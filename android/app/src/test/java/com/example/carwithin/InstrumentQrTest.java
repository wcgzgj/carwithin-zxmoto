package com.example.carwithin;

import org.junit.Test;

import static org.junit.Assert.*;

/** 张雪车机二维码实测样例（2026-12-02）。 */
public class InstrumentQrTest {
    private static final String ZXMOTO = "http://zxjc.cqzxmoto.com:8081/zx?device=EY_DC0D309C0619"
        + "&ssid=ZXMOTO-9C0619&pwd=REDACTED&name=ZXMOTO-9C0619&mac=EY_DC0D309C0619"
        + "&IP=192.168.21.1&key=REDACTED";

    @Test public void parsesZxmotoQr() {
        InstrumentQr qr = InstrumentQrParser.INSTANCE.parse(ZXMOTO);
        assertNotNull(qr);
        assertEquals("ZXMOTO-9C0619", qr.getSsid());
        assertEquals("REDACTED", qr.getPassword());
        assertEquals("192.168.21.1", qr.getAddress());
        assertEquals("ZXMOTO-9C0619", qr.getName());
        assertEquals("REDACTED", qr.getKey());
    }

    @Test public void parsesWifiQrWithEscapes() {
        InstrumentQr qr = InstrumentQrParser.INSTANCE.parse("WIFI:T:WPA;S:ZXMOTO-9C0619;P:REDACTED;;");
        assertNotNull(qr);
        assertEquals("ZXMOTO-9C0619", qr.getSsid());
        assertEquals("REDACTED", qr.getPassword());
        assertNull(qr.getAddress());
    }

    @Test public void rejectsUnrelatedText() {
        assertNull(InstrumentQrParser.INSTANCE.parse("https://example.com/download"));
        assertNull(InstrumentQrParser.INSTANCE.parse("hello world"));
        assertNull(InstrumentQrParser.INSTANCE.parse(""));
    }
}
