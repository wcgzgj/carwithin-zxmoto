#!/usr/bin/env python3
"""Minimal ZXMOTO 820 dashboard mock for local protocol/performance testing."""
import socket, struct, threading, time

HOST = '0.0.0.0'
VIDEO = 11111
CONTROL = 11113

state = {
    'frames': 0, 'bytes': 0, 'keys': 0, 'last_ts': None,
    'params_sent': False, 'last_stats': time.time(),
    'last_frames': 0, 'last_bytes': 0,
    'max_frame': 0, 'min_frame': 10**9,
    'intervals': [],
}
lock = threading.Lock()


def log(msg):
    print(time.strftime('%H:%M:%S'), msg, flush=True)


def recv_exact(conn, n):
    buf = b''
    while len(buf) < n:
        data = conn.recv(n - len(buf))
        if not data:
            return None
        buf += data
    return buf


def send_all(conn, data):
    with lock:
        conn.sendall(data)


def send_ok(conn):
    # OK + 11 bytes: portrait w/h, landscape w/h, fps, kbps
    params = struct.pack('<HHHHBH', 480, 1024, 1024, 480, 20, 2000)
    send_all(conn, b'OK' + params)
    log('sent OK 1024x480@20 2000kbps')


def feedback_loop(conn):
    js = b'{"ver":"mock","ack":1}'
    while True:
        time.sleep(1.0)
        try:
            send_all(conn, b'\xaa\xbb\xcc\x0f\x00\x00\x00\x00' + struct.pack('<I', len(js)) + js)
        except Exception as error:
            log('feedback send failed: %r' % (error,))
            return


def handle_control(conn, addr):
    log('control connected %r' % (addr,))
    try:
        while True:
            head = recv_exact(conn, 2)
            if head is None:
                break
            if head != b'\x45\x59':
                log('control bad magic %r' % (head,))
                break
            lens = recv_exact(conn, 8)
            if lens is None:
                break
            json_len, extra_len = struct.unpack('>II', lens)
            body = recv_exact(conn, json_len + extra_len)
            if body is None:
                break
            log('control msg json=%r extra=%d' % (body[:json_len].decode('utf-8', 'replace'), extra_len))
    except Exception as error:
        log('control error %r' % (error,))
    finally:
        conn.close()
        log('control closed')


def handle_video(conn, addr):
    log('video connected %r' % (addr,))
    # Reset per-session negotiation/stats: the app opens a new video connection for each output session.
    with lock:
        state['params_sent'] = False
        state['frames'] = 0
        state['bytes'] = 0
        state['keys'] = 0
        state['last_ts'] = None
        state['last_stats'] = time.time()
        state['last_frames'] = 0
        state['last_bytes'] = 0
        state['max_frame'] = 0
        state['min_frame'] = 10**9
    threading.Thread(target=feedback_loop, args=(conn,), daemon=True).start()
    try:
        while True:
            header = recv_exact(conn, 12)
            if header is None:
                break
            if header[:3] != b'\xaa\xbb\xcc':
                log('video bad magic %r' % (header[:3],))
                break
            func = header[3]
            length = struct.unpack('<I', header[8:12])[0]
            payload = recv_exact(conn, length) if length else b''
            if payload is None:
                break
            if func == 4:
                log('func4 start payload=%s' % payload.hex())
                if not state['params_sent']:
                    state['params_sent'] = True
                    send_ok(conn)
            elif func == 6:
                log('func6 window payload=%s' % payload.hex())
            elif func == 5:
                log('func5 stop')
                break
            elif func == 0:
                if len(payload) < 4:
                    continue
                ts = struct.unpack('<I', payload[:4])[0]
                annex = payload[4:]
                nal_types = []
                i = 0
                while i + 4 <= len(annex):
                    if annex[i:i+3] == b'\x00\x00\x01':
                        sc = 3
                    elif annex[i:i+4] == b'\x00\x00\x00\x01':
                        sc = 4
                    else:
                        i += 1
                        continue
                    if i + sc < len(annex):
                        nal_types.append(annex[i+sc] & 0x1f)
                    i += sc + 1
                picture = any(t not in (7, 8) for t in nal_types)
                with lock:
                    state['bytes'] += length
                    if picture:
                        state['frames'] += 1
                        if 5 in nal_types:
                            state['keys'] += 1
                        if state['last_ts'] is not None:
                            state['intervals'].append(ts - state['last_ts'])
                        state['last_ts'] = ts
                        state['max_frame'] = max(state['max_frame'], length)
                        state['min_frame'] = min(state['min_frame'], length)
                    if state['frames'] <= 5 or 5 in nal_types:
                        log('func0 ts=%d len=%d types=%s' % (ts, length, nal_types))
                    now = time.time()
                    if now - state['last_stats'] >= 2:
                        dt = now - state['last_stats']
                        df = state['frames'] - state['last_frames']
                        db = state['bytes'] - state['last_bytes']
                        log('STATS frames=%d (+%.1f fps) bytes=%d (+%.1f kbps) keys=%d last_ts=%s max=%d min=%d' % (
                            state['frames'], df / dt, state['bytes'], db * 8 / dt / 1000,
                            state['keys'], state['last_ts'], state['max_frame'], state['min_frame']))
                        state['last_stats'] = now
                        state['last_frames'] = state['frames']
                        state['last_bytes'] = state['bytes']
            else:
                log('func%d len=%d' % (func, length))
    except Exception as error:
        log('video error %r' % (error,))
    finally:
        conn.close()
        log('video closed frames=%d bytes=%d keys=%d' % (state['frames'], state['bytes'], state['keys']))


def listener(port, handler):
    sock = socket.socket()
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((HOST, port))
    sock.listen(5)
    log('listening %d' % port)
    while True:
        conn, addr = sock.accept()
        threading.Thread(target=handler, args=(conn, addr), daemon=True).start()


if __name__ == '__main__':
    log('mock ZXMOTO dashboard starting')
    threading.Thread(target=listener, args=(CONTROL, handle_control), daemon=True).start()
    listener(VIDEO, handle_video)
