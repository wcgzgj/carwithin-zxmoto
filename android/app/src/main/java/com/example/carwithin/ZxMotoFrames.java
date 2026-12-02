package com.example.carwithin;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * 把一帧 Annex-B 访问单元拆成 ZXMOTO 视频包。
 * 单独成类是为了能用单测锁住“参数集只发一次”这条规则（曾经在 MirrorSession 里静默失效）。
 */
public final class ZxMotoFrames {
    private ZxMotoFrames() {}

    /**
     * @param accessUnit 编码器输出的一帧（关键帧可能已包含 SPS/PPS）
     * @param key        是否关键帧
     * @param includeSets 是否随本帧发送参数集；非首次关键帧必须为 false
     * @param milliseconds 相对会话开始的毫秒
     */
    public static void buildInto(byte[] accessUnit, boolean key, boolean includeSets, long milliseconds,
                                 List<byte[]> packets, ByteArrayOutputStream picture) {
        packets.clear();
        picture.reset();
        if (!key) {
            packets.add(ZxMotoProtocol.video(accessUnit, milliseconds));
            return;
        }
        List<byte[]> sets = new java.util.ArrayList<>();
        ZxMotoProtocol.split(accessUnit, sets, picture);
        if (includeSets) {
            for (byte[] set : sets) {
                packets.add(ZxMotoProtocol.video(set, milliseconds));
            }
        }
        if (picture.size() > 0) {
            packets.add(ZxMotoProtocol.video(picture.toByteArray(), milliseconds));
        }
    }
}
