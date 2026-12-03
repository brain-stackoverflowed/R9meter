#pragma once
#include <juce_core/juce_core.h>

// R9 화면 배치 (레이아웃 프리셋)
//  { "active": 0,
//    "presets": [ { "name": "종합",
//                   "rows": [ { "weight": 1.0, "split": 0.6, "cells": ["loudnessCompact", "levels"] }, ... ] } ] }
//  - rows: 위에서 아래로. weight = 높이 비율
//  - cells: 한 행에 1~2개 패널. split = 왼쪽 칸 너비 비율
namespace Layouts
{
    struct PanelInfo { const char* id; const char* name; };

    inline const std::vector<PanelInfo>& panels()
    {
        static const std::vector<PanelInfo> p {
            { "loudness",        "Loudness" },
            { "loudnessCompact", "Loudness (숫자만)" },
            { "levels",          "Levels" },
            { "history",         "History" },
            { "spectrum",        "Spectrum" },
            { "spectrogram",     "Spectrogram" },
            { "soundfield",      "Sound Field" },
            { "vu",              "VU" },
            { "waveform",        "Waveform" },
            { "oscilloscope",    "Oscilloscope" },
        };
        return p;
    }

    inline int panelIndex (const juce::String& id)
    {
        for (size_t i = 0; i < panels().size(); ++i)
            if (id == panels()[i].id) return (int) i;
        return 0;
    }

    inline juce::var defaults()
    {
        const char* json = R"JSON({
  "active": 0,
  "presets": [
    { "name": "종합", "rows": [
      { "weight": 1.1, "split": 0.62, "cells": ["loudnessCompact", "levels"] },
      { "weight": 0.9, "cells": ["history"] },
      { "weight": 1.0, "cells": ["spectrum"] } ] },
    { "name": "Loudness", "rows": [
      { "weight": 1.4, "cells": ["loudness"] },
      { "weight": 1.0, "cells": ["history"] } ] },
    { "name": "믹스 체크", "rows": [
      { "weight": 1.0, "cells": ["spectrum"] },
      { "weight": 1.0, "cells": ["spectrogram"] },
      { "weight": 1.0, "split": 0.62, "cells": ["soundfield", "levels"] } ] },
    { "name": "전체", "rows": [
      { "weight": 1.0, "split": 0.62, "cells": ["loudnessCompact", "levels"] },
      { "weight": 0.8, "cells": ["spectrum"] },
      { "weight": 0.9, "split": 0.5, "cells": ["soundfield", "history"] } ] }
  ]
})JSON";
        return juce::JSON::parse (juce::String::fromUTF8 (json));
    }

    // 손상되거나 비어 있으면 기본값으로
    inline juce::var sanitize (const juce::var& v)
    {
        if (! v.isObject() || ! v["presets"].isArray() || v["presets"].size() == 0)
            return defaults();
        return v;
    }
}
