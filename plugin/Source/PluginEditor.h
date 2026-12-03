#pragma once
#include <juce_audio_processors/juce_audio_processors.h>
#include "PluginProcessor.h"

// PC 쪽 창: 연결 설정 + 간단한 수치 + 공통 조작(Reset/Pause/Hold, 프리셋, CSV).
// 미터 화면 자체는 R9 앱에 있습니다.
class R9MeterEditor : public juce::AudioProcessorEditor, private juce::Timer
{
public:
    explicit R9MeterEditor (R9MeterProcessor&);
    ~R9MeterEditor() override = default;

    void paint (juce::Graphics&) override;
    void resized() override;

private:
    void timerCallback() override;
    void applyTarget();
    void exportCsv();

    R9MeterProcessor& processor;
    juce::Label title, hostLabel, portLabel, statusLabel;
    juce::TextEditor hostEdit, portEdit;
    juce::TextButton connectButton, resetButton, pauseButton, csvButton;
    juce::ToggleButton holdToggle, stoppedToggle;
    juce::ComboBox presetBox;
    std::unique_ptr<juce::FileChooser> chooser;

    r9::LoudnessSnapshot snap;
    MeterSettings shownSettings;

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR (R9MeterEditor)
};
