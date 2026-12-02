package com.example.carwithin;

import org.junit.Test;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;

/** 夹具来自 500RR 抓包（xmz28/CarWithin#83 评论，capture_B_203531.pcap records 455–494）。 */
public class ZxMotoProtocolTest {
    private static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        return out;
    }
    private static byte[] tail(byte[] data, int from) { return Arrays.copyOfRange(data, from, data.length); }

    private static final byte[] RECORD455 = hex("aabbcc040000000004000000c804000a");
    private static final byte[] RECORD456 = hex("4f4b20039001200390011ed007");
    private static final byte[] RECORD479 = hex("45590000003f000000007b2264617461223a7b2274696d655a6f6e65223a2238222c2274696d657374616d70223a2231373935373832393437227d2c2266756e223a2274696d65227d");
    private static final byte[] RECORD485 = hex("aabbcc00000000001900000022030000000000016764001eacb406419d3505060506d0a135");
    private static final byte[] RECORD486 = hex("aabbcc00000000000d000000220300000000000168ee06f2c0");
    private static final byte[] RECORD487 = hex("aabbcc060000000004000000c00ba005");
    private static final byte[] RECORD492 = hex("aabbcc000000000069000000620300000000000165b8415fec837a5c2107f82e3637dd31e15940815bdc443dc95f0500000300000300000300000302decfeb706b40000de00df01e2047c0b402780c002dc0f004881880000003000003000003000003000003000003000003000003000003000808");
    private static final byte[] RECORD494 = hex("aabbcc000000000054000000840300000000000141e223bfb8fe880a5630aa3800d685e2e9fa6cbd835f6033bc9129aabfaabcca9cba07cc20ca6a8e199a80be4d375a358ab29d98165b5d7dd9a44854265be8341c9ebe0689100325824b61c0");

    @Test public void startCapsSourceCanvasAt2560() {
        assertArrayEquals(RECORD455, ZxMotoProtocol.start(1440, 3008));
    }

    @Test public void okReplyCarriesPortraitAndLandscapeSizes() throws Exception {
        ZxMotoProtocol.Parameters p = ZxMotoProtocol.parseParameters(tail(RECORD456, 2));
        assertEquals(800, p.portraitWidth());
        assertEquals(400, p.portraitHeight());
        assertEquals(800, p.width());
        assertEquals(400, p.height());
        assertEquals(30, p.fps());
        assertEquals(2000, p.bitrateKbps());
    }

    @Test public void windowReportPutsLongEdgeFirst() {
        assertArrayEquals(RECORD487, ZxMotoProtocol.windowSize(3008, 1440));
        assertArrayEquals(RECORD487, ZxMotoProtocol.windowPackets(1440, 3008)[1]);
    }

    @Test public void timeSyncMatchesCaptureByteForByte() {
        assertArrayEquals(RECORD479, ZxMotoProtocol.timeSync(1795782947L, 8));
    }

    @Test public void videoFramesPrefixRelativeMilliseconds() {
        assertArrayEquals(RECORD485, ZxMotoProtocol.video(tail(RECORD485, 16), 802));
        assertArrayEquals(RECORD486, ZxMotoProtocol.video(tail(RECORD486, 16), 802));
        assertArrayEquals(RECORD492, ZxMotoProtocol.video(tail(RECORD492, 16), 866));
        assertArrayEquals(RECORD494, ZxMotoProtocol.video(tail(RECORD494, 16), 900));
        assertArrayEquals(hex("aabbcc050000000000000000"), ZxMotoProtocol.stop());
    }

    @Test public void parameterSetsStaySeparateFromPicture() throws Exception {
        ByteArrayOutputStream merged = new ByteArrayOutputStream();
        merged.write(tail(RECORD485, 16));
        merged.write(tail(RECORD486, 16));
        merged.write(tail(RECORD492, 16));
        List<byte[]> sets = new ArrayList<>();
        ByteArrayOutputStream picture = new ByteArrayOutputStream();
        ZxMotoProtocol.split(merged.toByteArray(), sets, picture);
        assertEquals(2, sets.size());
        assertArrayEquals(tail(RECORD492, 16), picture.toByteArray());
    }

    @Test public void touchAndFeedbackCanArriveInOneRead() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(hex("5450" + "00".repeat(13)));
        stream.write(RECORD456);
        stream.write(hex("aabbcc0f00000000090000007b2261636b223a317d"));
        InputStream in = new ByteArrayInputStream(stream.toByteArray());
        ZxMotoProtocol.Reply touch = ZxMotoProtocol.read(in);
        assertEquals(ZxMotoProtocol.Kind.TOUCH, touch.kind());
        assertEquals(13, touch.touch().length);
        ZxMotoProtocol.Reply ok = ZxMotoProtocol.read(in);
        assertEquals(ZxMotoProtocol.Kind.PARAMETERS, ok.kind());
        ZxMotoProtocol.Reply feedback = ZxMotoProtocol.read(in);
        assertEquals(ZxMotoProtocol.Kind.FEEDBACK, feedback.kind());
        assertEquals("{\"ack\":1}", feedback.text());
        assertEquals(-1, in.read());
    }

    @Test(expected = IOException.class) public void corruptPrefixIsRejected() throws Exception {
        ZxMotoProtocol.read(new ByteArrayInputStream(hex("004f0000")));
    }

    @Test public void zxmotoProfileAddsTransportWithoutBreakingEncodedDefaults() {
        StreamProfile profile = StreamProfile.zxmoto();
        assertEquals(StreamProfile.Transport.ZXMOTO_TCP, profile.transport());
        assertEquals(profile, StreamProfile.decode(profile.encode()));
        assertEquals(StreamProfile.Transport.DIRECT, StreamProfile.decode("480,272,10,1500000,0,0,1,80").transport());
        assertEquals(11111, profile.zxmotoVideoPort());
        assertEquals(11113, profile.zxmotoControlPort());
    }
}
