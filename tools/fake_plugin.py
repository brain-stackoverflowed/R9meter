#!/usr/bin/env python3
"""DAW 없이 R9 앱 화면을 시험하는 가짜 플러그인.

사용법:  python fake_plugin.py 172.30.1.13 [--port 7777] [--seconds 120]
R9 앱에 접속해 음악처럼 움직이는 가짜 Levels/Loudness 데이터를 보냅니다.
R9에서 프리셋/타깃/Pause/Reset을 누르면 그 명령이 여기 터미널에 찍히고 화면에도 반영됩니다.
"""
import argparse, json, math, random, socket, struct, time

HELLO, LEVELS, LOUDNESS, STATE, HISTORY_RESET = 0x01, 0x02, 0x03, 0x04, 0x05
SPECTRUM, SPECTROGRAM, SOUND_FIELD = 0x06, 0x07, 0x08
SET_STATE, COMMAND = 0x81, 0x82
NAN = float('nan')

PRESETS = [
    ("AES TD1006.1.17-10", -16, 2.0, "program", -1, 0, 30, "LUFS"), ("AGCOM 219/09/CSP", -24, 0.5, "program", -2, 0, 30, "LUFS"),
    ("ARIB TR-B32", -24, 2.0, "program", -1, 0, 30, "LKFS"), ("ATSC A/85", -24, 2.0, "program", -2, 0, 30, "LKFS"),
    ("BS.1770-1", -24, 2.0, "off", -2, 0, 30, "LKFS"), ("BS.1770-2/3/4", -24, 2.0, "program", -2, 0, 30, "LKFS"),
    ("EBU R128", -23, 0.5, "program", -1, 0, 30, "LUFS"), ("EBU R128 DPP", -23, 0.5, "program", -3, 0, 30, "LUFS"),
    ("EBU R128 (South Africa)", -23, 1.0, "program", -2, 0, 30, "LUFS"), ("OP-59", -24, 1.0, "program", -2, 0, 30, "LKFS"),
    ("Portaria 354", -23, 0.5, "program", -2, 0, 30, "LUFS"), ("Netflix", -27, 0.5, "dialogue", -2, 0, 7, "LKFS"),
]


def msg(mtype, payload=b''):
    return struct.pack('<IB', len(payload) + 1, mtype) + payload


def jmsg(mtype, obj):
    return msg(mtype, json.dumps(obj).encode())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('host'); ap.add_argument('--port', type=int, default=7777); ap.add_argument('--seconds', type=float, default=120)
    a = ap.parse_args()

    state = dict(preset=6, loudnessTarget=-23.0, tolerance=0.5, peakTarget=-1.0, lraMin=0.0, lraMax=30.0, gate='program',
                 rmsIntegrationMs=300.0, hold=True, measureWhenStopped=False, paused=False, measuring=True)
    s = socket.create_connection((a.host, a.port), timeout=5)
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1); s.setblocking(False)
    print('connected to', a.host)
    presets = [dict(name=p[0], loudnessTarget=p[1], tolerance=p[2], gate=p[3], peakTarget=p[4], lraMin=p[5], lraMax=p[6], unit=p[7], notes='') for p in PRESETS]
    s.sendall(jmsg(HELLO, dict(proto=1, app='fake', version='0', sampleRate=48000, channels=2, hopSeconds=0.1, presets=presets)))
    s.sendall(jmsg(STATE, state)); s.sendall(msg(HISTORY_RESET))

    hist = []; sent = 0; energies = []; st_vals = []; m_max = -math.inf; tp_max = -math.inf
    level = -20.0; t0 = time.time(); next_hop = t0; rx = b''
    while time.time() - t0 < a.seconds:
        now = time.time()
        # R9 → PC 메시지
        try:
            rx += s.recv(65536)
        except BlockingIOError:
            pass
        while len(rx) >= 5:
            (n,) = struct.unpack_from('<I', rx);
            if len(rx) < 4 + n: break
            t, body = rx[4], rx[5:4 + n]; rx = rx[4 + n:]
            o = json.loads(body); print('<< from R9', hex(t), o)
            if t == SET_STATE:
                if 'preset' in o and 0 <= o['preset'] < len(PRESETS):
                    p = presets[o['preset']]; state.update({k: p[k] for k in ('loudnessTarget', 'tolerance', 'gate', 'peakTarget', 'lraMin', 'lraMax')})
                state.update({k: v for k, v in o.items() if k in state})
            elif t == COMMAND:
                if o['cmd'] == 'reset': hist.clear(); sent = 0; energies.clear(); st_vals.clear(); m_max = tp_max = -math.inf; s.sendall(msg(HISTORY_RESET))
                if o['cmd'] in ('pause', 'resume'): state['paused'] = o['cmd'] == 'pause'
            s.sendall(jmsg(STATE, state))

        # 음악처럼 움직이는 레벨
        level += random.gauss(0, 0.6) + (-18 - level) * 0.02
        beat = 4 * max(0, math.sin(now * 2 * math.pi * 2)) ** 8
        peaks = [10 ** ((level + 9 + beat + random.uniform(-1.5, 1.5)) / 20) for _ in range(2)]
        rms = [10 ** ((level + beat * 0.3) / 20) for _ in range(2)]
        s.sendall(msg(LEVELS, struct.pack('<B4f', 2, peaks[0], rms[0], peaks[1], rms[1])))

        # 가짜 스펙트럼 (핑크 노이즈 모양 + 흔들림) / 스펙트로그램 / 사운드필드
        frame_i = int((now - t0) * 60)
        if frame_i % 2 == 0:
            pts = [-20 - 9 * math.log2(1 + k / 25) + random.gauss(0, 2) + beat * 2 for k in range(512)]
            body = struct.pack('<BHff', 0, 512, 20.0, 20000.0) + b''.join(struct.pack('<h', int(max(-150, v) * 100)) for v in pts)
            s.sendall(msg(SPECTRUM, body))
            n = 256; corr = 0.7 + random.gauss(0, 0.05)
            lr = []
            for _ in range(n):
                m_ = random.gauss(0, 0.25); sd = random.gauss(0, 0.08)
                lr += [m_ + sd, m_ - sd]
            body = struct.pack('<ffH', corr, random.gauss(0, 0.05), n) + b''.join(struct.pack('<h', int(max(-2, min(2, v)) * 16384)) for v in lr)
            body += struct.pack('<B', 64) + b''.join(struct.pack('<H', int(min(3.9, 0.5 * math.exp(-((b - 32) / 8) ** 2)) * 16384)) for b in range(64))
            s.sendall(msg(SOUND_FIELD, body))
        if frame_i % 3 == 0:
            col = bytes(max(0, min(255, int((pts[k * 2] + 120) * 255 / 120))) for k in range(256))
            s.sendall(msg(SPECTROGRAM, struct.pack('<Hff', 256, 20.0, 20000.0) + col))

        if now >= next_hop and not state['paused']:
            next_hop += 0.1
            m = level + beat * 0.5 + 3.0; energies.append(10 ** (m / 10)); m_max = max(m_max, m)
            s_val = 10 * math.log10(sum(energies[-30:]) / len(energies[-30:])); st_vals.append(s_val)
            i_val = 10 * math.log10(sum(energies) / len(energies))
            tp_max = max(tp_max, 20 * math.log10(max(peaks)))
            srt = sorted(st_vals); lo = srt[int(0.1 * (len(srt) - 1))]; hi = srt[int(0.95 * (len(srt) - 1))]
            hist.append((m, s_val, i_val))
            new = hist[sent:]
            body = struct.pack('<8fdBIH', m, s_val, i_val, m_max, hi - lo, lo, hi, tp_max, len(hist) * 0.1, 0, sent, len(new))
            body += b''.join(struct.pack('<3f', *p) for p in new)
            s.sendall(msg(LOUDNESS, body)); sent = len(hist)
        time.sleep(1 / 60)


if __name__ == '__main__':
    main()
