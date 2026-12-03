// EBU Tech 3341 / 3342 방식의 테스트 신호로 엔진을 검증합니다.
//   g++ -std=c++17 -O2 -I.. test_engine.cpp ../LoudnessEngine.cpp -o test && ./test
#include "LoudnessEngine.h"
#include <cstdio>
#include <functional>
#include <string>

using namespace r9;
static int failures = 0;

static void check (const std::string& name, double got, double want, double tol)
{
    const bool ok = std::abs (got - want) <= tol;
    std::printf ("%s %-48s got %8.3f  want %8.3f ±%.2f\n", ok ? "PASS" : "FAIL", name.c_str(), got, want, tol);
    if (! ok) ++failures;
}

struct Segment { double seconds, dbfs, freq; };

// 스테레오 사인 세그먼트들을 엔진에 흘림
static void run (LoudnessEngine& e, double sr, const std::vector<Segment>& segs, double phaseOffset = 0.0)
{
    std::vector<float> l (512), r (512);
    const float* ch[2] = { l.data(), r.data() };
    double phase = phaseOffset;
    for (auto& s : segs)
    {
        const double amp = std::pow (10.0, s.dbfs / 20.0);
        long remaining = std::lround (s.seconds * sr);
        while (remaining > 0)
        {
            const int n = (int) std::min<long> (512, remaining);
            for (int i = 0; i < n; ++i)
            {
                l[(size_t) i] = r[(size_t) i] = (float) (amp * std::sin (phase));
                phase += 2.0 * 3.14159265358979323846 * s.freq / sr;
            }
            e.process (ch, 2, n);
            remaining -= n;
        }
    }
}

int main()
{
    for (double sr : { 44100.0, 48000.0, 96000.0 })
    {
        const std::string tag = " @" + std::to_string ((int) sr);
        LoudnessEngine e;

        // 3341 #1: -23 dBFS 1kHz 20s → M, S, I = -23.0
        e.prepare (sr, 2);
        run (e, sr, { { 20, -23, 1000 } });
        auto s = e.snapshot();
        check ("3341-1 momentary" + tag, s.momentary, -23.0, 0.1);
        check ("3341-1 short-term" + tag, s.shortTerm, -23.0, 0.1);
        check ("3341-1 integrated" + tag, s.integrated, -23.0, 0.1);

        // 3341 #2: -33 dBFS → -33.0
        e.reset();
        run (e, sr, { { 20, -33, 1000 } });
        check ("3341-2 integrated" + tag, e.snapshot().integrated, -33.0, 0.1);

        // 3341 #3: -36/-23/-36 (10/60/10s) → I = -23.0 (상대 게이트)
        e.reset();
        run (e, sr, { { 10, -36, 1000 }, { 60, -23, 1000 }, { 10, -36, 1000 } });
        check ("3341-3 integrated (gated)" + tag, e.snapshot().integrated, -23.0, 0.1);

        // 3341 #4: -72/-36/-23/-36/-72 (10/10/60/10/10s) → -23.0 (절대 게이트)
        e.reset();
        run (e, sr, { { 10, -72, 1000 }, { 10, -36, 1000 }, { 60, -23, 1000 }, { 10, -36, 1000 }, { 10, -72, 1000 } });
        check ("3341-4 integrated (abs gate)" + tag, e.snapshot().integrated, -23.0, 0.1);

        // 3341 #5: -26/-20/-26 (20/20.1/20s) → -23.0
        e.reset();
        run (e, sr, { { 20, -26, 1000 }, { 20.1, -20, 1000 }, { 20, -26, 1000 } });
        check ("3341-5 integrated" + tag, e.snapshot().integrated, -23.0, 0.1);

        // Gate Off (BS.1770-1): -36/-23/-36 → 전체 에너지 평균
        e.reset();
        e.setGate (Gate::off);
        run (e, sr, { { 10, -36, 1000 }, { 60, -23, 1000 }, { 10, -36, 1000 } });
        {
            const double eHi = std::pow (10.0, -2.3), eLo = std::pow (10.0, -3.6);
            const double want = 10.0 * std::log10 ((60 * eHi + 20 * eLo) / 80.0);
            check ("gate off integrated" + tag, e.snapshot().integrated, want, 0.1);
        }
        e.setGate (Gate::program);
        check ("gate switch back to program" + tag, e.snapshot().integrated, -23.0, 0.1);

        // 3342 LRA 케이스 1~4
        struct L { double a, b, want; };
        for (auto c : { L { -20, -30, 10 }, L { -20, -15, 5 }, L { -40, -20, 20 } })
        {
            e.reset();
            run (e, sr, { { 20, c.a, 1000 }, { 20, c.b, 1000 } });
            check ("3342 LRA " + std::to_string ((int) c.a) + "/" + std::to_string ((int) c.b) + tag, e.snapshot().lra, c.want, 1.0);
        }
        e.reset();
        run (e, sr, { { 20, -50, 1000 }, { 20, -35, 1000 }, { 20, -20, 1000 }, { 20, -35, 1000 }, { 20, -50, 1000 } });
        check ("3342 LRA case 4" + tag, e.snapshot().lra, 15.0, 1.0);

        // True peak: fs/4 사인, 위상 45° → 샘플 피크는 -3 dB, 진짜 피크는 0 dB(진폭)
        //   (시작 순간의 계단 과도응답을 빼기 위해 1초 흘린 뒤 다음 1초의 채널 피크로 측정)
        e.reset();
        run (e, sr, { { 1, -6, sr / 4.0 } }, 3.14159265358979323846 / 4.0);
        e.takeChannelPeak (0);
        run (e, sr, { { 1, -6, sr / 4.0 } }, 3.14159265358979323846 / 4.0);
        if (sr <= 50000.0) // 4x 오버샘플링 영역
            check ("true peak fs/4 @45deg (steady)" + tag, 20.0 * std::log10 (e.takeChannelPeak (0)), -6.0, 0.1);

        // 1kHz 0 dBFS 근처 true peak
        e.reset();
        run (e, sr, { { 2, -1, 997 } });
        check ("true peak 997Hz -1dBFS" + tag, e.snapshot().truePeakMax, -1.0, 0.1);

        // Levels RMS: -20 dBFS 사인 → RMS -23.01 dB
        const double rmsDb = 20.0 * std::log10 (e.channelRms (0));
        check ("RMS of -1 dBFS sine" + tag, rmsDb, -1.0 - 3.0103, 0.05);
    }

    // Freeze: 정지 구간은 Integrated/히스토리에 들어가지 않아야 함
    {
        LoudnessEngine e;
        e.prepare (48000, 2);
        run (e, 48000, { { 10, -23, 1000 } });
        const auto n = e.history().size();
        e.setLoudnessFrozen (true);
        run (e, 48000, { { 10, -40, 1000 } });
        check ("frozen: history unchanged", (double) e.history().size(), (double) n, 0.0);
        check ("frozen: levels still update (RMS)", 20.0 * std::log10 (e.channelRms (0)), -43.01, 0.05);
        e.setLoudnessFrozen (false);
        run (e, 48000, { { 10, -23, 1000 } });
        check ("frozen: integrated ignores frozen part", e.snapshot().integrated, -23.0, 0.1);
    }

    std::printf ("\n%s (%d failures)\n", failures == 0 ? "ALL PASSED" : "SOME FAILED", failures);
    return failures == 0 ? 0 : 1;
}
