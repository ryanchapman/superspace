package sh.superspace.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.math.abs
import kotlin.math.max

/** Reads the pairing QR code from the Mac's screen. Frames are read in memory and never kept. */
class ScannerActivity : Activity() {
    private lateinit var preview: TextureView
    private lateinit var note: TextView
    private lateinit var thread: HandlerThread
    private lateinit var background: Handler

    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null
    private var opening = false
    private var found = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        thread = HandlerThread("scanner").apply { start() }
        background = Handler(thread.looper)
        preview = TextureView(this)
        note = TextView(this).apply {
            text = "Point the camera at the code on your Mac"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(getColor(android.R.color.white))
            setBackgroundColor(0xB3000000.toInt())
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad * 2)
        }
        val root = FrameLayout(this)
        root.setBackgroundColor(getColor(android.R.color.black))
        root.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        root.addView(note, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open()
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        if (!cameraAllowed()) requestPermissions(arrayOf(Manifest.permission.CAMERA), 0)
    }

    override fun onStart() {
        super.onStart()
        if (preview.isAvailable) open()
    }

    override fun onStop() {
        close()
        super.onStop()
    }

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        if (cameraAllowed()) {
            if (preview.isAvailable) open()
        } else {
            note.text = "Superspace may not use the camera. Go back and type your Mac’s address instead."
        }
    }

    private fun cameraAllowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun open() {
        if (camera != null || opening || !cameraAllowed()) return
        val manager = getSystemService(CameraManager::class.java)
        try {
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: return unavailable()
            val sizes = manager.getCameraCharacteristics(id)[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
                ?.getOutputSizes(ImageFormat.YUV_420_888) ?: return unavailable()
            // Enough detail for a QR code on a screen, small enough to read many frames a second.
            val size = sizes.minBy { abs(it.width * it.height - 1280 * 720) }
            opening = true
            manager.openCamera(id, mainExecutor, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    opening = false
                    // The screen may have gone away, or its preview with it, while the camera opened.
                    if (isFinishing || !preview.isAvailable) return device.close()
                    camera = device
                    start(device, size)
                }

                override fun onDisconnected(device: CameraDevice) = close()

                override fun onError(device: CameraDevice, error: Int) {
                    opening = false
                    device.close()
                    camera = null
                    unavailable()
                }
            })
        } catch (_: CameraAccessException) {
            opening = false
            unavailable()
        }
    }

    private fun start(device: CameraDevice, size: Size) {
        // Fill the screen without stretching. The camera sees sideways, so its width is our height.
        val scale = max(preview.width / size.height.toFloat(), preview.height / size.width.toFloat())
        preview.scaleX = size.height * scale / preview.width
        preview.scaleY = size.width * scale / preview.height
        val texture = preview.surfaceTexture ?: return
        texture.setDefaultBufferSize(size.width, size.height)
        val screen = Surface(texture)
        val frames = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        reader = frames
        val qr = QRCodeReader()
        frames.setOnImageAvailableListener({ r ->
            val image = try {
                r.acquireLatestImage()
            } catch (_: IllegalStateException) {
                null
            }
            image?.use { read(qr, it) }?.let { text -> runOnUiThread { finishWith(text) } }
        }, background)
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(screen)
                addTarget(frames.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }.build()
            val outputs = listOf(OutputConfiguration(screen), OutputConfiguration(frames.surface))
            device.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, outputs, mainExecutor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (camera !== device) return
                            try {
                                session.setRepeatingRequest(request, null, null)
                            } catch (_: CameraAccessException) {
                                unavailable()
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) = unavailable()
                    },
                ),
            )
        } catch (_: CameraAccessException) {
            unavailable()
        }
    }

    /** QR codes read the same at any rotation, so the frame is used as the sensor gives it. */
    private fun read(qr: QRCodeReader, image: Image): String? {
        val plane = image.planes[0]
        // Rows can be longer than the picture, and the last one may be cut short.
        val pixels = ByteArray(plane.rowStride * image.height)
        plane.buffer.get(pixels, 0, minOf(plane.buffer.remaining(), pixels.size))
        val source = PlanarYUVLuminanceSource(
            pixels, plane.rowStride, image.height, 0, 0, image.width, image.height, false,
        )
        return try {
            qr.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: ReaderException) {
            null
        }
    }

    private fun finishWith(text: String) {
        if (found) return
        found = true
        setResult(RESULT_OK, Intent().putExtra(TEXT, text))
        finish()
    }

    private fun unavailable() {
        note.text = "The camera isn’t available. Go back and type your Mac’s address instead."
    }

    private fun close() {
        camera?.close()
        camera = null
        reader?.close()
        reader = null
    }

    companion object {
        const val TEXT = "text"
    }
}
