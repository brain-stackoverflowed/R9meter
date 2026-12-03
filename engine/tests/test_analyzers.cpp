// Spectrum / Sound Field 검증
//   g++ -std=c++17 -O2 -I.. test_analyzers.cpp ../Analyzers.cpp -o ta && ./ta
#include "Analyzers.h"
#include <cstdio>
#include <string>
using namespace r9;
static int failures = 0;
static void check (const std::string& n, double got, double want, double tol)
{
    const bool ok = std::abs (got - want) <= tol;
    std::printf ("%s %-52s got %8.3f  want %8.3f ±%.2f\n", ok ? "PASS" : "FAIL", n.c_str(), got, want, tol);
    if (! ok) ++failures;
}
static std::vector<float> sine (double sr, double f, double db, double sec, double phase = 0)
{
    std::vector<float> v ((size_t) (sr * sec));
    const double a = std::pow (10.0, db / 20.0);
    for (size_t i = 0; i < v.size(); ++i) v[i] = (float) (a * std::sin (2 * 3.14159265358979 * f * i / sr + phase));
    return v;
}
int main()
{
    const double sr = 48000;
    for (auto w : { WindowType::hann, WindowType::blackmanHarris, WindowType::flatTop })
    {
        const std::string tag = " win" + std::to_string ((int) w);
        SpectrumAnalyzer s; s.prepare (sr); s.configure (8192, w, 0.75, 0);
        auto x = sine (sr, 1000.0, -6.0, 1.0);
        s.process (x.data(), (int) x.size());
        std::vector<float> lin; s.linearSpectrum (512, 20, 20000, lin);
        float mx = -200; for (float v : lin) mx = std::max (mx, v);
        check ("linear peak of -6 dBFS 1k sine" + tag, mx, -6.0, w == WindowType::flatTop ? 0.1 : 1.6);
        std::vector<float> c, b; s.bandSpectrum (SpectrumType::thirdOctave, c, b);
        float b1k = -200; for (size_t i = 0; i < c.size(); ++i) if (std::abs (c[i] - 1000) < 1) b1k = b[i];
        check ("1/3 oct band @1k" + tag, b1k, -6.0, 0.3);
        s.bandSpectrum (SpectrumType::octave, c, b);
        float o1k = -200; for (size_t i = 0; i < c.size(); ++i) if (std::abs (c[i] - 1000) < 1) o1k = b[i];
        check ("octave band @1k" + tag, o1k, -6.0, 0.3);
        s.bandSpectrum (SpectrumType::criticalBands, c, b);
        check ("critical band count", (double) c.size(), 24, 0);
    }
    {
        SpectrumAnalyzer s; s.prepare (sr); s.configure (4096, WindowType::hann, 0.5, 0);
        std::vector<float> c, b; s.bandSpectrum (SpectrumType::thirdOctave, c, b);
        check ("1/3 octave band count (20Hz-20kHz)", (double) c.size(), 31, 0);
        s.bandSpectrum (SpectrumType::octave, c, b);
        check ("octave band count", (double) c.size(), 10, 0);
    }
    {
        SoundFieldAnalyzer f; f.prepare (sr);
        auto x = sine (sr, 440, -10, 2.0);
        f.process (x.data(), x.data(), (int) x.size());
        check ("mono: correlation", f.correlation(), 1.0, 0.01);
        check ("mono: balance", f.balance(), 0.0, 0.01);
        int best = 0; for (int k = 0; k < SoundFieldAnalyzer::polarBins; ++k) if (f.polarLevels()[k] > f.polarLevels()[best]) best = k;
        check ("mono: polar ray points up (centre bins)", best, SoundFieldAnalyzer::polarBins / 2, 1);
        std::vector<float> inv (x.size()); for (size_t i = 0; i < x.size(); ++i) inv[i] = -x[i];
        f.reset(); f.process (x.data(), inv.data(), (int) x.size());
        check ("out of phase: correlation", f.correlation(), -1.0, 0.01);
        std::vector<float> zero (x.size(), 0.0f);
        f.reset(); f.process (x.data(), zero.data(), (int) x.size());
        check ("left only: balance", f.balance(), -1.0, 0.01);
        check ("left only: correlation", f.correlation(), 0.0, 0.01);
        auto y = sine (sr, 440, -10, 2.0, 3.14159265358979 / 2);
        f.reset(); f.process (x.data(), y.data(), (int) x.size());
        check ("90deg phase: correlation", f.correlation(), 0.0, 0.05);
        std::vector<float> pts; f.reset(); f.process (x.data(), x.data(), 4800); f.takePoints (pts, 512);
        check ("points decimated to max", (double) pts.size() / 2, 512, 0);
    }
    std::printf ("\n%s (%d failures)\n", failures == 0 ? "ALL PASSED" : "SOME FAILED", failures);
    return failures ? 1 : 0;
}
