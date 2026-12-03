#pragma once
#include <juce_audio_processors/juce_audio_processors.h>
#include "AudioFifo.h"
#include "MeterService.h"
#include "AdbHelper.h"

class R9MeterProcessor : public juce::AudioProcessor
{
public:
    R9MeterProcessor();
    ~R9MeterProcessor() override;

    void prepareToPlay (double sampleRate, int samplesPerBlock) override;
    void releaseResources() override {}
    bool isBusesLayoutSupported (const BusesLayout& layouts) const override;
    void processBlock (juce::AudioBuffer<float>&, juce::MidiBuffer&) override;
    using AudioProcessor::processBlock;

    juce::AudioProcessorEditor* createEditor() override;
    bool hasEditor() const override { return true; }

    const juce::String getName() const override { return JucePlugin_Name; }
    bool acceptsMidi() const override { return false; }
    bool producesMidi() const override { return false; }
    bool isMidiEffect() const override { return false; }
    // 무한 꼬리: 정지 후에도 호스트가 processBlock을 계속 불러 잔향까지 측정되게
    double getTailLengthSeconds() const override { return std::numeric_limits<double>::infinity(); }

    int getNumPrograms() override { return 1; }
    int getCurrentProgram() override { return 0; }
    void setCurrentProgram (int) override {}
    const juce::String getProgramName (int) override { return {}; }
    void changeProgramName (int, const juce::String&) override {}

    void getStateInformation (juce::MemoryBlock& destData) override;
    void setStateInformation (const void* data, int sizeInBytes) override;

    void setTarget (const juce::String& host, int port); // 전역 저장 포함
    MeterService& getService() noexcept { return service; }
    AdbHelper& getAdb() noexcept { return adbHelper; }

    // 레이아웃 프리셋: PC 전체에서 공유 (모든 세션/인스턴스)
    void setLayouts (const juce::var& layouts);
    void setThemes (const juce::var& themes);   // {"active", "custom":[...]} 전역 저장 + R9 전송
    void setAdbPath (const juce::String& path);
    void saveGlobal (const juce::String& key, const juce::var& value);

    // Insight의 "Export Loudness CSV" 형식 (0.5초 간격, 절대값)
    juce::String buildLoudnessCsv() const;

    // Relay 모드 (대사 버스에 넣어 Intelligibility 소스로 사용)
    void setRelayMode (bool on);
    bool isRelayMode() const noexcept { return relaySlot.load() >= 0; }
    void setRelayName (const juce::String& n);
    juce::String getRelayName() const { const juce::ScopedLock sl (nameLock); return relayName; }
    void updateTrackProperties (const TrackProperties& p) override;

private:
    static std::unique_ptr<juce::PropertiesFile> openGlobalSettings();

    AudioFifo fifo;
    MeterService service { fifo };
    AdbHelper adbHelper;
    juce::CriticalSection propsLock;
    std::atomic<int> relaySlot { -1 };
    mutable juce::CriticalSection nameLock;
    juce::String relayName { "Dialogue" };
    bool relayNameFromUser = false;
    bool wasPlaying = false;

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR (R9MeterProcessor)
};
