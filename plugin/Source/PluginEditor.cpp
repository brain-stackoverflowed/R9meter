#include "PluginEditor.h"

static juce::String u8 (const char* s) { return juce::String::fromUTF8 (s); }
static const juce::Colour bgCol (0xff15171c), panelCol (0xff1c1f26), textDim (0xff8a919c);

static juce::String fmtLufs (float v) { return std::isnan (v) ? juce::String ("--.-") : juce::String (v, 1); }
static juce::var deepCopy (const juce::var& v) { return juce::JSON::parse (juce::JSON::toString (v, true)); }

// ============================================================ 연결 탭
class ConnectionTab : public juce::Component, private juce::Timer
{
public:
    explicit ConnectionTab (R9MeterProcessor& p) : processor (p)
    {
        auto& svc = p.getService();
        hostLabel.setText (u8 ("R9 IP"), juce::dontSendNotification);
        portLabel.setText (u8 ("포트"), juce::dontSendNotification);
        addAndMakeVisible (hostLabel);
        addAndMakeVisible (portLabel);

        hostEdit.setText (svc.getHost(), false);
        hostEdit.setTextToShowWhenEmpty ("172.30.1.13", juce::Colours::grey);
        hostEdit.onReturnKey = [this] { applyTarget(); };
        hostEdit.onFocusLost = [this] { applyTarget(); };
        addAndMakeVisible (hostEdit);
        portEdit.setText (juce::String (svc.getPort()), false);
        portEdit.setInputRestrictions (5, "0123456789");
        portEdit.onReturnKey = [this] { applyTarget(); };
        portEdit.onFocusLost = [this] { applyTarget(); };
        portEdit.setTooltip (u8 ("미터 연결 포트 — R9 앱 ⚙ > 연결 포트와 같게 (기본 7777). ADB(5555)와는 별개"));
        addAndMakeVisible (portEdit);

        connectButton.setButtonText (u8 ("연결"));
        connectButton.onClick = [this] { applyTarget(); };
        addAndMakeVisible (connectButton);

        statusLabel.setFont (juce::FontOptions (15.0f));
        addAndMakeVisible (statusLabel);

        int id = 1;
        for (const auto& lp : loudnessPresets())
            presetBox.addItem (u8 (lp.name), id++);
        presetBox.setTextWhenNothingSelected ("Custom");
        presetBox.onChange = [this]
        {
            if (const int idx = presetBox.getSelectedId() - 1; idx >= 0)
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
        holdToggle.onClick = [this] { setBool ("hold", holdToggle.getToggleState()); };
        addAndMakeVisible (holdToggle);
        stoppedToggle.setButtonText (u8 ("정지 중에도 계속 측정 (잔향까지)"));
        stoppedToggle.onClick = [this] { setBool ("measureStopped", stoppedToggle.getToggleState()); };
        addAndMakeVisible (stoppedToggle);

        csvButton.setButtonText (u8 ("Loudness CSV 내보내기"));
        csvButton.onClick = [this] { exportCsv(); };
        addAndMakeVisible (csvButton);


        startTimerHz (10);
        timerCallback();
    }

    void paint (juce::Graphics& g) override
    {
        g.fillAll (bgCol);
        auto area = juce::Rectangle<int> (16, getHeight() - 76, getWidth() - 32, 60);
        g.setColour (panelCol);
        g.fillRoundedRectangle (area.toFloat().expanded (4), 6.0f);
        const int w = area.getWidth() / 5;
        const auto& s = shown;
        const auto white = juce::Colours::white, red = juce::Colour (0xffff5252), yellow = juce::Colour (0xffffd54f);
        struct Item { const char* label; juce::String value; juce::Colour col; };
        const Item items[] = {
            { "Integrated", fmtLufs (snap.integrated), (! std::isnan (snap.integrated) && snap.integrated > s.loudnessTarget + s.tolerance) ? red : white },
            { "Short-term", fmtLufs (snap.shortTerm), (! std::isnan (snap.shortTerm) && snap.shortTerm > s.loudnessTarget) ? yellow : white },
            { "Momentary", fmtLufs (snap.momentary), (! std::isnan (snap.momentary) && snap.momentary > s.loudnessTarget) ? yellow : white },
            { "LRA", fmtLufs (snap.lra), (! std::isnan (snap.lra) && (snap.lra < s.lraMin || snap.lra > s.lraMax)) ? red : white },
            { "TP Max", fmtLufs (snap.truePeakMax), (! std::isnan (snap.truePeakMax) && snap.truePeakMax > s.peakTarget) ? red : white },
        };
        for (int i = 0; i < 5; ++i)
        {
            auto r = area.withX (area.getX() + i * w).withWidth (w);
            g.setColour (textDim);
            g.setFont (juce::FontOptions (12.0f));
            g.drawText (u8 (items[i].label), r.removeFromTop (18), juce::Justification::centred);
            g.setColour (items[i].col);
            g.setFont (juce::FontOptions (24.0f));
            g.drawText (items[i].value, r, juce::Justification::centred);
        }
    }

    void resized() override
    {
        auto r = getLocalBounds().reduced (16);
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
        r.removeFromTop (12);
        row = r.removeFromTop (26);
        presetBox.setBounds (row.removeFromLeft (220));
        row.removeFromLeft (8);
        resetButton.setBounds (row.removeFromLeft (70));
        row.removeFromLeft (6);
        pauseButton.setBounds (row.removeFromLeft (70));
        r.removeFromTop (10);
        holdToggle.setBounds (r.removeFromTop (24));
        stoppedToggle.setBounds (r.removeFromTop (24));
        r.removeFromTop (8);
        csvButton.setBounds (r.removeFromTop (26).removeFromLeft (220));
    }

private:
    void setBool (const char* key, bool v)
    {
        auto* o = new juce::DynamicObject();
        o->setProperty (key, v);
        processor.getService().updateSettings (juce::var (o));
    }

    // 미터 연결 포트 (R9 앱 설정의 "연결 포트"와 같아야 함, 기본 7777). ADB 포트 5555와는 별개
    void applyTarget()
    {
        int port = portEdit.getText().getIntValue();
        if (port < 1024 || port > 65535)
        {
            port = MeterService::defaultPort;
            portEdit.setText (juce::String (port), false);
        }
        processor.setTarget (hostEdit.getText().trim(), port);
    }

    void exportCsv()
    {
        chooser = std::make_unique<juce::FileChooser> (u8 ("Loudness CSV 저장"),
            juce::File::getSpecialLocation (juce::File::userDocumentsDirectory).getChildFile ("loudness.csv"), "*.csv");
        chooser->launchAsync (juce::FileBrowserComponent::saveMode | juce::FileBrowserComponent::warnAboutOverwriting,
                              [this] (const juce::FileChooser& fc)
                              {
                                  if (const auto f = fc.getResult(); f != juce::File())
                                      f.replaceWithText (processor.buildLoudnessCsv());
                              });
    }

    void timerCallback() override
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
                statusLabel.setText (u8 ("● 연결 시도 중… (R9에서 앱이 켜져 있나요? ADB 탭에서 앱을 띄울 수 있습니다)"), juce::dontSendNotification);
                statusLabel.setColour (juce::Label::textColourId, juce::Colour (0xffffb300));
                break;
            case S::idle:
                statusLabel.setText (u8 ("● R9 앱에 표시된 IP를 입력하고 '연결'을 누르세요"), juce::dontSendNotification);
                statusLabel.setColour (juce::Label::textColourId, juce::Colours::lightgrey);
                break;
        }
        shown = svc.getSettings();
        presetBox.setSelectedId (shown.presetIndex >= 0 ? shown.presetIndex + 1 : 0, juce::dontSendNotification);
        holdToggle.setToggleState (shown.hold, juce::dontSendNotification);
        stoppedToggle.setToggleState (shown.measureWhenStopped, juce::dontSendNotification);
        pauseButton.setToggleState (svc.isPaused(), juce::dontSendNotification);
        snap = svc.getSnapshot();
        repaint (0, getHeight() - 90, getWidth(), 90);
    }

    R9MeterProcessor& processor;
    juce::Label hostLabel, portLabel, statusLabel;
    juce::TextEditor hostEdit, portEdit;
    juce::TextButton connectButton, resetButton, pauseButton, csvButton;
    juce::ToggleButton holdToggle, stoppedToggle;
    juce::ComboBox presetBox;
    std::unique_ptr<juce::FileChooser> chooser;
    r9::LoudnessSnapshot snap;
    MeterSettings shown;
};

// ============================================================ 레이아웃 탭
class LayoutTab : public juce::Component, private juce::Timer
{
public:
    static constexpr int maxRows = 4;

    explicit LayoutTab (R9MeterProcessor& p) : processor (p)
    {
        layouts = deepCopy (p.getService().getLayouts());

        addAndMakeVisible (presetBox);
        presetBox.onChange = [this]
        {
            const int idx = presetBox.getSelectedItemIndex();
            if (idx >= 0 && ! updating) { setActive (idx); commit(); refresh(); }
        };
        for (auto* b : { &addButton, &renameButton, &deleteButton, &resetButton })
            addAndMakeVisible (b);
        addButton.setButtonText (u8 ("추가"));
        renameButton.setButtonText (u8 ("이름 변경"));
        deleteButton.setButtonText (u8 ("삭제"));
        resetButton.setButtonText (u8 ("기본값"));
        addButton.onClick = [this] { addPreset(); };
        renameButton.onClick = [this] { renamePreset(); };
        deleteButton.onClick = [this] { deletePreset(); };
        resetButton.onClick = [this] { layouts = Layouts::defaults(); commit(); refresh(); };

        rowsLabel.setText (u8 ("행 개수"), juce::dontSendNotification);
        addAndMakeVisible (rowsLabel);
        for (int i = 1; i <= maxRows; ++i) rowsBox.addItem (juce::String (i), i);
        rowsBox.onChange = [this] { if (! updating) setRowCount (rowsBox.getSelectedId()); };
        addAndMakeVisible (rowsBox);

        for (int r = 0; r < maxRows; ++r)
        {
            auto& e = rows[(size_t) r];
            e.label.setText (u8 ("행 ") + juce::String (r + 1), juce::dontSendNotification);
            e.weight.setSliderStyle (juce::Slider::LinearHorizontal);
            e.weight.setRange (0.3, 3.0, 0.05);
            e.weight.setTextBoxStyle (juce::Slider::TextBoxRight, false, 44, 20);
            e.weight.setTooltip (u8 ("행 높이 비율"));
            e.cells.addItem (u8 ("1칸"), 1);
            e.cells.addItem (u8 ("2칸"), 2);
            e.split.setSliderStyle (juce::Slider::LinearHorizontal);
            e.split.setRange (0.2, 0.8, 0.01);
            e.split.setTextBoxStyle (juce::Slider::NoTextBox, false, 0, 0);
            int id = 1;
            for (const auto& pi : Layouts::panels())
            {
                e.a.addItem (u8 (pi.name), id);
                e.b.addItem (u8 (pi.name), id);
                ++id;
            }
            for (juce::Component* c : { (juce::Component*) &e.label, (juce::Component*) &e.weight, (juce::Component*) &e.cells,
                                        (juce::Component*) &e.a, (juce::Component*) &e.b, (juce::Component*) &e.split })
                addAndMakeVisible (c);
            e.weight.onValueChange = [this, r] { if (! updating) setRow (r, "weight", rows[(size_t) r].weight.getValue()); };
            e.split.onValueChange = [this, r] { if (! updating) setRow (r, "split", rows[(size_t) r].split.getValue()); };
            e.cells.onChange = [this, r] { if (! updating) setCells (r); };
            e.a.onChange = [this, r] { if (! updating) setCells (r); };
            e.b.onChange = [this, r] { if (! updating) setCells (r); };
        }

        hint.setText (u8 ("바꾸는 즉시 R9에 적용됩니다. R9 화면 위쪽 ◀ ▶로도 프리셋을 바꿀 수 있습니다."), juce::dontSendNotification);
        hint.setColour (juce::Label::textColourId, textDim);
        addAndMakeVisible (hint);

        refresh();
        startTimerHz (2); // R9에서 프리셋을 바꾸면 반영
    }

    void paint (juce::Graphics& g) override
    {
        g.fillAll (bgCol);
        // 미리보기 (R9 세로 화면 비율 1:2)
        auto area = preview.toFloat();
        g.setColour (juce::Colour (0xff0e1014));
        g.fillRoundedRectangle (area, 8.0f);
        auto inner = area.reduced (6.0f);
        const auto rowsVar = currentRows();
        double total = 0;
        for (auto& rv : *rowsVar.getArray()) total += (double) rv.getProperty ("weight", 1.0);
        float y = inner.getY();
        for (auto& rv : *rowsVar.getArray())
        {
            const float h = (float) ((double) rv.getProperty ("weight", 1.0) / juce::jmax (0.01, total)) * inner.getHeight();
            auto rowRect = juce::Rectangle<float> (inner.getX(), y, inner.getWidth(), h);
            const auto cells = rv["cells"];
            const int n = juce::jlimit (1, 2, cells.size());
            const float split = (float) (double) rv.getProperty ("split", 0.5);
            for (int c = 0; c < n; ++c)
            {
                auto cell = n == 1 ? rowRect : (c == 0 ? rowRect.withWidth (rowRect.getWidth() * split)
                                                       : rowRect.withTrimmedLeft (rowRect.getWidth() * split));
                cell = cell.reduced (2.0f);
                g.setColour (juce::Colour (0xff1f242c));
                g.fillRoundedRectangle (cell, 4.0f);
                g.setColour (juce::Colours::white.withAlpha (0.8f));
                g.setFont (juce::FontOptions (11.0f));
                const auto id = cells[c].toString();
                g.drawFittedText (u8 (Layouts::panels()[(size_t) Layouts::panelIndex (id)].name), cell.toNearestInt(), juce::Justification::centred, 2);
            }
            y += h;
        }
    }

    void resized() override
    {
        auto r = getLocalBounds().reduced (12);
        preview = r.removeFromRight (150).withHeight (juce::jmin (r.getHeight(), 300));
        r.removeFromRight (12);
        auto row = r.removeFromTop (26);
        presetBox.setBounds (row.removeFromLeft (140));
        row.removeFromLeft (6);
        for (auto* b : { &addButton, &renameButton, &deleteButton, &resetButton })
        {
            b->setBounds (row.removeFromLeft (juce::jmax (52, (row.getWidth() - 18) / 4)));
            row.removeFromLeft (4);
        }
        r.removeFromTop (12);
        row = r.removeFromTop (24);
        rowsLabel.setBounds (row.removeFromLeft (60));
        rowsBox.setBounds (row.removeFromLeft (60));
        r.removeFromTop (8);
        for (int i = 0; i < maxRows; ++i)
        {
            auto& e = rows[(size_t) i];
            auto block = r.removeFromTop (58);
            auto l1 = block.removeFromTop (26);
            e.label.setBounds (l1.removeFromLeft (40));
            e.cells.setBounds (l1.removeFromLeft (64));
            l1.removeFromLeft (6);
            e.weight.setBounds (l1);
            block.removeFromTop (4);
            auto l2 = block.removeFromTop (24);
            l2.removeFromLeft (40);
            const bool two = e.cells.getSelectedId() == 2;
            if (two)
            {
                const int w = (l2.getWidth() - 70) / 2;
                e.a.setBounds (l2.removeFromLeft (w));
                e.split.setBounds (l2.removeFromLeft (70));
                e.b.setBounds (l2);
            }
            else
                e.a.setBounds (l2);
            e.b.setVisible (two && i < rowCount());
            e.split.setVisible (two && i < rowCount());
        }
        hint.setBounds (r.removeFromBottom (36));
    }

private:
    struct RowEditor { juce::Label label; juce::Slider weight, split; juce::ComboBox cells, a, b; };

    juce::var presetsVar() const { return layouts["presets"]; }
    int activeIndex() const { return juce::jlimit (0, juce::jmax (0, presetsVar().size() - 1), (int) layouts["active"]); }
    juce::var currentPreset() const { return presetsVar()[activeIndex()]; }
    juce::var currentRows() const
    {
        auto r = currentPreset()["rows"];
        if (! r.isArray()) { juce::Array<juce::var> empty; return empty; }
        return r;
    }
    int rowCount() const { return currentRows().size(); }
    void setActive (int i) { if (auto* o = layouts.getDynamicObject()) o->setProperty ("active", i); }

    void commit()
    {
        processor.setLayouts (deepCopy (layouts));
        repaint();
    }

    void refresh()
    {
        updating = true;
        presetBox.clear (juce::dontSendNotification);
        const auto ps = presetsVar();
        for (int i = 0; i < ps.size(); ++i)
            presetBox.addItem (ps[i]["name"].toString(), i + 1);
        presetBox.setSelectedItemIndex (activeIndex(), juce::dontSendNotification);

        const auto rv = currentRows();
        rowsBox.setSelectedId (juce::jlimit (1, maxRows, rv.size()), juce::dontSendNotification);
        for (int i = 0; i < maxRows; ++i)
        {
            auto& e = rows[(size_t) i];
            const bool vis = i < rv.size();
            for (juce::Component* c : { (juce::Component*) &e.label, (juce::Component*) &e.weight, (juce::Component*) &e.cells, (juce::Component*) &e.a })
                c->setVisible (vis);
            if (! vis) { e.b.setVisible (false); e.split.setVisible (false); continue; }
            const auto row = rv[i];
            const auto cells = row["cells"];
            e.weight.setValue ((double) row.getProperty ("weight", 1.0), juce::dontSendNotification);
            e.split.setValue ((double) row.getProperty ("split", 0.5), juce::dontSendNotification);
            e.cells.setSelectedId (cells.size() >= 2 ? 2 : 1, juce::dontSendNotification);
            e.a.setSelectedId (Layouts::panelIndex (cells[0].toString()) + 1, juce::dontSendNotification);
            e.b.setSelectedId (Layouts::panelIndex (cells.size() >= 2 ? cells[1].toString() : juce::String ("levels")) + 1, juce::dontSendNotification);
        }
        updating = false;
        resized();
        repaint();
    }

    void setRow (int r, const char* key, double v)
    {
        auto row = currentRows()[r];
        if (auto* o = row.getDynamicObject()) o->setProperty (key, v);
        commit();
    }

    void setCells (int r)
    {
        auto& e = rows[(size_t) r];
        juce::Array<juce::var> cells;
        cells.add (juce::String (Layouts::panels()[(size_t) juce::jmax (0, e.a.getSelectedId() - 1)].id));
        if (e.cells.getSelectedId() == 2)
            cells.add (juce::String (Layouts::panels()[(size_t) juce::jmax (0, e.b.getSelectedId() - 1)].id));
        auto row = currentRows()[r];
        if (auto* o = row.getDynamicObject()) o->setProperty ("cells", cells);
        commit();
        resized();
    }

    void setRowCount (int n)
    {
        auto preset = currentPreset();
        auto rv = currentRows();
        juce::Array<juce::var> newRows;
        for (int i = 0; i < n; ++i)
        {
            if (i < rv.size()) newRows.add (rv[i]);
            else
            {
                auto* o = new juce::DynamicObject();
                o->setProperty ("weight", 1.0);
                juce::Array<juce::var> cells; cells.add ("spectrum");
                o->setProperty ("cells", cells);
                newRows.add (juce::var (o));
            }
        }
        if (auto* o = preset.getDynamicObject()) o->setProperty ("rows", newRows);
        commit();
        refresh();
    }

    void addPreset()
    {
        auto copy = deepCopy (currentPreset());
        if (auto* o = copy.getDynamicObject()) o->setProperty ("name", currentPreset()["name"].toString() + u8 (" 복사"));
        if (auto* arr = layouts["presets"].getArray()) arr->add (copy);
        setActive (presetsVar().size() - 1);
        commit();
        refresh();
    }

    void deletePreset()
    {
        if (presetsVar().size() <= 1) return;
        if (auto* arr = layouts["presets"].getArray()) arr->remove (activeIndex());
        setActive (juce::jmax (0, activeIndex() - 1));
        commit();
        refresh();
    }

    void renamePreset()
    {
        auto* w = new juce::AlertWindow (u8 ("이름 변경"), {}, juce::MessageBoxIconType::NoIcon, this);
        w->addTextEditor ("name", currentPreset()["name"].toString());
        w->addButton ("OK", 1, juce::KeyPress (juce::KeyPress::returnKey));
        w->addButton (u8 ("취소"), 0, juce::KeyPress (juce::KeyPress::escapeKey));
        w->enterModalState (true, juce::ModalCallbackFunction::create ([this, w] (int result)
        {
            if (result == 1)
            {
                const auto name = w->getTextEditorContents ("name").trim();
                auto preset = currentPreset();
                if (name.isNotEmpty())
                    if (auto* o = preset.getDynamicObject()) o->setProperty ("name", name);
                commit();
                refresh();
            }
        }), true);
    }

    void timerCallback() override
    {
        // R9에서 활성 프리셋을 바꿨으면 반영
        const auto fromSvc = processor.getService().getLayouts();
        if ((int) fromSvc["active"] != activeIndex() && fromSvc["presets"].size() == presetsVar().size())
        {
            setActive ((int) fromSvc["active"]);
            refresh();
        }
    }

    R9MeterProcessor& processor;
    juce::var layouts;
    bool updating = false;
    juce::ComboBox presetBox, rowsBox;
    juce::TextButton addButton, renameButton, deleteButton, resetButton;
    juce::Label rowsLabel, hint;
    std::array<RowEditor, maxRows> rows;
    juce::Rectangle<int> preview;
};

// ============================================================ ADB 탭
class AdbTab : public juce::Component, private juce::Timer
{
public:
    explicit AdbTab (R9MeterProcessor& p) : processor (p)
    {
        auto& adb = p.getAdb();
        pathLabel.setText (u8 ("adb 경로"), juce::dontSendNotification);
        addAndMakeVisible (pathLabel);
        pathEdit.setText (adb.getAdbPath(), false);
        pathEdit.onReturnKey = [this] { processor.setAdbPath (pathEdit.getText()); };
        pathEdit.onFocusLost = [this] { processor.setAdbPath (pathEdit.getText()); };
        addAndMakeVisible (pathEdit);
        detectButton.setButtonText (u8 ("자동 찾기"));
        detectButton.onClick = [this] { pathEdit.setText (AdbHelper::autoDetectAdb()); processor.setAdbPath (pathEdit.getText()); };
        addAndMakeVisible (detectButton);

        struct B { juce::TextButton* b; const char* text; std::function<void()> fn; };
        const B buttons[] = {
            { &testButton, "연결 테스트", [this] { processor.getAdb().testConnection(); } },
            { &wirelessButton, "USB로 무선 ADB 켜기", [this] { processor.getAdb().enableWirelessOverUsb(); } },
            { &frontButton, "R9 앱 화면에 띄우기", [this] { processor.getAdb().bringAppToFront(); } },
            { &installButton, "APK 파일 설치…", [this] { chooseApk(); } },
            { &latestButton, "최신 R9 앱 설치 (GitHub)", [this] { processor.getAdb().installLatestFromGitHub(); } },
        };
        for (const auto& b : buttons)
        {
            b.b->setButtonText (u8 (b.text));
            b.b->onClick = b.fn;
            addAndMakeVisible (b.b);
        }

        keepToggle.setButtonText (u8 ("자동 유지 — 3초마다 확인해서 앱이 꺼지면 다시 띄움 (USB DAC 모드 전환 대응)"));
        keepToggle.setToggleState (adb.isKeepAlive(), juce::dontSendNotification);
        keepToggle.onClick = [this]
        {
            processor.getAdb().setKeepAlive (keepToggle.getToggleState());
            processor.saveGlobal ("adbKeepAlive", keepToggle.getToggleState());
        };
        addAndMakeVisible (keepToggle);

        statusLabel.setFont (juce::FontOptions (14.0f));
        addAndMakeVisible (statusLabel);
        logView.setMultiLine (true);
        logView.setReadOnly (true);
        logView.setScrollbarsShown (true);
        logView.setFont (juce::FontOptions (juce::Font::getDefaultMonospacedFontName(), 12.0f, juce::Font::plain));
        addAndMakeVisible (logView);

        help.setText (u8 ("R9을 재부팅하면 무선 ADB가 꺼집니다 → R9을 안드로이드 모드로 USB 연결 후 'USB로 무선 ADB 켜기'."),
                      juce::dontSendNotification);
        help.setColour (juce::Label::textColourId, textDim);
        addAndMakeVisible (help);
        startTimerHz (4);
    }

    void paint (juce::Graphics& g) override { g.fillAll (bgCol); }

    void resized() override
    {
        auto r = getLocalBounds().reduced (12);
        auto row = r.removeFromTop (26);
        pathLabel.setBounds (row.removeFromLeft (60));
        detectButton.setBounds (row.removeFromRight (80));
        row.removeFromRight (6);
        pathEdit.setBounds (row);
        r.removeFromTop (10);
        row = r.removeFromTop (28);
        const int w = (row.getWidth() - 12) / 3;
        testButton.setBounds (row.removeFromLeft (w)); row.removeFromLeft (6);
        wirelessButton.setBounds (row.removeFromLeft (w)); row.removeFromLeft (6);
        frontButton.setBounds (row);
        r.removeFromTop (6);
        row = r.removeFromTop (28);
        installButton.setBounds (row.removeFromLeft (w)); row.removeFromLeft (6);
        latestButton.setBounds (row.removeFromLeft (w * 2 + 6));
        r.removeFromTop (8);
        keepToggle.setBounds (r.removeFromTop (24));
        statusLabel.setBounds (r.removeFromTop (22));
        help.setBounds (r.removeFromBottom (34));
        r.removeFromTop (4);
        logView.setBounds (r);
    }

private:
    void chooseApk()
    {
        chooser = std::make_unique<juce::FileChooser> (u8 ("R9Meter.apk 선택"),
            juce::File::getSpecialLocation (juce::File::userHomeDirectory).getChildFile ("Downloads"), "*.apk");
        chooser->launchAsync (juce::FileBrowserComponent::openMode | juce::FileBrowserComponent::canSelectFiles,
                              [this] (const juce::FileChooser& fc)
                              {
                                  if (const auto f = fc.getResult(); f.existsAsFile())
                                      processor.getAdb().installApk (f);
                              });
    }

    void timerCallback() override
    {
        auto& adb = processor.getAdb();
        statusLabel.setText (adb.getStatusLine(), juce::dontSendNotification);
        const auto text = adb.getLog().joinIntoString ("\n");
        if (text != lastLog)
        {
            lastLog = text;
            logView.setText (text, false);
            logView.moveCaretToEnd();
        }
    }

    R9MeterProcessor& processor;
    juce::Label pathLabel, statusLabel, help;
    juce::TextEditor pathEdit, logView;
    juce::TextButton detectButton, testButton, wirelessButton, frontButton, installButton, latestButton;
    juce::ToggleButton keepToggle;
    std::unique_ptr<juce::FileChooser> chooser;
    juce::String lastLog;
};

#include "ThemeTab.h"

// ============================================================ 에디터
R9MeterEditor::R9MeterEditor (R9MeterProcessor& p)
    : AudioProcessorEditor (&p)
{
    tabs.setTabBarDepth (30);
    tabs.addTab (u8 ("연결"), bgCol, new ConnectionTab (p), true);
    tabs.addTab (u8 ("레이아웃"), bgCol, new LayoutTab (p), true);
    tabs.addTab ("ADB", bgCol, new AdbTab (p), true);
    tabs.addTab (u8 ("테마"), bgCol, new ThemeTab (p), true);
    addAndMakeVisible (tabs);
    setSize (640, 560);
}

void R9MeterEditor::paint (juce::Graphics& g) { g.fillAll (bgCol); }
void R9MeterEditor::resized() { tabs.setBounds (getLocalBounds()); }
