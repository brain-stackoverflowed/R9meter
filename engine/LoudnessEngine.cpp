#include "LoudnessEngine.h"
#include <algorithm>

namespace r9
{

static constexpr double kPi = 3.14159265358979323846;

// ============================================================ Histogram
void LoudnessHistogram::clear()
{
    std::fill (counts.begin(), counts.end(), 0u);
    std::fill (energies.begin(), energies.end(), 0.0);
    totalEnergyAll = 0;
    totalCountAll = 0;
}

int LoudnessHistogram::binFor (double l) const noexcept
{
    const int b = (int) std::floor ((l - minLU) / step);
    return std::clamp (b, 0, numBins - 1);
}

void LoudnessHistogram::add (double loudness, double energy)
{
    totalEnergyAll += energy;
    ++totalCountAll;
    if (! (loudness > minLU)) // 절대 게이트(-70) 이하 또는 -inf: 히스토그램에는 넣지 않음
        return;
    const int b = binFor (loudness);
    ++counts[(size_t) b];
    energies[(size_t) b] += energy;
}

void LoudnessHistogram::sumAbove (double threshold, double& energySum, uint64_t& count) const
{
    energySum = 0;
    count = 0;
    // threshold 이상인 bin부터 (bin 하단 기준, 오차 ≤ 0.01 LU)
    const int start = threshold <= minLU ? 0 : (int) std::ceil ((threshold - minLU) / step - 1e-9);
    for (int b = std::max (0, start); b < numBins; ++b)
    {
        energySum += energies[(size_t) b];
        count += counts[(size_t) b];
    }
}

double LoudnessHistogram::quantileAbove (double threshold, double q) const
{
    const int start = threshold <= minLU ? 0 : (int) std::ceil ((threshold - minLU) / step - 1e-9);
    uint64_t total = 0;
    for (int b = std::max (0, start); b < numBins; ++b)
        total += counts[(size_t) b];
    if (total == 0)
        return std::numeric_limits<double>::quiet_NaN();

    // nearest-rank
    const uint64_t rank = (uint64_t) std::max (1.0, std::ceil (q * (double) total));
    uint64_t acc = 0;
    for (int b = std::max (0, start); b < numBins; ++b)
    {
        acc += counts[(size_t) b];
        if (acc >= rank)
            return minLU + (b + 0.5) * step;
    }
    return maxLU;
}

// ============================================================ True peak
static double besselI0 (double x)
{
    double sum = 1.0, term = 1.0;
    for (int k = 1; k < 50; ++k)
    {
        term *= (x / (2.0 * k)) * (x / (2.0 * k));
        sum += term;
        if (term < 1e-12 * sum)
            break;
    }
    return sum;
}

void TruePeakDetector::prepare (double sampleRate)
{
    factor = sampleRate <= 50000.0 ? 4 : (sampleRate <= 100000.0 ? 2 : 1);
    coeffs.assign ((size_t) (factor * tapsPerPhase), 0.0f);

    // Kaiser 창 sinc 보간 필터. 원래 나이퀴스트의 95%에서 차단.
    const double beta = 8.0, fc = 0.95, half = tapsPerPhase / 2.0;
    for (int p = 0; p < factor; ++p)
    {
        const double tau = -half + (double) p / factor; // 목표 시점 (최신 샘플 기준, 샘플 단위)
        double sum = 0;
        std::vector<double> c ((size_t) tapsPerPhase);
        for (int k = 0; k < tapsPerPhase; ++k)
        {
            const double t = (double) k - (tapsPerPhase - 1); // h[k]의 시점
            const double x = t - tau;
            const double r = x / (half + 1.0);
            const double w = std::abs (r) < 1.0 ? besselI0 (beta * std::sqrt (1.0 - r * r)) / besselI0 (beta) : 0.0;
            const double s = std::abs (x) < 1e-12 ? 1.0 : std::sin (kPi * fc * x) / (kPi * fc * x);
            c[(size_t) k] = w * fc * s;
            sum += c[(size_t) k];
        }
        for (int k = 0; k < tapsPerPhase; ++k)
            coeffs[(size_t) (p * tapsPerPhase + k)] = (float) (c[(size_t) k] / sum);
    }
    reset();
}

void TruePeakDetector::reset()
{
    std::fill (hist.begin(), hist.end(), 0.0f);
    pos = 0;
}

// ============================================================ Engine
double LoudnessEngine::channelWeight (int ch, int n) noexcept
{
    // BS.1770: L R C = 1.0, 서라운드 = 1.41 (+1.5 dB), LFE = 0
    // 채널 순서는 SMPTE (L R C LFE Ls Rs [Lrs Rrs] [Ltf Rtf]) 가정
    if (n <= 2) return 1.0;
    if (n >= 6)
    {
        if (ch == 3) return 0.0;   // LFE
        if (ch >= 4 && ch < 8) return 1.41;
        return 1.0;
    }
    return 1.0;
}

void LoudnessEngine::prepare (double sampleRate, int numChannels)
{
    sr = sampleRate;
    numCh = std::clamp (numChannels, 1, kMaxChannels);

    // K-weighting 계수: 임의 샘플레이트에서 48k 기준 BS.1770 계수를 재현하는 해석식
    {
        const double f0 = 1681.974450955533, G = 3.999843853973347, Q = 0.7071752369554196;
        const double K = std::tan (kPi * f0 / sr);
        const double Vh = std::pow (10.0, G / 20.0);
        const double Vb = std::pow (Vh, 0.4996667741545416);
        const double a0 = 1.0 + K / Q + K * K;
        Biquad b;
        b.b0 = (Vh + Vb * K / Q + K * K) / a0;
        b.b1 = 2.0 * (K * K - Vh) / a0;
        b.b2 = (Vh - Vb * K / Q + K * K) / a0;
        b.a1 = 2.0 * (K * K - 1.0) / a0;
        b.a2 = (1.0 - K / Q + K * K) / a0;
        for (auto& f : pre) f = b;
    }
    {
        const double f0 = 38.13547087602444, Q = 0.5003270373238773;
        const double K = std::tan (kPi * f0 / sr);
        const double a0 = 1.0 + K / Q + K * K;
        Biquad b;
        b.b0 = 1.0; b.b1 = -2.0; b.b2 = 1.0;
        b.a1 = 2.0 * (K * K - 1.0) / a0;
        b.a2 = (1.0 - K / Q + K * K) / a0;
        for (auto& f : rlb) f = b;
    }

    for (int c = 0; c < kMaxChannels; ++c)
        weights[(size_t) c] = channelWeight (c, numCh);

    hop = (int) std::lround (sr * 0.1);

    for (auto& t : tp)
        t.prepare (sr);

    rmsSubLen = std::max (1, (int) std::lround (sr * rmsSubMs / 1000.0));
    setRmsIntegrationMs (rmsIntegrationMs);
    reset();
}

void LoudnessEngine::setRmsIntegrationMs (double ms)
{
    rmsIntegrationMs = std::clamp (ms, 10.0, 5000.0);
    rmsNumSubs = std::max (1, (int) std::lround (rmsIntegrationMs / rmsSubMs));
    for (auto& r : rmsRing)
        r.assign ((size_t) rmsNumSubs, 0.0);
    rmsRingSum.fill (0.0);
    rmsAcc.fill (0.0);
    rmsRingPos = rmsFilled = rmsSubPos = 0;
}

void LoudnessEngine::reset()
{
    for (auto& f : pre) f.reset();
    for (auto& f : rlb) f.reset();
    subAcc.fill (0.0);
    hopPos = 0;
    subRing.fill (0.0);
    subCount = subWrite = 0;
    blockHist.clear();
    stHist.clear();
    lastM = lastS = maxM = -INFINITY;
    tpMax = 0.0;
    totalSubBlocks = 0;
    hist.clear();
    hist.reserve (36000);
    for (auto& t : tp) t.reset();
    framePeak.fill (0.0f);
    setRmsIntegrationMs (rmsIntegrationMs);
}

void LoudnessEngine::process (const float* const* in, int nCh, int n)
{
    nCh = std::min (nCh, numCh);
    for (int i = 0; i < n; ++i)
    {
        for (int c = 0; c < nCh; ++c)
        {
            const float x = in[c][i];

            // True peak (Levels + Loudness 공용)
            const float p = tp[(size_t) c].process (x);
            framePeak[(size_t) c] = std::max (framePeak[(size_t) c], p);

            if (! loudnessFrozen)
            {
                // Loudness (K-weighting)
                const double y = rlb[(size_t) c].process (pre[(size_t) c].process ((double) x));
                subAcc[(size_t) c] += y * y;
                if (p > tpMax) tpMax = p;
            }

            rmsAcc[(size_t) c] += (double) x * x;
        }

        if (++rmsSubPos >= rmsSubLen)
        {
            for (int c = 0; c < nCh; ++c)
            {
                auto& ring = rmsRing[(size_t) c];
                rmsRingSum[(size_t) c] += rmsAcc[(size_t) c] - ring[(size_t) rmsRingPos];
                ring[(size_t) rmsRingPos] = rmsAcc[(size_t) c];
                rmsAcc[(size_t) c] = 0.0;
            }
            rmsRingPos = (rmsRingPos + 1) % rmsNumSubs;
            rmsFilled = std::min (rmsFilled + 1, rmsNumSubs);
            rmsSubPos = 0;
            // 부동소수 누적 오차 방지: 링 한 바퀴마다 합을 다시 계산
            if (rmsRingPos == 0)
                for (int c = 0; c < nCh; ++c)
                {
                    double s = 0;
                    for (double v : rmsRing[(size_t) c]) s += v;
                    rmsRingSum[(size_t) c] = s;
                }
        }

        if (! loudnessFrozen && ++hopPos >= hop)
        {
            endOfSubBlock();
            hopPos = 0;
        }
    }
}

void LoudnessEngine::endOfSubBlock()
{
    double e = 0;
    for (int c = 0; c < numCh; ++c)
    {
        e += weights[(size_t) c] * subAcc[(size_t) c] / hop;
        subAcc[(size_t) c] = 0.0;
    }
    subRing[(size_t) subWrite] = e;
    subWrite = (subWrite + 1) % (int) subRing.size();
    subCount = std::min (subCount + 1, (int) subRing.size());
    ++totalSubBlocks;

    auto meanOfLast = [this] (int k)
    {
        double s = 0;
        for (int j = 1; j <= k; ++j)
            s += subRing[(size_t) ((subWrite - j + (int) subRing.size()) % (int) subRing.size())];
        return s / k;
    };

    if (subCount >= 4)
    {
        const double eM = meanOfLast (4);
        lastM = energyToLufs (eM);
        maxM = std::max (maxM, lastM);
        blockHist.add (lastM, eM); // 400ms 블록, 75% 오버랩 (100ms 간격)
    }
    if (subCount >= 30)
    {
        const double eS = meanOfLast (30);
        lastS = energyToLufs (eS);
        stHist.add (lastS, eS);
    }

    auto toF = [] (double v) { return std::isfinite (v) ? (float) v : kInvalid; };
    hist.push_back ({ subCount >= 4 ? toF (lastM) : kInvalid,
                      subCount >= 30 ? toF (lastS) : kInvalid,
                      toF (integratedEnergyLufs()) });
}

double LoudnessEngine::integratedEnergyLufs() const
{
    if (gate == Gate::off)
    {
        // BS.1770-1: 게이트 없이 전체 평균
        if (blockHist.totalCountAll == 0) return -INFINITY;
        return energyToLufs (blockHist.totalEnergyAll / (double) blockHist.totalCountAll);
    }

    // Program (BS.1770-2/3/4). Dialogue 게이트는 3차에서 구현 예정 → 현재는 Program으로 계산
    double e; uint64_t n;
    blockHist.sumAbove (-70.0, e, n);
    if (n == 0) return -INFINITY;
    const double rel = energyToLufs (e / (double) n) - 10.0;
    blockHist.sumAbove (std::max (-70.0, rel), e, n);
    if (n == 0) return -INFINITY;
    return energyToLufs (e / (double) n);
}

void LoudnessEngine::computeLra (float& lra, float& lo, float& hi) const
{
    // EBU Tech 3342: 단기값, 절대 -70, 상대 -20 LU, 10~95 백분위
    lra = lo = hi = kInvalid;
    double e; uint64_t n;
    stHist.sumAbove (-70.0, e, n);
    if (n == 0) return;
    const double rel = energyToLufs (e / (double) n) - 20.0;
    const double thr = std::max (-70.0, rel);
    const double qlo = stHist.quantileAbove (thr, 0.10);
    const double qhi = stHist.quantileAbove (thr, 0.95);
    if (std::isnan (qlo) || std::isnan (qhi)) return;
    lo = (float) qlo;
    hi = (float) qhi;
    lra = (float) std::max (0.0, qhi - qlo);
}

LoudnessSnapshot LoudnessEngine::snapshot() const
{
    auto toF = [] (double v) { return std::isfinite (v) ? (float) v : kInvalid; };
    LoudnessSnapshot s;
    s.momentary = subCount >= 4 ? toF (lastM) : kInvalid;
    s.shortTerm = subCount >= 30 ? toF (lastS) : kInvalid;
    s.integrated = toF (integratedEnergyLufs());
    s.momentaryMax = toF (maxM);
    computeLra (s.lra, s.lraLow, s.lraHigh);
    s.truePeakMax = tpMax > 0 ? (float) (20.0 * std::log10 (tpMax)) : kInvalid;
    s.elapsedSeconds = (double) totalSubBlocks * hop / sr;
    return s;
}

float LoudnessEngine::takeChannelPeak (int ch) noexcept
{
    if (ch < 0 || ch >= kMaxChannels) return 0.0f;
    const float p = framePeak[(size_t) ch];
    framePeak[(size_t) ch] = 0.0f;
    return p;
}

float LoudnessEngine::channelRms (int ch) const noexcept
{
    if (ch < 0 || ch >= numCh || rmsFilled == 0) return 0.0f;
    const double denom = (double) rmsNumSubs * rmsSubLen; // 채워지기 전엔 0으로 채워진 창 기준
    return (float) std::sqrt (std::max (0.0, rmsRingSum[(size_t) ch]) / denom);
}

} // namespace r9
