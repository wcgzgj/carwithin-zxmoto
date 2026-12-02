package com.example.carwithin;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 张雪 ZXMOTO 仪表线协议（Erya AVC 分支）。
 * 只做组帧/解帧，不依赖 Android API，便于用抓包夹具做 JVM 单测。
 *
 * 视频通道 TCP 11111：AA BB CC <func> 00000000 <LE32 len> <payload>
 * 控制通道 TCP 11113：45 59 <BE32 jsonLen> <BE32 extraLen> <json> <extra>
 *
 * func 0x00 视频：LE32 相对毫秒 + Annex B
 * func 0x04 开始投屏：LE16 短边 + LE16 长边（手机画布，长边上限 2560）
 * func 0x05 停止
 * func 0x06 窗口尺寸：LE16 宽 + LE16 高（手机横屏窗口像素）
 * func 0x0F 仪表反馈：0..49 字节文本，含 "ver"/"ack"/{"timestamp":N}
 * 仪表回复：OK + 11 字节参数；TP + 13 字节触控；AA BB CC 0F 反馈
 */
public final class ZxMotoProtocol {
    private ZxMotoProtocol() {}

    public static final int MAX_PAYLOAD = 2 * 1024 * 1024;
    public static final int MAX_LONG_EDGE = 2560;
    public static final int FUNC_VIDEO = 0, FUNC_START = 4, FUNC_STOP = 5, FUNC_WINDOW = 6;
    public static final int FUNC_JPEG = 7, FUNC_FEEDBACK = 15;

    public record Parameters(int portraitWidth, int portraitHeight, int width, int height,
                             int fps, int bitrateKbps) {}

    public enum Kind { PARAMETERS, TOUCH, FEEDBACK }

    public record Reply(Kind kind, Parameters parameters, String text, byte[] touch) {
        public static Reply parameters(Parameters p) { return new Reply(Kind.PARAMETERS, p, "", new byte[0]); }
        public static Reply touch(byte[] payload) { return new Reply(Kind.TOUCH, null, "", payload); }
        public static Reply feedback(String text) { return new Reply(Kind.FEEDBACK, null, text, new byte[0]); }
    }

    /** AA BB CC func 00 00 00 00 LE32(len) payload */
    public static byte[] packet(int function, byte[] payload) {
        if (payload == null) payload = new byte[0];
        if (payload.length > MAX_PAYLOAD) throw new IllegalArgumentException("ZXMOTO 载荷过长");
        byte[] out = new byte[12 + payload.length];
        out[0] = (byte) 0xAA; out[1] = (byte) 0xBB; out[2] = (byte) 0xCC; out[3] = (byte) function;
        out[8] = (byte) payload.length; out[9] = (byte) (payload.length >>> 8);
        out[10] = (byte) (payload.length >>> 16); out[11] = (byte) (payload.length >>> 24);
        System.arraycopy(payload, 0, out, 12, payload.length);
        return out;
    }

    /** 开始投屏：手机画布按长边 2560 缩放，尺寸按短边在前发送。 */
    public static byte[] start(int sourceWidth, int sourceHeight) {
        if (sourceWidth < 1 || sourceHeight < 1) throw new IllegalArgumentException("ZXMOTO 源画布尺寸异常");
        int shortEdge = Math.min(sourceWidth, sourceHeight);
        int longEdge = Math.max(sourceWidth, sourceHeight);
        if (longEdge > MAX_LONG_EDGE) {
            shortEdge = (shortEdge * MAX_LONG_EDGE / longEdge) & ~1;
            longEdge = MAX_LONG_EDGE;
        }
        return packet(FUNC_START, le16(shortEdge, longEdge));
    }

    /** 窗口尺寸单包：官方按「宽、高」原样发送，并连续发送正反两组。 */
    public static byte[] windowSize(int width, int height) {
        if (width < 1 || height < 1 || width > 65535 || height > 65535)
            throw new IllegalArgumentException("ZXMOTO 窗口尺寸异常");
        return packet(FUNC_WINDOW, le16(width, height));
    }

    /** 官方每 2 秒连续发送 (宽,高) 与 (高,宽) 两组尺寸。 */
    public static byte[][] windowPackets(int width, int height) {
        return new byte[][]{windowSize(width, height), windowSize(height, width)};
    }

    /** 一帧视频：LE32 相对毫秒前缀 + Annex B 访问单元。 */
    public static byte[] video(byte[] annexB, long milliseconds) {
        if (annexB == null || !hasStartCode(annexB)) throw new IllegalArgumentException("ZXMOTO H.264 缺少 Annex B 起始码");
        byte[] payload = new byte[4 + annexB.length];
        payload[0] = (byte) milliseconds; payload[1] = (byte) (milliseconds >>> 8);
        payload[2] = (byte) (milliseconds >>> 16); payload[3] = (byte) (milliseconds >>> 24);
        System.arraycopy(annexB, 0, payload, 4, annexB.length);
        return packet(FUNC_VIDEO, payload);
    }

    public static byte[] stop() { return packet(FUNC_STOP, new byte[0]); }

    /** 控制通道时间同步（45 59 帧）。 */
    public static byte[] timeSync(long epochSeconds, int timeZoneHours) {
        String json = "{\"data\":{\"timeZone\":\"" + timeZoneHours + "\",\"timestamp\":\"" + epochSeconds + "\"},\"fun\":\"time\"}";
        return control(json);
    }

    public static byte[] activate() { return control("{\"type\":\"1\",\"fun\":\"activate\"}"); }

    private static byte[] control(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[10 + body.length];
        out[0] = 0x45; out[1] = 0x59;
        out[2] = (byte) (body.length >>> 24); out[3] = (byte) (body.length >>> 16);
        out[4] = (byte) (body.length >>> 8); out[5] = (byte) body.length;
        System.arraycopy(body, 0, out, 10, body.length);
        return out;
    }

    /** 从视频通道读一条回复。"TP" 与 AA BB CC 0F 可以在同一次读中连续到达。 */
    public static Reply read(InputStream in) throws IOException {
        byte[] prefix = exact(in, 2);
        if (prefix[0] == 0x4F && prefix[1] == 0x4B) { // "OK"
            return Reply.parameters(parseParameters(exact(in, 11)));
        }
        if (prefix[0] == 0x54 && prefix[1] == 0x50) { // "TP"
            return Reply.touch(exact(in, 13));
        }
        if ((prefix[0] & 0xFF) != 0xAA || (prefix[1] & 0xFF) != 0xBB)
            throw new IOException("ZXMOTO 回复帧头不符：" + hex(prefix, 2));
        byte[] header = exact(in, 10); // CC 0F 00 00 00 00 LE32
        if ((header[0] & 0xFF) != 0xCC || (header[1] & 0xFF) != 0x0F)
            throw new IOException("ZXMOTO 未知功能码：" + hex(header, 2));
        int length = (header[6] & 0xFF) | ((header[7] & 0xFF) << 8) | ((header[8] & 0xFF) << 16) | ((header[9] & 0xFF) << 24);
        if (length < 0 || length > 4096) throw new IOException("ZXMOTO 反馈长度异常：" + length);
        return Reply.feedback(new String(exact(in, length), StandardCharsets.UTF_8));
    }

    /** OK 11 字节：竖屏宽/高、横屏宽/高（LE16，四舍五入到偶数）、帧率、码率 kbps。 */
    public static Parameters parseParameters(byte[] b) throws IOException {
        if (b.length != 11) throw new IOException("ZXMOTO OK 参数长度不符");
        int portraitWidth = even(u16(b, 0)), portraitHeight = even(u16(b, 2));
        int width = even(u16(b, 4)), height = even(u16(b, 6));
        int fps = b[8] & 0xFF, bitrateKbps = u16(b, 9);
        if (width < 16 || height < 16 || width > MAX_LONG_EDGE || height > MAX_LONG_EDGE)
            throw new IOException("ZXMOTO 仪表尺寸异常：" + width + "×" + height);
        if (fps < 1 || fps > 120) throw new IOException("ZXMOTO 帧率异常：" + fps);
        if (bitrateKbps < 1 || bitrateKbps > 20000) throw new IOException("ZXMOTO 码率异常：" + bitrateKbps);
        return new Parameters(portraitWidth, portraitHeight, width, height, fps, bitrateKbps);
    }

    /** 把编码器输出拆成「各自单独成包的参数集」和「其余访问单元」。 */
    public static void split(byte[] annexB, List<byte[]> parameterSets, ByteArrayOutputStream picture) {
        int at = 0;
        while (at < annexB.length) {
            int prefix = startCodeLength(annexB, at);
            if (prefix == 0) {
                if (at == 0) throw new IllegalArgumentException("ZXMOTO H.264 缺少 Annex B 起始码");
                picture.write(annexB, at, annexB.length - at);
                return;
            }
            int end = at + prefix + 1;
            while (end < annexB.length && startCodeLength(annexB, end) == 0) end++;
            int type = annexB[at + prefix] & 0x1F;
            byte[] unit = new byte[4 + end - at - prefix];
            unit[3] = 1;
            System.arraycopy(annexB, at + prefix, unit, 4, end - at - prefix);
            if (type == 7 || type == 8) parameterSets.add(unit);
            else picture.write(unit, 0, unit.length);
            at = end;
        }
    }

    public static byte[] exact(InputStream in, int count) throws IOException {
        byte[] b = new byte[count];
        int offset = 0;
        while (offset < count) {
            int n = in.read(b, offset, count - offset);
            if (n < 0) throw new EOFException("ZXMOTO 连接已关闭");
            offset += n;
        }
        return b;
    }

    private static byte[] le16(int first, int second) {
        return new byte[]{(byte) first, (byte) (first >>> 8), (byte) second, (byte) (second >>> 8)};
    }

    private static int u16(byte[] b, int at) { return (b[at] & 0xFF) | ((b[at + 1] & 0xFF) << 8); }

    private static int even(int value) { return (value + 1) & ~1; }

    private static boolean hasStartCode(byte[] b) { return startCodeLength(b, 0) > 0; }

    private static int startCodeLength(byte[] b, int i) {
        if (i + 2 < b.length && b[i] == 0 && b[i + 1] == 0) {
            if (b[i + 2] == 1) return 3;
            if (i + 3 < b.length && b[i + 2] == 0 && b[i + 3] == 1) return 4;
        }
        return 0;
    }

    /** 列出 Annex B 数据里的 NAL 类型，便于日志核对码流结构。 */
    public static String nalTypes(byte[] annexB) {
        List<byte[]> units = new ArrayList<>();
        ByteArrayOutputStream picture = new ByteArrayOutputStream();
        try {
            split(annexB, units, picture);
        } catch (Exception ignored) {
        }
        StringBuilder text = new StringBuilder();
        for (byte[] unit : units) {
            int at = startCodeLength(unit, 0);
            if (at > 0 && at < unit.length) {
                if (text.length() > 0) text.append(',');
                text.append(unit[at] & 0x1F);
            }
        }
        return text.length() == 0 ? "无" : text.toString();
    }

    public static String hex(byte[] b, int max) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(max, b.length); i++) s.append(String.format("%02x", b[i] & 0xFF));
        return s.toString();
    }
}
