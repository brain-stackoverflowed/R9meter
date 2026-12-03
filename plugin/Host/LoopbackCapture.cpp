#include "LoopbackCapture.h"
#include <algorithm>
#include <chrono>
#include <cstdint>

void LoopbackCapture::start (const std::string& deviceId)
{
    stop();
    running = true;
    worker = std::thread ([this, deviceId] { run (deviceId); });
}

void LoopbackCapture::stop()
{
    running = false;
    if (worker.joinable()) worker.join();
}

#if defined (_WIN32)
 #ifndef NOMINMAX
  #define NOMINMAX
 #endif
 #include <windows.h>
 #include <mmdeviceapi.h>
 #include <audioclient.h>
 #include <mmreg.h>
 #include <propsys.h>

namespace
{
    // GUID·키를 직접 정의 (INITGUID 순서 문제 없이)
    const GUID kSubFloat = { 0x00000003, 0x0000, 0x0010, { 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71 } };
    const GUID kSubPcm   = { 0x00000001, 0x0000, 0x0010, { 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71 } };
    const PROPERTYKEY kFriendlyName = { { 0xa45c254e, 0xdf1c, 0x4efd, { 0x80, 0x20, 0x67, 0xd1, 0x46, 0xa8, 0x50, 0xe0 } }, 14 };

    template <typename T> void release (T*& p) { if (p != nullptr) { p->Release(); p = nullptr; } }

    std::string toUtf8 (const wchar_t* w)
    {
        if (w == nullptr) return {};
        const int n = WideCharToMultiByte (CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
        std::string s ((size_t) (n > 0 ? n - 1 : 0), '\0');
        if (n > 1) WideCharToMultiByte (CP_UTF8, 0, w, -1, s.data(), n, nullptr, nullptr);
        return s;
    }

    std::wstring toWide (const std::string& s)
    {
        if (s.empty()) return {};
        const int n = MultiByteToWideChar (CP_UTF8, 0, s.c_str(), -1, nullptr, 0);
        std::wstring w ((size_t) (n > 0 ? n - 1 : 0), L'\0');
        if (n > 1) MultiByteToWideChar (CP_UTF8, 0, s.c_str(), -1, w.data(), n);
        return w;
    }

    IMMDeviceEnumerator* makeEnumerator()
    {
        IMMDeviceEnumerator* en = nullptr;
        CoCreateInstance (__uuidof (MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof (IMMDeviceEnumerator), (void**) &en);
        return en;
    }

    std::string deviceId (IMMDevice* d)
    {
        LPWSTR id = nullptr;
        std::string s;
        if (d != nullptr && SUCCEEDED (d->GetId (&id))) { s = toUtf8 (id); CoTaskMemFree (id); }
        return s;
    }

    std::string deviceName (IMMDevice* d)
    {
        IPropertyStore* ps = nullptr;
        std::string name;
        if (d != nullptr && SUCCEEDED (d->OpenPropertyStore (STGM_READ, &ps)))
        {
            PROPVARIANT v; PropVariantInit (&v);
            if (SUCCEEDED (ps->GetValue (kFriendlyName, &v)) && v.vt == VT_LPWSTR) name = toUtf8 (v.pwszVal);
            PropVariantClear (&v);
            release (ps);
        }
        return name;
    }

    std::string defaultRenderId (IMMDeviceEnumerator* en)
    {
        IMMDevice* d = nullptr;
        std::string s;
        if (en != nullptr && SUCCEEDED (en->GetDefaultAudioEndpoint (eRender, eConsole, &d))) s = deviceId (d);
        release (d);
        return s;
    }
}

bool LoopbackCapture::isSupported() { return true; }

std::vector<LoopbackCapture::Device> LoopbackCapture::listDevices()
{
    std::vector<Device> out;
    out.push_back ({ "", u8"기본 출력 장치 (Windows 설정을 따라감)" });
    const bool needUninit = SUCCEEDED (CoInitializeEx (nullptr, COINIT_MULTITHREADED));
    if (auto* en = makeEnumerator())
    {
        IMMDeviceCollection* col = nullptr;
        if (SUCCEEDED (en->EnumAudioEndpoints (eRender, DEVICE_STATE_ACTIVE, &col)))
        {
            UINT n = 0; col->GetCount (&n);
            for (UINT i = 0; i < n; ++i)
            {
                IMMDevice* d = nullptr;
                if (SUCCEEDED (col->Item (i, &d))) out.push_back ({ deviceId (d), deviceName (d) });
                release (d);
            }
            release (col);
        }
        en->Release();
    }
    if (needUninit) CoUninitialize();
    return out;
}

void LoopbackCapture::run (std::string wantedId)
{
    const bool needUninit = SUCCEEDED (CoInitializeEx (nullptr, COINIT_MULTITHREADED));
    IMMDeviceEnumerator* en = makeEnumerator();
    using clock = std::chrono::steady_clock;

    while (running)
    {
        IMMDevice* dev = nullptr;
        IAudioClient* ac = nullptr;
        IAudioCaptureClient* cc = nullptr;
        WAVEFORMATEX* wf = nullptr;
        std::string openedDefault;

        bool ok = en != nullptr;
        if (ok)
        {
            if (wantedId.empty()) { ok = SUCCEEDED (en->GetDefaultAudioEndpoint (eRender, eConsole, &dev)); openedDefault = deviceId (dev); }
            else ok = SUCCEEDED (en->GetDevice (toWide (wantedId).c_str(), &dev));
        }
        ok = ok && SUCCEEDED (dev->Activate (__uuidof (IAudioClient), CLSCTX_ALL, nullptr, (void**) &ac));
        ok = ok && SUCCEEDED (ac->GetMixFormat (&wf));
        ok = ok && SUCCEEDED (ac->Initialize (AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, 10000000, 0, wf, nullptr));
        ok = ok && SUCCEEDED (ac->GetService (__uuidof (IAudioCaptureClient), (void**) &cc));
        ok = ok && SUCCEEDED (ac->Start());

        if (! ok)
        {
            setStatus (u8"출력 장치를 열 수 없음 — 1초 뒤 다시 시도");
            if (wf != nullptr) CoTaskMemFree (wf);
            release (cc); release (ac); release (dev);
            for (int i = 0; i < 10 && running; ++i) std::this_thread::sleep_for (std::chrono::milliseconds (100));
            continue;
        }

        const int channels = wf->nChannels;
        const int bits = wf->wBitsPerSample;
        const int blockAlign = wf->nBlockAlign;
        bool isFloat = wf->wFormatTag == WAVE_FORMAT_IEEE_FLOAT;
        if (wf->wFormatTag == WAVE_FORMAT_EXTENSIBLE)
        {
            const auto* ext = reinterpret_cast<const WAVEFORMATEXTENSIBLE*> (wf);
            isFloat = IsEqualGUID (ext->SubFormat, kSubFloat) != 0;
            if (! isFloat && ! IsEqualGUID (ext->SubFormat, kSubPcm)) isFloat = bits == 32;
        }
        const double sr = (double) wf->nSamplesPerSec;
        sampleRate = sr;
        setStatus (u8"캡처 중 — " + deviceName (dev) + " (" + std::to_string ((int) sr) + " Hz, " + std::to_string (channels) + "ch)");

        auto sample = [&] (const BYTE* frame, int ch) -> float
        {
            const BYTE* p = frame + (size_t) ch * (size_t) (bits / 8);
            if (isFloat) return *reinterpret_cast<const float*> (p);
            if (bits == 16) return *reinterpret_cast<const int16_t*> (p) / 32768.0f;
            if (bits == 24) { const int v = (int) (p[0] | (p[1] << 8) | ((int8_t) p[2] << 16)); return v / 8388608.0f; }
            if (bits == 32) return (float) (*reinterpret_cast<const int32_t*> (p) / 2147483648.0);
            return 0.0f;
        };

        auto lastData = clock::now();
        auto lastDefaultCheck = clock::now();
        bool failed = false;
        while (running && ! failed)
        {
            std::this_thread::sleep_for (std::chrono::milliseconds (5));
            UINT32 packet = 0;
            if (FAILED (cc->GetNextPacketSize (&packet))) { failed = true; break; }
            bool got = false;
            while (packet > 0)
            {
                BYTE* data = nullptr; UINT32 frames = 0; DWORD flags = 0;
                if (FAILED (cc->GetBuffer (&data, &frames, &flags, nullptr, nullptr))) { failed = true; break; }
                bufL.resize (frames); bufR.resize (frames);
                if ((flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || data == nullptr)
                {
                    std::fill (bufL.begin(), bufL.end(), 0.0f); std::fill (bufR.begin(), bufR.end(), 0.0f);
                }
                else
                {
                    for (UINT32 i = 0; i < frames; ++i)
                    {
                        const BYTE* f = data + (size_t) i * (size_t) blockAlign;
                        bufL[i] = sample (f, 0);
                        bufR[i] = channels > 1 ? sample (f, 1) : bufL[i];
                    }
                }
                cc->ReleaseBuffer (frames);
                if (onAudio && frames > 0) onAudio (bufL.data(), bufR.data(), (int) frames, sr);
                got = true;
                if (FAILED (cc->GetNextPacketSize (&packet))) { failed = true; break; }
            }

            // 아무것도 재생하지 않으면 루프백은 패킷을 주지 않음 → 그만큼 무음을 넣어 미터가 내려가게
            const auto now = clock::now();
            if (got) lastData = now;
            else if (now - lastData > std::chrono::milliseconds (30))
            {
                const int n = (int) (sr * std::chrono::duration<double> (now - lastData).count());
                bufL.assign ((size_t) n, 0.0f); bufR.assign ((size_t) n, 0.0f);
                if (onAudio && n > 0) onAudio (bufL.data(), bufR.data(), n, sr);
                lastData = now;
            }

            // 기본 장치를 따라가는 중이면, Windows에서 출력 장치를 바꿨는지 1초마다 확인
            if (wantedId.empty() && now - lastDefaultCheck > std::chrono::seconds (1))
            {
                lastDefaultCheck = now;
                if (defaultRenderId (en) != openedDefault) failed = true; // 다시 열기
            }
        }
        ac->Stop();
        CoTaskMemFree (wf);
        release (cc); release (ac); release (dev);
        if (failed && running) setStatus (u8"출력 장치가 바뀜 — 다시 연결 중");
    }

    if (en != nullptr) en->Release();
    if (needUninit) CoUninitialize();
    setStatus (u8"정지");
}

#else
// Windows가 아니면 캡처 없음 (빌드 확인용)
bool LoopbackCapture::isSupported() { return false; }
std::vector<LoopbackCapture::Device> LoopbackCapture::listDevices() { return { { "", u8"(Windows에서만 지원)" } }; }
void LoopbackCapture::run (std::string)
{
    setStatus (u8"Windows 출력 캡처는 Windows에서만 동작합니다");
    while (running) std::this_thread::sleep_for (std::chrono::milliseconds (100));
}
#endif
