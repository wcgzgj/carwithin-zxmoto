package com.example.carwithin;

import android.net.Network;
import android.os.SystemClock;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 张雪 ZXMOTO（Erya AVC 分支）TCP 会话。手机是客户端：
 * 控制通道 TCP 11113 收 45 59 JSON 帧；视频通道 TCP 11111 发 AA BB CC 帧。
 * 仪表的 OK 参数、TP 触控和 0x0F 心跳都从视频通道回来。
 */
final class ZxMotoConnection implements AutoCloseable {
    private static final int START_RETRY_MS = 500;
    private static final long NEGOTIATE_TIMEOUT_MS = 10_000;
    private static final long FEEDBACK_TIMEOUT_MS = 12_000;

    private final Inet4Address remote;
    private final Network network;
    private final int sourceWidth, sourceHeight, videoPort, controlPort;
    private final MirrorSession.Listener listener;
    private final ReentrantLock writeLock = new ReentrantLock();
    private final Object closeLock = new Object();

    private volatile Socket videoSocket, controlSocket;
    private volatile boolean closed;
    private volatile IOException failure;
    private volatile boolean heartbeatSeen;
    private volatile long lastFeedback;
    private long began;
    private volatile long carTime;
    private volatile long carTimeAt;
    private static final java.util.regex.Pattern TIMESTAMP =
        java.util.regex.Pattern.compile("\"timestamp\"\\s*:\\s*\"?(\\d+)");
    private ZxMotoProtocol.Parameters parameters;

    ZxMotoConnection(Inet4Address remote, Network network,
                     int sourceWidth, int sourceHeight, int videoPort, int controlPort,
                     MirrorSession.Listener listener) {
        this.remote = remote; this.network = network;
        this.sourceWidth = sourceWidth; this.sourceHeight = sourceHeight;
        this.videoPort = videoPort; this.controlPort = controlPort;
        this.listener = listener;
    }

    ZxMotoProtocol.Parameters start() throws IOException {
        began = SystemClock.elapsedRealtime();
        lastFeedback = began;
        startControlChannel();
        Socket video = connect(videoPort);
        videoSocket = video;
        CountDownLatch negotiated = new CountDownLatch(1);
        readFeedback(video, negotiated);
        long deadline = began + NEGOTIATE_TIMEOUT_MS;
        while (!closed && failure == null && negotiated.getCount() != 0) {
            if (SystemClock.elapsedRealtime() >= deadline) break;
            try {
                write(video, ZxMotoProtocol.start(sourceWidth, sourceHeight));
            } catch (IOException error) {
                throw failure = error;
            }
            try {
                if (negotiated.await(START_RETRY_MS, TimeUnit.MILLISECONDS)) break;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("ZXMOTO 协商被中断", interrupted);
            }
        }
        if (failure != null) throw failure;
        if (parameters == null) throw new IOException("仪表未返回画面参数（" + remote.getHostAddress() + ":" + videoPort + "）：若刚卡过，请在车机上退出并重新进入手机互联页面再试");
        Socket control = controlSocket;
        if (control != null) {
            try {
                write(control, ZxMotoProtocol.activate());
            } catch (IOException error) {
                listener.log("ZXMOTO 激活消息发送失败：" + error.getMessage());
            }
        }
        return parameters;
    }

    /** 控制通道只做诊断与激活；仪表没开 11113 时按 iOS 的行为继续走视频通道。 */
    private void startControlChannel() {
        try {
            Socket control = connect(controlPort);
            controlSocket = control;
            long zone = java.util.TimeZone.getDefault().getRawOffset() / 3_600_000L;
            write(control, ZxMotoProtocol.timeSync(System.currentTimeMillis() / 1000, (int) zone));
            readControl(control);
            listener.log("ZXMOTO 控制通道已连接 " + remote.getHostAddress() + ":" + controlPort);
        } catch (IOException error) {
            Socket failed = controlSocket;
            controlSocket = null;
            if (failed != null) try { failed.close(); } catch (IOException ignored) {}
            listener.log("ZXMOTO 控制通道 " + controlPort + " 不可用，继续视频通道：" + error.getMessage());
        }
    }

    /** 0x06：周期上报手机窗口像素（长边在前），官方抓包为每 2 秒。 */
    void sendWindow(int width, int height) throws IOException {
        send(ZxMotoProtocol.windowPackets(width, height));
    }

    /** 关键帧时参数集各自成包，画面单独一包；一次 write 保证访问单元连续。 */
    void send(byte[]... packets) throws IOException {
        checkHealth();
        writeLock.lock();
        try {
            if (closed) throw new IOException("ZXMOTO 会话已停止");
            Socket socket = videoSocket;
            if (socket == null) throw new IOException("ZXMOTO 视频通道未连接");
            OutputStream out = socket.getOutputStream();
            for (byte[] packet : packets) out.write(packet);
            out.flush();
        } finally {
            writeLock.unlock();
        }
    }

    /** 仪表回传的播放时间戳；为 0 表示还没收到，调用方不应据此判断延迟。 */
    long lagFromCar(long elapsedMs) {
        long reference = carTime;
        // 时间戳必须是最近收到的，否则仪表只发过一次时会误判延迟并一直只发关键帧。
        if (reference == 0 || SystemClock.elapsedRealtime() - carTimeAt > 2_000) return -1;
        return Math.abs(elapsedMs - reference);
    }

    void checkHealth() throws IOException {
        if (closed) throw new IOException("ZXMOTO 会话已停止");
        if (failure != null) throw failure;
        if (heartbeatSeen && SystemClock.elapsedRealtime() - lastFeedback > FEEDBACK_TIMEOUT_MS)
            throw new IOException("ZXMOTO 仪表心跳超时");
    }

    /** 调用方可能是主线程：这里不等待可能被阻塞的写锁，只做标记并异步收尾。 */
    public void close() {
        Socket video, control;
        synchronized (closeLock) {
            if (closed) return;
            closed = true;
            video = videoSocket; control = controlSocket;
            videoSocket = null; controlSocket = null;
        }
        Thread stopper = new Thread(() -> {
            if (video != null) {
                boolean locked = false;
                try {
                    locked = writeLock.tryLock(150, TimeUnit.MILLISECONDS);
                    if (locked && !video.isClosed()) {
                        OutputStream out = video.getOutputStream();
                        out.write(ZxMotoProtocol.stop());
                        out.flush();
                        listener.log("ZXMOTO 已发送停止包");
                    }
                } catch (Exception error) {
                    listener.log("ZXMOTO 停止包发送失败：" + error.getMessage());
                } finally {
                    if (locked) writeLock.unlock();
                }
                try { video.close(); } catch (Exception ignored) {}
            }
            if (control != null) try { control.close(); } catch (Exception ignored) {}
        }, "CarWithin.zxmoto.stop");
        stopper.setDaemon(true);
        stopper.start();
    }

    private Socket connect(int port) throws IOException {
        // 先尝试把本地地址钉在车机同网段的接口（p2p0/热点），再绑定 Network。
        // 这样即使系统里有 VPN 策略路由，SYN 也会从 p2p0 发出。
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            Socket socket = new Socket();
            try {
                Inet4Address local = attempt == 0 ? localAddressFor(remote) : null;
                if (local != null) {
                    socket.bind(new InetSocketAddress(local, 0));
                    listener.log("ZXMOTO 本地地址 " + local.getHostAddress() + ":" + port);
                }
                if (network != null && attempt < 2) network.bindSocket(socket);
                listener.log("ZXMOTO 连接 " + remote.getHostAddress() + ":" + port
                    + "，尝试 " + (attempt + 1) + "/3，网络="
                    + (network == null || attempt == 2 ? "默认" : network.toString()));
                socket.connect(new InetSocketAddress(remote, port), 3_000);
                socket.setSoTimeout(0);
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                socket.setSendBufferSize(512 * 1024);
                listener.log("ZXMOTO 已连接 " + remote.getHostAddress() + ":" + port);
                return socket;
            } catch (IOException error) {
                last = error;
                try { socket.close(); } catch (IOException ignored) {}
            }
        }
        throw new IOException("连接仪表 " + remote.getHostAddress() + ":" + port + " 失败："
            + (last == null ? "未知错误" : last.getMessage()), last);
    }

    /** 找与车机同一网段的本地 IPv4（p2p0 优先），用于钉住出口接口。 */
    private Inet4Address localAddressFor(Inet4Address target) {
        byte[] t = target.getAddress();
        Inet4Address fallback = null;
        try {
            for (java.net.NetworkInterface nif : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp()) continue;
                for (java.net.InterfaceAddress ifa : nif.getInterfaceAddresses()) {
                    java.net.InetAddress address = ifa.getAddress();
                    if (!(address instanceof Inet4Address)) continue;
                    int prefix = ifa.getNetworkPrefixLength();
                    if (prefix <= 0 || prefix > 32) continue;
                    int mask = prefix == 32 ? -1 : ~((1 << (32 - prefix)) - 1);
                    byte[] a = address.getAddress();
                    int av = ((a[0] & 0xFF) << 24) | ((a[1] & 0xFF) << 16) | ((a[2] & 0xFF) << 8) | (a[3] & 0xFF);
                    int tv = ((t[0] & 0xFF) << 24) | ((t[1] & 0xFF) << 16) | ((t[2] & 0xFF) << 8) | (t[3] & 0xFF);
                    if ((av & mask) != (tv & mask)) continue;
                    Inet4Address candidate = (Inet4Address) address;
                    if (nif.getName() != null && nif.getName().startsWith("p2p")) return candidate;
                    if (fallback == null) fallback = candidate;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    /** SO_TIMEOUT 只影响读；读写线程共用 socket，写路径不得改动它。 */
    private void write(Socket socket, byte[] data) throws IOException {
        socket.getOutputStream().write(data);
        socket.getOutputStream().flush();
    }

    private void readFeedback(Socket video, CountDownLatch negotiated) {
        Thread thread = new Thread(() -> {
            try {
                InputStream in = video.getInputStream();
                while (!closed) {
                    ZxMotoProtocol.Reply reply = ZxMotoProtocol.read(in);
                    if (reply.kind() == ZxMotoProtocol.Kind.PARAMETERS) {
                        parameters = reply.parameters();
                        negotiated.countDown();
                    } else if (reply.kind() == ZxMotoProtocol.Kind.TOUCH) {
                        listener.log("ZXMOTO 触控 " + ZxMotoProtocol.hex(reply.touch(), 13) + "（暂不转发）");
                    } else {
                        String text = reply.text();
                        java.util.regex.Matcher match = TIMESTAMP.matcher(text);
                        if (match.find()) {
                            try {
                                carTime = Long.parseLong(match.group(1));
                                carTimeAt = SystemClock.elapsedRealtime();
                                lastFeedback = carTimeAt;
                                if (!heartbeatSeen) listener.log("ZXMOTO 收到仪表时间戳 " + carTime);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        if (text.contains("ver")) {
                            heartbeatSeen = true;
                            lastFeedback = SystemClock.elapsedRealtime();
                        } else if (text.contains("ack") || text.contains("timestamp")) {
                            lastFeedback = SystemClock.elapsedRealtime();
                        } else {
                            listener.log("ZXMOTO 反馈 " + text);
                        }
                    }
                }
            } catch (Exception error) {
                if (!closed) fail(error instanceof IOException ? (IOException) error : new IOException(error));
            }
        }, "CarWithin.zxmoto.video");
        thread.setDaemon(true);
        thread.start();
    }

    private void readControl(Socket control) {
        Thread thread = new Thread(() -> {
            try {
                InputStream in = control.getInputStream();
                while (!closed) {
                    int first = in.read();
                    if (first < 0) {
                        if (!closed) listener.log("ZXMOTO 控制通道已关闭（仪表端 EOF）");
                        return;
                    }
                    if (first != 0x45) continue;
                    int second = in.read();
                    if (second < 0) {
                        if (!closed) listener.log("ZXMOTO 控制通道已关闭（仪表端 EOF）");
                        return;
                    }
                    if (second != 0x59) continue;
                    byte[] head = ZxMotoProtocol.exact(in, 8);
                    int jsonLength = ((head[0] & 0xFF) << 24) | ((head[1] & 0xFF) << 16) | ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
                    int extraLength = ((head[4] & 0xFF) << 24) | ((head[5] & 0xFF) << 16) | ((head[6] & 0xFF) << 8) | (head[7] & 0xFF);
                    if (jsonLength < 0 || jsonLength > 64 * 1_024 || extraLength < 0 || extraLength > 64 * 1_024) {
                        throw new IOException("ZXMOTO 控制帧长度异常");
                    }
                    byte[] body = ZxMotoProtocol.exact(in, jsonLength + extraLength);
                    listener.log("ZXMOTO 消息 " + new String(body, 0, jsonLength, StandardCharsets.UTF_8));
                }
            } catch (Exception error) {
                // 控制通道只做信息同步，坏了不应连带关闭视频会话。
                if (!closed) listener.log("ZXMOTO 控制通道读取结束：" + error.getMessage());
            }
        }, "CarWithin.zxmoto.control");
        thread.setDaemon(true);
        thread.start();
    }

    private void fail(IOException error) {
        if (failure == null) failure = error;
        Socket video = videoSocket, control = controlSocket;
        if (video != null) try { video.close(); } catch (IOException ignored) {}
        if (control != null) try { control.close(); } catch (IOException ignored) {}
    }
}
