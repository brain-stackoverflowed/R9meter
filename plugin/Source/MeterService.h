#pragma once
#include <juce_core/juce_core.h>
#include "AudioFifo.h"
#include "MeterSettings.h"
#include "Layouts.h"
#include "../../engine/Analyzers.h"
#include "../../engine/Scope.h"
#include "../../engine/Intelligibility.h"
#include "RelayRegistry.h"

// 분석 + 네트워크 스레드.
//  - FIFO에서 오디오를 꺼내 LoudnessEngine으로 측정
//  - R9 앱(TCP 서버)에 접속해 결과를 보내고, R9에서 오는 설정/명령을 받음
//  프로토콜은 docs/PROTOCOL.md 참고.
class MeterService : private juce::Thread
{
public:
    static constexpr int defaultPort = 7777;

    explicit MeterService (AudioFifo&);
    ~MeterService() override;

    // ---- 아무 스레드에서나 호출 가능 ----
    void prepare (double sampleRate, int numChannels);
    void setTarget (const juce::String& host, int port);
    juce::String getHost() const;
    int getPort() const;

    enum class Status { idle, connecting, connected };
    Status getStatus() const noexcept { return status.load(); }

    MeterSettings getSettings() const;
    void updateSettings (const juce::var& partial); // MeterSettings::applyVar 형식
    void replaceSettings (const MeterSettings&);

    void requestReset() noexcept { resetRequested = true; }
    // Relay 모드: 이 인스턴스는 R9에 접속하지 않고 오디오만 메인 인스턴스로 넘김
    void setRelayMode (bool r) noexcept { relayMode = r; targetChanged = true; }
    bool isRelayMode() const noexcept { return relayMode.load(); }
    void setPaused (bool p) noexcept { paused = p; stateDirty = true; }
    bool isPaused() const noexcept { return paused.load(); }

    // 레이아웃 프리셋 (Layouts.h 형식). 바뀌면 R9에 바로 전송
    void setLayouts (const juce::var& layouts);
    juce::var getLayouts() const;
    std::function<void (const juce::var&)> onLayoutsChangedByR9; // 분석 스레드에서 호출됨

    // 테마 {"active": 이름, "custom": [테마...]}. 바뀌면 R9에 전송
    void setThemes (const juce::var& themes);
    juce::var getThemes() const;
    std::function<void (const juce::var&)> onThemesChangedByR9;

    r9::LoudnessSnapshot getSnapshot() const;
    std::vector<r9::HistoryPoint> copyHistory() const;

    // 오디오 스레드에서 갱신 (트랜스포트)
    std::atomic<bool> transportMeasuring { true };
    std::atomic<int> playStartCounter { 0 };

private:
    void run() override;
    void processAudio();
    void handleNetwork();
    bool ensureConnected();
    void closeSocket();
    void readIncoming();
    void handleMessage (int type, const juce::MemoryBlock& payload);

    bool sendMessage (int type, const void* data, size_t size, bool mustSend);
    bool sendJson (int type, const juce::var& v);
    void sendHello();
    void sendState();
    bool sendLoudness();
    void sendLevels();
    void sendSpectrum();
    void sendSpectrogram();
    void queueSpectrogramColumn();
    void sendSoundField();
    void sendLayouts();
    void sendThemes();
    void sendScope();
    void sendBandPoints();
    void sendIntelligibility();
    void sendRelaySources();
    void applyAnalyzerSettings (const MeterSettings&);

    AudioFifo& fifo;
    r9::LoudnessEngine engine;
    mutable juce::CriticalSection engineLock;   // engine + snapshot/히스토리 복사 보호
    std::vector<std::vector<float>> planar;
    std::vector<float> mono;
    r9::SpectrumAnalyzer spectrum, sgram;
    r9::SoundFieldAnalyzer soundField;
    r9::ScopeAnalyzer scope;
    std::vector<std::vector<juce::uint8>> sgPending;
    std::vector<float> sgScratch;
    std::vector<r9::WaveColumn> waveCols;
    std::vector<float> scopeBuf, bandPts[3];
    // R9 화면에 있는 패널만 보냄 (R9 수신·발열 부담 감소). 새 연결은 전부 켬
    enum PanelBits { pSpectrum = 1, pSpectrogram = 2, pSoundField = 4, pScope = 8, pBandPoints = 16, pAll = 31 };
    std::atomic<int> panelMask { pAll };
    juce::String analyzerConfigKey;
    int frameCounter = 0;
    double lastSpectrogramMs = 0;
    std::vector<float> scratch, scratch2;
    r9::IntelligibilityAnalyzer intel;
    std::vector<float> dialogueBuf = std::vector<float> (8192, 0.0f);
    const juce::uint32 consumerId = (juce::uint32) juce::Random::getSystemRandom().nextInt (0x7fffffff) + 1u;
    int consumedSlot = -1, lastRelayVersion = -1;
    std::atomic<bool> relayMode { false };

    mutable juce::CriticalSection layoutLock;
    juce::var layouts;
    std::atomic<bool> layoutsDirty { true };
    juce::var themes;
    std::atomic<bool> themesDirty { true };

    std::atomic<double> pendingSampleRate { 0.0 };
    std::atomic<int> pendingChannels { 2 };

    mutable juce::CriticalSection settingsLock;
    MeterSettings settings;
    std::atomic<bool> settingsDirty { true }, stateDirty { true };
    std::atomic<bool> resetRequested { false }, paused { false };
    int lastPlayStartCounter = 0;
    double lastAudioMs = 0;
    double lastFillMs = 0;   // 무음 채우기를 마지막으로 한 시각

    mutable juce::CriticalSection targetLock;
    juce::String host;
    int port = defaultPort;
    std::atomic<bool> targetChanged { true };
    std::unique_ptr<juce::StreamingSocket> socket;
    std::atomic<Status> status { Status::idle };
    juce::int64 lastConnectAttemptMs = 0, lastWriteOkMs = 0;
    size_t historySent = 0;
    juce::MemoryBlock rxBuffer;

    JUCE_DECLARE_NON_COPYABLE_WITH_LEAK_DETECTOR (MeterService)
};
