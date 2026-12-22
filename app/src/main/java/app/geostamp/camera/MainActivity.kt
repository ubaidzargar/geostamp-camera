package app.geostamp.camera

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.effects.OverlayEffect
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var source: StampSource
    private lateinit var camera: LifecycleCameraController
    private lateinit var effect: OverlayEffect
    private lateinit var status: TextView
    private lateinit var shutter: View
    private lateinit var mode: ImageButton
    private lateinit var flash: ImageButton
    private lateinit var last: ImageButton

    private val main = Handler(Looper.getMainLooper())
    private val overlayThread = HandlerThread("overlay").apply { start() }
    private val saver = Executors.newSingleThreadExecutor()

    @Volatile private var stamp: Stamp? = null
    private var recording: Recording? = null
    private var videoMode = false
    private var flashOn = false
    private var lastUri: Uri? = null

    private val askStart = registerForActivityResult(RequestMultiplePermissions()) { source.start(); showPermissionState() }
    private val askAudio = registerForActivityResult(RequestMultiplePermissions()) { startRecording() }

    private val tick = object : Runnable {
        override fun run() {
            stamp = source.current()
            main.postDelayed(this, 1000 - System.currentTimeMillis() % 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        status = findViewById(R.id.status)
        shutter = findViewById(R.id.shutter)
        mode = findViewById(R.id.mode)
        flash = findViewById(R.id.flash)
        last = findViewById(R.id.last)
        source = StampSource(this)

        val preview = findViewById<PreviewView>(R.id.preview)
        preview.scaleType = PreviewView.ScaleType.FIT_CENTER // the whole picture stays visible, stamp included
        camera = LifecycleCameraController(this)
        camera.setEnabledUseCases(CameraController.IMAGE_CAPTURE or CameraController.VIDEO_CAPTURE)
        camera.imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        effect = stampEffect()
        camera.setEffects(setOf(effect))
        camera.bindToLifecycle(this)
        preview.controller = camera

        shutter.setOnClickListener { if (videoMode) toggleRecording() else takePhoto() }
        findViewById<View>(R.id.flip).setOnClickListener { flipCamera() }
        flash.setOnClickListener { flashOn = !flashOn; showControls() }
        last.setOnClickListener { openLast() }
        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        status.setOnClickListener {
            if (!granted(CAMERA)) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        if (savedInstanceState == null) askStart.launch(arrayOf(CAMERA, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION))
        showControls()
    }

    override fun onStart() {
        super.onStart()
        source.start()
        main.post(tick)
        showPermissionState()
    }

    override fun onStop() {
        super.onStop()
        recording?.stop()
        source.stop()
        main.removeCallbacks(tick)
    }

    override fun onDestroy() {
        super.onDestroy()
        camera.unbind()
        effect.close()
        overlayThread.quitSafely()
        source.close()
        saver.shutdown() // lets a photo that is still being saved finish
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PERMISSION_GRANTED

    private fun showPermissionState() {
        if (recording == null) status.text = if (granted(CAMERA)) "" else getString(R.string.need_camera)
    }

    private fun showControls() {
        val busy = recording != null
        shutter.isActivated = videoMode
        shutter.contentDescription = getString(if (busy) R.string.stop_recording else if (videoMode) R.string.start_recording else R.string.take_photo)
        // While recording this button takes a photo instead of leaving video mode.
        mode.setImageResource(if (videoMode) R.drawable.ic_photo else R.drawable.ic_video)
        mode.contentDescription = getString(if (busy) R.string.take_photo else if (videoMode) R.string.to_photo else R.string.to_video)
        mode.setOnClickListener { if (recording != null) takePhoto() else { videoMode = !videoMode; showControls() } }
        findViewById<View>(R.id.flip).isEnabled = !busy
        findViewById<View>(R.id.settings).isEnabled = !busy
        flash.setImageResource(if (flashOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off)
        flash.contentDescription = getString(if (flashOn) R.string.flash_on else R.string.flash_off)
        camera.imageCaptureFlashMode = if (flashOn && !videoMode) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        camera.enableTorch(flashOn && videoMode)
    }

    private fun flipCamera() {
        val other = if (camera.cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (camera.initializationFuture.isDone && camera.hasCamera(other)) {
            camera.cameraSelector = other
            showControls()
        }
    }

    /** Burns the stamp into the live preview and the recorded video. Photos are stamped at full size in [stampAndSave]. */
    private fun stampEffect(): OverlayEffect {
        val renderer = StampRenderer()
        return OverlayEffect(CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE, 0, Handler(overlayThread.looper)) {
            Log.e(TAG, "Overlay failed", it)
        }.apply {
            setOnDrawListener { frame ->
                val canvas = frame.overlayCanvas
                canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                stamp?.let { renderer.drawOnBuffer(canvas, frame.cropRect, frame.rotationDegrees, frame.isMirroring, it) }
                true
            }
        }
    }

    private fun takePhoto() {
        if (!granted(CAMERA)) return
        val photoStamp = source.current()
        val location = source.location
        shutter.isEnabled = recording != null
        camera.takePicture(saver, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val result = runCatching { image.use { stampAndSave(it, photoStamp, location) } }
                main.post {
                    shutter.isEnabled = true
                    result.onSuccess(::showLast).onFailure(::showError)
                }
            }

            override fun onError(e: ImageCaptureException) {
                main.post { shutter.isEnabled = true; showError(e) }
            }
        })
    }

    private fun stampAndSave(image: ImageProxy, stamp: Stamp, location: Location?): Uri {
        val raw = image.toBitmap()
        val crop = image.cropRect
        val turn = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
        var photo = Bitmap.createBitmap(raw, crop.left, crop.top, crop.width(), crop.height(), turn, true)
        if (!photo.isMutable) photo = photo.copy(Bitmap.Config.ARGB_8888, true)
        StampRenderer().draw(Canvas(photo), photo.width, photo.height, stamp)

        val values = media("IMG", "image/jpeg", Environment.DIRECTORY_PICTURES).apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("storage not available")
        try {
            contentResolver.openOutputStream(uri)!!.use { check(photo.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "storage full" } }
            contentResolver.openFileDescriptor(uri, "rw")!!.use { file ->
                ExifInterface(file.fileDescriptor).apply {
                    val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US))
                    setAttribute(ExifInterface.TAG_DATETIME, now)
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now)
                    setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                    setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                    location?.let {
                        setLatLong(it.latitude, it.longitude)
                        if (it.hasAltitude()) setAltitude(it.altitude)
                    }
                    saveAttributes()
                }
            }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            contentResolver.delete(uri, null, null) // only the half-written file made above
            throw e
        }
    }

    private fun media(prefix: String, mime: String, folder: String) = ContentValues().apply {
        val name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US))
        put(MediaStore.MediaColumns.DISPLAY_NAME, "${prefix}_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/GeoStamp")
    }

    private fun toggleRecording() {
        when {
            recording != null -> recording?.stop()
            !granted(CAMERA) -> Unit
            granted(RECORD_AUDIO) -> startRecording()
            else -> askAudio.launch(arrayOf(RECORD_AUDIO)) // a "no" still records, without sound
        }
    }

    @SuppressLint("MissingPermission") // audio is only switched on when it was granted
    private fun startRecording() {
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(media("VID", "video/mp4", Environment.DIRECTORY_MOVIES))
            .setLocation(source.location)
            .build()
        // Turning the phone restarts the screen, which would cut the video.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        recording = camera.startRecording(output, AudioConfig.create(granted(RECORD_AUDIO)), mainExecutor) { event ->
            status.text = DateUtils.formatElapsedTime(event.recordingStats.recordedDurationNanos / 1_000_000_000)
            if (event is VideoRecordEvent.Finalize) {
                recording = null
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                showControls()
                showPermissionState()
                if (event.outputResults.outputUri != Uri.EMPTY) showLast(event.outputResults.outputUri)
                if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
                    showError(event.cause ?: Exception("video error ${event.error}"))
                }
            }
        }
        showControls()
    }

    private fun showLast(uri: Uri) {
        lastUri = uri
        last.visibility = View.VISIBLE
        val thumbnail = runCatching { contentResolver.loadThumbnail(uri, Size(192, 192), null) }.getOrNull()
        if (thumbnail != null) last.setImageBitmap(thumbnail) else last.setImageResource(R.drawable.ic_photo)
    }

    private fun openLast() {
        val uri = lastUri ?: return
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            showError(e)
        }
    }

    private fun showError(e: Throwable) {
        Log.e(TAG, "Failed", e)
        if (!isDestroyed) Toast.makeText(this, getString(R.string.save_failed, e.message), Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val TAG = "GeoStamp"
    }
}
