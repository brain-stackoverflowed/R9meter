// 플러그인의 MeterService를 DAW 없이 돌리는 테스트: -23 dBFS 1kHz 사인을 실시간 속도로 넣음
#include <juce_core/juce_core.h>
#include "../../plugin/Source/MeterService.h"
int main (int argc, char** argv)
{
    const int seconds = argc > 1 ? atoi (argv[1]) : 6;
    AudioFifo fifo;
    MeterService svc (fifo);
    svc.prepare (48000.0, 2);
    svc.setTarget ("127.0.0.1", 7777);
    juce::AudioBuffer<float> buf (2, 480);
    double ph = 0; const double amp = std::pow (10.0, -23.0 / 20.0);
    for (int blk = 0; blk < seconds * 100; ++blk)
    {
        for (int i = 0; i < 480; ++i) { float v = (float) (amp * std::sin (ph)); ph += 2 * juce::MathConstants<double>::pi * 1000.0 / 48000.0; buf.setSample (0, i, v); buf.setSample (1, i, v); }
        fifo.push (buf, 2);
        juce::Thread::sleep (10);
    }
    // 두 번째 인자: 오디오를 끊고 몇 초 더 돌릴지 (재생 정지 시 미터가 내려가는지 확인용)
    if (argc > 2) juce::Thread::sleep (atoi (argv[2]) * 1000);
    auto s = svc.getSnapshot();
    printf ("harness: I=%.2f S=%.2f M=%.2f TP=%.2f  settings.preset=%d target=%.1f paused=%d\n", s.integrated, s.shortTerm, s.momentary, s.truePeakMax, svc.getSettings().presetIndex, svc.getSettings().loudnessTarget, (int) svc.isPaused());
    return 0;
}
