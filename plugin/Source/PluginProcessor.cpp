#include "PluginProcessor.h"
#include "PluginEditor.h"

R9MeterProcessor::R9MeterProcessor()
    : AudioProcessor (BusesProperties()
                          .withInput ("Input", juce::AudioChannelSet::stereo(), true)
                          .withOutput ("Output", juce::AudioChannelSet::stereo(), true))
{
    if (auto props = openGlobalSettings())
    {
        const auto host = props->getValue ("host", "");
        service.setTarget (host, props->getIntValue ("port", MeterService::defaultPort));
        adbHelper.setDevice (host);
        if (props->containsKey ("adbPath"))
            adbHelper.setAdbPath (props->getValue ("adbPath"));
        if (props->containsKey ("layouts"))
            service.setLayouts (juce::JSON::parse (props->getValue ("layouts")));
        adbHelper.setKeepAlive (props->getBoolValue ("adbKeepAlive", false));
        if (props->containsKey ("themes"))
            service.setThemes (juce::JSON::parse (props->getValue ("themes")));
    }

    // R9에서 레이아웃을 넘기면 PC에도 기억
    service.onLayoutsChangedByR9 = [this] (const juce::var& l) { saveGlobal ("layouts", juce::JSON::toString (l, true)); };
    service.onThemesChangedByR9 = [this] (const juce::var& t) { saveGlobal ("themes", juce::JSON::toString (t, true)); };
}

R9MeterProcessor::~R9MeterProcessor()
{
    RelayRegistry::get().release (relaySlot.exchange (-1));
}

void R9MeterProcessor::setRelayMode (bool on)
{
    if (on == isRelayMode()) return;
    if (on) relaySlot = RelayRegistry::get().acquire (getRelayName());
    else RelayRegistry::get().release (relaySlot.exchange (-1));
    service.setRelayMode (relaySlot.load() >= 0);
}

void R9MeterProcessor::setRelayName (const juce::String& n)
{
    {
        const juce::ScopedLock sl (nameLock);
        relayName = n.trim().isEmpty() ? juce::String ("Dialogue") : n.trim();
        relayNameFromUser = true;
    }
    RelayRegistry::get().setName (relaySlot.load(), getRelayName());
}

void R9MeterProcessor::updateTrackProperties (const TrackProperties& p)
{
    // 사용자가 이름을 직접 정하지 않았으면 DAW 트랙 이름을 Relay 이름으로
    if (p.name.isNotEmpty() && ! relayNameFromUser)
    {
        {
            const juce::ScopedLock sl (nameLock);
            relayName = p.name;
        }
        RelayRegistry::get().setName (relaySlot.load(), getRelayName());
    }
}

void R9MeterProcessor::saveGlobal (const juce::String& key, const juce::var& value)
{
    const juce::ScopedLock sl (propsLock);
    if (auto props = openGlobalSettings())
    {
        props->setValue (key, value);
        props->saveIfNeeded();
    }
}

void R9MeterProcessor::setThemes (const juce::var& t)
{
    service.setThemes (t);
    saveGlobal ("themes", juce::JSON::toString (t, true));
}

void R9MeterProcessor::setLayouts (const juce::var& l)
{
    service.setLayouts (l);
    saveGlobal ("layouts", juce::JSON::toString (service.getLayouts(), true));
}

void R9MeterProcessor::setAdbPath (const juce::String& path)
{
    adbHelper.setAdbPath (path);
    saveGlobal ("adbPath", path);
}

std::unique_ptr<juce::PropertiesFile> R9MeterProcessor::openGlobalSettings()
{
    juce::PropertiesFile::Options o;
    o.applicationName = "R9Meter";
    o.filenameSuffix = ".settings";
    o.folderName = "R9Meter";
    o.osxLibrarySubFolder = "Application Support";
    return std::make_unique<juce::PropertiesFile> (o);
}

void R9MeterProcessor::setTarget (const juce::String& host, int port)
{
    service.setTarget (host, port);
    adbHelper.setDevice (host);
    saveGlobal ("host", host);
    saveGlobal ("port", port);
}

void R9MeterProcessor::prepareToPlay (double sampleRate, int)
{
    service.prepare (sampleRate, juce::jmax (1, getTotalNumInputChannels()));
}

bool R9MeterProcessor::isBusesLayoutSupported (const BusesLayout& layouts) const
{
    // 1차: 모노/스테레오. (엔진은 10채널까지 지원 — 서라운드는 이후 단계에서 활성화)
    const auto& out = layouts.getMainOutputChannelSet();
    if (out != juce::AudioChannelSet::mono() && out != juce::AudioChannelSet::stereo())
        return false;
    return layouts.getMainInputChannelSet() == out;
}

void R9MeterProcessor::processBlock (juce::AudioBuffer<float>& buffer, juce::MidiBuffer&)
{
    juce::ScopedNoDenormals noDenormals;

    // 트랜스포트: 재생 중에만 라우드니스 측정. 트랜스포트 정보가 없는 호스트는 항상 측정.
    bool playing = true;
    if (auto* ph = getPlayHead())
        if (auto pos = ph->getPosition())
            playing = pos->getIsPlaying();

    if (playing && ! wasPlaying)
        service.playStartCounter.fetch_add (1, std::memory_order_relaxed);
    wasPlaying = playing;
    service.transportMeasuring.store (playing, std::memory_order_relaxed);

    // 오디오는 그대로 통과. 분석용으로 복사만 함.
    fifo.push (buffer, getTotalNumInputChannels());
    if (const int slot = relaySlot.load(std::memory_order_relaxed); slot >= 0)
        RelayRegistry::get().push (slot, buffer, getTotalNumInputChannels());
}

void R9MeterProcessor::getStateInformation (juce::MemoryBlock& destData)
{
    // 타깃 설정은 세션에 저장 (Insight와 동일)
    juce::ValueTree t ("R9Meter");
    t.setProperty ("settings", juce::JSON::toString (service.getSettings().toVar(), true), nullptr);
    t.setProperty ("relay", isRelayMode(), nullptr);
    if (relayNameFromUser) t.setProperty ("relayName", getRelayName(), nullptr);
    juce::MemoryOutputStream os (destData, false);
    t.writeToStream (os);
}

void R9MeterProcessor::setStateInformation (const void* data, int sizeInBytes)
{
    auto t = juce::ValueTree::readFromData (data, (size_t) sizeInBytes);
    if (! t.isValid() || ! t.hasProperty ("settings"))
        return;
    if (t.hasProperty ("relayName")) setRelayName (t["relayName"].toString());
    setRelayMode ((bool) t.getProperty ("relay", false));
    MeterSettings s;
    s.applyVar (juce::JSON::parse (t["settings"].toString()));
    // applyVar는 개별 값 변경 시 Custom으로 바꾸므로, 저장된 프리셋 번호를 다시 넣어줌
    s.presetIndex = (int) juce::JSON::parse (t["settings"].toString())["preset"];
    service.replaceSettings (s);
}

juce::String R9MeterProcessor::buildLoudnessCsv() const
{
    const auto hist = service.copyHistory();
    auto fmt = [] (float v) { return std::isnan (v) ? juce::String ("-inf") : juce::String (v, 4); };

    juce::String csv = "h:m:s.ms, Integrated [LKFS], Short-term [LKFS], Momentary [LKFS],\n";
    // 히스토리는 0.1초 간격 → 0.5초마다 기록
    for (size_t i = 4; i < hist.size(); i += 5)
    {
        const double t = (double) (i + 1) * 0.1;
        const int h = (int) (t / 3600.0), m = (int) (std::fmod (t, 3600.0) / 60.0);
        const double sec = std::fmod (t, 60.0);
        csv << juce::String (h).paddedLeft ('0', 2) << ":" << juce::String (m).paddedLeft ('0', 2) << ":"
            << juce::String (sec, 1) << ", "
            << fmt (hist[i].i) << ", " << fmt (hist[i].s) << ", " << fmt (hist[i].m) << ",\n";
    }
    return csv;
}

juce::AudioProcessorEditor* R9MeterProcessor::createEditor()
{
    return new R9MeterEditor (*this);
}

juce::AudioProcessor* JUCE_CALLTYPE createPluginFilter()
{
    return new R9MeterProcessor();
}
