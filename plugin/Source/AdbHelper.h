#pragma once
#include <juce_core/juce_core.h>

// 플러그인 창에서 R9을 ADB로 다루는 도우미 (백그라운드 스레드에서 adb.exe 실행)
//  - 연결 테스트, USB로 무선 ADB 켜기, R9 Meter 앱 띄우기
//  - 자동 유지: 3초마다 앱이 화면 앞에 있는지 확인하고 없으면 다시 띄움
//    (R9이 USB DAC 모드로 바뀌면 앱이 꺼지는 문제 대응)
//  - APK 설치 (파일 또는 GitHub 최신 릴리스)
class AdbHelper : private juce::Thread
{
public:
    static constexpr const char* package = "com.r9meter";
    static constexpr const char* activity = "com.r9meter/.MainActivity";
    static constexpr const char* latestApkUrl = "https://github.com/brain-stackoverflowed/R9meter/releases/download/latest/R9Meter.apk";

    AdbHelper();
    ~AdbHelper() override;

    void setDevice (const juce::String& ip, int adbPort = 5555);
    void setAdbPath (const juce::String& path);
    juce::String getAdbPath() const;
    static juce::String autoDetectAdb();

    void testConnection();
    void enableWirelessOverUsb();
    void bringAppToFront();
    void installApk (const juce::File& apk);
    void installLatestFromGitHub();

    void setKeepAlive (bool on) noexcept { keepAlive = on; notify(); }
    bool isKeepAlive() const noexcept { return keepAlive.load(); }

    juce::StringArray getLog() const;
    juce::String getStatusLine() const;

private:
    enum class Job { test, wireless, front, install, installLatest };
    void run() override;
    void push (Job j, juce::File f = {});
    juce::String adb (const juce::StringArray& args, int timeoutMs, int* exitCode = nullptr);
    void log (const juce::String& line);
    juce::String serial() const;
    bool appIsInFront();
    void installFile (const juce::String& serial, const juce::File& apk);
    bool isOnline (const juce::String& serial);
    bool ensureOnline (const juce::String& serial);
    void explainConnectError (const juce::String& adbOutput);
    juce::String installedVersion (const juce::String& serial);

    mutable juce::CriticalSection lock;
    juce::String deviceIp, adbPath;
    int devicePort = 5555;
    juce::Array<std::pair<Job, juce::File>> jobs;
    juce::StringArray lines;
    juce::String status { juce::String::fromUTF8 ("ADB: 대기") };
    std::atomic<bool> keepAlive { false };
    juce::int64 lastKeepAliveMs = 0;
};
