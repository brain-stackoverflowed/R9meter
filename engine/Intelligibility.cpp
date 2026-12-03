#include "Intelligibility.h"

namespace r9
{

// ANSI S3.5-1997 표 3: 1/3 옥타브 밴드 중요도 (평균 음성), 160 Hz ~ 8 kHz
static const float kImportance[IntelligibilityAnalyzer::numSiiBands] = {
    0.0083f, 0.0095f, 0.0150f, 0.0289f, 0.0440f, 0.0578f, 0.0653f, 0.0711f, 0.0818f,
    0.0844f, 0.0882f, 0.0898f, 0.0868f, 0.0844f, 0.0771f, 0.0527f, 0.0364f, 0.0185f };

void IntelligibilityAnalyzer::prepare (double sr)
{
    for (auto* a : { &speech, &mix })
    {
        a->prepare (sr);
        a->configure (4096, WindowType::hann, 0.5, 400.0); // 400 ms 평균
    }
}

void IntelligibilityAnalyzer::reset()
{
    speech.reset();
    mix.reset();
}

void IntelligibilityAnalyzer::process (const float* d, const float* m, int n)
{
    speech.process (d, n);
    mix.process (m, n);
}

static double aWeightDb (double f)
{
    const double f2 = f * f;
    const double ra = (12194.0 * 12194.0 * f2 * f2)
                    / ((f2 + 20.6 * 20.6) * std::sqrt ((f2 + 107.7 * 107.7) * (f2 + 737.9 * 737.9)) * (f2 + 12194.0 * 12194.0));
    return 20.0 * std::log10 (std::max (ra, 1e-12)) + 2.0;
}

float IntelligibilityAnalyzer::bandsToPhon (const std::vector<float>& centers, const std::vector<float>& bandDb, float calib)
{
    // 밴드별 "소네" 합 → phon. 1 kHz 40 dB SPL 단일 밴드 = 1 sone = 40 phon 이 되도록
    double sone = 0;
    for (size_t b = 0; b < centers.size(); ++b)
    {
        const double ln = bandDb[b] + calib + aWeightDb (centers[b]);
        if (ln > 0) sone += std::pow (2.0, (ln - 40.0) / 10.0);
    }
    if (sone <= 0) return 0.0f;
    if (sone >= 1.0) return (float) (40.0 + 10.0 * std::log2 (sone));
    return (float) (40.0 * std::pow (sone + 0.0005, 0.35)); // 1 sone 미만 영역 근사
}

float IntelligibilityAnalyzer::siiFromBands (const float* S, const float* M, int env)
{
    static const double ratio[3] = { 1e-3, 1e-2, 1e-1 }; // 프로그램 대비 −30 / −20 / −10 dB
    double total = 0, tiltSum = 0;
    double tilt[numSiiBands];
    for (int b = 0; b < numSiiBands; ++b)
    {
        total += M[b];
        const double f = 1000.0 * std::pow (2.0, (b - 8) / 3.0);
        tilt[b] = std::pow (f / 1000.0, -0.3); // 실내 소음: 저역이 큼
        tiltSum += tilt[b];
    }
    const double envTotal = total * ratio[std::clamp (env, 0, 2)];
    double sii = 0;
    for (int b = 0; b < numSiiBands; ++b)
    {
        const double residual = std::max (0.0, (double) M[b] - S[b]); // 믹스에서 대사를 뺀 나머지
        const double noise = residual + envTotal * tilt[b] / tiltSum + 1e-14;
        const double snr = 10.0 * std::log10 ((S[b] + 1e-15) / noise);
        const double a = std::clamp ((snr + 15.0) / 30.0, 0.0, 1.0);
        sii += kImportance[b] * a;
    }
    return (float) sii;
}

IntelligibilityAnalyzer::Result IntelligibilityAnalyzer::compute (int env) const
{
    Result r;
    std::vector<float> cS, dS, cM, dM;
    speech.bandSpectrum (SpectrumType::thirdOctave, cS, dS);
    mix.bandSpectrum (SpectrumType::thirdOctave, cM, dM);
    if (cS.size() != cM.size() || cS.empty()) return r;

    // 160 Hz 밴드부터 18개
    size_t first = 0;
    while (first < cS.size() && cS[first] < 150.0f) ++first;
    if (first + numSiiBands > cS.size()) return r;

    float S[numSiiBands], M[numSiiBands];
    double speechTotal = 0;
    for (int b = 0; b < numSiiBands; ++b)
    {
        S[b] = std::pow (10.0f, dS[first + (size_t) b] / 10.0f);
        M[b] = std::pow (10.0f, dM[first + (size_t) b] / 10.0f);
        speechTotal += S[b];
    }
    if (speechTotal < 1e-7) return r; // 대사 없음 (−70 dB 미만)

    r.valid = true;
    r.sii = siiFromBands (S, M, env);
    r.sourcePhon = bandsToPhon (cS, dS);
    r.outputPhon = bandsToPhon (cM, dM);
    r.differencePhon = r.outputPhon - r.sourcePhon;
    return r;
}

} // namespace r9
