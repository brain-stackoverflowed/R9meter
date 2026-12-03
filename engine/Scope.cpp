#include "Scope.h"
#include <algorithm>
#include <cmath>

namespace r9
{
static constexpr double kPi = 3.14159265358979323846;

XoverBiquad XoverBiquad::lowpass (double sr, double f)
{
    const double w = 2.0 * kPi * f / sr, c = std::cos (w), s = std::sin (w), alpha = s / (2.0 * 0.70710678118);
    const double a0 = 1.0 + alpha;
    XoverBiquad q;
    q.b0 = (1.0 - c) / 2.0 / a0; q.b1 = (1.0 - c) / a0; q.b2 = q.b0;
    q.a1 = -2.0 * c / a0; q.a2 = (1.0 - alpha) / a0;
    return q;
}

XoverBiquad XoverBiquad::highpass (double sr, double f)
{
    const double w = 2.0 * kPi * f / sr, c = std::cos (w), s = std::sin (w), alpha = s / (2.0 * 0.70710678118);
    const double a0 = 1.0 + alpha;
    XoverBiquad q;
    q.b0 = (1.0 + c) / 2.0 / a0; q.b1 = -(1.0 + c) / a0; q.b2 = q.b0;
    q.a1 = -2.0 * c / a0; q.a2 = (1.0 - alpha) / a0;
    return q;
}

void BandSplit::prepare (double sr, double f1, double f2)
{
    lp1a = lp1b = XoverBiquad::lowpass (sr, f1);
    hp1a = hp1b = XoverBiquad::highpass (sr, f1);
    lp2a = lp2b = XoverBiquad::lowpass (sr, f2);
    hp2a = hp2b = XoverBiquad::highpass (sr, f2);
}

void BandSplit::reset()
{
    for (auto* b : { &lp1a, &lp1b, &hp1a, &hp1b, &lp2a, &lp2b, &hp2a, &hp2b }) b->reset();
}

void ScopeAnalyzer::prepare (double sampleRate)
{
    sr = sampleRate > 0 ? sampleRate : 48000.0;
    splitL.prepare (sr);
    splitR.prepare (sr);
    vuCoef = 1.0 - std::exp (-1.0 / (0.045 * sr));      // 2단 × 45 ms → 300 ms에 99 %
    bandCoef = 1.0 - std::exp (-1.0 / (0.05 * sr));
    corrCoef = 1.0 - std::exp (-1.0 / (0.3 * sr));
    reset();
}

void ScopeAnalyzer::reset()
{
    splitL.reset(); splitR.reset();
    for (int i = 0; i < 4; ++i) { vuA[i] = vuB[i] = 0; peak[i] = 0; }
    for (int b = 0; b < 3; ++b) { bandMs[b] = 0; cLR[b] = cLL[b] = cRR[b] = 0; bandPts[b].clear(); }
    std::fill (ring.begin(), ring.end(), 0.0f);
    ringPos = 0;
    columns.clear();
    resetColumn();
}

void ScopeAnalyzer::resetColumn()
{
    for (int i = 0; i < 4; ++i) { colMin[i] = 1e9f; colMax[i] = -1e9f; }
    for (auto& b : colBand) b = 0;
    colCount = 0;
}

static inline int8_t q8 (float v) { return (int8_t) std::clamp ((int) std::lround (v * 127.0f), -127, 127); }

void ScopeAnalyzer::process (const float* L, const float* R, int n)
{
    const int ringMask = (int) ring.size() - 1;
    for (int i = 0; i < n; ++i)
    {
        const float l = L[i], r = R[i];
        const float ch[4] = { l, r, 0.5f * (l + r), 0.5f * (l - r) };
        for (int c = 0; c < 4; ++c)
        {
            const double a = std::fabs (ch[c]);
            vuA[c] += (a - vuA[c]) * vuCoef;
            vuB[c] += (vuA[c] - vuB[c]) * vuCoef;
            peak[c] = std::max (peak[c], (float) a);
            colMin[c] = std::min (colMin[c], ch[c]);
            colMax[c] = std::max (colMax[c], ch[c]);
        }

        float bl[3], br[3];
        splitL.process (l, bl[0], bl[1], bl[2]);
        splitR.process (r, br[0], br[1], br[2]);
        for (int b = 0; b < 3; ++b)
        {
            const double m = 0.5 * (bl[b] + br[b]);
            bandMs[b] += (m * m - bandMs[b]) * bandCoef;
            colBand[b] += m * m;
            cLR[b] += ((double) bl[b] * br[b] - cLR[b]) * corrCoef;
            cLL[b] += ((double) bl[b] * bl[b] - cLL[b]) * corrCoef;
            cRR[b] += ((double) br[b] * br[b] - cRR[b]) * corrCoef;
        }
        if (++ptCounter >= 16)
        {
            ptCounter = 0;
            for (int b = 0; b < 3; ++b)
                if (bandPts[b].size() < 4096) { bandPts[b].push_back (bl[b]); bandPts[b].push_back (br[b]); }
        }

        ring[(size_t) ringPos] = ch[2];
        ringPos = (ringPos + 1) & ringMask;

        if (++colCount >= columnHop)
        {
            WaveColumn col;
            for (int c = 0; c < 4; ++c) { col.mm[c * 2] = q8 (colMin[c]); col.mm[c * 2 + 1] = q8 (colMax[c]); }
            for (int b = 0; b < 3; ++b)
            {
                const double rms = std::sqrt (colBand[b] / columnHop);
                const double db = rms > 1e-9 ? 20.0 * std::log10 (rms) : -120.0;
                col.band[b] = (uint8_t) std::clamp ((int) std::lround ((db + 96.0) * 255.0 / 96.0), 0, 255);
            }
            if (columns.size() < 4000) columns.push_back (col);
            resetColumn();
        }
    }
}

float ScopeAnalyzer::bandRms (int b) const noexcept { return (float) std::sqrt (std::max (0.0, bandMs[b])); }

float ScopeAnalyzer::bandCorrelation (int b) const noexcept
{
    const double d = std::sqrt (cLL[b] * cRR[b]);
    return d > 1e-12 ? (float) std::clamp (cLR[b] / d, -1.0, 1.0) : 0.0f;
}

void ScopeAnalyzer::takeColumns (std::vector<WaveColumn>& out)
{
    out.swap (columns);
    columns.clear();
}

void ScopeAnalyzer::takeBandPoints (std::vector<float> (&out)[3], int maxPerBand)
{
    for (int b = 0; b < 3; ++b)
    {
        out[b].clear();
        const int n = (int) bandPts[b].size() / 2;
        const int step = std::max (1, (n + maxPerBand - 1) / std::max (1, maxPerBand));
        for (int i = 0; i < n; i += step) { out[b].push_back (bandPts[b][(size_t) i * 2]); out[b].push_back (bandPts[b][(size_t) i * 2 + 1]); }
        bandPts[b].clear();
    }
}

int ScopeAnalyzer::scope (std::vector<float>& out, bool followPitch)
{
    // 최근 8192 샘플 → 4개 평균으로 줄여 2048개 (오래된 것부터)
    constexpr int D = 2048;
    dec.resize (D);
    const int ringMask = (int) ring.size() - 1;
    int idx = (ringPos - D * scopeDecim) & ringMask;
    for (int i = 0; i < D; ++i)
    {
        float s = 0;
        for (int k = 0; k < scopeDecim; ++k) { s += ring[(size_t) idx]; idx = (idx + 1) & ringMask; }
        dec[(size_t) i] = s / scopeDecim;
    }

    int period = 0;      // 줄인 샘플 단위
    int start = D - scopePoints;
    if (followPitch)
    {
        // 자기상관: 최근 512개와 lag 3..600 (약 20 Hz ~ 4 kHz)
        constexpr int W = 512, maxLag = 600, minLag = 3;
        double e0 = 0;
        for (int i = D - W; i < D; ++i) e0 += (double) dec[(size_t) i] * dec[(size_t) i];
        if (e0 > 1e-7)
        {
            bool wentNegative = false;
            double best = 0.5;
            for (int lag = minLag; lag <= maxLag; ++lag)
            {
                double acc = 0, el = 0;
                for (int i = D - W; i < D; ++i)
                {
                    const double a = dec[(size_t) i], b = dec[(size_t) (i - lag)];
                    acc += a * b; el += b * b;
                }
                const double rr = acc / std::sqrt (e0 * el + 1e-20);
                if (rr < 0) wentNegative = true;
                if (wentNegative && rr > best) { best = rr; period = lag; }
                if (period > 0 && rr < best - 0.2) break; // 첫 봉우리를 지나면 그만
            }
        }
        // 상승 영점: 마지막 창 시작점에서 뒤로 찾기 (주기 안에서)
        const int searchBack = period > 0 ? period + 2 : 512;
        for (int i = start; i > std::max (1, start - searchBack); --i)
            if (dec[(size_t) i - 1] < 0.0f && dec[(size_t) i] >= 0.0f) { start = i; break; }
    }
    out.assign (dec.begin() + start, dec.begin() + start + scopePoints);
    return period * scopeDecim;
}
} // namespace r9
