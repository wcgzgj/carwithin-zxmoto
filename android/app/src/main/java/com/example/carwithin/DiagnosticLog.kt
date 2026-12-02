package com.example.carwithin

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * 持久化日志：进程被杀或崩溃后仍能在「分享日志」里看到现场。
 * 异步写入，单文件上限约 2 MB，超出后保留一份 .old。
 */
internal object DiagnosticLog {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "CarWithin.log").apply { isDaemon = true }
    }
    private val formatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
    private const val STREAM_LIMIT = 8L * 1024 * 1024
    @Volatile private var file: File? = null
    @Volatile private var stream: File? = null

    fun init(context: Context) {
        if (file != null) return
        synchronized(this) {
            if (file != null) return
            val dir = context.filesDir
            val target = File(dir, "carwithin.log")
            if (target.length() > 2 * 1024 * 1024) {
                val old = File(dir, "carwithin.old.log")
                runCatching { old.delete() }
                runCatching { target.renameTo(old) }
            }
            file = target
            stream = File(dir, "zxmoto.h264")
        }
    }

    /** 把实际发送的 H.264 码流落盘（上限 8MB），便于离线用 ffmpeg 校验。 */
    fun appendStream(bytes: ByteArray) {
        val target = stream ?: return
        runCatching {
            synchronized(this) {
                if (target.length() < STREAM_LIMIT) target.appendBytes(bytes)
            }
        }
    }

    private fun line(message: String): String =
        LocalDateTime.now().format(formatter) + " " + message

    fun append(message: String) {
        val target = file ?: return
        val text = line(message)
        executor.execute { runCatching { target.appendText(text + "\n") } }
    }

    /** 崩溃 handler 内使用：同步写入，尽量保证落地。 */
    fun appendNow(message: String) {
        val target = file ?: return
        runCatching { target.appendText(line(message) + "\n") }
    }

    fun tail(maxLines: Int): String {
        val target = file ?: return ""
        return runCatching {
            target.readLines().takeLast(maxLines).joinToString("\n")
        }.getOrDefault("")
    }
}
