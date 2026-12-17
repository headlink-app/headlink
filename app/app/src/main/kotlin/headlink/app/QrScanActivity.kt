package headlink.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Escáner del código QR del radio (modo «red del radio»): cámara trasera (Camera2) y decodificación con ZXing core
 * (Apache 2.0, Java puro). Sin AndroidX ni servicios de Google. Devuelve el texto en [EXTRA_TEXT]; el permiso de
 * cámara se pide aquí, solo al usarlo.
 */
class QrScanActivity : Activity() {

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var texture: TextureView
    private val worker = HandlerThread("qr-scan").apply { start() }
    private val handler = Handler(worker.looper)
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private val decoding = AtomicBoolean(false)
    private val done = AtomicBoolean(false)
    private val qr = QRCodeReader()
    private val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        texture = TextureView(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(texture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            addView(Viewfinder(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(label(tr(R.string.phone_car_ap_qr_prompt), 17f), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { topMargin = dp(72) })
            addView(TextView(this@QrScanActivity).apply {
                text = tr(R.string.phone_action_cancel)
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                background = PhoneUi.pressable(Color.argb(0x99, 0x24, 0x28, 0x2F), dp(26).toFloat())
                setPadding(dp(36), dp(14), dp(36), dp(14))
                setOnClickListener { finish() }
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(56) })
        }
        setContentView(root)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) waitForTexture()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) waitForTexture()
        else {
            Toast.makeText(this, tr(R.string.phone_car_ap_camera_denied), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun waitForTexture() {
        if (texture.isAvailable) return open()
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = open()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    @SuppressLint("MissingPermission") // se verifica antes de llamar
    private fun open() {
        val cm = getSystemService(CameraManager::class.java)
        val id = runCatching {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: cm.cameraIdList.first()
        }.getOrNull() ?: return fail("sin cámara")
        val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return fail("sin tamaños")
        // ~1280×720: suficiente para un QR en pantalla y liviano de decodificar.
        val size = map.getOutputSizes(ImageFormat.YUV_420_888).filter { it.width <= 1920 }
            .minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) } ?: Size(1280, 720)
        fitPreview(size)
        texture.surfaceTexture?.setDefaultBufferSize(size.width, size.height)
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        r.setOnImageAvailableListener({ decode(it) }, handler)
        reader = r
        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                camera = device
                val preview = Surface(texture.surfaceTexture)
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(preview, r.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(preview)
                            addTarget(r.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }.build()
                        runCatching { s.setRepeatingRequest(req, null, handler) }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) = fail("sesión")
                }, handler)
            }

            override fun onDisconnected(device: CameraDevice) = device.close()
            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                fail("error $error")
            }
        }, handler)
    }

    /** La imagen de la cámara llega apaisada; en vertical se ve girada, así que la vista toma el alto que le toca. */
    private fun fitPreview(size: Size) = runOnUiThread {
        val w = texture.width
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val ratio = if (portrait) size.width.toFloat() / size.height else size.height.toFloat() / size.width
        texture.layoutParams = (texture.layoutParams as FrameLayout.LayoutParams).apply { height = (w * ratio).toInt() }
    }

    private fun decode(r: ImageReader) {
        val image = r.acquireLatestImage() ?: return
        try {
            if (done.get() || !decoding.compareAndSet(false, true)) return
            val plane = image.planes[0]
            val w = image.width
            val h = image.height
            val buf = plane.buffer
            val y = ByteArray(w * h)
            for (row in 0 until h) {
                buf.position(row * plane.rowStride)
                buf.get(y, row * w, w)
            }
            val text = runCatching {
                qr.decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false))), hints).text
            }.getOrNull()
            qr.reset()
            if (text != null && done.compareAndSet(false, true)) runOnUiThread {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
                finish()
            }
        } finally {
            decoding.set(false)
            image.close()
        }
    }

    private fun fail(why: String) {
        SessionLog.log("[radio] No se pudo abrir la cámara para el QR: $why")
        runOnUiThread { finish() }
    }

    private fun label(value: String, sp: Float) = TextView(this).apply {
        text = value
        textSize = sp
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setShadowLayer(8f, 0f, 0f, Color.BLACK)
        setPadding(dp(24), dp(8), dp(24), dp(8))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Visor: oscurece alrededor de un cuadrado central y marca sus esquinas en azul. */
    private inner class Viewfinder : View(this) {
        private val scrim = Paint().apply { color = Color.argb(0x8C, 0, 0, 0) }
        private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PhoneUi.BLUE
            style = Paint.Style.STROKE
            strokeWidth = dp(5).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

        init { setLayerType(LAYER_TYPE_HARDWARE, null) }

        override fun onDraw(canvas: Canvas) {
            val side = minOf(width, height) * 0.68f
            val l = (width - side) / 2
            val t = (height - side) / 2
            val box = RectF(l, t, l + side, t + side)
            val r = dp(24).toFloat()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
            canvas.drawRoundRect(box, r, r, hole)
            val len = side * 0.16f
            val path = Path().apply {
                moveTo(box.left, box.top + len); lineTo(box.left, box.top + r); quadTo(box.left, box.top, box.left + r, box.top); lineTo(box.left + len, box.top)
                moveTo(box.right - len, box.top); lineTo(box.right - r, box.top); quadTo(box.right, box.top, box.right, box.top + r); lineTo(box.right, box.top + len)
                moveTo(box.right, box.bottom - len); lineTo(box.right, box.bottom - r); quadTo(box.right, box.bottom, box.right - r, box.bottom); lineTo(box.right - len, box.bottom)
                moveTo(box.left + len, box.bottom); lineTo(box.left + r, box.bottom); quadTo(box.left, box.bottom, box.left, box.bottom - r); lineTo(box.left, box.bottom - len)
            }
            canvas.drawPath(path, corner)
        }
    }

    override fun onDestroy() {
        runCatching { session?.close() }
        runCatching { camera?.close() }
        runCatching { reader?.close() }
        worker.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TEXT = "text"
        const val REQUEST_SCAN = 41
        private const val REQUEST_CAMERA = 1
    }
}
