#include "MeterService.h"

namespace msg
{
    // PC → R9
    constexpr int hello = 0x01, levels = 0x02, loudness = 0x03, state = 0x04, historyReset = 0x05;
    // R9 → PC
    constexpr int setState = 0x81, command = 0x82;
}

static constexpr int maxPointsPerMessage = 2048;
static constexpr juce::uint32 maxIncomingMessage = 1 << 20;

MeterService::MeterService (AudioFifo& f)
    : juce::Thread ("R9 Meter Service"), fifo (f)
{
    planar.assign ((size_t) r9::kMaxChannels, std::vector<float> (4096, 0.0f));
    engine.prepare (48000.0, 2);
    startThread (juce::Thread::Priority::normal);
}

MeterService::~MeterService()
{
    signalThreadShouldExit();
    {
        const juce::ScopedLock sl (targetLock);
        if (socket != nullptr)
            socket->close();
    }
    stopThread (3000);
}

// ------------------------------------------------------------------ public API
void MeterService::prepare (double sampleRate, int numChannels)
{
    pendingChannels = numChannels;
    pendingSampleRate = sampleRate;
}

void MeterService::setTarget (const juce::String& h, int p)
{
    const juce::ScopedLock sl (targetLock);
    host = h.trim();
    port = p;
    targetChanged = true;
}

juce::String MeterService::getHost() const { const juce::ScopedLock sl (targetLock); return host; }
int MeterService::getPort() const           { const juce::ScopedLock sl (targetLock); return port; }

MeterSettings MeterService::getSettings() const
{
    const juce::ScopedLock sl (settingsLock);
    return settings;
}

void MeterService::updateSettings (const juce::var& partial)
{
    {
        const juce::ScopedLock sl (settingsLock);
        settings.applyVar (partial);
    }
    settingsDirty = true;
    stateDirty = true;
}

void MeterService::replaceSettings (const MeterSettings& s)
{
    {
        const juce::ScopedLock sl (settingsLock);
        settings = s;
    }
    settingsDirty = true;
    stateDirty = true;
}

r9::LoudnessSnapshot MeterService::getSnapshot() const
{
    const juce::ScopedLock sl (engineLock);
    return engine.snapshot();
}

std::vector<r9::HistoryPoint> MeterService::copyHistory() const
{
    const juce::ScopedLock sl (engineLock);
    return engine.history();
}

// ------------------------------------------------------------------ thread
void MeterService::run()
{
    constexpr double frameMs = 1000.0 / 60.0;
    auto next = juce::Time::getMillisecondCounterHiRes();

    while (! threadShouldExit())
    {
        processAudio();
        handleNetwork();

        next += frameMs;
        const auto now = juce::Time::getMillisecondCounterHiRes();
        if (next < now) next = now;
        wait (juce::jmax (1, (int) (next - now)));
    }
}

void MeterService::processAudio()
{
    bool didReset = false;

    // 샘플레이트/채널 변경 → 엔진 재준비 (측정 리셋)
    if (const double sr = pendingSampleRate.exchange (0.0); sr > 0.0)
    {
        const juce::ScopedLock sl (engineLock);
        const int ch = pendingChannels.load();
        if (std::abs (sr - engine.getSampleRate()) > 0.5 || ch != engine.getNumChannels())
        {
            engine.prepare (sr, ch);
            didReset = true;
        }
    }

    // 설정 반영 (게이트, RMS 적분시간)
    if (settingsDirty.exchange (false))
    {
        const auto s = getSettings();
        const juce::ScopedLock sl (engineLock);
        engine.setGate (s.gate);
        engine.setRmsIntegrationMs (s.rmsIntegrationMs);
    }

    const auto s = getSettings();

    // Hold 꺼짐: 재생이 다시 시작될 때마다 리셋 (Insight 동작)
    const int psc = playStartCounter.load();
    if (psc != lastPlayStartCounter)
    {
        lastPlayStartCounter = psc;
        if (! s.hold)
            resetRequested = true;
    }

    if (resetRequested.exchange (false))
    {
        const juce::ScopedLock sl (engineLock);
        engine.reset();
        didReset = true;
    }

    if (didReset)
    {
        historySent = 0;
        if (socket != nullptr)
            sendMessage (msg::historyReset, nullptr, 0, true);
    }

    const bool measuring = (transportMeasuring.load() || s.measureWhenStopped) && ! paused.load();
    if (measuring == engine.isLoudnessFrozen())
        stateDirty = true; // R9에 측정 상태 변화를 알림

    const juce::ScopedLock sl (engineLock);
    engine.setLoudnessFrozen (! measuring);

    const int chs = juce::jmin (fifo.getNumChannels(), engine.getNumChannels());
    const float* ptrs[r9::kMaxChannels];
    for (int c = 0; c < r9::kMaxChannels; ++c)
        ptrs[c] = planar[(size_t) c].data();

    for (;;)
    {
        const int n = fifo.pop (planar, 4096);
        if (n <= 0) break;
        engine.process (ptrs, chs, n);
        lastAudioMs = juce::Time::getMillisecondCounterHiRes();
    }
}

// ------------------------------------------------------------------ network
void MeterService::closeSocket()
{
    const juce::ScopedLock sl (targetLock);
    if (socket != nullptr)
    {
        socket->close();
        socket.reset();
    }
    rxBuffer.reset();
    status = host.isEmpty() ? Status::idle : Status::connecting;
}

bool MeterService::ensureConnected()
{
    juce::String h;
    int p;
    {
        const juce::ScopedLock sl (targetLock);
        h = host;
        p = port;
    }
    if (targetChanged.exchange (false))
        closeSocket();

    if (socket != nullptr && socket->isConnected())
        return true;

    if (h.isEmpty() || p <= 0)
    {
        status = Status::idle;
        return false;
    }

    const auto now = juce::Time::currentTimeMillis();
    if (now - lastConnectAttemptMs < 1000)
        return false;
    lastConnectAttemptMs = now;
    status = Status::connecting;

    auto s = std::make_unique<juce::StreamingSocket>();
    if (! s->connect (h, p, 500))
        return false;

    {
        const juce::ScopedLock sl (targetLock);
        socket = std::move (s);
    }
    status = Status::connected;
    lastWriteOkMs = now;
    rxBuffer.reset();

    // 접속 직후: 인사 → 상태 → 히스토리 전체 재전송
    sendHello();
    sendState();
    sendMessage (msg::historyReset, nullptr, 0, true);
    historySent = 0;
    return socket != nullptr;
}

void MeterService::handleNetwork()
{
    if (! ensureConnected())
        return;

    readIncoming();
    if (socket == nullptr) return;

    if (stateDirty.exchange (false))
        sendState();
    if (socket == nullptr) return;

    sendLoudness();
    if (socket == nullptr) return;

    sendLevels();
}

bool MeterService::sendMessage (int type, const void* data, size_t size, bool mustSend)
{
    if (socket == nullptr)
        return false;

    const auto now = juce::Time::currentTimeMillis();
    if (socket->waitUntilReady (false, mustSend ? 2000 : 0) != 1)
    {
        // 쓰기가 3초 넘게 막히면 WiFi가 끊긴 것으로 보고 재접속
        if (mustSend || now - lastWriteOkMs > 3000)
            closeSocket();
        return false;
    }

    juce::MemoryOutputStream out (size + 5);
    out.writeInt ((int) (size + 1)); // little-endian 길이 (type 바이트 포함)
    out.writeByte ((char) type);
    if (size > 0)
        out.write (data, size);

    const int total = (int) out.getDataSize();
    if (socket->write (out.getData(), total) != total)
    {
        closeSocket();
        return false;
    }
    lastWriteOkMs = now;
    return true;
}

bool MeterService::sendJson (int type, const juce::var& v)
{
    const auto text = juce::JSON::toString (v, true).toStdString();
    return sendMessage (type, text.data(), text.size(), true);
}

void MeterService::sendHello()
{
    auto* o = new juce::DynamicObject();
    o->setProperty ("proto", 1);
    o->setProperty ("app", "R9 Meter");
    o->setProperty ("version", JucePlugin_VersionString);
    {
        const juce::ScopedLock sl (engineLock);
        o->setProperty ("sampleRate", engine.getSampleRate());
        o->setProperty ("channels", engine.getNumChannels());
    }
    o->setProperty ("hopSeconds", 0.1);
    o->setProperty ("presets", MeterSettings::presetsAsVar());
    sendJson (msg::hello, juce::var (o));
}

void MeterService::sendState()
{
    auto v = getSettings().toVar();
    if (auto* o = v.getDynamicObject())
    {
        o->setProperty ("paused", paused.load());
        o->setProperty ("measuring", ! engine.isLoudnessFrozen());
    }
    sendJson (msg::state, v);
}

bool MeterService::sendLoudness()
{
    r9::LoudnessSnapshot snap;
    std::vector<r9::HistoryPoint> pts;
    size_t first;
    bool frozen;
    {
        const juce::ScopedLock sl (engineLock);
        const auto& h = engine.history();
        if (historySent > h.size()) historySent = 0;
        // 새 히스토리 포인트가 없고 처음도 아니면 보낼 필요 없음 (10Hz)
        if (h.size() == historySent && historySent != 0)
            return true;
        first = historySent;
        const size_t count = juce::jmin ((size_t) maxPointsPerMessage, h.size() - first);
        pts.assign (h.begin() + (long) first, h.begin() + (long) (first + count));
        snap = engine.snapshot();
        frozen = engine.isLoudnessFrozen();
    }

    juce::MemoryOutputStream out (64 + pts.size() * 12);
    for (float v : { snap.momentary, snap.shortTerm, snap.integrated, snap.momentaryMax,
                     snap.lra, snap.lraLow, snap.lraHigh, snap.truePeakMax })
        out.writeFloat (v);
    out.writeDouble (snap.elapsedSeconds);
    out.writeByte ((char) ((paused.load() ? 1 : 0) | (frozen ? 2 : 0)));
    out.writeInt ((int) first);
    out.writeShort ((short) pts.size());
    for (const auto& p : pts)
    {
        out.writeFloat (p.m);
        out.writeFloat (p.s);
        out.writeFloat (p.i);
    }

    if (sendMessage (msg::loudness, out.getData(), out.getDataSize(), true))
    {
        historySent = first + pts.size();
        return true;
    }
    return false;
}

void MeterService::sendLevels()
{
    juce::MemoryOutputStream out (1 + r9::kMaxChannels * 8);
    {
        const juce::ScopedLock sl (engineLock);
        const int n = engine.getNumChannels();
        const bool silent = juce::Time::getMillisecondCounterHiRes() - lastAudioMs > 250.0;
        out.writeByte ((char) n);
        for (int c = 0; c < n; ++c)
        {
            const float pk = engine.takeChannelPeak (c);
            out.writeFloat (silent ? 0.0f : pk);
            out.writeFloat (silent ? 0.0f : engine.channelRms (c)); // 호스트가 처리를 멈추면 0으로
        }
    }
    sendMessage (msg::levels, out.getData(), out.getDataSize(), false);
}

void MeterService::readIncoming()
{
    char buf[4096];
    while (socket != nullptr && socket->waitUntilReady (true, 0) == 1)
    {
        const int n = socket->read (buf, (int) sizeof (buf), false);
        if (n <= 0) { closeSocket(); return; } // 상대가 연결을 닫음
        rxBuffer.append (buf, (size_t) n);
    }

    // [u32 len][u8 type][payload]
    for (;;)
    {
        if (rxBuffer.getSize() < 5) break;
        const auto* d = static_cast<const juce::uint8*> (rxBuffer.getData());
        const juce::uint32 len = (juce::uint32) d[0] | ((juce::uint32) d[1] << 8) | ((juce::uint32) d[2] << 16) | ((juce::uint32) d[3] << 24);
        if (len == 0 || len > maxIncomingMessage) { closeSocket(); return; }
        if (rxBuffer.getSize() < 4 + (size_t) len) break;
        const int type = d[4];
        juce::MemoryBlock payload (d + 5, len - 1);
        rxBuffer.removeSection (0, 4 + (size_t) len);
        handleMessage (type, payload);
        if (socket == nullptr) return;
    }
}

void MeterService::handleMessage (int type, const juce::MemoryBlock& payload)
{
    const auto json = juce::JSON::parse (payload.toString());
    if (type == msg::setState)
    {
        updateSettings (json);
    }
    else if (type == msg::command)
    {
        const auto cmd = json["cmd"].toString();
        if (cmd == "reset")       requestReset();
        else if (cmd == "pause")  setPaused (true);
        else if (cmd == "resume") setPaused (false);
        stateDirty = true;
    }
}
