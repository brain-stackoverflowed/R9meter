#pragma once
// 대사 명료도 추정 (Insight 2의 Intelligibility 미터에 해당하는 공개 방식 근사)
//
//  SII (ANSI S3.5-1997, 1/3 옥타브 18밴드 160 Hz~8 kHz, 평균 음성 밴드 중요도)
//   S = 대사(Relay) 밴드 파워
//   N = (전체 믹스 − 대사) 밴드 파워 + 청취 환경 소음
//   밴드 가청도 A = (SNR + 15) / 30 (0..1),  SII = Σ 중요도 × A
//  청취 환경 소음: 프로그램 전체 파워 대비 Low −30 dB / Medium −20 dB / High −10 dB, 고역으로 갈수록 낮아지는 기울기
//  phon: 1/3 옥타브 레벨에 A-가중을 적용한 근사 라우드니스 레벨 (0 dBFS = 100 dB SPL 가정)
//
//  Insight의 실제 알고리즘과 환경 소음 곡선은 공개되지 않아 수치는 같지 않습니다.
#include "Analyzers.h"

namespace r9
{

class IntelligibilityAnalyzer
{
public:
    struct Result
    {
        bool valid = false;        // 대사 신호가 있을 때만
        float sii = 0.0f;          // 0..1
        float sourcePhon = 0.0f;   // 대사
        float outputPhon = 0.0f;   // 전체 출력
        float differencePhon = 0.0f; // 출력 − 대사
    };

    void prepare (double sampleRate);
    void reset();
    // 같은 길이로 맞춰 넣기 (대사 모노, 전체 믹스 모노)
    void process (const float* dialogue, const float* mix, int n);
    // 두 흐름을 따로 넣기 (Relay에서 오는 대사와 메인 믹스의 블록 크기가 다를 때)
    void processSpeech (const float* dialogue, int n) { speech.process (dialogue, n); }
    void processMix (const float* m, int n) { mix.process (m, n); }
    Result compute (int environment) const; // 0 Low, 1 Medium, 2 High

    static float bandsToPhon (const std::vector<float>& centers, const std::vector<float>& bandDb, float calibrationDb = 100.0f);
    static float siiFromBands (const float* speechPow, const float* mixPow, int environment);

    static constexpr int numSiiBands = 18;

private:
    SpectrumAnalyzer speech, mix;
};

} // namespace r9
