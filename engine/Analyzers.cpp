#include "Analyzers.h"

namespace r9
{

static constexpr double kPi2 = 3.14159265358979323846;

// ============================================================ FFT
void SimpleFFT::prepare (int size)
{
    n = size;
    int bits = 0;
    while ((1 << bits) < n) ++bits;
    rev.assign ((size_t) n, 0);
    for (int i = 0; i < n; ++i)
    {
        int r = 0;
        for (int b = 0; b < bits; ++b)
            if (i & (1 << b)) r |= 1 << (bits - 1 - b);
        rev[(size_t) i] = r;
    }
    twiddle.resize ((size_t) (n / 2));
    for (int i = 0; i < n / 2; ++i)
        twiddle[(size_t) i] = std::polar (1.0f, (float) (-2.0 * kPi2 * i / n));
}

void SimpleFFT::forward (std::vector<std::complex<float>>& a) const
{
    for (int i = 0; i < n; ++i)
        if (i < rev[(size_t) i]) std::swap (a[(size_t) i], a[(size_t) rev[(size_t) i]]);
    for (int len = 2; len <= n; len <<= 1)
    {
        const int half = len / 2, step = n / len;
        for (int i = 0; i < n; i += len)
            for (int j = 0; j < half; ++j)
            {
                const auto w = twiddle[(size_t) (j * step)];
                const auto u = a[(size_t) (i + j)];
                const auto v = a[(size_t) (i + j + half)] * w;
                a[(size_t) (i + j)] = u + v;
                a[(size_t) (i + j + half)] = u - v;
            }
    }
}

// ============================================================ Spectrum
void SpectrumAnalyzer::prepare (double sampleRate)
{
    sr = sampleRate;
    configure (fftSize, windowType, overlap, averageMs);
}

void SpectrumAnalyzer::configure (int size, WindowType w, double ov, double avgMs)
{
    int s = 1024;
    while (s < size && s < 32768) s <<= 1;
    fftSize = s;
    windowType = w;
    overlap = std::clamp (ov, 0.0, 0.9375);
    averageMs = avgMs;
    hop = std::max (64, (int) std::lround (fftSize * (1.0 - overlap)));

    fft.prepare (fftSize);
    window.assign ((size_t) fftSize, 1.0f);
    const double N = fftSize;
    for (int i = 0; i < fftSize; ++i)
    {
        const double x = 2.0 * kPi2 * i / (N - 1);
        double v = 1.0;
        switch (windowType)
        {
            case WindowType::hann:           v = 0.5 - 0.5 * std::cos (x); break;
            case WindowType::hamming:        v = 0.54 - 0.46 * std::cos (x); break;
            case WindowType::blackman:       v = 0.42 - 0.5 * std::cos (x) + 0.08 * std::cos (2 * x); break;
            case WindowType::bartlett:       v = 1.0 - std::abs (2.0 * i / (N - 1) - 1.0); break;
            case WindowType::kaiser:
            {
                auto i0 = [] (double xx) { double acc = 1, t = 1; for (int k = 1; k < 40; ++k) { t *= (xx / (2 * k)) * (xx / (2 * k)); acc += t; } return acc; };
                const double r = 2.0 * i / (N - 1) - 1.0, beta = 8.0;
                v = i0 (beta * std::sqrt (std::max (0.0, 1.0 - r * r))) / i0 (beta);
                break;
            }
        }
        window[(size_t) i] = (float) v;
    }
    double sum = 0, sum2 = 0;
    for (float v : window) { sum += v; sum2 += (double) v * v; }
    coherentGain = sum / N;
    enbwBins = N * sum2 / (sum * sum);

    ring.assign ((size_t) fftSize, 0.0f);
    buf.assign ((size_t) fftSize, {});
    power.assign ((size_t) (fftSize / 2 + 1), 0.0f);
    avgPower.assign ((size_t) (fftSize / 2 + 1), 0.0f);
    reset();
}

void SpectrumAnalyzer::reset()
{
    std::fill (ring.begin(), ring.end(), 0.0f);
    std::fill (power.begin(), power.end(), 0.0f);
    std::fill (avgPower.begin(), avgPower.end(), 0.0f);
    ringPos = sinceHop = filled = 0;
    firstFrame = true;
    newFrame = false;
}

void SpectrumAnalyzer::process (const float* x, int n)
{
    for (int i = 0; i < n; ++i)
    {
        ring[(size_t) ringPos] = x[i];
        ringPos = (ringPos + 1) % fftSize;
        filled = std::min (filled + 1, fftSize);
        if (++sinceHop >= hop)
        {
            sinceHop = 0;
            runFft();
        }
    }
}

void SpectrumAnalyzer::runFft()
{
    for (int i = 0; i < fftSize; ++i)
        buf[(size_t) i] = { ring[(size_t) ((ringPos + i) % fftSize)] * window[(size_t) i], 0.0f };
    fft.forward (buf);

    // 사인 진폭 A의 피크 bin |X| = A·Σw/2 → P = |X|²·4/(Σw)² = A²  (풀스케일 = 0 dB)
    const double sumW = coherentGain * fftSize;
    const float scale = (float) (4.0 / (sumW * sumW));
    const int half = fftSize / 2;
    for (int k = 0; k <= half; ++k)
        power[(size_t) k] = std::norm (buf[(size_t) k]) * scale * (k == 0 || k == half ? 0.25f : 1.0f);

    if (std::abs (averageMs) < 1e-9 || firstFrame)
    {
        avgPower = power;
        avgCount = 1.0;
    }
    else if (averageMs < 0.0) // 무한 평균 (누적 평균)
    {
        avgCount += 1.0;
        for (size_t k = 0; k < power.size(); ++k)
            avgPower[k] += (float) ((power[k] - avgPower[k]) / avgCount);
    }
    else
    {
        const float a = (float) std::exp (-(hop / sr) / (averageMs / 1000.0));
        for (size_t k = 0; k < power.size(); ++k)
            avgPower[k] = a * avgPower[k] + (1.0f - a) * power[k];
    }
    firstFrame = false;
    newFrame = true;
}

static float toDb (double p) { return p > 1e-15 ? (float) (10.0 * std::log10 (p)) : -150.0f; }

void SpectrumAnalyzer::linearSpectrum (int numPoints, float fMin, float fMax, std::vector<float>& out, bool averaged) const
{
    const auto& P = averaged ? avgPower : power;
    out.assign ((size_t) numPoints, -150.0f);
    const double binHz = sr / fftSize;
    const int maxK = fftSize / 2;
    fMax = (float) std::min ((double) fMax, sr * 0.5);
    const double ratio = std::pow ((double) fMax / fMin, 1.0 / std::max (1, numPoints - 1));
    const double halfStep = std::sqrt (ratio);
    for (int j = 0; j < numPoints; ++j)
    {
        const double f = fMin * std::pow (ratio, j);
        const int k0 = std::max (1, (int) std::ceil (f / halfStep / binHz));
        const int k1 = std::min (maxK, (int) std::floor (f * halfStep / binHz));
        double p = 0;
        if (k1 >= k0)
            for (int k = k0; k <= k1; ++k) p = std::max (p, (double) P[(size_t) k]);
        else // bin보다 좁은 구간: 이웃 bin 사이 보간
        {
            const double kf = f / binHz;
            const int a = std::clamp ((int) kf, 1, maxK - 1);
            const double t = std::clamp (kf - a, 0.0, 1.0);
            p = P[(size_t) a] * (1 - t) + P[(size_t) (a + 1)] * t;
        }
        out[(size_t) j] = toDb (p);
    }
}

void SpectrumAnalyzer::bandEdges (SpectrumType t, double nyquist, std::vector<float>& centers, std::vector<std::pair<float, float>>& edges)
{
    centers.clear();
    edges.clear();
    if (t == SpectrumType::thirdOctave || t == SpectrumType::octave)
    {
        const bool third = t == SpectrumType::thirdOctave;
        const int k0 = third ? -17 : -5, k1 = third ? 13 : 4;
        const double half = third ? std::pow (2.0, 1.0 / 6.0) : std::sqrt (2.0);
        for (int k = k0; k <= k1; ++k)
        {
            const double c = 1000.0 * std::pow (2.0, third ? k / 3.0 : (double) k);
            if (c * half > nyquist) break;
            centers.push_back ((float) c);
            edges.push_back ({ (float) (c / half), (float) (c * half) });
        }
    }
    else if (t == SpectrumType::criticalBands)
    {
        // Zwicker 임계대역 (Bark) 경계
        static const float e[] = { 20, 100, 200, 300, 400, 510, 630, 770, 920, 1080, 1270, 1480, 1720, 2000,
                                   2320, 2700, 3150, 3700, 4400, 5300, 6400, 7700, 9500, 12000, 15500 };
        for (size_t i = 0; i + 1 < std::size (e); ++i)
        {
            if (e[i + 1] > nyquist) break;
            centers.push_back (std::sqrt (e[i] * e[i + 1]));
            edges.push_back ({ e[i], e[i + 1] });
        }
    }
}

void SpectrumAnalyzer::bandSpectrum (SpectrumType t, std::vector<float>& centers, std::vector<float>& out) const
{
    std::vector<std::pair<float, float>> edges;
    bandEdges (t, sr * 0.5, centers, edges);
    out.assign (centers.size(), -150.0f);
    const double binHz = sr / fftSize;
    const int maxK = fftSize / 2;
    for (size_t b = 0; b < edges.size(); ++b)
    {
        const int k0 = std::max (1, (int) std::ceil (edges[b].first / binHz));
        const int k1 = std::min (maxK, (int) std::ceil (edges[b].second / binHz) - 1);
        double p = 0;
        if (k1 >= k0)
        {
            for (int k = k0; k <= k1; ++k) p += avgPower[(size_t) k];
            p /= enbwBins; // 밴드 에너지 (사인 = A²)
        }
        else
            p = avgPower[(size_t) std::clamp ((int) std::lround (centers[b] / binHz), 1, maxK)];
        out[b] = toDb (p);
    }
}

// ============================================================ Sound Field
void SoundFieldAnalyzer::prepare (double sampleRate)
{
    sr = sampleRate;
    corrCoef = std::exp (-1.0 / (0.3 * sr));      // 상관도/밸런스 300 ms
    peakRelease = std::exp (-1.0 / (1.5 * sr));    // Polar Level 줄어드는 속도
    rmsCoef = std::exp (-1.0 / (0.3 * sr));
    envAttack = 1.0 - std::exp (-1.0 / (0.01 * sr));
    envRelease = 1.0 - std::exp (-1.0 / (0.5 * sr));
    reset();
}

void SoundFieldAnalyzer::reset()
{
    lr = ll = rr = 0;
    balL = balR = 0;
    pts.clear();
    polar.fill (0.0f);
    polarEnergy.fill (0.0);
}

void SoundFieldAnalyzer::process (const float* L, const float* R, int n)
{
    if (n <= 0) return;
    const double a = corrCoef, b = 1.0 - corrCoef;
    std::array<float, polarBins> blockPeak {};
    std::array<double, polarBins> blockEnergy {};

    for (int i = 0; i < n; ++i)
    {
        const double l = L[i], r = R[i];
        lr = a * lr + b * l * r;
        ll = a * ll + b * l * l;
        rr = a * rr + b * r * r;
        pts.push_back ((float) l);
        pts.push_back ((float) r);

        // 폴라 좌표: 오른쪽 = +x, 모노(위상 일치) = 위쪽. 아래 반은 위로 접음.
        double x = (r - l) * 0.70710678, y = (l + r) * 0.70710678;
        if (y < 0) { x = -x; y = -y; }
        const double mag = std::sqrt (x * x + y * y);
        if (mag < 1e-6) continue;
        const double th = std::atan2 (y, x); // 0(오른쪽) .. π(왼쪽)
        const int bin = std::clamp ((int) (th / kPi2 * polarBins), 0, polarBins - 1);
        blockPeak[(size_t) bin] = std::max (blockPeak[(size_t) bin], (float) mag);
        blockEnergy[(size_t) bin] += mag * mag;
    }
    if (pts.size() > 2 * 48000) // 아무도 안 가져가면 1초 분량만 유지
        pts.erase (pts.begin(), pts.end() - 2 * 48000);

    const double decayPeak = std::pow (peakRelease, n);
    const double decayRms = std::pow (rmsCoef, n);
    const double atk = 1.0 - std::pow (1.0 - envAttack, n), rel = 1.0 - std::pow (1.0 - envRelease, n);
    for (int k = 0; k < polarBins; ++k)
    {
        auto& p = polar[(size_t) k];
        switch (detection)
        {
            case Detection::peak:
                p = std::max ((float) (p * decayPeak), blockPeak[(size_t) k]);
                break;
            case Detection::rms:
                polarEnergy[(size_t) k] = polarEnergy[(size_t) k] * decayRms + (1.0 - decayRms) * blockEnergy[(size_t) k] / n * polarBins;
                p = (float) std::sqrt (polarEnergy[(size_t) k]);
                break;
            case Detection::envelope:
            {
                const float target = blockPeak[(size_t) k];
                p += (float) ((target - p) * (target > p ? atk : rel));
                break;
            }
        }
    }
}

float SoundFieldAnalyzer::correlation() const noexcept
{
    const double d = std::sqrt (ll * rr);
    return d > 1e-12 ? (float) std::clamp (lr / d, -1.0, 1.0) : 0.0f;
}

float SoundFieldAnalyzer::balance() const noexcept
{
    const double s = ll + rr;
    return s > 1e-12 ? (float) ((rr - ll) / s) : 0.0f;
}

void SoundFieldAnalyzer::takePoints (std::vector<float>& out, int maxPoints)
{
    out.clear();
    const size_t n = pts.size() / 2;
    if (n == 0) return;
    const double step = std::max (1.0, (double) n / maxPoints);
    for (double i = 0; i < (double) n && (int) out.size() < maxPoints * 2; i += step)
    {
        const size_t k = (size_t) i;
        out.push_back (pts[2 * k]);
        out.push_back (pts[2 * k + 1]);
    }
    pts.clear();
}

} // namespace r9
