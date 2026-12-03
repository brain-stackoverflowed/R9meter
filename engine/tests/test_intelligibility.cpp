// 명료도(SII) / phon 검증
//   g++ -std=c++17 -O2 -I.. test_intelligibility.cpp ../Intelligibility.cpp ../Analyzers.cpp -o ti && ./ti
#include "Intelligibility.h"
#include <cstdio>
#include <random>
#include <string>
using namespace r9;
static int failures = 0;
static void check (const std::string& n, double got, double want, double tol)
{
    const bool ok = std::abs (got - want) <= tol;
    std::printf ("%s %-52s got %8.3f  want %8.3f ±%.2f\n", ok ? "PASS" : "FAIL", n.c_str(), got, want, tol);
    if (! ok) ++failures;
}
int main()
{
    using IA = IntelligibilityAnalyzer;
    float S[IA::numSiiBands], M[IA::numSiiBands];
    for (int b = 0; b < IA::numSiiBands; ++b) S[b] = 1e-3f;
    for (int b = 0; b < IA::numSiiBands; ++b) M[b] = S[b];
    check ("dialogue only, low noise -> ~1", IA::siiFromBands (S, M, 0), 1.0, 0.02);
    check ("dialogue only, high noise env -> lower", IA::siiFromBands (S, M, 2) < IA::siiFromBands (S, M, 0) ? 1 : 0, 1, 0);
    for (int b = 0; b < IA::numSiiBands; ++b) M[b] = 2 * S[b];
    check ("music = dialogue power (SNR 0) -> ~0.5", IA::siiFromBands (S, M, 0), 0.5, 0.03);
    for (int b = 0; b < IA::numSiiBands; ++b) M[b] = S[b] * (1 + 31.6f);
    check ("music 15 dB over dialogue -> ~0", IA::siiFromBands (S, M, 0), 0.0, 0.02);

    // 실제 신호: 대사 = 백색잡음, 믹스 = 대사 + 같은 파워의 다른 잡음
    const double sr = 48000; const int N = 48000 * 3;
    std::mt19937 rng (1); std::normal_distribution<float> g (0.0f, 0.05f);
    std::vector<float> d (N), m (N);
    for (int i = 0; i < N; ++i) { d[i] = g (rng); m[i] = d[i] + g (rng); }
    IA a; a.prepare (sr); a.process (d.data(), m.data(), N);
    auto r = a.compute (0);
    check ("signals: valid", r.valid ? 1 : 0, 1, 0);
    check ("signals: equal-power noise -> SII ~0.5", r.sii, 0.5, 0.08);
    check ("signals: difference phon > 0", r.differencePhon > 0 ? 1 : 0, 1, 0);
    IA b; b.prepare (sr); b.process (d.data(), d.data(), N);
    check ("signals: dialogue alone -> SII ~1", b.compute (0).sii, 1.0, 0.05);
    std::vector<float> z (N, 0.0f);
    IA c; c.prepare (sr); c.process (z.data(), m.data(), N);
    check ("no dialogue -> invalid", c.compute (0).valid ? 1 : 0, 0, 0);

    // phon: 1 kHz 사인 -60 dBFS (= 40 dB SPL 가정) → 약 40 phon
    std::vector<float> s (N);
    for (int i = 0; i < N; ++i) s[i] = (float) (std::pow (10.0, -60.0 / 20.0) * std::sin (2 * 3.14159265358979 * 1000 * i / sr));
    SpectrumAnalyzer sp; sp.prepare (sr); sp.configure (4096, WindowType::hann, 0.5, 400); sp.process (s.data(), N);
    std::vector<float> cc, dd; sp.bandSpectrum (SpectrumType::thirdOctave, cc, dd);
    check ("1 kHz 40 dB SPL -> ~40 phon", IA::bandsToPhon (cc, dd), 40.0, 1.5);
    std::printf ("\n%s (%d failures)\n", failures == 0 ? "ALL PASSED" : "SOME FAILED", failures);
    return failures ? 1 : 0;
}
