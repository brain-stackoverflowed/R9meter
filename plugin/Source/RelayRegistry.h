#pragma once
#include <juce_audio_basics/juce_audio_basics.h>

// Relay 모드 인스턴스 → 메인 인스턴스로 대사 오디오(모노)를 넘기는 프로세스 내 공유 레지스트리.
// 같은 플러그인 DLL이 한 번만 로드되므로 정적 객체로 공유됩니다.
// (DAW가 플러그인마다 별도 프로세스를 띄우는 샌드박스 모드에서는 동작하지 않음)
class RelayRegistry
{
public:
    static constexpr int maxSlots = 8;
    static constexpr int fifoSize = 1 << 16; // 48k에서 약 1.4초

    static RelayRegistry& get()
    {
        static RelayRegistry instance;
        return instance;
    }

    int acquire (const juce::String& name)
    {
        const juce::ScopedLock sl (lock);
        for (int i = 0; i < maxSlots; ++i)
            if (! slots[(size_t) i].used)
            {
                auto& s = slots[(size_t) i];
                s.used = true;
                s.name = name;
                s.consumer = 0;
                s.fifo.reset();
                ++version;
                return i;
            }
        return -1;
    }

    void release (int slot)
    {
        if (slot < 0 || slot >= maxSlots) return;
        const juce::ScopedLock sl (lock);
        slots[(size_t) slot].used = false;
        ++version;
    }

    void setName (int slot, const juce::String& name)
    {
        if (slot < 0 || slot >= maxSlots) return;
        const juce::ScopedLock sl (lock);
        if (slots[(size_t) slot].name != name) { slots[(size_t) slot].name = name; ++version; }
    }

    // Relay 인스턴스의 오디오 스레드 (단일 생산자). 가득 차면 버림 — 블록되지 않음
    void push (int slot, const juce::AudioBuffer<float>& buf, int numChannels) noexcept
    {
        if (slot < 0 || slot >= maxSlots) return;
        auto& s = slots[(size_t) slot];
        const int n = buf.getNumSamples();
        const int chs = juce::jlimit (1, 2, juce::jmin (numChannels, buf.getNumChannels()));
        int s1, n1, s2, n2;
        s.fifo.prepareToWrite (n, s1, n1, s2, n2);
        auto write = [&] (int dst, int count, int off)
        {
            for (int i = 0; i < count; ++i)
            {
                float m = 0;
                for (int c = 0; c < chs; ++c) m += buf.getSample (c, off + i);
                s.data[(size_t) (dst + i)] = m / (float) chs;
            }
        };
        write (s1, n1, 0);
        write (s2, n2, n1);
        s.fifo.finishedWrite (n1 + n2);
    }

    // 메인 인스턴스의 분석 스레드 (단일 소비자: consumerId가 먼저 차지한 인스턴스만)
    int pop (int slot, juce::uint32 consumerId, float* dst, int maxN) noexcept
    {
        if (slot < 0 || slot >= maxSlots) return 0;
        auto& s = slots[(size_t) slot];
        if (! s.used) return 0;
        juce::uint32 expected = 0;
        if (s.consumer.load() != consumerId && ! s.consumer.compare_exchange_strong (expected, consumerId))
            return 0;
        int s1, n1, s2, n2;
        s.fifo.prepareToRead (juce::jmin (maxN, s.fifo.getNumReady()), s1, n1, s2, n2);
        for (int i = 0; i < n1; ++i) dst[i] = s.data[(size_t) (s1 + i)];
        for (int i = 0; i < n2; ++i) dst[n1 + i] = s.data[(size_t) (s2 + i)];
        s.fifo.finishedRead (n1 + n2);
        return n1 + n2;
    }

    void releaseConsumer (int slot, juce::uint32 consumerId) noexcept
    {
        if (slot < 0 || slot >= maxSlots) return;
        juce::uint32 expected = consumerId;
        slots[(size_t) slot].consumer.compare_exchange_strong (expected, 0);
    }

    // 목록: [{slot, name}]
    juce::var list() const
    {
        const juce::ScopedLock sl (lock);
        juce::Array<juce::var> arr;
        for (int i = 0; i < maxSlots; ++i)
            if (slots[(size_t) i].used)
            {
                auto* o = new juce::DynamicObject();
                o->setProperty ("slot", i);
                o->setProperty ("name", slots[(size_t) i].name);
                arr.add (juce::var (o));
            }
        return arr;
    }

    int getVersion() const noexcept { return version.load(); }

private:
    struct Slot
    {
        bool used = false;
        juce::String name;
        std::atomic<juce::uint32> consumer { 0 };
        juce::AbstractFifo fifo { fifoSize };
        std::vector<float> data = std::vector<float> ((size_t) fifoSize, 0.0f);
    };
    mutable juce::CriticalSection lock;
    std::array<Slot, maxSlots> slots;
    std::atomic<int> version { 0 };
};
