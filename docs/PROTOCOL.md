# R9 Meter 통신 프로토콜 (v1)

- R9 앱 = **TCP 서버** (포트 7777), PC 플러그인 = **클라이언트**
- 모든 정수/실수는 **little-endian**. 값이 없으면(무음, 아직 측정 전) `NaN`.
- 메시지 틀: `[u32 length][u8 type][payload]` — `length` = type 1바이트 + payload 길이

## PC → R9

| type | 이름 | payload |
|---|---|---|
| 0x01 | HELLO | JSON `{proto, app, version, sampleRate, channels, hopSeconds, presets:[{name, loudnessTarget, tolerance, gate, peakTarget, lraMin, lraMax, unit, notes}]}` |
| 0x02 | LEVELS (60 Hz) | `u8 n`, 채널마다 `f32 truePeak(선형, 직전 프레임 이후 최대)`, `f32 rms(선형)` |
| 0x03 | LOUDNESS (10 Hz) | `f32 M, S, I, Mmax, LRA, LRAlow, LRAhigh, TPmax(dBTP)` · `f64 elapsedSec` · `u8 flags (bit0 paused, bit1 측정 정지)` · `u32 firstIndex` · `u16 count` · `count × (f32 m, s, i)` |
| 0x04 | STATE | JSON 설정 전체 + `paused`, `measuring` |
| 0x05 | HISTORY_RESET | 없음 — 히스토리 비우기 |
| 0x06 | SPECTRUM (30 Hz) | `u8 type(0 Linear,1 1/3oct,2 oct,3 critical)` · `u16 n` · `f32 fMin, fMax` · (type≠0: `n × f32 center`) · `n × i16 centi-dB` (풀스케일 사인 = 0) |
| 0x07 | SPECTROGRAM (FFT 프레임마다) | `u16 n` · `f32 fMin, fMax` · `n × u8` (0..255 = −120..0 dB, 로그 간격) |
| 0x08 | SOUND_FIELD (30 Hz) | `f32 correlation, balance` · `u16 n` · `n × (i16 L, i16 R)` (16384 = 1.0) · `u8 bins` · `bins × u16 polar level` (16384 = 1.0) |
| 0x09 | LAYOUT | JSON `{active, presets:[{name, rows:[{weight, split, cells:[panelId…]}]}]}` |
| 0x0C | THEMES | JSON `{active, custom:[theme…]}` — 기본 테마는 themes/builtin.json, 키 설명은 같은 파일 |

접속 직후 순서: `HELLO → STATE → HISTORY_RESET → LOUDNESS(히스토리 전체를 2048포인트씩)`.
히스토리는 100 ms 간격이며 `firstIndex`는 이어붙일 위치입니다.

## R9 → PC

| type | 이름 | payload |
|---|---|---|
| 0x81 | SET_STATE | JSON 일부. `{"preset":3}` → 프리셋 적용. 타깃류 값을 따로 바꾸면 Custom(-1) |
| 0x82 | COMMAND | JSON `{"cmd":"reset" \| "pause" \| "resume"}` |

설정 키: `preset, loudnessTarget, tolerance, peakTarget, lraMin, lraMax, gate("off"|"program"|"dialogue"), rmsIntegrationMs, hold, measureStopped, spectrumType, spectrumAvgMs, fftSize, windowType, overlap, sgFftSize, sgOverlap, polarDetection, layoutActive, themeActive`

패널 ID: `loudness, loudnessCompact, levels, history, spectrum, spectrogram, soundfield`
