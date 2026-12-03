package com.example.carwithin

import android.view.ScaleGestureDetector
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
                applyZoom()
                return true
            }
        })
        // 预览和取景框都不消费触摸，根布局可以拿到完整的双指事件。
        content.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            false
        }
        content.barcodeView.addStateListener(object : CameraPreview.StateListener {
            override fun previewSized() = Unit
            override fun previewStarted() = applyZoom()
            override fun previewStopped() = Unit
            override fun cameraError(exception: Exception) = Unit
            override fun cameraClosed() = Unit
        })
        return content
    }

    private fun applyZoom() {
        val currentZoom = zoom
        decorated.changeCameraParameters { parameters ->
            if (parameters.isZoomSupported) {
                val max = parameters.maxZoom
                if (max > 0) {
                    val fraction = ((currentZoom - 1f) / (MAX_ZOOM - 1f)).coerceIn(0f, 1f)
                    parameters.zoom = (fraction * max).toInt().coerceIn(0, max)
                }
            }
            parameters
        }
    }

    private companion object {
        const val MAX_ZOOM = 4f
    }
}
