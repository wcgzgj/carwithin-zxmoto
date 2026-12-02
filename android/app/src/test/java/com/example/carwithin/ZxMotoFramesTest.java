package com.example.carwithin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class ZxMotoFramesTest {
    private static final byte[] SPS = new byte[]{0, 0, 0, 1, 0x67, 0x64, 0, 0x1f, 0x11, 0x22};
    private static final byte[] PPS = new byte[]{0, 0, 0, 1, 0x68, (byte) 0xee, 0x06};
    private static final byte[] IDR = new byte[]{0, 0, 0, 1, 0x65, (byte) 0xb8, 0x40, 0x01, 0x02};
    private static final byte[] P = new byte[]{0, 0, 0, 1, 0x41, (byte) 0xe2, 0x23, 0x03};

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }

    @Test public void firstKeyframeCarriesParameterSets() {
        List<byte[]> packets = new ArrayList<>();
        ZxMotoFrames.buildInto(join(SPS, PPS, IDR), true, true, 10, packets, new ByteArrayOutputStream());
        assertEquals(3, packets.size());
        assertTrue(contains(packets.get(0), SPS));
        assertTrue(contains(packets.get(1), PPS));
        assertTrue(contains(packets.get(2), IDR));
    }

    @Test public void laterKeyframesDoNotRepeatParameterSets() {
        List<byte[]> packets = new ArrayList<>();
        ZxMotoFrames.buildInto(join(SPS, PPS, IDR), true, false, 2100, packets, new ByteArrayOutputStream());
        assertEquals("关键帧只发图像", 1, packets.size());
        assertTrue(contains(packets.get(0), IDR));
    }

    @Test public void laterKeyframeWithoutParameterSetsIsSent() {
        List<byte[]> packets = new ArrayList<>();
        ZxMotoFrames.buildInto(IDR, true, false, 1000, packets, new ByteArrayOutputStream());
        assertEquals("后续关键帧只发 IDR", 1, packets.size());
        assertTrue(contains(packets.get(0), IDR));
    }

    @Test public void pFrameIsSinglePacket() {
        List<byte[]> packets = new ArrayList<>();
        ZxMotoFrames.buildInto(P, false, false, 2160, packets, new ByteArrayOutputStream());
        assertEquals(1, packets.size());
        assertTrue(contains(packets.get(0), P));
    }

    private static boolean contains(byte[] packet, byte[] body) {
        byte[] payload = java.util.Arrays.copyOfRange(packet, 16, packet.length);
        return java.util.Arrays.equals(payload, body);
    }
}
