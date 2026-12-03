#!/usr/bin/env python3
"""R9 앱 대신 PC에서 플러그인 데이터를 받아 보는 테스트 서버.

사용법:  python fake_r9.py [--port 7777] [--seconds 10] [--selftest]
플러그인의 R9 IP에 127.0.0.1 을 넣으면 이 서버로 접속합니다.
--selftest: 접속 후 프리셋 변경/Custom 타깃/Pause·Resume 명령을 보내 양방향 동작을 확인합니다.
"""
import argparse, json, math, socket, struct, time

HELLO, LEVELS, LOUDNESS, STATE, HISTORY_RESET = 0x01, 0x02, 0x03, 0x04, 0x05
SET_STATE, COMMAND = 0x81, 0x82


def send(conn, mtype, obj):
    body = json.dumps(obj).encode()
    conn.sendall(struct.pack('<IB', len(body) + 1, mtype) + body)


def fmt(v):
    return ' --.-' if math.isnan(v) else f'{v:6.1f}'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, default=7777)
    ap.add_argument('--seconds', type=float, default=10)
    ap.add_argument('--selftest', action='store_true')
    a = ap.parse_args()

    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(('0.0.0.0', a.port)); srv.listen(1)
    print(f'listening on :{a.port}')
    conn, addr = srv.accept(); print('connected from', addr)
    conn.settimeout(0.2)

    buf = b''; counts = {}; history = []; t0 = time.time(); last_print = 0; step = 0
    while time.time() - t0 < a.seconds:
        try:
            chunk = conn.recv(65536)
            if not chunk: print('closed by plugin'); break
            buf += chunk
        except socket.timeout:
            pass
        while len(buf) >= 5:
            (length,) = struct.unpack_from('<I', buf, 0)
            if len(buf) < 4 + length: break
            mtype = buf[4]; p = buf[5:4 + length]; buf = buf[4 + length:]
            counts[mtype] = counts.get(mtype, 0) + 1
            if mtype == HELLO:
                h = json.loads(p); print('HELLO', {k: v for k, v in h.items() if k != 'presets'}, f"presets={len(h['presets'])}")
            elif mtype == STATE:
                print('STATE', json.loads(p))
            elif mtype == HISTORY_RESET:
                history.clear(); print('HISTORY_RESET')
            elif mtype == LEVELS:
                n = p[0]; vals = struct.unpack_from(f'<{2*n}f', p, 1)
                levels = [(20*math.log10(vals[2*i]) if vals[2*i] > 0 else -math.inf,
                           20*math.log10(vals[2*i+1]) if vals[2*i+1] > 0 else -math.inf) for i in range(n)]
            elif mtype == LOUDNESS:
                m, s, i, mmax, lra, lo, hi, tp = struct.unpack_from('<8f', p, 0)
                elapsed, = struct.unpack_from('<d', p, 32); flags = p[40]
                first, count = struct.unpack_from('<IH', p, 41)
                assert first == len(history), f'history gap: first={first} have={len(history)}'
                for k in range(count):
                    history.append(struct.unpack_from('<3f', p, 47 + 12*k))
                if time.time() - last_print > 1:
                    last_print = time.time()
                    lv = ' '.join(f'TP{fmt(x[0])}/RMS{fmt(x[1])}' for x in levels) if 'levels' in dir() else ''
                    print(f't={elapsed:5.1f}s M{fmt(m)} S{fmt(s)} I{fmt(i)} Mmax{fmt(mmax)} LRA{fmt(lra)} TPmax{fmt(tp)} flags={flags} hist={len(history)} | {lv}')
        if a.selftest:
            el = time.time() - t0
            if step == 0 and el > 2: send(conn, SET_STATE, {'preset': 3}); step = 1; print('>> SET preset 3 (ATSC A/85)')
            elif step == 1 and el > 3: send(conn, SET_STATE, {'loudnessTarget': -20.0}); step = 2; print('>> SET loudnessTarget -20 (-> Custom)')
            elif step == 2 and el > 4: send(conn, COMMAND, {'cmd': 'pause'}); step = 3; print('>> pause')
            elif step == 3 and el > 5: send(conn, COMMAND, {'cmd': 'resume'}); step = 4; print('>> resume')
    print('message counts:', {hex(k): v for k, v in counts.items()}, 'history points:', len(history))


if __name__ == '__main__':
    main()
