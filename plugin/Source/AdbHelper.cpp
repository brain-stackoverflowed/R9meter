#include "AdbHelper.h"

static juce::String u8 (const char* s) { return juce::String::fromUTF8 (s); }

AdbHelper::AdbHelper() : juce::Thread ("R9 ADB")
{
    adbPath = autoDetectAdb();
    startThread (juce::Thread::Priority::low);
}

AdbHelper::~AdbHelper()
{
    signalThreadShouldExit();
    notify();
    stopThread (8000);
}

juce::String AdbHelper::autoDetectAdb()
{
#if JUCE_WINDOWS
    // Android Studio 기본 설치 위치 → PATH
    const auto local = juce::File::getSpecialLocation (juce::File::windowsLocalAppData)
                           .getChildFile ("Android/Sdk/platform-tools/adb.exe");
    if (local.existsAsFile())
        return local.getFullPathName();
    const auto tools = juce::File ("C:/platform-tools/adb.exe");
    if (tools.existsAsFile())
        return tools.getFullPathName();
    return "adb.exe";
#else
    return "adb";
#endif
}

void AdbHelper::setDevice (const juce::String& ip, int port) { const juce::ScopedLock sl (lock); deviceIp = ip.trim(); devicePort = port; }
void AdbHelper::setAdbPath (const juce::String& p)          { const juce::ScopedLock sl (lock); adbPath = p.trim().isEmpty() ? autoDetectAdb() : p.trim(); }
juce::String AdbHelper::getAdbPath() const                   { const juce::ScopedLock sl (lock); return adbPath; }
juce::String AdbHelper::serial() const                       { const juce::ScopedLock sl (lock); return deviceIp + ":" + juce::String (devicePort); }

juce::StringArray AdbHelper::getLog() const { const juce::ScopedLock sl (lock); return lines; }
juce::String AdbHelper::getStatusLine() const { const juce::ScopedLock sl (lock); return status; }

void AdbHelper::log (const juce::String& line)
{
    const juce::ScopedLock sl (lock);
    lines.add (juce::Time::getCurrentTime().toString (false, true, true, true) + "  " + line);
    while (lines.size() > 60) lines.remove (0);
}

void AdbHelper::push (Job j, juce::File f)
{
    {
        const juce::ScopedLock sl (lock);
        jobs.add ({ j, f });
    }
    notify();
}

void AdbHelper::testConnection()          { push (Job::test); }
void AdbHelper::enableWirelessOverUsb()   { push (Job::wireless); }
void AdbHelper::bringAppToFront()         { push (Job::front); }
void AdbHelper::installApk (const juce::File& f) { push (Job::install, f); }

// get-state 출력이 정확히 "device"일 때만 연결된 것 (오류 문구 "device '…' not found"도 device를 포함하므로 contains 금지)
bool AdbHelper::isOnline (const juce::String& s)
{
    int code = -1;
    const auto st = adb ({ "-s", s, "get-state" }, 5000, &code).trim();
    return code == 0 && st == "device";
}

bool AdbHelper::ensureOnline (const juce::String& s)
{
    if (isOnline (s)) return true;
    const auto conn = adb ({ "connect", s }, 8000);
    if (isOnline (s)) return true;
    log (u8 ("✘ R9에 ADB로 연결되지 않아 중단합니다 (") + s + ")");
    explainConnectError (conn);
    return false;
}

void AdbHelper::explainConnectError (const juce::String& out)
{
    if (out.contains ("10061") || out.containsIgnoreCase ("refused"))
        log (u8 ("  → R9이 이 IP에 있지만 무선 ADB가 꺼져 있습니다 (재부팅하면 꺼짐). R9을 안드로이드 모드로 USB 연결하고 'USB로 무선 ADB 켜기'를 누르세요."));
    else if (out.contains ("10060") || out.containsIgnoreCase ("timed out") || out.containsIgnoreCase ("no route"))
        log (u8 ("  → 이 IP에서 응답이 없습니다. R9의 IP가 바뀌었을 수 있습니다 (R9 앱이 연결 안 됐을 때 위쪽에 IP가 표시됨, 또는 R9 설정 > WiFi). 같은 WiFi인지도 확인하세요."));
    else
        log (u8 ("  → R9이 켜져 있고 같은 WiFi인지, IP가 맞는지 확인하세요."));
}

juce::String AdbHelper::installedVersion (const juce::String& s)
{
    const auto out = adb ({ "-s", s, "shell", "dumpsys", "package", package }, 8000);
    const auto i = out.indexOf ("versionName=");
    return i < 0 ? juce::String() : out.substring (i + 12).upToFirstOccurrenceOf ("\n", false, false).trim();
}

// 업데이트 설치: -r (데이터·설정 유지). 서명이 다른 예전 빌드라 업데이트가 거부되면
// 한 번만 삭제 후 새로 설치 (v0.4.1부터 서명 키가 고정되어 이후로는 항상 업데이트)
void AdbHelper::installFile (const juce::String& s, const juce::File& apk)
{
    const auto before = installedVersion (s);
    log (before.isEmpty() ? u8 ("설치 안 됨 → 새로 설치") : u8 ("설치된 버전 ") + before + u8 (" → 업데이트"));
    int code = 0;
    auto out = adb ({ "-s", s, "install", "-r", "-d", apk.getFullPathName() }, 120000, &code);
    if (out.contains ("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || out.contains ("signatures do not match"))
    {
        log (u8 ("예전 빌드와 서명 키가 달라 업데이트 불가 → 이번 한 번만 삭제 후 설치 (앱 표시 설정 초기화)"));
        log (adb ({ "-s", s, "uninstall", package }, 30000));
        out = adb ({ "-s", s, "install", apk.getFullPathName() }, 120000, &code);
    }
    log (out.trim());
    const auto after = installedVersion (s);
    if (out.contains ("Success"))
        log (u8 ("✔ 완료: ") + (before.isEmpty() ? juce::String() : before + u8 (" → ")) + after);
    else
        log (u8 ("✘ 설치 실패 — 위 메시지를 확인하세요"));
    adb ({ "-s", s, "shell", "am", "start", "-n", activity }, 8000);
}
void AdbHelper::installLatestFromGitHub() { push (Job::installLatest); }

juce::String AdbHelper::adb (const juce::StringArray& args, int timeoutMs, int* exitCode)
{
    juce::StringArray cmd;
    cmd.add (getAdbPath());
    cmd.addArray (args);
    juce::ChildProcess p;
    if (! p.start (cmd, juce::ChildProcess::wantStdOut | juce::ChildProcess::wantStdErr))
    {
        if (exitCode) *exitCode = -1;
        return u8 ("adb를 실행할 수 없습니다. ADB 경로를 확인하세요: ") + getAdbPath();
    }
    juce::String out;
    const auto deadline = juce::Time::getMillisecondCounter() + (juce::uint32) timeoutMs;
    char buf[1024];
    while (p.isRunning() && juce::Time::getMillisecondCounter() < deadline && ! threadShouldExit())
    {
        const int n = p.readProcessOutput (buf, sizeof (buf));
        if (n > 0) out += juce::String::fromUTF8 (buf, n);
        else juce::Thread::sleep (20);
    }
    if (p.isRunning())
    {
        p.kill();
        if (exitCode) *exitCode = -2;
        return out + u8 (" (시간 초과)");
    }
    out += p.readAllProcessOutput();
    if (exitCode) *exitCode = (int) p.getExitCode();
    return out.trim();
}

bool AdbHelper::appIsInFront()
{
    const auto out = adb ({ "-s", serial(), "shell", "dumpsys activity activities | grep mResumedActivity" }, 5000);
    return out.contains (package);
}

void AdbHelper::run()
{
    while (! threadShouldExit())
    {
        std::pair<Job, juce::File> job { Job::test, {} };
        bool has = false;
        {
            const juce::ScopedLock sl (lock);
            if (! jobs.isEmpty()) { job = jobs.removeAndReturn (0); has = true; }
        }

        if (has)
        {
            const auto s = serial();
            switch (job.first)
            {
                case Job::test:
                {
                    log (u8 ("연결 테스트: ") + s + u8 ("  (ADB 포트 5555 — 미터 연결 포트 7777과 별개)"));
                    const auto conn = adb ({ "connect", s }, 8000);
                    log (conn);
                    if (isOnline (s))
                    {
                        const auto model = adb ({ "-s", s, "shell", "getprop ro.product.model" }, 5000);
                        const auto installed = adb ({ "-s", s, "shell", "pm list packages com.r9meter" }, 5000).contains (package);
                        log (u8 ("✔ 연결됨 — ") + model + (installed ? u8 (" / R9 Meter 앱 설치됨") : u8 (" / R9 Meter 앱 없음 (설치 필요)")));
                        const juce::ScopedLock sl (lock);
                        status = u8 ("ADB: 연결됨 (") + model + ")";
                    }
                    else
                    {
                        log (u8 ("✘ 연결 실패"));
                        explainConnectError (conn);
                        const juce::ScopedLock sl (lock);
                        status = u8 ("ADB: 연결 안 됨");
                    }
                    break;
                }
                case Job::wireless:
                {
                    log (u8 ("USB로 무선 ADB 켜기 (adb -d tcpip 5555)"));
                    const auto r = adb ({ "-d", "tcpip", "5555" }, 10000);
                    log (r);
                    if (r.contains ("no devices") || r.contains ("not found"))
                    {
                        log (u8 ("✘ USB로 연결된 기기가 없습니다. R9을 안드로이드 모드로 두고 USB 케이블로 PC에 연결한 뒤 다시 누르세요."));
                        log (u8 ("  (USB DAC 모드에서는 USB ADB가 안 됩니다. R9 설정 > 개발자 옵션 > USB 디버깅도 켜져 있어야 합니다.)"));
                        break;
                    }
                    juce::Thread::sleep (2000);
                    const auto conn = adb ({ "connect", s }, 8000);
                    log (conn);
                    if (isOnline (s)) log (u8 ("✔ 무선 ADB 연결됨 — 이제 USB를 빼거나 DAC 모드로 바꿔도 됩니다."));
                    else explainConnectError (conn);
                    break;
                }
                case Job::front:
                    if (! ensureOnline (s)) break;
                    log (u8 ("앱 띄우기: ") + adb ({ "-s", s, "shell", "am", "start", "-n", activity }, 8000));
                    break;
                case Job::install:
                    log (u8 ("APK 설치: ") + job.second.getFileName());
                    if (! ensureOnline (s)) break;
                    installFile (s, job.second);
                    break;
                case Job::installLatest:
                {
                    if (! ensureOnline (s)) break;   // 기기가 없으면 다운로드도 하지 않음
                    log (u8 ("GitHub 최신 APK 다운로드 중…"));
                    const auto tmp = juce::File::getSpecialLocation (juce::File::tempDirectory).getChildFile ("R9Meter-latest.apk");
                    tmp.deleteFile();
                    juce::URL url (latestApkUrl);
                    auto stream = url.createInputStream (juce::URL::InputStreamOptions (juce::URL::ParameterHandling::inAddress)
                                                             .withConnectionTimeoutMs (15000).withNumRedirectsToFollow (8));
                    if (stream == nullptr) { log (u8 ("✘ 다운로드 실패")); break; }
                    {
                        juce::FileOutputStream fos (tmp);
                        fos.writeFromInputStream (*stream, -1);
                    }
                    log (u8 ("다운로드 완료 (") + juce::String (tmp.getSize() / 1024) + " KB), " + u8 ("설치 중…"));
                    installFile (s, tmp);
                    break;
                }
            }
            continue;
        }

        // 자동 유지: 3초마다 확인
        if (keepAlive.load())
        {
            const auto now = juce::Time::currentTimeMillis();
            if (now - lastKeepAliveMs >= 3000)
            {
                lastKeepAliveMs = now;
                const auto s = serial();
                if (! isOnline (s))
                    adb ({ "connect", s }, 6000);
                if (isOnline (s) && ! appIsInFront())
                {
                    adb ({ "-s", s, "shell", "am", "start", "-n", activity }, 6000);
                    log (u8 ("자동 유지: 앱이 앞에 없어서 다시 띄움"));
                }
            }
        }
        wait (keepAlive.load() ? 500 : 2000);
    }
}
