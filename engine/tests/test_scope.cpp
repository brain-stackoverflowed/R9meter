// VU / 3밴드 / 오실로스코프 / 대역 상관도 검증
//   g++ -std=c++17 -O2 -I.. test_scope.cpp ../Scope.cpp -o ts && ./ts
#include "Scope.h"
#include <cmath>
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
static double db (double v) { return 20 * std::log10 (std::max (1e-12, v)); }
static std::vector<float> sine (double sr, double f, double amp, double sec)
{
    std::vector<float> v ((size_t) (sr * sec));
    for (size_t i = 0; i < v.size(); ++i) v[i] = (float) (amp * std::sin (2 * 3.14159265358979 * f * i / sr));
    return v;
}
int main()
{
    const double sr = 48000;
    {   // VU: 사인 −18 dBFS 피크 → RMS −21 dB
        ScopeAnalyzer s; s.prepare (sr);
        auto x = sine (sr, 1000, std::pow (10.0, -18 / 20.0), 1.5);
        s.process (x.data(), x.data(), (int) x.size());
        check ("VU L, 1 kHz −18 dBFS sine (RMS dB)", db (s.vu (0)), -21.01, 0.2);
        check ("VU S (mono) silent (< −100 dB)", db (s.vu (3)) < -100 ? 1 : 0, 1, 0);
        check ("peak", db (s.takePeak (0)), -18, 0.05);
    }
    {   // VU 응답: 300 ms 뒤 99 %
        ScopeAnalyzer s; s.prepare (sr);
        auto x = sine (sr, 1000, 1.0, 0.3);
        s.process (x.data(), x.data(), (int) x.size());
        check ("VU rise after 300 ms (fraction)", s.vu (0) / 0.70711, 0.99, 0.02);
    }
    {   // 3밴드
        for (auto [f, band] : { std::pair<double,int> { 60, 0 }, { 1000, 1 }, { 10000, 2 } })
        {
            ScopeAnalyzer s; s.prepare (sr);
            auto x = sine (sr, f, 0.5, 1.0);
            s.process (x.data(), x.data(), (int) x.size());
            int best = 0; for (int b = 1; b < 3; ++b) if (s.bandRms (b) > s.bandRms (best)) best = b;
            check ("band of " + std::to_string ((int) f) + " Hz", best, band, 0);
            check ("band level of " + std::to_string ((int) f) + " Hz (dB)", db (s.bandRms (band)), db (0.5 / std::sqrt (2.0)), 1.0);
            std::vector<WaveColumn> cols; s.takeColumns (cols);
            check ("columns per second", cols.size(), 48000 / 256, 1);
        }
    }
    {   // 상관도: 같은 신호 +1, 반전 −1
        ScopeAnalyzer s; s.prepare (sr);
        auto x = sine (sr, 1000, 0.5, 1.0); auto y = x; for (auto& v : y) v = -v;
        s.process (x.data(), y.data(), (int) x.size());
        check ("mid band correlation, inverted", s.bandCorrelation (1), -1, 0.01);
    }
    {   // 오실로스코프 주기
        for (double f : { 110.0, 440.0, 1000.0 })
        {
            ScopeAnalyzer s; s.prepare (sr);
            auto x = sine (sr, f, 0.5, 0.5);
            s.process (x.data(), x.data(), (int) x.size());
            std::vector<float> out; const int p = s.scope (out, true);
            check ("scope period " + std::to_string ((int) f) + " Hz (samples)", p, sr / f, 4.5);
            check ("scope starts at rising zero", out[0] >= 0 && out[1] > out[0] ? 1 : 0, 1, 0);
            check ("scope points", out.size(), ScopeAnalyzer::scopePoints, 0);
        }
    }
    std::printf (failures ? "\n%d FAILURES\n" : "\nALL PASSED (0 failures)\n", failures);
    return failures ? 1 : 0;
}
