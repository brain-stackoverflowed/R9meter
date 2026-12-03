// R9 Meter Host: DAW 없이 Windows 출력(유튜브, 음악 앱 등 모든 소리)을 잡아서 R9에 미터를 띄움.
// 분석·전송·설정 화면은 VST 플러그인과 같은 코드를 그대로 씀 (R9MeterProcessor + 에디터).
#include <juce_gui_extra/juce_gui_extra.h>
#include "../Source/PluginProcessor.h"
#include "LoopbackCapture.h"

static juce::String u8s (const char* s) { return juce::String::fromUTF8 (s); }

class HostContent : public juce::Component, private juce::Timer
{
public:
    explicit HostContent (juce::PropertiesFile& p) : props (p)
    {
        // 저장해 둔 측정 설정 (타깃, FFT 등) 복원
        juce::MemoryBlock state;
        if (state.fromBase64Encoding (props.getValue ("processorState")) && state.getSize() > 0)
            processor.setStateInformation (state.getData(), (int) state.getSize());

        processor.setRateAndBufferSizeDetails (48000.0, 1024);
        processor.prepareToPlay (48000.0, 1024);
        buffer.setSize (2, 48000);

        title.setText (u8s ("Windows 출력 캡처"), juce::dontSendNotification);
        title.setFont (juce::FontOptions (14.0f, juce::Font::bold));
        addAndMakeVisible (title);
        addAndMakeVisible (deviceBox);
        addAndMakeVisible (refreshButton);
        refreshButton.setButtonText (u8s ("새로고침"));
        refreshButton.onClick = [this] { fillDevices(); };
        deviceBox.onChange = [this] {
            const int i = deviceBox.getSelectedItemIndex();
            if (i < 0 || i >= (int) devices.size()) return;
            props.setValue ("device", juce::String::fromUTF8 (devices[(size_t) i].id.c_str()));
            startCapture();
        };
        status.setColour (juce::Label::textColourId, juce::Colour (0xff8a919c));
        addAndMakeVisible (status);
        addAndMakeVisible (levelBar);

        capture.onAudio = [this] (const float* L, const float* R, int n, double sr) { onAudio (L, R, n, sr); };

        editor.reset (processor.createEditorIfNeeded());
        addAndMakeVisible (editor.get());
        setSize (editor->getWidth(), editor->getHeight() + headerH);

        fillDevices();
        startTimerHz (10);
    }

    ~HostContent() override
    {
        capture.stop();
        juce::MemoryBlock state;
        processor.getStateInformation (state);
        props.setValue ("processorState", state.toBase64Encoding());
        props.saveIfNeeded();
        editor.reset();
    }

    void paint (juce::Graphics& g) override { g.fillAll (juce::Colour (0xff15171c)); }

    void resized() override
    {
        auto r = getLocalBounds();
        auto top = r.removeFromTop (headerH).reduced (8, 6);
        auto row1 = top.removeFromTop (24);
        title.setBounds (row1.removeFromLeft (130));
        refreshButton.setBounds (row1.removeFromRight (80));
        row1.removeFromRight (6);
        deviceBox.setBounds (row1);
        top.removeFromTop (4);
        auto row2 = top.removeFromTop (20);
        levelBar.setBounds (row2.removeFromRight (160).reduced (0, 5));
        status.setBounds (row2);
        if (editor != nullptr) editor->setBounds (r);
    }

private:
    struct LevelBar : public juce::Component
    {
        float level = 0.0f;
        void paint (juce::Graphics& g) override
        {
            auto b = getLocalBounds().toFloat();
            g.setColour (juce::Colour (0xff23262a)); g.fillRoundedRectangle (b, 3.0f);
            const float db = level > 0 ? 20.0f * std::log10 (level) : -100.0f;
            const float f = juce::jlimit (0.0f, 1.0f, (db + 60.0f) / 60.0f);
            g.setColour (db > -1.0f ? juce::Colour (0xffff4d6a) : juce::Colour (0xff3cc274));
            g.fillRoundedRectangle (b.withWidth (b.getWidth() * f), 3.0f);
        }
    };

    void fillDevices()
    {
        devices = LoopbackCapture::listDevices();
        deviceBox.clear (juce::dontSendNotification);
        const auto saved = props.getValue ("device");
        int sel = 0;
        for (size_t i = 0; i < devices.size(); ++i)
        {
            deviceBox.addItem (juce::String::fromUTF8 (devices[i].name.c_str()), (int) i + 1);
            if (juce::String::fromUTF8 (devices[i].id.c_str()) == saved) sel = (int) i;
        }
        deviceBox.setSelectedItemIndex (sel, juce::dontSendNotification);
        startCapture();
    }

    void startCapture()
    {
        const int i = juce::jmax (0, deviceBox.getSelectedItemIndex());
        capture.start (i < (int) devices.size() ? devices[(size_t) i].id : std::string());
    }

    // 캡처 스레드
    void onAudio (const float* L, const float* R, int n, double sr)
    {
        if (std::abs (sr - currentRate) > 0.5)
        {
            currentRate = sr;
            processor.setRateAndBufferSizeDetails (sr, 1024);
            processor.prepareToPlay (sr, 1024);
        }
        for (int o = 0; o < n; o += 4096)
        {
            const int m = juce::jmin (4096, n - o);
            buffer.setSize (2, m, false, false, true);
            buffer.copyFrom (0, 0, L + o, m);
            buffer.copyFrom (1, 0, R + o, m);
            float pk = 0;
            for (int k = 0; k < m; ++k) pk = juce::jmax (pk, std::abs (L[o + k]), std::abs (R[o + k]));
            peak.store (juce::jmax (peak.load(), pk));
            processor.processBlock (buffer, midi);
        }
    }

    void timerCallback() override
    {
        status.setText (juce::String::fromUTF8 (capture.getStatus().c_str()), juce::dontSendNotification);
        const float p = peak.exchange (0.0f);
        levelBar.level = juce::jmax (p, levelBar.level * 0.7f);
        levelBar.repaint();
    }

    static constexpr int headerH = 60;
    juce::PropertiesFile& props;
    R9MeterProcessor processor;
    std::unique_ptr<juce::AudioProcessorEditor> editor;
    LoopbackCapture capture;
    std::vector<LoopbackCapture::Device> devices;
    juce::AudioBuffer<float> buffer;
    juce::MidiBuffer midi;
    double currentRate = 48000.0;
    std::atomic<float> peak { 0.0f };

    juce::Label title, status;
    juce::ComboBox deviceBox;
    juce::TextButton refreshButton;
    LevelBar levelBar;
};

class HostWindow : public juce::DocumentWindow
{
public:
    explicit HostWindow (juce::PropertiesFile& props)
        : juce::DocumentWindow ("R9 Meter Host", juce::Colour (0xff15171c), juce::DocumentWindow::closeButton | juce::DocumentWindow::minimiseButton)
    {
        setUsingNativeTitleBar (true);
        setContentOwned (new HostContent (props), true);
        setResizable (false, false);
        centreWithSize (getWidth(), getHeight());
        setVisible (true);
    }
    void closeButtonPressed() override { juce::JUCEApplication::getInstance()->systemRequestedQuit(); }
};

class HostApp : public juce::JUCEApplication
{
public:
    const juce::String getApplicationName() override { return "R9 Meter Host"; }
    const juce::String getApplicationVersion() override { return "0.5.1"; }
    bool moreThanOneInstanceAllowed() override { return false; }

    void initialise (const juce::String&) override
    {
        juce::PropertiesFile::Options o;
        o.applicationName = "R9MeterHost";
        o.filenameSuffix = ".settings";
        o.folderName = "R9Meter";
        o.osxLibrarySubFolder = "Application Support";
        props = std::make_unique<juce::PropertiesFile> (o);
        window = std::make_unique<HostWindow> (*props);
    }

    void shutdown() override
    {
        window.reset();
        props.reset();
    }

    void systemRequestedQuit() override { quit(); }

private:
    std::unique_ptr<juce::PropertiesFile> props;
    std::unique_ptr<HostWindow> window;
};

START_JUCE_APPLICATION (HostApp)
