#pragma once
#include <juce_audio_basics/juce_audio_basics.h>
#include "../../engine/LoudnessEngine.h"

// 오디오 스레드 → 분석 스레드로 원본 샘플을 넘기는 락프리 FIFO (SPSC, 인터리브).
// 분석은 전부 분석 스레드에서 하므로 오디오 스레드 부담은 복사뿐입니다.
class AudioFifo
{
public:
    static constexpr int capacityFrames = 1 << 18; // 48kHz에서 약 5.4초

    // 오디오 스레드. 공간이 모자라면 들어가는 만큼만 넣고 넘친 프레임 수를 기록
    void push (const juce::AudioBuffer<float>& buf, int numChannels) noexcept
    {
        const int n = buf.getNumSamples();
        const int chs = juce::jlimit (1, r9::kMaxChannels, juce::jmin (numChannels, buf.getNumChannels()));
        channels.store (chs, std::memory_order_relaxed);

        int s1, n1, s2, n2;
        fifo.prepareToWrite (n, s1, n1, s2, n2);
        auto write = [&] (int dstFrame, int count, int srcOffset)
        {
            for (int c = 0; c < chs; ++c)
            {
                const float* src = buf.getReadPointer (c) + srcOffset;
                float* dst = data.data() + (size_t) dstFrame * r9::kMaxChannels + (size_t) c;
                for (int i = 0; i < count; ++i)
                    dst[(size_t) i * r9::kMaxChannels] = src[i];
            }
        };
        write (s1, n1, 0);
        write (s2, n2, n1);
        fifo.finishedWrite (n1 + n2);
        if (n1 + n2 < n)
            overflowFrames.fetch_add (n - n1 - n2, std::memory_order_relaxed);
    }

    // 분석 스레드. 최대 maxFrames를 planar 버퍼로 꺼냄
    int pop (std::vector<std::vector<float>>& planar, int maxFrames) noexcept
    {
        const int chs = channels.load (std::memory_order_relaxed);
        int s1, n1, s2, n2;
        fifo.prepareToRead (juce::jmin (maxFrames, fifo.getNumReady()), s1, n1, s2, n2);
        for (int c = 0; c < chs; ++c)
        {
            auto& out = planar[(size_t) c];
            for (int i = 0; i < n1; ++i) out[(size_t) i] = data[(size_t) (s1 + i) * r9::kMaxChannels + (size_t) c];
            for (int i = 0; i < n2; ++i) out[(size_t) (n1 + i)] = data[(size_t) (s2 + i) * r9::kMaxChannels + (size_t) c];
        }
        fifo.finishedRead (n1 + n2);
        return n1 + n2;
    }

    void discardAll() noexcept { fifo.finishedRead (fifo.getNumReady()); }
    int getNumChannels() const noexcept { return channels.load (std::memory_order_relaxed); }

    std::atomic<int> overflowFrames { 0 };

private:
    juce::AbstractFifo fifo { capacityFrames };
    std::vector<float> data = std::vector<float> ((size_t) capacityFrames * r9::kMaxChannels, 0.0f);
    std::atomic<int> channels { 2 };
};
