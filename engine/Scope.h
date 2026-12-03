#pragma once
#include <cstdint>
#include <vector>

// MiniMeters 계열 미터용 분석 (스테레오 전용)
//  - 3밴드 분할 (LR4 크로스오버 200 Hz / 3 kHz): 저역 = 빨강, 중역 = 초록, 고역 = 파랑 색 정보
//  - VU: 정류 평균 + 임계 감쇠 2차(300 ms에 99%), 사인 기준 RMS 보정 → 채널 L, R, M, S
//  - 파형 열: 256 샘플마다 L/R/M/S 최소·최대 + 모노 3밴드 레벨
//  - 오실로스코프: 자기상관으로 주기 추정, 상승 영점에서 시작 (Follow Pitch)
//  - 대역별 상관도, 대역별 Sound Field 점
namespace r9
{
struct XoverBiquad
{
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
    inline float process (float x) noexcept
    {
        const double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return (float) y;
    }
    void reset() noexcept { z1 = z2 = 0; }
    static XoverBiquad lowpass (double sr, double f);   // Butterworth 2차 (Q = 0.7071)
    static XoverBiquad highpass (double sr, double f);
};

/** LR4 3밴드 분할 (한 채널) */
class BandSplit
{
public:
    void prepare (double sr, double f1 = 200.0, double f2 = 3000.0);
    void reset();
    inline void process (float x, float& lo, float& mid, float& hi) noexcept
    {
        lo = lp1b.process (lp1a.process (x));
        const float rest = hp1b.process (hp1a.process (x));
        mid = lp2b.process (lp2a.process (rest));
        hi = hp2b.process (hp2a.process (rest));
    }
private:
    XoverBiquad lp1a, lp1b, hp1a, hp1b, lp2a, lp2b, hp2a, hp2b;
};

struct WaveColumn
{
    int8_t mm[8];       // L min,max · R min,max · M min,max · S min,max (×127)
    uint8_t band[3];    // 모노 저/중/고역 RMS: 0..255 = −96..0 dB
};

class ScopeAnalyzer
{
public:
    static constexpr int columnHop = 256;
    static constexpr int scopeDecim = 4;
    static constexpr int scopePoints = 1024;

    void prepare (double sampleRate);
    void reset();
    void process (const float* L, const float* R, int n);

    double getSampleRate() const noexcept { return sr; }
    /** VU (선형, 사인 1.0 피크 → 0.7071 = RMS). ch 0 L 1 R 2 M 3 S */
    float vu (int ch) const noexcept { return (float) (vuB[ch] * 1.1107207345); }
    /** 마지막 호출 이후 샘플 피크 (선형) */
    float takePeak (int ch) noexcept { const float p = peak[ch]; peak[ch] = 0.0f; return p; }
    /** 모노 대역 RMS (선형, 약 50 ms 평균). b 0 저 1 중 2 고 */
    float bandRms (int b) const noexcept;
    /** 대역별 L/R 상관도 (약 300 ms) */
    float bandCorrelation (int b) const noexcept;

    void takeColumns (std::vector<WaveColumn>& out);
    /** 오실로스코프 창: out = scopePoints개 (−1..1 정규화 전 원래 값). @return 추정 주기(원래 샘플 수, 모르면 0) */
    int scope (std::vector<float>& out, bool followPitch);
    /** 대역별 L/R 점 (interleaved l,r). 마지막 호출 이후 */
    void takeBandPoints (std::vector<float> (&out)[3], int maxPerBand);

private:
    double sr = 48000.0;
    BandSplit splitL, splitR;
    double vuA[4] {}, vuB[4] {}, vuCoef = 0;
    float peak[4] {};
    double bandMs[3] {}, bandCoef = 0;
    double cLR[3] {}, cLL[3] {}, cRR[3] {}, corrCoef = 0;

    // 파형 열
    float colMin[4] {}, colMax[4] {};
    double colBand[3] {};
    int colCount = 0;
    std::vector<WaveColumn> columns;

    // 오실로스코프 (모노 링)
    std::vector<float> ring = std::vector<float> (16384, 0.0f);
    int ringPos = 0;
    std::vector<float> dec;

    // 대역 점
    std::vector<float> bandPts[3];
    int ptCounter = 0;

    void resetColumn();
};
} // namespace r9
