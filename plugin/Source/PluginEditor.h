#pragma once
#include <juce_audio_processors/juce_audio_processors.h>
#include "PluginProcessor.h"

// PC 쪽 창: [연결] [레이아웃] [ADB] 탭. 미터 화면 자체는 R9 앱에 있습니다.
class R9MeterEditor : public juce::AudioProcessorEditor
{
public:
    explicit R9MeterEditor (R9MeterProcessor&);
    ~R9MeterEditor() override = default;

    void paint (juce::Graphics&) override;
    void resized() override;

private:
    juce::TabbedComponent tabs { juce::TabbedButtonBar::TabsAtTop };

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR (R9MeterEditor)
};
