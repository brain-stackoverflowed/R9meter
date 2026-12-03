# R9 Meter — Insight 2 방식 미터를 FiiO R9 화면에

Windows DAW의 VST3 플러그인이 오디오를 분석하고, 그 결과를 WiFi로 FiiO R9 안드로이드 앱에 보내 화면에 표시합니다.
R9은 **USB DAC 모드** 그대로 두고(소리는 USB), 미터 데이터만 WiFi로 받습니다.

```
[DAW] ─ VST3 "R9 Meter" (마스터 버스 끝) ─ 분석: BS.1770-4 / Tech 3342 / True Peak / RMS
            │  TCP (WiFi), 포트 7777
            ▼
[FiiO R9] ─ "R9 Meter" 앱 ─ 종합 / Loudness / History / Levels 페이지, 타깃 패널
```

## 폴더

| 폴더 | 내용 |
|---|---|
| `engine/` | 측정 엔진 (C++17, 플랫폼 독립) + EBU 테스트 (`engine/tests`) |
| `plugin/` | JUCE VST3 플러그인 (Windows 빌드) |
| `android/` | R9 앱 (Kotlin, Android 10+) |
| `tools/fake_plugin.py` | DAW 없이 R9 앱 화면 시험 |
| `tools/fake_r9.py` | R9 없이 플러그인 출력 확인 |
| `docs/` | 통신 프로토콜, 기능 대응표/로드맵 |

---

## 1. VST3 플러그인 빌드 (Windows)

필요: **Visual Studio 2022** ("C++를 사용한 데스크톱 개발"), **CMake 3.22+**, **Git**

```bat
cd plugin
cmake -B build -G "Visual Studio 17 2022"
cmake --build build --config Release --target R9Meter_VST3
```

- 처음 빌드할 때 JUCE를 GitHub에서 자동으로 받습니다 (몇 분 걸림).
- 결과물 `plugin\build\R9Meter_artefacts\Release\VST3\R9 Meter.vst3` 폴더를
  `C:\Program Files\Common Files\VST3\` 에 복사하고 DAW에서 플러그인을 다시 스캔하세요.

## 2. R9 앱 빌드 · 설치

필요: **Android Studio** (최신)

1. Android Studio → **Open** → `android` 폴더 선택 → Gradle 동기화가 끝날 때까지 대기
2. R9을 연결:
   - R9 **안드로이드 모드**에서 USB로 연결하거나, 무선으로 `adb connect 172.30.1.13:5555`
3. 상단 기기 목록에서 R9을 고르고 **▶ Run**
   - 또는 *Build → Build APK* 후 `adb install -r app\build\outputs\apk\debug\app-debug.apk`

> 앱 설치는 처음 한 번만 하면 됩니다. 이후 사용에는 ADB가 필요 없습니다.

## 3. 사용

1. R9에서 **R9 Meter** 앱 실행 → 화면 위에 `대기 중 — PC에서 172.30.1.13 : 7777` 표시
2. R9을 **USB DAC 모드**로 전환 (앱은 계속 떠 있음)
3. DAW 마스터 버스 **맨 끝**에 `R9 Meter` 삽입 → 플러그인 창에 R9 IP 입력 → **연결**
4. 플러그인 창에 "● R9 연결됨"이 뜨면 R9 화면에 미터가 움직입니다

- R9 IP가 바뀌지 않게 공유기에서 **DHCP 고정 할당**을 해 두면 편합니다.
- DAW 트랜스포트가 정지돼 있으면 Loudness는 측정하지 않습니다 (Insight와 동일). DAW가 아닌 호스트(예: 시스템 오디오용 VST 호스트)에서 쓸 때는 **"트랜스포트 정지 중에도 측정"**을 켜세요.

### PC 플러그인 창

| 탭 | 내용 |
|---|---|
| 연결 | R9 IP, 상태, 프리셋, Reset/Pause/Hold, CSV 내보내기 |
| 레이아웃 | 화면 배치 프리셋 편집 (행 개수·높이, 칸마다 패널, 좌우 비율) → 바꾸는 즉시 R9에 적용 |
| ADB | 연결 테스트, USB로 무선 ADB 켜기, R9 앱 띄우기, **자동 유지**(DAC 모드 전환으로 앱이 꺼지면 다시 띄움), APK 설치 / GitHub 최신 앱 설치 |

### R9 화면 조작

| 위치 | 동작 |
|---|---|
| 프리셋 버튼 | Targets 패널: 표준 프리셋 12종, Loudness/Peak 타깃, 허용오차, LRA 범위, Gate |
| Reset / Pause / Hold | Insight 헤더와 동일 (Hold 끄면 재생 시작마다 리셋) |
| ◀ 레이아웃 ▶ | 레이아웃 프리셋 전환 |
| 패널 ⚙ | 패널별 옵션 (Insight와 같은 항목) |
| 패널 ⤢ | 그 패널만 크게 보기 / 되돌리기 |
| History | 핀치 = 시간축 확대, 길게 누르기 = 그 시점 수치, 더블탭 = 확대 초기화 |
| Levels | 더블탭 = 피크홀드/클립 리셋 |

### DAW 없이 R9 앱만 시험

```bat
python tools\fake_plugin.py 172.30.1.13
```

---

## 정확도 검증

`engine/tests/test_engine.cpp` — EBU Tech 3341 (라우드니스), Tech 3342 (LRA), True Peak, 게이트 동작을 44.1/48/96 kHz에서 검사합니다.

```bash
cd engine/tests
g++ -std=c++17 -O2 -I.. test_engine.cpp ../LoudnessEngine.cpp -o test && ./test
```

현재 결과: 전 항목 통과 (Loudness 오차 ≤ 0.03 LU, LRA 정확, True Peak 오차 0.0 dB).
