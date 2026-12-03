#pragma once
// Windows 출력(스피커/헤드폰)으로 나가는 소리를 그대로 받는 WASAPI 루프백 캡처.
// JUCE 헤더와 섞지 않으려고 순수 C++ 인터페이스만 둠. Windows가 아니면 아무것도 안 함.
#include <atomic>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

class LoopbackCapture
{
public:
    struct Device { std::string id, name; };   // id가 비어 있으면 "기본 출력 장치"

    LoopbackCapture() = default;
    ~LoopbackCapture() { stop(); }

    /** 활성 출력 장치 목록 (UTF-8 이름) */
    static std::vector<Device> listDevices();
    static bool isSupported();

    /** 캡처 스레드에서 호출: L, R, 프레임 수, 샘플레이트 */
    std::function<void (const float*, const float*, int, double)> onAudio;

    void start (const std::string& deviceId);
    void stop();

    std::string getStatus() const { std::lock_guard<std::mutex> l (statusLock); return status; }
    double getSampleRate() const noexcept { return sampleRate.load(); }

private:
    void run (std::string deviceId);
    void setStatus (const std::string& s) { std::lock_guard<std::mutex> l (statusLock); status = s; }

    std::thread worker;
    std::atomic<bool> running { false };
    std::atomic<double> sampleRate { 0.0 };
    mutable std::mutex statusLock;
    std::string status { "정지" };
    std::vector<float> bufL, bufR;
};
