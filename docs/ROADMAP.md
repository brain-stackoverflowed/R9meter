# Insight 2 기능 대응표 · 로드맵

기준: Insight 2 Help Documentation (2.1). 측정은 공개 표준대로 구현하고, 화면은 같은 구성으로 새로 그렸습니다.

## 1차 (현재 버전) ✅

| Insight 2 | R9 Meter |
|---|---|
| Loudness: Short-term / Integrated / Momentary / Momentary Max / LRA / LRA 막대 / True Peak Max | ✅ BS.1770-4, EBU Tech 3342 |
| Gate: Off (BS.1770-1) / Program (-10 LU) | ✅ |
| Gate: Dialogue | ⏳ 3차 (현재는 Program으로 계산) |
| 표준 프리셋 12종 (AES, AGCOM, ARIB, ATSC, BS.1770-1, BS.1770-2/3/4, EBU R128, DPP, 남아공, OP-59, Portaria 354, Netflix) | ✅ 매뉴얼 표 값 그대로 |
| Targets 패널: Loudness/Peak 타깃, LRA 범위 0~30, 값 변경 시 Custom | ✅ (+ 허용오차 편집) |
| 색 규칙: I 초과 빨강, M/S/Mmax 초과 노랑, TP 초과 빨강, LRA 범위 밖 빨강 | ✅ |
| Range: dB(linear) / dB(non-linear) / BS1771 / EBU +9 / EBU +18, Scale: Absolute / Relative | ✅ |
| Reset / Pause / Hold (트랜스포트 연동) | ✅ |
| History: M/S/I 트레이스, 타깃 점선, I 초과 시 빨강, 커서 수치, 줌, 트레이스 표시 옵션 | ✅ |
| Loudness CSV 내보내기 (0.5초 간격) | ✅ PC 플러그인 창 |
| Levels: True Peak + RMS, K-System(K-12/14/20), dB linear/non-linear | ✅ |
| Peak Hold 표시/시간(5ms~무한, 더블탭 리셋), RMS 적분시간, Readout, Color | ✅ |
| Peak 타깃 점선 (Levels) | ✅ |
| 최대 10채널 / SMPTE·Film 순서 | 엔진 지원, UI는 4차 |

## 2차 ✅ (v0.3)

- Spectrum: Linear / 1/3 Octave / Full Octave / Critical Bands, Average Time, Peak Hold, Window Size/Type(6종), Overlap
- Spectrogram 2D (Hot/Ice/Gray, Scroll Speed) / 3D (경량 워터폴, Front/Diagonal/Side)
- Sound Field: Polar Sample / Polar Level(Peak/RMS/Envelope) / Lissajous, 밸런스, 상관도, 클립 샘플 빨강, 탭으로 잔상 지우기
- Insight식 패널 틀(⚙ / 제목 / 최대화), 레이아웃 프리셋 (VST에서 편집 → R9에 push, R9에서 ◀ ▶ 전환)
- VST ADB 도구: 연결 테스트, USB로 무선 ADB 켜기, 앱 띄우기, 자동 유지, APK/최신 앱 설치
- 저사양 최적화: 바뀐 패널만 다시 그리기, 그리기 중 할당 제거, 10Hz 값 보간, 저지연 WiFi 잠금

## 3차

- Relay 플러그인 (대사 버스 → 메인 인스턴스, 같은 PC 내부 통신)
- Dialogue 게이트 (자체 음성 감지 — Dolby Dialogue Intelligence와 수치가 다를 수 있음), Dialogue Content %
- Intelligibility: Relay 대사(S) vs 나머지 믹스 + 청취 환경 소음(N)으로 SII(ANSI S3.5) 계산, Low/Medium/High Noise, Source(phon)/Difference 미터, 10초 히스토리 — Insight와 수치가 다를 수 있음
- Spectrogram 다중 소스(Relay 최대 8개)

## 4차

- 서라운드 UI (7.1.2까지), 서라운드 스코프, SMPTE/Film 표시 순서
- 자동화 출력 (Loudness overflow / Integrated)
