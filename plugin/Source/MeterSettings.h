#pragma once
#include <juce_core/juce_core.h>
#include "../../engine/LoudnessEngine.h"

// Insight 2 매뉴얼의 "Loudness Standard Target Presets" 표
struct LoudnessPreset
{
    const char* name;
    float loudnessTarget; // LUFS/LKFS
    float tolerance;      // ± LU
    r9::Gate gate;
    float peakTarget;     // dBTP
    float lraMin, lraMax; // LU
    const char* unit;     // "LUFS" | "LKFS"
    const char* notes;
};

inline const std::vector<LoudnessPreset>& loudnessPresets()
{
    using G = r9::Gate;
    static const std::vector<LoudnessPreset> p {
        { "AES TD1006.1.17-10",  -16.0f, 2.0f, G::program, -1.0f, 0.0f, 30.0f, "LUFS", "OTT/OVD" },
        { "AGCOM 219/09/CSP",    -24.0f, 0.5f, G::program, -2.0f, 0.0f, 30.0f, "LUFS", "Italy" },
        { "ARIB TR-B32",         -24.0f, 2.0f, G::program, -1.0f, 0.0f, 30.0f, "LKFS", "Japan" },
        { "ATSC A/85",           -24.0f, 2.0f, G::program, -2.0f, 0.0f, 30.0f, "LKFS", "USA, Canada, Puerto Rico" },
        { "BS.1770-1",           -24.0f, 2.0f, G::off,     -2.0f, 0.0f, 30.0f, "LKFS", "International" },
        { "BS.1770-2/3/4",       -24.0f, 2.0f, G::program, -2.0f, 0.0f, 30.0f, "LKFS", "International" },
        { "EBU R128",            -23.0f, 0.5f, G::program, -1.0f, 0.0f, 30.0f, "LUFS", "Europe" },
        { "EBU R128 DPP",        -23.0f, 0.5f, G::program, -3.0f, 0.0f, 30.0f, "LUFS", "Europe" },
        { "EBU R128 (South Africa)", -23.0f, 1.0f, G::program, -2.0f, 0.0f, 30.0f, "LUFS", "South Africa" },
        { "OP-59",               -24.0f, 1.0f, G::program, -2.0f, 0.0f, 30.0f, "LKFS", "Australia/New Zealand" },
        { "Portaria 354",        -23.0f, 0.5f, G::program, -2.0f, 0.0f, 30.0f, "LUFS", "Brazil" },
        { "Netflix",             -27.0f, 0.5f, G::dialogue, -2.0f, 0.0f, 7.0f, "LKFS", "Dialogue-gated, LRA ≤ 7 LU" },
    };
    return p;
}

// 계산과 판정에 영향을 주는 설정 (세션에 저장됨, R9과 동기화)
struct MeterSettings
{
    int presetIndex = 6;                 // 기본: EBU R128. -1 = Custom
    float loudnessTarget = -23.0f;
    float tolerance = 0.5f;
    float peakTarget = -1.0f;
    float lraMin = 0.0f, lraMax = 30.0f;
    r9::Gate gate = r9::Gate::program;
    float rmsIntegrationMs = 300.0f;
    bool hold = true;
    bool measureWhenStopped = true;      // 정지 중에도 계속 측정 (잔향까지 보이게). 키 이름 "measureStopped" (예전 false 값은 무시)

    // Spectrum / Spectrogram (Insight의 Spectrum 옵션)
    int spectrumType = 0;                // 0 Linear, 1 1/3 Octave, 2 Full Octave, 3 Critical Bands
    float spectrumAvgMs = 0.0f;          // 0 = Real Time, -1 = 무한
    int fftSize = 8192;                  // Window Size (저역 해상도: 8192 → 5.9 Hz 간격)
    int windowType = 0;                  // 0 Hann 1 Hamming 2 Blackman 3 Bartlett 4 Kaiser
    float overlap = 0.75f;               // 0.5 / 0.75 / 0.875 (8192에서 75 % → 약 23 Hz 갱신)
    int sgFftSize = 4096;                // Spectrogram FFT size (Insight는 Spectrum과 별도)
    float sgOverlap = 0.75f;
    // Sound Field
    int polarDetection = 0;              // 0 Peak 1 RMS 2 Envelope
    bool scopeFollow = true;             // 오실로스코프 Follow Pitch
    int specPoints = 512;                // Spectrum 점 수 (256 / 512 / 1024 / 2048)
    int sgBins = 1024;                   // Spectrogram 빈 수 (256 / 512 / 1024) — R9 화면 약 900 px를 1:1로 채우려면 1024
    // Intelligibility
    int relaySource = -1;                // Relay 슬롯 (−1 = 없음)
    int listenerEnv = 0;                 // 0 Low 1 Medium 2 High Noise

    void applyPreset (int index)
    {
        const auto& ps = loudnessPresets();
        if (index < 0 || index >= (int) ps.size()) { presetIndex = -1; return; }
        const auto& p = ps[(size_t) index];
        presetIndex = index;
        loudnessTarget = p.loudnessTarget;
        tolerance = p.tolerance;
        peakTarget = p.peakTarget;
        lraMin = p.lraMin;
        lraMax = p.lraMax;
        gate = p.gate;
    }

    static const char* gateName (r9::Gate g)
    {
        switch (g) { case r9::Gate::off: return "off"; case r9::Gate::dialogue: return "dialogue"; case r9::Gate::program: break; }
        return "program";
    }
    static r9::Gate gateFromName (const juce::String& s)
    {
        if (s == "off") return r9::Gate::off;
        if (s == "dialogue") return r9::Gate::dialogue;
        return r9::Gate::program;
    }

    juce::var toVar() const
    {
        auto* o = new juce::DynamicObject();
        o->setProperty ("preset", presetIndex);
        o->setProperty ("loudnessTarget", loudnessTarget);
        o->setProperty ("tolerance", tolerance);
        o->setProperty ("peakTarget", peakTarget);
        o->setProperty ("lraMin", lraMin);
        o->setProperty ("lraMax", lraMax);
        o->setProperty ("gate", gateName (gate));
        o->setProperty ("rmsIntegrationMs", rmsIntegrationMs);
        o->setProperty ("hold", hold);
        o->setProperty ("measureStopped", measureWhenStopped);
        o->setProperty ("spectrumType", spectrumType);
        o->setProperty ("spectrumAvgMs", spectrumAvgMs);
        o->setProperty ("fftSize", fftSize);
        o->setProperty ("windowType", windowType);
        o->setProperty ("overlap", overlap);
        o->setProperty ("sgFftSize", sgFftSize);
        o->setProperty ("sgOverlap", sgOverlap);
        o->setProperty ("polarDetection", polarDetection);
        o->setProperty ("scopeFollow", scopeFollow);
        o->setProperty ("specPoints", specPoints);
        o->setProperty ("sgBins", sgBins);
        o->setProperty ("relaySource", relaySource);
        o->setProperty ("listenerEnv", listenerEnv);
        return juce::var (o);
    }

    // 부분 업데이트. "preset"이 있으면 프리셋을 먼저 적용하고,
    // 타깃류 값이 개별로 바뀌면 Custom(-1)이 됩니다 (Insight와 동일한 동작).
    void applyVar (const juce::var& v)
    {
        if (! v.isObject()) return;
        if (v.hasProperty ("preset"))
            applyPreset ((int) v["preset"]);

        bool targetsChanged = false;
        auto setF = [&] (const char* key, float& field, float lo, float hi)
        {
            if (! v.hasProperty (key)) return;
            const float nv = juce::jlimit (lo, hi, (float) (double) v[key]);
            if (std::abs (nv - field) > 1e-4f) { field = nv; targetsChanged = true; }
        };
        setF ("loudnessTarget", loudnessTarget, -70.0f, 0.0f);
        setF ("tolerance", tolerance, 0.0f, 10.0f);
        setF ("peakTarget", peakTarget, -20.0f, 3.0f);
        setF ("lraMin", lraMin, 0.0f, 30.0f);
        setF ("lraMax", lraMax, 0.0f, 30.0f);
        if (lraMin > lraMax) std::swap (lraMin, lraMax);
        if (v.hasProperty ("gate"))
        {
            const auto g = gateFromName (v["gate"].toString());
            if (g != gate) { gate = g; targetsChanged = true; }
        }
        if (targetsChanged && ! v.hasProperty ("preset"))
            presetIndex = -1;

        if (v.hasProperty ("rmsIntegrationMs"))
            rmsIntegrationMs = juce::jlimit (10.0f, 5000.0f, (float) (double) v["rmsIntegrationMs"]);
        if (v.hasProperty ("hold"))
            hold = (bool) v["hold"];
        if (v.hasProperty ("measureStopped"))
            measureWhenStopped = (bool) v["measureStopped"];
        if (v.hasProperty ("spectrumType"))   spectrumType = juce::jlimit (0, 3, (int) v["spectrumType"]);
        if (v.hasProperty ("spectrumAvgMs"))  spectrumAvgMs = juce::jlimit (-1.0f, 10000.0f, (float) (double) v["spectrumAvgMs"]);
        if (v.hasProperty ("fftSize"))        fftSize = juce::jlimit (1024, 32768, (int) v["fftSize"]);
        if (v.hasProperty ("windowType"))     windowType = juce::jlimit (0, 4, (int) v["windowType"]);
        if (v.hasProperty ("sgFftSize"))      sgFftSize = juce::jlimit (1024, 16384, (int) v["sgFftSize"]);
        if (v.hasProperty ("sgOverlap"))      sgOverlap = juce::jlimit (0.0f, 0.9375f, (float) (double) v["sgOverlap"]);
        if (v.hasProperty ("overlap"))        overlap = juce::jlimit (0.0f, 0.9375f, (float) (double) v["overlap"]);
        if (v.hasProperty ("polarDetection")) polarDetection = juce::jlimit (0, 2, (int) v["polarDetection"]);
        if (v.hasProperty ("scopeFollow"))    scopeFollow = (bool) v["scopeFollow"];
        if (v.hasProperty ("specPoints"))     specPoints = juce::jlimit (128, 2048, (int) v["specPoints"]);
        if (v.hasProperty ("sgBins"))         sgBins = juce::jlimit (128, 1024, (int) v["sgBins"]);
        if (v.hasProperty ("relaySource"))    relaySource = juce::jlimit (-1, 7, (int) v["relaySource"]);
        if (v.hasProperty ("listenerEnv"))    listenerEnv = juce::jlimit (0, 2, (int) v["listenerEnv"]);
    }

    static juce::var presetsAsVar()
    {
        juce::Array<juce::var> arr;
        for (const auto& p : loudnessPresets())
        {
            auto* o = new juce::DynamicObject();
            o->setProperty ("name", p.name);
            o->setProperty ("loudnessTarget", p.loudnessTarget);
            o->setProperty ("tolerance", p.tolerance);
            o->setProperty ("gate", gateName (p.gate));
            o->setProperty ("peakTarget", p.peakTarget);
            o->setProperty ("lraMin", p.lraMin);
            o->setProperty ("lraMax", p.lraMax);
            o->setProperty ("unit", juce::String::fromUTF8 (p.unit));
            o->setProperty ("notes", juce::String::fromUTF8 (p.notes));
            arr.add (juce::var (o));
        }
        return arr;
    }
};
