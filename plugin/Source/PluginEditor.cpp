#include "PluginEditor.h"

static juce::String u8 (const char* s) { return juce::String::fromUTF8 (s); }

static juce::String fmtLufs (float v)
{
    return std::isnan (v) ? juce::String ("--.-") : juce::String (v, 1);
}

R9MeterEditor::R9MeterEditor (R9MeterProcessor& p)
    : AudioProcessorEditor (&p), processor (p)
{
    auto& svc = p.getService();

    title.setText ("R9 Meter", juce::dontSendNotification);
    title.setFont (juce::FontOptions (22.0f, juce::Font::bold));
    addAndMakeVisible (title);

    hostLabel.setText (u8 ("R9 IP"), juce::dontSendNotification);
    portLabel.setText (u8 ("포트"), juce::dontSendNotification);
    addAndMakeVisible (hostLabel);
    addAndMakeVisible (portLabel);

    hostEdit.setText (svc.getHost(), false);
    hostEdit.setTextToShowWhenEmpty ("172.30.1.13", juce::Colours::grey);
    hostEdit.onReturnKey = [this] { applyTarget(); };
    addAndMakeVisible (hostEdit);

    portEdit.setText (juce::String (svc.getPort()), false);
    portEdit.setInputRestrictions (5, "0123456789");
    portEdit.onReturnKey = [this] { applyTarget(); };
    addAndMakeVisible (portEdit);

    connectButton.setButtonText (u8 ("연결"));
    connectButton.onClick = [this] { applyTarget(); };
    addAndMakeVisible (connectButton);

    statusLabel.setFont (juce::FontOptions (15.0f));
    addAndMakeVisible (statusLabel);

    // 프리셋
    int id = 1;
    for (const auto& lp : loudnessPresets())
        presetBox.addItem (u8 (lp.name), id++);
    presetBox.setTextWhenNothingSelected ("Custom");
    presetBox.onChange = [this]
    {
        const int idx = presetBox.getSelectedId() - 1;
        if (idx >= 0)
        {
            auto* o = new juce::DynamicObject();
            o->setProperty ("preset", idx);
            processor.getService().updateSettings (juce::var (o));
        }
    };
    addAndMakeVisible (presetBox);

    resetButton.setButtonText ("Reset");
    resetButton.onClick = [this] { processor.getService().requestReset(); };
    addAndMakeVisible (resetButton);

    pauseButton.setButtonText ("Pause");
    pauseButton.setClickingTogglesState (true);
    pauseButton.onClick = [this] { processor.getService().setPaused (pauseButton.getToggleState()); };
    addAndMakeVisible (pauseButton);

    holdToggle.setButtonText (u8 ("Hold (정지해도 값 유지)"));
    holdToggle.onClick = [this]
    {
        auto* o = new juce::DynamicObject();
        o->setProperty ("hold", holdToggle.getToggleState());
        processor.getService().updateSettings (juce::var (o));
    };
    addAndMakeVisible (holdToggle);

    stoppedToggle.setButtonText (u8 ("트랜스포트 정지 중에도 측정"));
    stoppedToggle.onClick = [this]
    {
        auto* o = new juce::DynamicObject();
        o->setProperty ("measureWhenStopped", stoppedToggle.getToggleState());
        processor.getService().updateSettings (juce::var (o));
    };
    addAndMakeVisible (stoppedToggle);

    csvButton.setButtonText (u8 ("Loudness CSV 내보내기"));
    csvButton.onClick = [this] { exportCsv(); };
    addAndMakeVisible (csvButton);

    setSize (460, 360);
    startTimerHz (10);
    timerCallback();
}

void R9MeterEditor::applyTarget()
{
    processor.setTarget (hostEdit.getText().trim(), portEdit.getText().getIntValue());
}

void R9MeterEditor::exportCsv()
{
    chooser = std::make_unique<juce::FileChooser> (u8 ("Loudness CSV 저장"),
                                                   juce::File::getSpecialLocation (juce::File::userDocumentsDirectory).getChildFile ("loudness.csv"),
                                                   "*.csv");
    chooser->launchAsync (juce::FileBrowserComponent::saveMode | juce::FileBrowserComponent::warnAboutOverwriting,
                          [this] (const juce::FileChooser& fc)
                          {
                              const auto f = fc.getResult();
                              if (f != juce::File())
                                  f.replaceWithText (processor.buildLoudnessCsv());
                          });
}

void R9MeterEditor::timerCallback()
{
    auto& svc = processor.getService();
    using S = MeterService::Status;
    switch (svc.getStatus())
    {
        case S::connected:
            statusLabel.setText (u8 ("● R9 연결됨"), juce::dontSendNotification);
            statusLabel.setColour (juce::Label::textColourId, juce::Colour (0xff3ddc84));
            break;
        case S::connecting:
            statusLabel.setText (u8 ("● 연결 시도 중… (R9에서 앱이 켜져 있나요?)"), juce::dontSendNotification);
            statusLabel.setColour (juce::Label::textColourId, juce::Colour (0xffffb300));
            break;
        case S::idle:
            statusLabel.setText (u8 ("● R9 앱에 표시된 IP를 입력하고 '연결'을 누르세요"), juce::dontSendNotification);
            statusLabel.setColour (juce::Label::textColourId, juce::Colours::lightgrey);
            break;
    }

    shownSettings = svc.getSettings();
    if (shownSettings.presetIndex >= 0)
        presetBox.setSelectedId (shownSettings.presetIndex + 1, juce::dontSendNotification);
    else
        presetBox.setSelectedId (0, juce::dontSendNotification);
    holdToggle.setToggleState (shownSettings.hold, juce::dontSendNotification);
    stoppedToggle.setToggleState (shownSettings.measureWhenStopped, juce::dontSendNotification);
    pauseButton.setToggleState (svc.isPaused(), juce::dontSendNotification);

    snap = svc.getSnapshot();
    repaint (0, 230, getWidth(), 130);
}

void R9MeterEditor::paint (juce::Graphics& g)
{
    g.fillAll (juce::Colour (0xff15171c));

    // 간단 수치 (R9 화면과 같은 판정 색)
    auto area = juce::Rectangle<int> (16, 290, getWidth() - 32, 56);
    const int w = area.getWidth() / 5;
    const auto& s = shownSettings;
    struct Item { const char* label; juce::String value; juce::Colour col; };
    const auto white = juce::Colours::white;
    const auto red = juce::Colour (0xffff5252), yellow = juce::Colour (0xffffd54f);
    Item items[] = {
        { "Integrated", fmtLufs (snap.integrated), (! std::isnan (snap.integrated) && snap.integrated > s.loudnessTarget + s.tolerance) ? red : white },
        { "Short-term", fmtLufs (snap.shortTerm), (! std::isnan (snap.shortTerm) && snap.shortTerm > s.loudnessTarget) ? yellow : white },
        { "Momentary", fmtLufs (snap.momentary), (! std::isnan (snap.momentary) && snap.momentary > s.loudnessTarget) ? yellow : white },
        { "LRA", fmtLufs (snap.lra), (! std::isnan (snap.lra) && (snap.lra < s.lraMin || snap.lra > s.lraMax)) ? red : white },
        { "TP Max", fmtLufs (snap.truePeakMax), (! std::isnan (snap.truePeakMax) && snap.truePeakMax > s.peakTarget) ? red : white },
    };
    for (int i = 0; i < 5; ++i)
    {
        auto r = area.withX (area.getX() + i * w).withWidth (w);
        g.setColour (juce::Colours::grey);
        g.setFont (juce::FontOptions (12.0f));
        g.drawText (u8 (items[i].label), r.removeFromTop (18), juce::Justification::centred);
        g.setColour (items[i].col);
        g.setFont (juce::FontOptions (22.0f, juce::Font::bold));
        g.drawText (items[i].value, r, juce::Justification::centred);
    }
}

void R9MeterEditor::resized()
{
    auto r = getLocalBounds().reduced (16);
    title.setBounds (r.removeFromTop (30));
    r.removeFromTop (6);

    auto row = r.removeFromTop (26);
    hostLabel.setBounds (row.removeFromLeft (44));
    connectButton.setBounds (row.removeFromRight (64));
    row.removeFromRight (6);
    portEdit.setBounds (row.removeFromRight (56));
    portLabel.setBounds (row.removeFromRight (34));
    row.removeFromRight (6);
    hostEdit.setBounds (row);

    r.removeFromTop (6);
    statusLabel.setBounds (r.removeFromTop (22));
    r.removeFromTop (10);

    row = r.removeFromTop (26);
    presetBox.setBounds (row.removeFromLeft (200));
    row.removeFromLeft (8);
    resetButton.setBounds (row.removeFromLeft (70));
    row.removeFromLeft (6);
    pauseButton.setBounds (row.removeFromLeft (70));

    r.removeFromTop (8);
    holdToggle.setBounds (r.removeFromTop (24));
    stoppedToggle.setBounds (r.removeFromTop (24));
    r.removeFromTop (6);
    csvButton.setBounds (r.removeFromTop (26).removeFromLeft (200));
}
