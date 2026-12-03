#pragma once
// PluginEditor.cpp 안에서만 include (u8, bgCol, panelCol, textDim, deepCopy 사용)
#include "BinaryData.h"

// ============================================================ 테마 탭
// MiniMeters처럼 색 + 컬러맵 + 디자인(모서리, 테두리, 막대·스펙트럼 스타일)을 정해 R9에 보냄.
// 기본 테마(themes/builtin.json)는 읽기 전용: 고치기 시작하면 자동으로 "사본"이 만들어짐.
class ThemeTab : public juce::Component
{
public:
    explicit ThemeTab (R9MeterProcessor& p) : processor (p)
    {
        const auto builtin = juce::JSON::parse (juce::String::fromUTF8 (BinaryData::builtin_json, BinaryData::builtin_jsonSize));
        if (auto* arr = builtin["themes"].getArray()) for (auto& t : *arr) builtins.add (t);
        if (auto* arr = builtin["keys"].getArray()) for (auto& k : *arr) keys.add (k.toString());

        const auto saved = p.getService().getThemes();
        if (auto* arr = saved["custom"].getArray()) for (auto& t : *arr) customs.add (deepCopy (t));
        activeName = saved["active"].toString();
        if (activeName.isEmpty()) activeName = "Insight";

        addAndMakeVisible (themeBox);
        themeBox.onChange = [this] { select (themeBox.getSelectedItemIndex()); };
        for (auto* b : { &dupButton, &delButton, &applyButton }) addAndMakeVisible (b);
        dupButton.setButtonText (u8 ("복제"));
        delButton.setButtonText (u8 ("삭제"));
        applyButton.setButtonText (u8 ("R9에 적용"));
        applyButton.setColour (juce::TextButton::buttonColourId, juce::Colour (0xff2e7d4f));
        dupButton.onClick = [this] { duplicate(); };
        delButton.onClick = [this] { removeCurrent(); };
        applyButton.onClick = [this] { applyToR9(); };

        addAndMakeVisible (nameEdit);
        nameEdit.onTextChange = [this] {
            if (! isCustom() || refreshing) return;
            auto n = nameEdit.getText().trim();
            if (n.isEmpty() || nameExists (n, current)) return;
            current.getDynamicObject()->setProperty ("name", n); // 같은 객체 → customs 안의 것도 바뀜
            rebuildList();
        };

        for (int i = 0; i < keys.size(); ++i)
        {
            auto* l = rowLabels.add (new juce::Label ({}, labelFor (keys[i])));
            l->setColour (juce::Label::textColourId, textDim);
            l->setFont (juce::FontOptions (13.0f));
            addAndMakeVisible (l);
            auto* b = swatches.add (new juce::TextButton());
            const auto key = keys[i];
            b->onClick = [this, b, key] { pickColour (b, key); };
            addAndMakeVisible (b);
        }

        mapLabel.setText (u8 ("컬러맵 (어두움 → 밝음)"), juce::dontSendNotification);
        mapLabel.setColour (juce::Label::textColourId, textDim);
        addAndMakeVisible (mapLabel);
        for (int i = 0; i < 8; ++i)
        {
            auto* b = mapSwatches.add (new juce::TextButton());
            b->onClick = [this, b, i] { pickMapColour (b, i); };
            addAndMakeVisible (b);
        }
        for (auto* b : { &mapAdd, &mapDel }) addAndMakeVisible (b);
        mapAdd.setButtonText ("+"); mapDel.setButtonText (u8 ("−"));
        mapAdd.onClick = [this] { editMap (+1); };
        mapDel.onClick = [this] { editMap (-1); };

        specStyle.addItemList ({ u8 ("스펙트럼: 선 색 그라데이션"), u8 ("스펙트럼: 컬러맵 채움"), u8 ("스펙트럼: Color Bars (레벨별 색)") }, 1);
        levelStyle.addItemList ({ u8 ("막대: 단색"), u8 ("막대: 컬러맵") }, 1);
        specStyle.onChange = [this] { setNum ("spectrumStyle", specStyle.getSelectedItemIndex()); };
        levelStyle.onChange = [this] { setNum ("levelStyle", levelStyle.getSelectedItemIndex()); };
        addAndMakeVisible (specStyle); addAndMakeVisible (levelStyle);
        for (auto* s : { &radius, &border })
        {
            s->setSliderStyle (juce::Slider::LinearHorizontal);
            s->setTextBoxStyle (juce::Slider::TextBoxRight, false, 40, 20);
            addAndMakeVisible (s);
        }
        radius.setRange (0, 16, 1); border.setRange (0, 4, 1);
        radius.onValueChange = [this] { setNum ("radius", radius.getValue()); };
        border.onValueChange = [this] { setNum ("borderWidth", border.getValue()); };
        radiusLabel.setText (u8 ("모서리"), juce::dontSendNotification);
        borderLabel.setText (u8 ("테두리"), juce::dontSendNotification);
        for (auto* l : { &radiusLabel, &borderLabel }) { l->setColour (juce::Label::textColourId, textDim); addAndMakeVisible (l); }

        hint.setText (u8 ("기본 테마를 고치면 자동으로 사본이 만들어집니다. \"R9에 적용\"을 눌러야 저장되고 R9에 보내집니다."),
                      juce::dontSendNotification);
        hint.setColour (juce::Label::textColourId, textDim);
        hint.setFont (juce::FontOptions (12.0f));
        addAndMakeVisible (hint);

        rebuildList();
        int idx = indexOfName (activeName);
        select (idx < 0 ? 0 : idx);
    }

    void paint (juce::Graphics& g) override
    {
        g.fillAll (bgCol);
        drawPreview (g, preview.toFloat());
    }

    void resized() override
    {
        auto r = getLocalBounds().reduced (10);
        auto top = r.removeFromTop (26);
        applyButton.setBounds (top.removeFromRight (96));
        top.removeFromRight (6);
        delButton.setBounds (top.removeFromRight (56));
        top.removeFromRight (4);
        dupButton.setBounds (top.removeFromRight (56));
        top.removeFromRight (6);
        themeBox.setBounds (top);
        r.removeFromTop (6);
        nameEdit.setBounds (r.removeFromTop (24));
        r.removeFromTop (8);

        hint.setBounds (r.removeFromBottom (32));
        auto right = r.removeFromRight (190);
        preview = right.reduced (4, 0);

        // 색: 2열
        const int rows = (keys.size() + 1) / 2;
        auto colorArea = r.removeFromTop (rows * 24);
        const int cw = colorArea.getWidth() / 2;
        for (int i = 0; i < keys.size(); ++i)
        {
            const int c = i / rows, row = i % rows;
            juce::Rectangle<int> cell (colorArea.getX() + c * cw, colorArea.getY() + row * 24, cw - 8, 22);
            swatches[i]->setBounds (cell.removeFromRight (54));
            rowLabels[i]->setBounds (cell);
        }
        r.removeFromTop (8);
        mapLabel.setBounds (r.removeFromTop (20));
        auto mapRow = r.removeFromTop (24);
        mapDel.setBounds (mapRow.removeFromRight (26));
        mapAdd.setBounds (mapRow.removeFromRight (26));
        mapRow.removeFromRight (6);
        const int n = mapCount();
        const int sw = n > 0 ? mapRow.getWidth() / n : 0;
        for (int i = 0; i < mapSwatches.size(); ++i)
        {
            mapSwatches[i]->setVisible (i < n);
            if (i < n) mapSwatches[i]->setBounds (mapRow.getX() + i * sw, mapRow.getY(), sw - 3, 24);
        }
        r.removeFromTop (8);
        auto styles = r.removeFromTop (24);
        specStyle.setBounds (styles.removeFromLeft (styles.getWidth() / 2 - 3));
        styles.removeFromLeft (6);
        levelStyle.setBounds (styles);
        r.removeFromTop (6);
        auto sl = r.removeFromTop (24);
        radiusLabel.setBounds (sl.removeFromLeft (48));
        radius.setBounds (sl.removeFromLeft (sl.getWidth() / 2 - 6));
        sl.removeFromLeft (12);
        borderLabel.setBounds (sl.removeFromLeft (48));
        border.setBounds (sl);
    }

private:
    // ---------------------------------------------------------------- 데이터
    static juce::Colour parseHex (const juce::String& s)
    {
        auto h = s.trim().removeCharacters ("#");
        if (h.length() == 6) h = "ff" + h;
        return juce::Colour::fromString (h);
    }
    static juce::String toHex (juce::Colour c) { return "#" + c.toDisplayString (false); }

    juce::String labelFor (const juce::String& k) const
    {
        static const std::map<juce::String, const char*> names {
            { "bg", "배경" }, { "panel", "패널" }, { "border", "패널 테두리" }, { "plot", "그래프 바탕" }, { "trough", "막대 바탕" },
            { "grid", "격자" }, { "guide", "보조 격자" }, { "tick", "눈금 글자" }, { "text", "글자" }, { "dim", "흐린 글자" },
            { "button", "버튼" }, { "accent", "강조" }, { "level", "레벨 막대" }, { "line", "스펙트럼 선" },
            { "histM", "History M" }, { "histS", "History S" }, { "histI", "History I" },
            { "red", "초과 (빨강)" }, { "yellow", "경고 (노랑)" }, { "green", "정상 (초록)" } };
        auto it = names.find (k);
        return it != names.end() ? u8 (it->second) : k;
    }

    bool isCustom() const { return currentIndex >= builtins.size(); }
    int mapCount() const { auto* a = current["colormap"].getArray(); return a ? juce::jmin (8, a->size()) : 0; }

    bool nameExists (const juce::String& n, const juce::var& except) const
    {
        for (auto& t : builtins) if (t["name"].toString() == n) return true;
        for (auto& t : customs) if (t["name"].toString() == n && ! (t.getDynamicObject() == except.getDynamicObject())) return true;
        return false;
    }

    juce::String uniqueName (juce::String base) const
    {
        juce::String n = base + u8 (" 사본");
        for (int i = 2; nameExists (n, {}); ++i) n = base + u8 (" 사본 ") + juce::String (i);
        return n;
    }

    int indexOfName (const juce::String& n) const
    {
        for (int i = 0; i < builtins.size(); ++i) if (builtins[i]["name"].toString() == n) return i;
        for (int i = 0; i < customs.size(); ++i) if (customs[i]["name"].toString() == n) return builtins.size() + i;
        return -1;
    }

    void rebuildList()
    {
        juce::ScopedValueSetter<bool> svs (refreshing, true);
        themeBox.clear (juce::dontSendNotification);
        int id = 1;
        for (auto& t : builtins) themeBox.addItem (t["name"].toString() + u8 ("  (기본)") + (t["name"].toString() == activeName ? u8 ("  ● R9") : juce::String()), id++);
        for (auto& t : customs) themeBox.addItem (t["name"].toString() + (t["name"].toString() == activeName ? u8 ("  ● R9") : juce::String()), id++);
        themeBox.setSelectedItemIndex (currentIndex, juce::dontSendNotification);
    }

    void select (int i)
    {
        if (i < 0) return;
        currentIndex = i;
        current = i < builtins.size() ? builtins[i] : customs[i - builtins.size()];
        refresh();
    }

    /** 기본 테마를 고치려 하면 사본을 만들어 그것을 고침 */
    void ensureEditable()
    {
        if (isCustom()) return;
        auto copy = deepCopy (current);
        copy.getDynamicObject()->setProperty ("name", uniqueName (current["name"].toString()));
        customs.add (copy);
        currentIndex = builtins.size() + customs.size() - 1;
        current = copy;
        rebuildList();
        refresh();
    }

    void refresh()
    {
        juce::ScopedValueSetter<bool> svs (refreshing, true);
        themeBox.setSelectedItemIndex (currentIndex, juce::dontSendNotification);
        nameEdit.setText (current["name"].toString(), juce::dontSendNotification);
        nameEdit.setReadOnly (! isCustom());
        delButton.setEnabled (isCustom());
        for (int i = 0; i < keys.size(); ++i)
            swatches[i]->setColour (juce::TextButton::buttonColourId, parseHex (current[juce::Identifier (keys[i])].toString()));
        if (auto* a = current["colormap"].getArray())
            for (int i = 0; i < juce::jmin (8, a->size()); ++i)
                mapSwatches[i]->setColour (juce::TextButton::buttonColourId, parseHex ((*a)[i].toString()));
        specStyle.setSelectedItemIndex ((int) current["spectrumStyle"], juce::dontSendNotification);
        levelStyle.setSelectedItemIndex ((int) current["levelStyle"], juce::dontSendNotification);
        radius.setValue ((double) current.getProperty ("radius", 4), juce::dontSendNotification);
        border.setValue ((double) current.getProperty ("borderWidth", 1), juce::dontSendNotification);
        resized();
        repaint();
    }

    void setNum (const char* key, double v)
    {
        if (refreshing) return;
        ensureEditable();
        current.getDynamicObject()->setProperty (key, v);
        repaint();
    }

    // ---------------------------------------------------------------- 색 고르기
    struct Picker : public juce::ColourSelector, private juce::ChangeListener
    {
        std::function<void (juce::Colour)> onPick;
        explicit Picker (juce::Colour c)
            : juce::ColourSelector (juce::ColourSelector::showColourAtTop | juce::ColourSelector::showSliders | juce::ColourSelector::showColourspace)
        {
            setCurrentColour (c, juce::dontSendNotification);
            setSize (300, 300);
            addChangeListener (this);
        }
        void changeListenerCallback (juce::ChangeBroadcaster*) override { if (onPick) onPick (getCurrentColour()); }
    };

    void pickColour (juce::TextButton* b, const juce::String& key)
    {
        auto picker = std::make_unique<Picker> (b->findColour (juce::TextButton::buttonColourId));
        picker->onPick = [this, key] (juce::Colour c) {
            ensureEditable();
            current.getDynamicObject()->setProperty (juce::Identifier (key), toHex (c));
            const int i = keys.indexOf (key);
            if (i >= 0) swatches[i]->setColour (juce::TextButton::buttonColourId, c);
            repaint();
        };
        juce::CallOutBox::launchAsynchronously (std::move (picker), b->getScreenBounds(), nullptr);
    }

    void pickMapColour (juce::TextButton* b, int index)
    {
        auto picker = std::make_unique<Picker> (b->findColour (juce::TextButton::buttonColourId));
        picker->onPick = [this, index] (juce::Colour c) {
            ensureEditable();
            if (auto* a = current["colormap"].getArray(); a != nullptr && index < a->size())
                a->set (index, toHex (c));
            mapSwatches[index]->setColour (juce::TextButton::buttonColourId, c);
            repaint();
        };
        juce::CallOutBox::launchAsynchronously (std::move (picker), b->getScreenBounds(), nullptr);
    }

    void editMap (int delta)
    {
        ensureEditable();
        auto* a = current["colormap"].getArray();
        if (a == nullptr) { current.getDynamicObject()->setProperty ("colormap", juce::Array<juce::var> { "#000000", "#ffffff" }); a = current["colormap"].getArray(); }
        if (delta > 0 && a->size() < 8) a->insert (a->size() - 1, a->getLast());
        if (delta < 0 && a->size() > 2) a->remove (a->size() - 2);
        refresh();
    }

    void duplicate()
    {
        auto copy = deepCopy (current);
        copy.getDynamicObject()->setProperty ("name", uniqueName (current["name"].toString()));
        customs.add (copy);
        rebuildList();
        select (builtins.size() + customs.size() - 1);
    }

    void removeCurrent()
    {
        if (! isCustom()) return;
        if (current["name"].toString() == activeName) activeName = "Insight";
        customs.remove (currentIndex - builtins.size());
        currentIndex = 0;
        rebuildList();
        select (0);
    }

    void applyToR9()
    {
        activeName = current["name"].toString();
        juce::Array<juce::var> arr;
        for (auto& t : customs) arr.add (deepCopy (t));
        auto* o = new juce::DynamicObject();
        o->setProperty ("active", activeName);
        o->setProperty ("custom", arr);
        processor.setThemes (juce::var (o));
        rebuildList();
    }

    // ---------------------------------------------------------------- 미리보기
    juce::Colour col (const char* k) const { return parseHex (current[k].toString()); }

    juce::Colour mapAt (float t) const
    {
        auto* a = current["colormap"].getArray();
        if (a == nullptr || a->size() < 2) return juce::Colours::grey;
        const float pos = juce::jlimit (0.0f, 1.0f, t) * (float) (a->size() - 1);
        const int i = juce::jlimit (0, a->size() - 2, (int) pos);
        return parseHex ((*a)[i].toString()).interpolatedWith (parseHex ((*a)[i + 1].toString()), pos - (float) i);
    }

    void drawPreview (juce::Graphics& g, juce::Rectangle<float> r) const
    {
        if (r.isEmpty()) return;
        g.setColour (col ("bg"));
        g.fillRect (r);
        const float rad = (float) (double) current.getProperty ("radius", 4);
        const float bw = (float) (double) current.getProperty ("borderWidth", 1);
        auto area = r.reduced (6);
        auto panel = [&] (juce::Rectangle<float> p, const char* title) {
            g.setColour (col ("panel")); g.fillRoundedRectangle (p, rad);
            if (bw > 0) { g.setColour (col ("border")); g.drawRoundedRectangle (p, rad, bw); }
            g.setColour (col ("text")); g.setFont (juce::FontOptions (11.0f));
            g.drawText (u8 (title), p.removeFromTop (16), juce::Justification::centred);
            return p.reduced (6, 2);
        };
        const float h = area.getHeight();

        // Levels
        auto lv = panel (area.removeFromTop (h * 0.34f), "Levels");
        area.removeFromTop (4);
        const bool mapBars = (int) current["levelStyle"] == 1;
        const float heights[] = { 0.72f, 0.58f };
        for (int k = 0; k < 2; ++k)
        {
            auto bar = juce::Rectangle<float> (lv.getCentreX() - 26 + k * 32, lv.getY(), 20, lv.getHeight());
            g.setColour (col ("trough")); g.fillRect (bar);
            auto fill = bar.withTrimmedTop (bar.getHeight() * (1 - heights[k]));
            if (mapBars)
            {
                juce::ColourGradient grad (mapAt (1.0f), 0, bar.getY(), mapAt (0.3f), 0, bar.getBottom(), false);
                g.setGradientFill (grad);
            }
            else g.setColour (col ("level"));
            g.fillRect (fill);
        }
        g.setColour (col ("red")); g.fillRect (lv.getCentreX() - 26, lv.getY() + lv.getHeight() * 0.2f, 20.0f, 2.0f);

        // Spectrum
        auto sp = panel (area.removeFromTop (h * 0.34f), "Spectrum");
        area.removeFromTop (4);
        g.setColour (col ("plot")); g.fillRect (sp);
        g.setColour (col ("grid"));
        for (int i = 1; i < 4; ++i) g.drawHorizontalLine ((int) (sp.getY() + sp.getHeight() * i / 4), sp.getX(), sp.getRight());
        juce::Path curve;
        for (int i = 0; i <= 40; ++i)
        {
            const float x = sp.getX() + sp.getWidth() * i / 40.0f;
            const float v = 0.75f - 0.012f * i + 0.12f * std::sin (i * 0.7f) * std::exp (-i / 25.0f);
            const float y = sp.getBottom() - sp.getHeight() * juce::jlimit (0.05f, 0.95f, v);
            if (i == 0) curve.startNewSubPath (x, y); else curve.lineTo (x, y);
        }
        juce::Path fillPath (curve);
        fillPath.lineTo (sp.getRight(), sp.getBottom()); fillPath.lineTo (sp.getX(), sp.getBottom()); fillPath.closeSubPath();
        if ((int) current["spectrumStyle"] == 2)
        {
            for (int i = 0; i < 40; ++i)
            {
                const float x = sp.getX() + sp.getWidth() * i / 40.0f;
                const float v = 0.75f - 0.012f * i + 0.12f * std::sin (i * 0.7f) * std::exp (-i / 25.0f);
                g.setColour (mapAt (0.1f + 0.9f * v));
                g.fillRect (x, sp.getBottom() - sp.getHeight() * v, sp.getWidth() / 40.0f + 0.5f, sp.getHeight() * v);
            }
            g.setColour (col ("line")); g.strokePath (curve, juce::PathStrokeType (1.2f));
        }
        else
        {
            if ((int) current["spectrumStyle"] == 1)
                g.setGradientFill (juce::ColourGradient (mapAt (1.0f), 0, sp.getY(), mapAt (0.12f), 0, sp.getBottom(), false));
            else
                g.setGradientFill (juce::ColourGradient (col ("line").withAlpha (0.35f), 0, sp.getY(), col ("line").withAlpha (0.03f), 0, sp.getBottom(), false));
            g.fillPath (fillPath);
            g.setColour (col ("line")); g.strokePath (curve, juce::PathStrokeType (1.4f));
        }

        // Spectrogram (컬러맵)
        auto sg = panel (area, "Spectrogram");
        juce::Random rnd (7);
        const int cols = 36, rows = 14;
        for (int x = 0; x < cols; ++x)
            for (int y = 0; y < rows; ++y)
            {
                const float t = juce::jlimit (0.0f, 1.0f, 0.85f - (float) x / cols * 0.7f + rnd.nextFloat() * 0.3f - 0.15f);
                g.setColour (mapAt (t));
                g.fillRect (sg.getX() + sg.getWidth() * x / cols, sg.getY() + sg.getHeight() * y / rows,
                            sg.getWidth() / cols + 0.5f, sg.getHeight() / rows + 0.5f);
            }
    }

    R9MeterProcessor& processor;
    juce::Array<juce::var> builtins, customs;
    juce::StringArray keys;
    juce::var current;
    int currentIndex = 0;
    juce::String activeName;
    bool refreshing = false;

    juce::ComboBox themeBox, specStyle, levelStyle;
    juce::TextButton dupButton, delButton, applyButton, mapAdd, mapDel;
    juce::TextEditor nameEdit;
    juce::OwnedArray<juce::Label> rowLabels;
    juce::OwnedArray<juce::TextButton> swatches, mapSwatches;
    juce::Label mapLabel, hint, radiusLabel, borderLabel;
    juce::Slider radius, border;
    juce::Rectangle<int> preview;
};
