#pragma once
// Spectrum / Spectrogram / Sound Field 분석 (플랫폼 독립 C++17)
#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <cstdint>
#include <vector>

namespace r9
{

// ------------------------------------------------------------------ FFT
// 반복형 radix-2 복소 FFT (크기 2^n). 실수 입력은 0 허수부로 넣어 사용.
class SimpleFFT
{
public:
    void prepare (int size);
    void forward (std::vector<std::complex<float>>& data) const;
    int size() const noexcept { return n; }

private:
    int n = 0;
    std::vector<int> rev;
    std::vector<std::complex<float>> twiddle;
};

enum class WindowType : int { hann = 0, hamming, blackman, blackmanHarris, flatTop, rectangular };
enum class SpectrumType : int { linear = 0, thirdOctave, octave, criticalBands };

// ------------------------------------------------------------------ Spectrum
// 모노(채널 평균) 입력. 창 크기 / 창 종류 / 오버랩 / 평균 시간 설정.
// 출력 dB 기준: 풀스케일 사인 = 0 dB (Linear은 피크, 밴드는 밴드 에너지).
class SpectrumAnalyzer
{
public:
    void prepare (double sampleRate);
    void configure (int fftSize, WindowType w, double overlap, double averageMs);
    void reset();

    void process (const float* mono, int n);

    // 새 FFT 프레임이 있었으면 true (호출 시 플래그 리셋)
    bool takeNewFrame() noexcept { const bool f = newFrame; newFrame = false; return f; }

    // Linear: fMin~fMax 로그 간격 numPoints개 (점 구간 안 최대 피크)
    void linearSpectrum (int numPoints, float fMin, float fMax, std::vector<float>& outDb, bool averaged = true) const;
    // 밴드: 중심 주파수와 dB
    void bandSpectrum (SpectrumType t, std::vector<float>& centers, std::vector<float>& outDb) const;

    double getSampleRate() const noexcept { return sr; }
    int getFftSize() const noexcept { return fftSize; }

    static void bandEdges (SpectrumType t, double nyquist, std::vector<float>& centers, std::vector<std::pair<float, float>>& edges);

private:
    void runFft();

    double sr = 48000.0;
    int fftSize = 8192;
    WindowType windowType = WindowType::hann;
    double overlap = 0.75, averageMs = 300.0;
    int hop = 2048;

    SimpleFFT fft;
    std::vector<float> window, ring;
    int ringPos = 0, sinceHop = 0, filled = 0;
    std::vector<std::complex<float>> buf;
    std::vector<float> power;      // 최신 프레임 (단측, 사인 피크 = 1.0 이 0 dB)
    std::vector<float> avgPower;   // 평균
    double coherentGain = 0.5, enbwBins = 1.5;
    bool newFrame = false, firstFrame = true;
    double avgCount = 0;
};

// ------------------------------------------------------------------ Sound Field
// 스테레오 상관도 / 밸런스 / 벡터스코프 점 / Polar Level
class SoundFieldAnalyzer
{
public:
    enum class Detection : int { peak = 0, rms, envelope };
    static constexpr int polarBins = 64;

    void prepare (double sampleRate);
    void setDetection (Detection d) noexcept { detection = d; }
    void reset();

    void process (const float* left, const float* right, int n);

    float correlation() const noexcept;   // -1..+1
    float balance() const noexcept;       // -1(L)..+1(R)

    // 마지막 호출 이후 벡터스코프 점 (L,R) — 최대 maxPoints로 균등 솎아냄
    void takePoints (std::vector<float>& lr, int maxPoints);
    const std::array<float, polarBins>& polarLevels() const noexcept { return polar; } // 선형 0..

private:
    double sr = 48000.0;
    double lr = 0, ll = 0, rr = 0, corrCoef = 0;
    double balL = 0, balR = 0;
    std::vector<float> pts;
    std::array<float, polarBins> polar {};
    std::array<double, polarBins> polarEnergy {};
    double peakRelease = 0, rmsCoef = 0, envAttack = 0, envRelease = 0;
    Detection detection = Detection::peak;
};

} // namespace r9
