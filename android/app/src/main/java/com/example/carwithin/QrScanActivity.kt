package com.example.carwithin

import android.graphics.Color
import android.util.Log
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/**
 * zxing 默认扫码页不支持缩放；这里在预览上接双指缩放手势，
 * 通过 CameraPreview.changeCameraParameters 在相机线程设置 Camera zoom。
 */
class QrScanActivity : CaptureActivity() {
    private var zoom = 1f
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var decorated: DecoratedBarcodeView

    override fun initializeContent(): DecoratedBarcodeView {
        val content = super.initializeContent()
        decorated = content
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, MAX_ZOOM)
                Log.d("QrScan", "onScale factor=${detector.scaleFactor} zoom=$zoom")
                applyZoom()
                return true
            }
        })
        // 相机预览/取景框可能消费触摸；在上面盖一层透明手势层，保证双指事件一定到达。
        val gestureLayer = View(this).apply {
            isClickable = true
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "双指缩放"
            setOnTouchListener { _, event ->
                Log.d("QrScan", "gesture action=${event.actionMasked} pointers=${event.pointerCount}")
                scaleDetector.onTouchEvent(event)
                true
            }
        }
        content.addView(
            gestureLayer,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        content.barcodeView.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() {
                Log.d("QrScan", "previewStarted, applying zoom=$zoom")
                applyZoom()
            }
            override fun previewStopped() = Unit
            override fun cameraError(exception: Exception) {
                Log.w("QrScan", "cameraError", exception)
            }
            override fun cameraClosed() = Unit
        })
        return content
    }

    private fun applyZoom() {
        val currentZoom = zoom
        Log.d("QrScan", "applyZoom request=$currentZoom")
        decorated.changeCameraParameters { parameters ->
            if (parameters.isZoomSupported) {
                val max = parameters.maxZoom
                if (max > 0) {
                    val fraction = ((currentZoom - 1f) / (MAX_ZOOM - 1f)).coerceIn(0f, 1f)
                    val value = (fraction * max).toInt().coerceIn(0, max)
                    parameters.zoom = value
                    Log.d("QrScan", "camera zoom max=$max set=$value")
                } else {
                    Log.d("QrScan", "camera maxZoom=0")
                }
            } else {
                Log.d("QrScan", "camera zoom unsupported")
            }
            parameters
        }
    }

    private companion object {
        const val MAX_ZOOM = 4f
    }
}
