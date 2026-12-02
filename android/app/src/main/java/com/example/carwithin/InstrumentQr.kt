package com.example.carwithin

import java.net.URI
import java.net.URLDecoder

/** 车机二维码里能拿到的连接信息（张雪/亿连用的是 URL 查询参数）。 */
internal data class InstrumentQr(
    val ssid: String? = null,
    val password: String? = null,
    val address: String? = null,
    val name: String? = null,
    val key: String? = null,
)

internal object InstrumentQrParser {
    /**
     * 已确认的张雪二维码样例：
     * http://zxjc.cqzxmoto.com:8081/zx?device=EY_DC0D309C0619&ssid=ZXMOTO-9C0619
     *   &pwd=REDACTED&name=ZXMOTO-9C0619&mac=EY_DC0D309C0619&IP=192.168.21.1&key=...
     * 同时兼容标准 Wi-Fi 二维码 WIFI:T:WPA;S:...;P:...;;
     */
    fun parse(text: String): InstrumentQr? {
        val raw = text.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("WIFI:", ignoreCase = true)) return parseWifi(raw)
        val query = when {
            raw.startsWith("http", ignoreCase = true) ->
                runCatching { URI(raw).rawQuery }.getOrNull()
            raw.contains('=') -> raw
            else -> null
        } ?: return null
        val params = query.split('&').mapNotNull { pair ->
            val at = pair.indexOf('=')
            if (at <= 0) null
            else decode(pair.substring(0, at)).trim() to decode(pair.substring(at + 1)).trim()
        }.toMap()
        val ssid = params["ssid"] ?: params["SSID"] ?: params["s"]
        val password = params["pwd"] ?: params["password"] ?: params["P"]
        val address = params["IP"] ?: params["ip"]
        val name = params["name"] ?: params["device"] ?: params["p2pName"]
        val key = params["key"]
        if (ssid.isNullOrBlank() && address.isNullOrBlank()) return null
        return InstrumentQr(
            ssid = ssid?.takeIf { it.isNotBlank() },
            password = password?.takeIf { it.isNotEmpty() },
            address = address?.takeIf { it.isNotBlank() },
            name = name?.takeIf { it.isNotBlank() },
            key = key?.takeIf { it.isNotBlank() },
        )
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun parseWifi(raw: String): InstrumentQr? {
        val fields = linkedMapOf<String, String>()
        val body = raw.substringAfter(':', "").removeSuffix(";;")
        val value = StringBuilder()
        var key: String? = null
        var escaped = false
        for (ch in body) {
            when {
                escaped -> { value.append(ch); escaped = false }
                ch == '\\' -> escaped = true
                ch == ';' -> {
                    if (key != null) fields[key] = value.toString()
                    key = null
                    value.clear()
                }
                ch == ':' && key == null -> {
                    key = value.toString().trim()
                    value.clear()
                }
                else -> value.append(ch)
            }
        }
        if (key != null) fields[key!!] = value.toString()
        val ssid = fields["S"] ?: return null
        return InstrumentQr(ssid = ssid, password = fields["P"])
    }
}
