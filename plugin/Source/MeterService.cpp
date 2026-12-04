#include "MeterService.h"

namespace msg
{
    // PC → R9
    constexpr int hello = 0x01, levels = 0x02, loudness = 0x03, state = 0x04, historyReset = 0x05;
    constexpr int spectrum = 0x06, spectrogram = 0x07, soundField = 0x08, layout = 0x09;
    constexpr int intelligibility = 0x0A, relaySources = 0x0B, themes = 0x0C, scope = 0x0D, bandPoints = 0x0E;
    // R9 → PC
    constexpr int setState = 0x81, command = 0x82;
}

static constexpr int maxPointsPerMessage = 2048;
static constexpr juce::uint32 maxIncomingMessage = 1 << 20;

MeterService::MeterService (AudioFifo& f)
    : juce::Thread ("R9 Meter Service"), fifo (f)
{
    planar.assign ((size_t) r9::kMaxChannels, std::vector<float> (4096, 0.0f));
    mono.assign (4096, 0.0f);
    engine.prepare (48000.0, 2);
    spectrum.prepare (48000.0);
    sgram.prepare (48000.0);
    soundField.prepare (48000.0);
    scope.prepare (48000.0);
    intel.prepare (48000.0);
    layouts = Layouts::defaults();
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

void MeterService::setLayouts (const juce::var& l)
{
    {
        const juce::ScopedLock sl (layoutLock);
        layouts = Layouts::sanitize (l);
    }
    layoutsDirty = true;
}

juce::var MeterService::getLayouts() const
{
    const juce::ScopedLock sl (layoutLock);
    return layouts;
}

void MeterService::setThemes (const juce::var& t)
{
    {
        const juce::ScopedLock sl (layoutLock);
        themes = juce::JSON::parse (juce::JSON::toString (t)); // 깊은 복사
    }
    themesDirty = true;
}

juce::var MeterService::getThemes() const
{
    const juce::ScopedLock sl (layoutLock);
    return themes;
}

void MeterService::sendThemes()
{
    const auto t = getThemes();
    if (t.isObject()) sendJson (msg::themes, t);
}

void MeterService::applyAnalyzerSettings (const MeterSettings& s)
{
    const auto key = juce::String (s.fftSize) + "/" + juce::String (s.windowType) + "/" + juce::String (s.overlap) + "/" + juce::String (s.spectrumAvgMs)
                   + "/" + juce::String (s.sgFftSize) + "/" + juce::String (s.sgOverlap);
    if (key != analyzerConfigKey)
    {
        analyzerConfigKey = key;
        spectrum.configure (s.fftSize, (r9::WindowType) s.windowType, s.overlap, s.spectrumAvgMs);
        sgram.configure (s.sgFftSize, r9::WindowType::hann, s.sgOverlap, 0.0);
    }
    soundField.setDetection ((r9::SoundFieldAnalyzer::Detection) s.polarDetection);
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
            spectrum.prepare (sr);
            sgram.prepare (sr);
            soundField.prepare (sr);
            scope.prepare (sr);
            intel.prepare (sr);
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
        applyAnalyzerSettings (s);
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

    // 한 블록 분석 (실제 오디오든, 호스트가 멈춰서 대신 넣는 무음이든 같은 경로)
    auto analyze = [&] (int n)
    {
        engine.process (ptrs, chs, n);

        // Spectrum은 채널 평균, Sound Field는 L/R (모노면 같은 신호)
        for (int i = 0; i < n; ++i)
        {
            float m = 0.0f;
            for (int c = 0; c < chs; ++c) m += planar[(size_t) c][(size_t) i];
            mono[(size_t) i] = m / (float) juce::jmax (1, chs);
        }
        spectrum.process (mono.data(), n);
        // Spectrogram: 작은 조각으로 넣어서 FFT 프레임을 하나도 빠뜨리지 않고 모두 열로 만듦
        // (예전: 38 ms마다 최신 것만 보냄 → 프레임이 1~2개씩 불규칙하게 빠져 시간축이 떨림)
        for (int o = 0; o < n; o += 256)
        {
            const int m = juce::jmin (256, n - o);
            sgram.process (mono.data() + o, m);
            if (sgram.takeNewFrame() && (panelMask.load() & pSpectrogram) != 0 && ! paused.load())
                queueSpectrogramColumn();
        }
        soundField.process (ptrs[0], ptrs[chs >= 2 ? 1 : 0], n);
        scope.process (ptrs[0], ptrs[chs >= 2 ? 1 : 0], n);
    };

    for (;;)
    {
        const int n = fifo.pop (planar, 4096);
        if (n <= 0) break;
        analyze (n);
        lastAudioMs = lastFillMs = juce::Time::getMillisecondCounterHiRes();
    }

    // 재생을 멈추면 많은 호스트가 플러그인에 오디오를 더 넘기지 않음 → 마지막 스펙트럼·레벨이 그대로 멈춰 보임.
    // 150 ms 넘게 아무것도 안 오면 그동안의 시간만큼 무음을 대신 넣어 미터가 자연스럽게 내려가게 함.
    // (Integrated / LRA는 절대 게이트(−70 LUFS) 아래라 무음이 반영되지 않음)
    const double nowMs = juce::Time::getMillisecondCounterHiRes();
    if (nowMs - lastAudioMs > 150.0 && ! paused.load())
    {
        const double sr = engine.getSampleRate();
        int remaining = (int) juce::jmin (sr * 0.5, sr * (nowMs - lastFillMs) / 1000.0);
        if (remaining > 0)
        {
            for (auto& ch : planar) std::fill (ch.begin(), ch.end(), 0.0f);
            while (remaining > 0)
            {
                const int n = juce::jmin (remaining, 4096);
                analyze (n);
                remaining -= n;
            }
            lastFillMs = nowMs;
        }
    }

    // Intelligibility: 선택한 Relay 슬롯의 대사 오디오를 가져와 분석
    const int slot = s.relaySource;
    if (slot != consumedSlot)
    {
        RelayRegistry::get().releaseConsumer (consumedSlot, consumerId);
        consumedSlot = slot;
        intel.reset();
    }
    if (slot >= 0 && ! relayMode.load())
        for (;;)
        {
            const int got = RelayRegistry::get().pop (slot, consumerId, dialogueBuf.data(), (int) dialogueBuf.size());
            if (got <= 0) break;
            intel.processSpeech (dialogueBuf.data(), got);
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
    if (relayMode.load())
    {
        status = Status::idle;
        return false;
    }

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
    layoutsDirty = true;
    themesDirty = true;
    panelMask = pAll; // 예전 앱 호환: R9이 "panels"를 보내면 줄임
    lastRelayVersion = -1;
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

    if (layoutsDirty.exchange (false))
        sendLayouts();
    if (socket == nullptr) return;

    if (themesDirty.exchange (false))
        sendThemes();
    if (socket == nullptr) return;

    sendLoudness();
    if (socket == nullptr) return;

    // R9(구형 SD660, RAM 3GB)의 부담과 발열을 줄이기 위해 전송률을 낮춤:
    // Levels 30 Hz, Spectrum / Sound Field 20 Hz, Spectrogram 최대 20 Hz
    ++frameCounter;
    if ((frameCounter & 1) == 0)
    {
        sendLevels();
        if (socket != nullptr && (panelMask.load() & pScope) != 0) sendScope();
        else scope.takeColumns (waveCols); // 안 보내도 쌓이지 않게 비움
    }
    if (socket == nullptr) return;

    spectrum.takeNewFrame();
    sendSpectrogram();
    if (socket == nullptr) return;

    if (frameCounter % 3 == 0)
    {
        const int mask = panelMask.load();
        if (mask & pSpectrum) sendSpectrum();
        if (socket != nullptr && (mask & pSoundField)) sendSoundField();
        if (socket != nullptr && (mask & pBandPoints)) sendBandPoints();
        else scope.takeBandPoints (bandPts, 0);
    }
    if (socket == nullptr) return;

}

void MeterService::sendIntelligibility()
{
    const auto s = getSettings();
    r9::IntelligibilityAnalyzer::Result r;
    if (s.relaySource >= 0)
        r = intel.compute (s.listenerEnv);
    juce::MemoryOutputStream out (32);
    out.writeByte ((char) (r.valid ? 1 : 0));
    out.writeFloat (r.sii);
    out.writeFloat (r.sourcePhon);
    out.writeFloat (r.differencePhon);
    out.writeByte ((char) s.listenerEnv);
    out.writeByte ((char) s.relaySource);
    sendMessage (msg::intelligibility, out.getData(), out.getDataSize(), false);
}

void MeterService::sendRelaySources()
{
    sendJson (msg::relaySources, RelayRegistry::get().list());
}

void MeterService::sendLayouts()
{
    sendJson (msg::layout, getLayouts());
}

static void writeCentiDb (juce::MemoryOutputStream& out, float db)
{
    out.writeShort ((short) juce::jlimit (-15000, 3000, (int) std::lround (db * 100.0f)));
}

void MeterService::sendSpectrum()
{
    const auto s = getSettings();
    const float fMin = 20.0f, fMax = (float) juce::jmin (20000.0, spectrum.getSampleRate() * 0.5);
    juce::MemoryOutputStream out (2048);
    out.writeByte ((char) s.spectrumType);
    if (s.spectrumType == 0)
    {
        spectrum.linearSpectrum (s.specPoints, fMin, fMax, scratch);
        out.writeShort ((short) scratch.size());
        out.writeFloat (fMin);
        out.writeFloat (fMax);
    }
    else
    {
        spectrum.bandSpectrum ((r9::SpectrumType) s.spectrumType, scratch2, scratch);
        out.writeShort ((short) scratch.size());
        out.writeFloat (fMin);
        out.writeFloat (fMax);
        for (float c : scratch2) out.writeFloat (c);
    }
    for (float v : scratch) writeCentiDb (out, v);
    sendMessage (msg::spectrum, out.getData(), out.getDataSize(), false);
}

// Spectrogram 열: 512개 로그 간격 빈 (−120..0 dB → 0..255). FFT 홉마다 하나씩 (4096·75 % → 약 47열/초)
void MeterService::queueSpectrogramColumn()
{
    if (sgPending.size() >= 64) sgPending.erase (sgPending.begin()); // 연결이 막히면 오래된 것부터 버림
    const float fMin = 20.0f, fMax = (float) juce::jmin (20000.0, sgram.getSampleRate() * 0.5);
    const int bins = getSettings().sgBins;
    sgram.linearSpectrum (bins, fMin, fMax, sgScratch, false);
    std::vector<juce::uint8> col ((size_t) bins);
    for (int k = 0; k < bins; ++k)
        col[(size_t) k] = (juce::uint8) juce::jlimit (0, 255, (int) std::lround ((sgScratch[(size_t) k] + 120.0f) * 255.0f / 120.0f));
    sgPending.push_back (std::move (col));
}

void MeterService::sendSpectrogram()
{
    if (sgPending.empty()) return;
    const float fMin = 20.0f, fMax = (float) juce::jmin (20000.0, sgram.getSampleRate() * 0.5);
    for (auto& col : sgPending)
    {
        juce::MemoryOutputStream out (col.size() + 16);
        out.writeShort ((short) col.size());
        out.writeFloat (fMin);
        out.writeFloat (fMax);
        out.write (col.data(), col.size());
        if (! sendMessage (msg::spectrogram, out.getData(), out.getDataSize(), false)) break;
    }
    sgPending.clear();
}

// 0x0D SCOPE (30 Hz): VU · 피크 · 3밴드 · 대역 상관도 · 파형 열 · 오실로스코프
void MeterService::sendScope()
{
    juce::MemoryOutputStream out (4096);
    out.writeByte (1);
    for (int c = 0; c < 4; ++c) out.writeFloat (scope.vu (c));
    for (int c = 0; c < 4; ++c) out.writeFloat (scope.takePeak (c));
    for (int b = 0; b < 3; ++b) out.writeFloat (scope.bandRms (b));
    for (int b = 0; b < 3; ++b) out.writeFloat (scope.bandCorrelation (b));
    scope.takeColumns (waveCols);
    const int nc = juce::jmin ((int) waveCols.size(), 2000);
    out.writeShort ((short) nc);
    for (int i = (int) waveCols.size() - nc; i < (int) waveCols.size(); ++i)
    {
        out.write (waveCols[(size_t) i].mm, 8);
        out.write (waveCols[(size_t) i].band, 3);
    }
    const int period = scope.scope (scopeBuf, getSettings().scopeFollow);
    float peakAbs = 1e-6f;
    for (float v : scopeBuf) peakAbs = juce::jmax (peakAbs, std::abs (v));
    out.writeFloat (peakAbs);
    out.writeInt (period);
    out.writeShort ((short) scopeBuf.size());
    for (float v : scopeBuf) out.writeByte ((char) juce::jlimit (-127, 127, (int) std::lround (v / peakAbs * 127.0f)));
    out.writeFloat ((float) scope.getSampleRate());
    sendMessage (msg::scope, out.getData(), out.getDataSize(), false);
}

// 0x0E 대역별 Sound Field 점 (20 Hz): 저/중/고역 각각 l,r (16384 = 1.0)
void MeterService::sendBandPoints()
{
    scope.takeBandPoints (bandPts, 160);
    juce::MemoryOutputStream out (4096);
    for (auto& v : bandPts)
    {
        out.writeShort ((short) (v.size() / 2));
        for (float x : v) out.writeShort ((short) juce::jlimit (-32767, 32767, (int) std::lround (x * 16384.0f)));
    }
    sendMessage (msg::bandPoints, out.getData(), out.getDataSize(), false);
}

void MeterService::sendSoundField()
{
    soundField.takePoints (scratch, 256);
    juce::MemoryOutputStream out (4096);
    out.writeFloat (soundField.correlation());
    out.writeFloat (soundField.balance());
    const int n = (int) scratch.size() / 2;
    out.writeShort ((short) n);
    for (float v : scratch) // 16384 = 1.0 (±2.0까지 표현해서 클립 샘플 구분)
        out.writeShort ((short) juce::jlimit (-32767, 32767, (int) std::lround (v * 16384.0f)));
    const auto& polar = soundField.polarLevels();
    out.writeByte ((char) polar.size());
    for (float v : polar)
        out.writeShort ((short) (juce::uint16) juce::jlimit (0, 65535, (int) std::lround (v * 16384.0f)));
    sendMessage (msg::soundField, out.getData(), out.getDataSize(), false);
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
        if (json.hasProperty ("layoutActive"))
        {
            juce::var copy;
            {
                const juce::ScopedLock sl (layoutLock);
                if (auto* o = layouts.getDynamicObject())
                    o->setProperty ("active", (int) json["layoutActive"]);
                copy = layouts;
            }
            if (onLayoutsChangedByR9) onLayoutsChangedByR9 (copy);
        }
        if (json.hasProperty ("themeActive"))
        {
            juce::var copy;
            {
                const juce::ScopedLock sl (layoutLock);
                if (! themes.isObject()) themes = juce::var (new juce::DynamicObject());
                themes.getDynamicObject()->setProperty ("active", json["themeActive"]);
                copy = themes;
            }
            if (onThemesChangedByR9) onThemesChangedByR9 (copy);
        }
        updateSettings (json);
    }
    else if (type == msg::command)
    {
        const auto cmd = json["cmd"].toString();
        if (cmd == "reset")       requestReset();
        else if (cmd == "pause")  setPaused (true);
        else if (cmd == "resume") setPaused (false);
        else if (cmd == "panels")
        {
            int mask = 0;
            if (auto* ids = json["ids"].getArray())
                for (auto& v : *ids)
                {
                    const auto id = v.toString();
                    if (id == "spectrum") mask |= pSpectrum;
                    else if (id == "spectrogram") mask |= pSpectrogram;
                    else if (id == "soundfield") mask |= pSoundField;
                    else if (id == "bandpoints") mask |= pBandPoints;
                    else if (id == "vu" || id == "waveform" || id == "oscilloscope" || id == "scope") mask |= pScope;
                }
            panelMask = mask;
        }
        stateDirty = true;
    }
}
