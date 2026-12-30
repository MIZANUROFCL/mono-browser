package app.mono.browser

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

// Reads QR codes with the camera or from a picture. Everything happens on the phone; no picture is kept.

object QrReader {
    /** What the code in a picture says. Throws if there is none. */
    fun read(b: Bitmap): String {
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        return read(RGBLuminanceSource(b.width, b.height, px), true)
    }

    fun read(s: LuminanceSource, hard: Boolean): String {
        fun look(x: LuminanceSource) = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(x)), if (hard) mapOf(DecodeHintType.TRY_HARDER to true) else emptyMap<DecodeHintType, Any>()).text
        // Some codes are light on dark.
        return runCatching { look(s) }.getOrElse { look(s.invert()) }
    }

    fun read(c: Context, u: Uri): String {
        // A photo from the camera is far bigger than a code needs.
        val bytes = c.contentResolver.openInputStream(u)!!.use { it.readUpTo(30 shl 20) }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return read(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(o.outWidth, o.outHeight) / 1000)) })!!)
    }
}

fun BrowserActivity.scanPage() = withPermission(listOf(Manifest.permission.CAMERA)) { yes ->
    if (!yes) toast(s(R.string.scan_no_camera), s(R.string.scan_picture)) { scanPicture() } else {
        val view = ScanView(this)
        val torch = icon(R.drawable.ic_zap, label = s(R.string.scan_light)) { view.light = !view.light }
        val page = Page(s(R.string.scan), view, torch, icon(R.drawable.ic_image, label = s(R.string.scan_picture)) { scanPicture() })
        view.failed = { page.close(); toast(s(R.string.scan_no_camera), s(R.string.scan_picture)) { scanPicture() } }
        view.found = { text -> view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); page.close(); scanned(text) }
        page.onClose = { view.stop() }
    }
}

private fun BrowserActivity.scanPicture() = pickDocument("image/*") { u ->
    App.io({ QrReader.read(this, u) }) { r -> if (r == null) toast(s(R.string.scan_nothing)) else { overlays.toList().forEach { it.close(false) }; scanned(r) } }
}

/** Shows what a code says before anything is opened, as nobody can read a code by eye. */
fun BrowserActivity.scanned(text: String) {
    val url = Urls.asAddress(text.trim())?.takeIf { Urls.isWeb(it) }
    Sheet(if (url != null) Urls.displayHost(url) else s(R.string.scan_text)) { sh ->
        addView(text(text, 15, t.text2, lines = 12).apply { setTextIsSelectable(true); setPadding(dp(22), dp(2), dp(22), dp(18)) })
        addView(button(s(if (url != null) R.string.open else R.string.search)) { sh.close(); tab.load(url ?: Urls.search(prefs.engineUrl, text)); showTab() }, lp(MATCH, WRAP, l = 20, r = 20))
        addView(button(s(R.string.copy), false) { sh.close(); copy(text) }, lp(MATCH, WRAP, l = 20, top = 8, r = 20))
    }
}

/** The camera's picture with a frame to aim with. It runs only while it can be seen. */
@SuppressLint("ViewConstructor", "MissingPermission")
private class ScanView(private val a: BrowserActivity) : FrameLayout(a), TextureView.SurfaceTextureListener {
    var found: (String) -> Unit = {}
    var failed: () -> Unit = {}
    var light = false
        set(v) { field = v; again() }

    private val manager = a.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val picture = TextureView(a).also { it.surfaceTextureListener = this }
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var preview: Surface? = null
    private var size = Size(1280, 720)
    private var turn = 0
    private var lamp = false
    private var over = false
    /** Between asking for the camera and getting it, its thread has to stay for the answer. */
    private var opening = false
    /** Each opening of the camera has a number, so that an answer which comes too late is known as such. */
    @Volatile private var run = 0

    init {
        setBackgroundColor(Color.BLACK)
        addView(picture, LayoutParams(-1, -1))
        addView(Frame(a), LayoutParams(-1, -1))
        addView(a.text(a.s(R.string.scan_hint), 15, Color.WHITE).apply { gravity = Gravity.CENTER; setShadowLayer(8f, 0f, 1f, Color.BLACK) }, LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(a.dp(32), 0, a.dp(32), a.dp(56)) })
        keepScreenOn = true
    }

    override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) = start()
    override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = fit()
    override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { pause(); return true }

    // Another app in front must not find the camera taken.
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); if (v != View.VISIBLE) pause() else if (picture.isAvailable) start() }

    fun stop() { over = true; pause() }

    private fun fail() = post { if (!over) { stop(); failed() } }

    private fun start() {
        if (over || thread != null) return
        val me = ++run
        val th = HandlerThread("scan").apply { start() }
        val h = Handler(th.looper)
        thread = th
        handler = h
        try {
            val ids = manager.cameraIdList
            val id = ids.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: ids.first()
            val c = manager.getCameraCharacteristics(id)
            turn = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            lamp = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            // Enough for a code across the room, and little enough to look through several times a second.
            val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.YUV_420_888)
            size = sizes.filter { it.width <= 1280 && it.height <= 960 }.maxByOrNull { it.width * it.height } ?: sizes.minBy { it.width * it.height }
            val texture = picture.surfaceTexture!!
            texture.setDefaultBufferSize(size.width, size.height)
            fit()
            val out = Surface(texture)
            preview = out
            val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            reader = r
            r.setOnImageAvailableListener({ look(it, me) }, h)
            opening = true
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    synchronized(this@ScanView) {
                        // Closed again before the camera was ready: it must still be let go.
                        if (me != run) { d.close(); th.quitSafely(); return }
                        camera = d
                    }
                    runCatching {
                        @Suppress("DEPRECATION")
                        d.createCaptureSession(listOf(out, r.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) { if (me == run) { session = s; again() } }
                            override fun onConfigureFailed(s: CameraCaptureSession) { if (me == run) fail() }
                        }, h)
                    }.onFailure { if (me == run) fail() }
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (me == run) fail() else th.quitSafely() }
                override fun onError(d: CameraDevice, e: Int) { d.close(); if (me == run) fail() else th.quitSafely() }
            }, h)
        } catch (_: Exception) { opening = false; fail() }
    }

    /** Asks the camera for pictures, with or without its light. */
    private fun again() {
        val s = session ?: return
        runCatching {
            val q = s.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            q.addTarget(preview!!)
            q.addTarget(reader!!.surface)
            q.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            if (lamp) q.set(CaptureRequest.FLASH_MODE, if (light) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            s.setRepeatingRequest(q.build(), null, handler)
        }
    }

    private fun look(r: ImageReader, me: Int) {
        val text = runCatching {
            r.acquireLatestImage()?.use { i ->
                if (me != run) return
                val p = i.planes[0]
                val b = ByteArray(p.buffer.remaining()).also { p.buffer.get(it) }
                // The last row may be cut short.
                QrReader.read(PlanarYUVLuminanceSource(if (b.size < p.rowStride * i.height) b.copyOf(p.rowStride * i.height) else b, p.rowStride, i.height, 0, 0, i.width, i.height, false), false)
            }
        }.getOrNull() ?: return
        if (text.isNotBlank()) post { if (!over && me == run) { stop(); found(text) } }
    }

    @Synchronized private fun pause() {
        run++
        val h = handler ?: return
        val r = reader
        val p = preview
        runCatching { session?.close() }
        runCatching { camera?.close() }
        // On the thread that reads the pictures, so that none is taken away while it is being read.
        h.post { r?.close(); p?.release() }
        if (camera != null || !opening) thread?.quitSafely()
        session = null; camera = null; reader = null; preview = null; thread = null; handler = null; opening = false
    }

    /** Fills the view with the picture without stretching it. */
    private fun fit() {
        val w = picture.width.toFloat()
        val h = picture.height.toFloat()
        if (w == 0f || h == 0f) return
        @Suppress("DEPRECATION")
        val display = a.windowManager.defaultDisplay.rotation * 90
        // The view stretches the picture, turned upright for a phone held upright, over itself. Undo that, then turn it.
        val upright = turn % 180 != 0
        val pw = (if (upright) size.height else size.width).toFloat()
        val ph = (if (upright) size.width else size.height).toFloat()
        val side = display % 180 != 0
        val k = if (side) maxOf(w / ph, h / pw) else maxOf(w / pw, h / ph)
        picture.setTransform(Matrix().apply {
            postScale(pw * k / w, ph * k / h, w / 2, h / 2)
            postRotate(-display.toFloat(), w / 2, h / 2)
        })
    }

    /** Four corners in the middle. */
    private class Frame(a: BrowserActivity) : View(a) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = a.dp(3).toFloat(); strokeCap = Paint.Cap.ROUND }
        private val round = a.dp(22).toFloat()
        private val arm = a.dp(20).toFloat()

        override fun onDraw(c: Canvas) {
            val s = minOf(width, height) * 0.32f
            for (q in 0..3) {
                c.save()
                c.translate(width / 2f, height / 2f)
                c.rotate(90f * q)
                c.drawArc(RectF(-s, -s, -s + 2 * round, -s + 2 * round), 180f, 90f, false, p)
                c.drawLine(-s, -s + round, -s, -s + round + arm, p)
                c.drawLine(-s + round, -s, -s + round + arm, -s, p)
                c.restore()
            }
        }
    }
}
