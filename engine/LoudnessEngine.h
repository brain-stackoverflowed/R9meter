#pragma once
// R9 Meter 측정 엔진 — 플랫폼 독립 C++17 (JUCE 의존성 없음)
//
//  - ITU-R BS.1770-4 라우드니스: Momentary(400ms) / Short-term(3s) / Integrated
//    게이트: Off (BS.1770-1, 게이트 없음) / Program (-70 LUFS 절대 + -10 LU 상대)
//  - EBU Tech 3342 Loudness Range (LRA)
//  - True Peak (오버샘플링: 4x @ ≤48k, 2x @ ≤96k, 1x 그 이상)
//  - 채널별 Levels: True Peak + 슬라이딩 RMS (적분 시간 설정 가능)
//
// 스레드 안전하지 않음: 한 스레드에서만 사용하세요.

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <limits>
#include <vector>

namespace r9
{

constexpr int kMaxChannels = 2; // 스테레오 전용 (메모리·CPU 절약)
constexpr float kInvalid = std::numeric_limits<float>::quiet_NaN(); // "아직 값 없음 / -inf"

enum class Gate : int { off = 0, program = 1, dialogue = 2 };

struct Biquad
{
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    double z1 = 0, z2 = 0;
    inline double process (double x) noexcept
    {
        const double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
    void reset() noexcept { z1 = z2 = 0; }
};

// 0.01 LU 해상도 히스토그램: 개수와 에너지 합을 함께 저장해 게이팅을 정확하고 빠르게 계산
class LoudnessHistogram
{
public:
    static constexpr double minLU = -70.0, maxLU = 10.0, step = 0.01;
    static constexpr int numBins = (int) ((maxLU - minLU) / step);

    void clear();
    void add (double loudness, double energy);
    // threshold보다 큰 블록들의 (에너지 합, 개수)
    void sumAbove (double threshold, double& energySum, uint64_t& count) const;
    // threshold보다 큰 값들의 분위수 (0..1), 없으면 NaN
    double quantileAbove (double threshold, double q) const;

    double totalEnergyAll = 0; // 절대 게이트 아래 포함 전체 (Gate Off 용)
    uint64_t totalCountAll = 0;

private:
    int binFor (double l) const noexcept;
    std::vector<uint32_t> counts = std::vector<uint32_t> ((size_t) numBins, 0);
    std::vector<double> energies = std::vector<double> ((size_t) numBins, 0.0);
};

class TruePeakDetector
{
public:
    void prepare (double sampleRate);
    void reset();
    // 한 샘플을 넣고 이 샘플 구간의 true-peak 절댓값을 반환
    inline float process (float x) noexcept
    {
        hist[(size_t) pos] = x;
        hist[(size_t) (pos + tapsPerPhase)] = x; // 이중 버퍼: 래핑 없이 연속 읽기
        pos = (pos + 1) % tapsPerPhase;
        float pk = std::abs (x);
        if (factor > 1)
        {
            const float* h = &hist[(size_t) pos];
            for (int p = 0; p < factor; ++p)
            {
                const float* c = &coeffs[(size_t) (p * tapsPerPhase)];
                float acc = 0.0f;
                for (int k = 0; k < tapsPerPhase; ++k)
                    acc += c[k] * h[k];
                pk = std::max (pk, std::abs (acc));
            }
        }
        return pk;
    }
    int getFactor() const noexcept { return factor; }

private:
    int factor = 4;
    static constexpr int tapsPerPhase = 24;
    std::vector<float> coeffs;            // factor * tapsPerPhase (각 위상은 시간 역순)
    std::vector<float> hist = std::vector<float> (tapsPerPhase * 2, 0.0f);
    int pos = 0;
};

struct LoudnessSnapshot
{
    float momentary = kInvalid, shortTerm = kInvalid, integrated = kInvalid;
    float momentaryMax = kInvalid;
    float lra = kInvalid, lraLow = kInvalid, lraHigh = kInvalid;
    float truePeakMax = kInvalid;          // dBTP, 전 채널 최대
    double elapsedSeconds = 0;
};

struct HistoryPoint { float m, s, i; };

class LoudnessEngine
{
public:
    void prepare (double sampleRate, int numChannels);
    void reset();

    void setGate (Gate g) noexcept { gate = g; }
    Gate getGate() const noexcept { return gate; }
    void setRmsIntegrationMs (double ms);
    // true면 Loudness/History/TP Max 누적을 멈추고 Levels만 계속 갱신 (Pause, 트랜스포트 정지)
    void setLoudnessFrozen (bool f) noexcept { loudnessFrozen = f; }
    bool isLoudnessFrozen() const noexcept { return loudnessFrozen; }

    // planar 입력. 100ms마다 히스토리 포인트가 생깁니다.
    void process (const float* const* channels, int numChannels, int numSamples);

    LoudnessSnapshot snapshot() const;

    // 100ms 단위 히스토리 (M, S, I). 리셋 시 비워짐.
    const std::vector<HistoryPoint>& history() const noexcept { return hist; }

    // Levels: 마지막 호출 이후 채널별 true-peak 최대 (선형), 호출 시 리셋
    float takeChannelPeak (int ch) noexcept;
    // 현재 슬라이딩 RMS (선형)
    float channelRms (int ch) const noexcept;
    int getNumChannels() const noexcept { return numCh; }
    double getSampleRate() const noexcept { return sr; }

    static double energyToLufs (double e) noexcept { return e > 0 ? -0.691 + 10.0 * std::log10 (e) : -std::numeric_limits<double>::infinity(); }
    static double channelWeight (int ch, int numChannels) noexcept;

private:
    void endOfSubBlock();
    double integratedEnergyLufs() const;
    void computeLra (float& lra, float& lo, float& hi) const;

    double sr = 48000.0;
    int numCh = 2;
    Gate gate = Gate::program;
    bool loudnessFrozen = false;

    std::array<Biquad, kMaxChannels> pre {}, rlb {};
    std::array<double, kMaxChannels> weights {};
    std::array<double, kMaxChannels> subAcc {}; // 현재 100ms 서브블록 제곱합
    int hop = 4800, hopPos = 0;

    // 최근 30개 서브블록 에너지 (가중합, 샘플당 평균)
    std::array<double, 30> subRing {};
    int subCount = 0, subWrite = 0;

    LoudnessHistogram blockHist;  // 400ms 블록 (Integrated)
    LoudnessHistogram stHist;     // 3s 단기값 (LRA)

    double lastM = -INFINITY, lastS = -INFINITY, maxM = -INFINITY;
    double tpMax = 0.0;
    uint64_t totalSubBlocks = 0;
    std::vector<HistoryPoint> hist;

    // Levels
    std::array<TruePeakDetector, kMaxChannels> tp {};
    std::array<float, kMaxChannels> framePeak {};
    static constexpr int rmsSubMs = 5;
    int rmsSubLen = 240, rmsSubPos = 0, rmsNumSubs = 60;
    std::array<double, kMaxChannels> rmsAcc {};
    std::array<std::vector<double>, kMaxChannels> rmsRing;
    std::array<double, kMaxChannels> rmsRingSum {};
    int rmsRingPos = 0, rmsFilled = 0;
    double rmsIntegrationMs = 300.0;
};

} // namespace r9
