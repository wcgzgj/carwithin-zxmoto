package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Network
import java.net.Inet4Address

internal enum class InstrumentModel(val title: String, val profile: StreamProfile) {
    NINEBOT_JPEG("九号 4.3 寸", StreamProfile.jpeg43()),
    NINEBOT_FIVE("九号 5 寸", StreamProfile.defaults()),
    NINEBOT_SEVEN("九号 7 寸（实验）", StreamProfile.sevenInch()),
    TAILING("台铃 4.3 寸", StreamProfile.tailing43()),
    ZEEHO("极核 6.2 寸", StreamProfile.zeeho62()),
    ZXMOTO("张雪 820（实验）", StreamProfile.zxmoto()),
    ZXMOTO_500("张雪 500RR", StreamProfile.zxmoto500());

    /** 张雪由手机连仪表热点后主动建 TCP，不走 Wi-Fi Direct。 */
    val directTcp get() = this == ZXMOTO || this == ZXMOTO_500
    val supportsVehicleBle get() = this == NINEBOT_JPEG || this == NINEBOT_FIVE || this == NINEBOT_SEVEN

    fun matches(name: String?) = when (this) {
        NINEBOT_SEVEN -> name?.matches(Regex("DIRECT-[A-Za-z0-9]{8}")) == true
        TAILING -> DeviceCatalog.tailingCandidate(name)
        ZEEHO -> DeviceCatalog.zeehoCandidate(name)
        ZXMOTO, ZXMOTO_500 -> !name.isNullOrBlank()
        else -> DeviceCatalog.ninebotCandidate(name)
    }
}

/** The decoder owns its input bitmap. Copy once only for an active instrument output. */
internal class VideoPreview {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var serial = 0L

    @Synchronized
    fun update(frame: Bitmap) {
        val previous = bitmap
        val target = if (previous?.width == frame.width && previous.height == frame.height) {
            previous
        } else {
            previous?.recycle()
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        }
        Canvas(target).drawBitmap(frame, 0f, 0f, paint)
        serial++
    }

    @Synchronized
    fun clear() {
        bitmap?.recycle()
        bitmap = null
        serial++
    }

    fun source(profile: StreamProfile, displayArea: OutputDisplayArea): MirrorSession.FrameSource = object : MirrorSession.FrameSource {
        private var drawn = -1L
        private var fresh = false
        private var updates = 0L
        private var targetWidth = 0
        private var targetHeight = 0
        private val area = RectF()

        /** 仪表协商出的编码尺寸可能和预设不同，按比例重映射显示区域。 */
        override fun retarget(width: Int, height: Int) {
            synchronized(this@VideoPreview) {
                if (width == targetWidth && height == targetHeight) return
                targetWidth = width
                targetHeight = height
                drawn = -1L
            }
        }

        override fun draw(canvas: Canvas, paint: Paint, frame: Int): Boolean = synchronized(this@VideoPreview) {
            val picture = bitmap ?: return@synchronized false
            if (drawn != serial) {
                val width = if (targetWidth > 0) targetWidth else canvas.width
                val height = if (targetHeight > 0) targetHeight else canvas.height
                val sx = width.toFloat() / profile.width()
                val sy = height.toFloat() / profile.height()
                val left = (displayArea.left * sx).toInt()
                val right = (displayArea.right * sx).toInt()
                val top = (displayArea.top * sy).toInt()
                val bottom = (displayArea.bottom * sy).toInt()
                val usableWidth = width - left - right
                val usableHeight = height - top - bottom
                val bounds = profile.rect(picture.width, picture.height, usableWidth, usableHeight)
                area.set(left + bounds[0], top + bounds[1], left + bounds[2], top + bounds[3])
                canvas.drawColor(Color.BLACK)
                canvas.save()
                canvas.clipRect(left, top, width - right, height - bottom)
                canvas.drawBitmap(picture, null, area, this@VideoPreview.paint)
                canvas.restore()
                drawn = serial
                fresh = true
                updates++
            }
            true
        }

        override fun hasFreshFrame(): Boolean = synchronized(this@VideoPreview) {
            bitmap != null && (drawn != serial || fresh)
        }
        override fun freshFrame() = fresh
        override fun freshFrames() = updates
        override fun submitted() { fresh = false }
    }
}

/**
 * 一路仪表输出。P2P 仪表传 [route]；张雪这类直连仪表传 [direct] + [directNetwork]，
 * 并用 CarLife 画布尺寸作为启动协商的源尺寸。
 */
internal class InstrumentOutput(
    context: Context,
    route: P2pController.Route?,
    direct: Inet4Address?,
    directNetwork: Network?,
    profile: StreamProfile,
    preview: VideoPreview?,
    displayArea: OutputDisplayArea,
    sourceWidth: Int,
    sourceHeight: Int,
    sourceFps: java.util.function.IntSupplier,
    hardwareInput: Boolean = false,
    onHardwareSurface: ((android.view.Surface) -> Boolean)? = null,
    onHardwareFallback: (() -> Unit)? = null,
    onStatus: (String) -> Unit,
    onLog: (String) -> Unit,
    onFinished: (String?) -> Unit,
) {
    /** 硬解直通时内容在编码画布上的目标矩形；软解路径由 VideoPreview 自己画黑边。 */
    private val hardwareRect: android.graphics.Rect? = if (hardwareInput) {
        val usableWidth = (profile.width() - displayArea.left - displayArea.right).coerceAtLeast(1)
        val usableHeight = (profile.height() - displayArea.top - displayArea.bottom).coerceAtLeast(1)
        val bounds = profile.rect(sourceWidth, sourceHeight, usableWidth, usableHeight)
        android.graphics.Rect(
            displayArea.left + bounds[0].toInt(),
            displayArea.top + bounds[1].toInt(),
            displayArea.left + bounds[2].toInt(),
            displayArea.top + bounds[3].toInt(),
        )
    } else null

    private val listener = object : MirrorSession.Listener {
        override fun log(message: String) {
            if (!message.startsWith("FPS：") && !message.startsWith("手机耗时") &&
                !message.startsWith("新来源帧") && !message.startsWith("封包/发送") &&
                !message.startsWith("节奏：") && !message.startsWith("RTCP #") &&
                !message.startsWith("KCP待确认")) onLog(message)
        }

        override fun stats(message: String) = onStatus(message)
        override fun finished() = onFinished(null)
        override fun finished(reason: String?) = onFinished(reason)
        override fun onHardwareSurface(surface: android.view.Surface): Boolean =
            onHardwareSurface?.invoke(surface) ?: false
        override fun onHardwareFallback() { onHardwareFallback?.invoke() }
    }

    private val session = if (profile.transport() == StreamProfile.Transport.ZXMOTO_TCP) {
        // 张雪：官方 App 走 Wi-Fi Direct（P2P），组主地址即仪表；手动地址作为备用。
        val remote = direct ?: route?.remote()
        requireNotNull(remote) { "张雪仪表地址未就绪" }
        MirrorSession(
            context, remote, directNetwork ?: route?.network(), sourceWidth, sourceHeight, sourceFps, hardwareInput,
            hardwareRect, profile, preview?.source(profile, displayArea), listener,
        )
    } else {
        MirrorSession(
            context, requireNotNull(route), null, false,
            profile, preview?.source(profile, displayArea), listener,
        )
    }

    fun run() = session.run()
    fun stop() = session.stop()
    fun lastSendAt(): Long = session.lastSendAt()
    fun readyAt(): Long = session.readyAt()
    fun disableHardwareInput() = session.disableHardwareInput()
    fun setPreviewSurface(surface: android.view.Surface?) = session.setPreviewSurface(surface)
    fun previewActive(): Boolean = session.previewActive()

    companion object {
        const val WIDTH = 848
        const val HEIGHT = 480
        const val FPS = 20
    }
}
