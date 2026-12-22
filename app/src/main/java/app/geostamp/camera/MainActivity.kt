package app.geostamp.camera

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.location.Location
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import android.util.Size
import android.view.Surface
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.exifinterface.media.ExifInterface
import androidx.preference.PreferenceManager
import java.io.File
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
    private lateinit var preview: PreviewView
    private lateinit var numbers: NumbersView

    private val main = Handler(Looper.getMainLooper())
    private val overlayThread = HandlerThread("overlay").apply { start() }
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    private val saver = Executors.newSingleThreadExecutor()
    private val faceFinder = Executors.newSingleThreadExecutor()

    @Volatile private var stamp: Stamp? = null
    private var recording: Recording? = null
    private var videoMode = false
    private var flashOn = false
    private var lastUri: Uri? = null

    private val askStart = registerForActivityResult(RequestMultiplePermissions()) {
        source.start()
        showPermissionState()
        if (!granted(CAMERA)) hideLoader()
    }
    private val askAudio = registerForActivityResult(RequestMultiplePermissions()) { startRecording() }

    private val tick = object : Runnable {
        override fun run() {
            source.keepFresh()
            stamp = source.current()
            main.postDelayed(this, 1000 - System.currentTimeMillis() % 1000)
        }
    }

    /** Looks for faces in what the preview shows, a few times a second, while numbering is on. */
    private val watchFaces = object : Runnable {
        override fun run() {
            val picture = if (numberPeople && !videoMode) preview.bitmap else null
            if (picture == null) {
                tracker = People.Tracker()
                numbers.faces = emptyList()
                main.postDelayed(this, 500)
                return
            }
            faceFinder.execute {
                // The picture lies in the middle of the view, 3:4 like the photo.
                val shape = if (picture.height > picture.width) 3 / 4f else 4 / 3f
                val width = minOf(picture.width.toFloat(), picture.height * shape)
                val left = (picture.width - width) / 2
                val top = (picture.height - width / shape) / 2
                val faces = runCatching { People.find(this@MainActivity, picture, People.LIVE) }.onFailure { Log.w(TAG, "Face search failed", it) }.getOrDefault(emptyList())
                    .filterNot { liveStamp.area.contains((it.x - left) / width, (it.y - top) / (width / shape)) }
                main.post {
                    if (!watching) return@post
                    numbers.faces = if (numberPeople && !videoMode) tracker.update(faces) else emptyList()
                    main.postDelayed(this, 60)
                }
            }
        }
    }
    private val liveStamp = StampRenderer()
    private var watching = false
    private var tracker = People.Tracker()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTurn()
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

        preview = findViewById(R.id.preview)
        numbers = findViewById(R.id.numbers)
        preview.scaleType = PreviewView.ScaleType.FIT_CENTER // the whole picture stays visible, stamp included
        camera = LifecycleCameraController(this)
        camera.setEnabledUseCases(CameraController.IMAGE_CAPTURE or CameraController.VIDEO_CAPTURE)
        camera.imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        effect = stampEffect()
        camera.setEffects(setOf(effect))
        // Turning the phone starts this screen again: go on as it was.
        savedInstanceState?.run {
            videoMode = getBoolean("video")
            flashOn = getBoolean("flash")
            if (getBoolean("front")) camera.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
            getString("last")?.let { showLast(Uri.parse(it)) }
        }
        camera.bindToLifecycle(this)
        preview.controller = camera

        shutter.setOnClickListener { if (videoMode) toggleRecording() else takePhoto() }
        findViewById<View>(R.id.flip).setOnClickListener { flipCamera() }
        findViewById<View>(R.id.people).setOnClickListener {
            prefs.edit().putBoolean("numbers_shown", !numberPeople).apply()
            showControls()
        }
        findViewById<View>(R.id.turn).setOnClickListener {
            val next = (turn + 1) % TURNS.size
            prefs.edit().putInt("turn", next).apply()
            toast(TURNS[next].second)
            applyTurn()
        }
        flash.setOnClickListener { flashOn = !flashOn; showControls() }
        last.setOnClickListener { openLast() }
        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        status.setOnClickListener {
            if (!granted(CAMERA)) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            else if (recording == null) switchMode()
        }
        findViewById<View>(R.id.refresh).setOnClickListener {
            toast(R.string.refreshing)
            source.refresh { complete -> if (!isDestroyed) toast(if (complete) R.string.refreshed else R.string.refresh_failed) }
        }
        if (savedInstanceState == null) {
            showLoader()
            val storage = if (Build.VERSION.SDK_INT < 29) arrayOf(WRITE_EXTERNAL_STORAGE) else emptyArray()
            askStart.launch(arrayOf(CAMERA, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION) + storage)
        }
        showControls()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("video", videoMode)
        state.putBoolean("flash", flashOn)
        state.putBoolean("front", camera.cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA)
        state.putString("last", lastUri?.toString())
    }

    override fun onStart() {
        super.onStart()
        source.start()
        main.post(tick)
        watching = true
        main.post(watchFaces)
        showControls()
        showPermissionState()
    }

    override fun onStop() {
        super.onStop()
        recording?.stop()
        source.stop()
        main.removeCallbacks(tick)
        watching = false
        main.removeCallbacks(watchFaces)
    }

    override fun onDestroy() {
        super.onDestroy()
        // No camera.unbind() here: it is app-wide and would switch off a newer screen. The lifecycle releases ours.
        effect.close()
        overlayThread.quitSafely()
        source.close()
        faceFinder.shutdown()
        sound.release()
        saver.shutdown() // lets a photo that is still being saved finish
    }

    /** Covers the black start of the camera; goes away once the picture is live, or after a few seconds whatever happens. */
    private fun showLoader() {
        findViewById<View>(R.id.loader).visibility = View.VISIBLE
        val start = SystemClock.uptimeMillis()
        preview.previewStreamState.observe(this) {
            // At least a moment on screen, so it does not flash by.
            if (it == PreviewView.StreamState.STREAMING) main.postAtTime(::hideLoader, start + 1_500)
        }
        main.postAtTime(::hideLoader, start + 6_000)
    }

    private fun hideLoader() {
        val loader = findViewById<View>(R.id.loader)
        if (loader.visibility == View.VISIBLE) loader.animate().alpha(0f).setDuration(250).withEndAction { loader.visibility = View.GONE }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PERMISSION_GRANTED

    private fun showPermissionState() {
        if (recording != null) return
        val mode = getString(if (manual) R.string.mode_manual else R.string.mode_auto)
        status.text = if (granted(CAMERA)) mode else getString(R.string.need_camera)
        status.contentDescription = if (granted(CAMERA)) getString(R.string.mode_hint, mode) else null
    }

    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(this)
    /** The settings switch brings the button to the camera screen; the button shows or hides the numbers. */
    private val peopleFeature get() = prefs.getBoolean("number_people", false)
    private val numberPeople get() = peopleFeature && prefs.getBoolean("numbers_shown", true)
    private val turn get() = prefs.getInt("turn", 0)

    private fun applyTurn() { requestedOrientation = TURNS[turn].first }

    private val manual get() = prefs.getBoolean("manual_on", false)

    /** Auto and manual keep their own values; going to manual opens the page while no position is typed yet. */
    private fun switchMode() {
        prefs.edit().putBoolean("manual_on", !manual).apply()
        showPermissionState()
        source.stop()
        source.start()
        if (manual && prefs.getString("lat", "").isNullOrEmpty()) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.MANUAL, true))
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun showControls() {
        val busy = recording != null
        findViewById<View>(R.id.people).apply {
            isActivated = numberPeople
            contentDescription = getString(if (numberPeople) R.string.people_on else R.string.people_off)
            visibility = if (videoMode || !peopleFeature) View.INVISIBLE else View.VISIBLE // numbers are for photos only
        }
        shutter.isActivated = videoMode
        shutter.contentDescription = getString(if (busy) R.string.stop_recording else if (videoMode) R.string.start_recording else R.string.take_photo)
        // While recording this button takes a photo instead of leaving video mode.
        mode.setImageResource(if (videoMode) R.drawable.ic_photo else R.drawable.ic_video)
        mode.contentDescription = getString(if (busy) R.string.take_photo else if (videoMode) R.string.to_photo else R.string.to_video)
        mode.setOnClickListener { if (recording != null) takePhoto() else { videoMode = !videoMode; showControls() } }
        findViewById<View>(R.id.flip).isEnabled = !busy
        findViewById<View>(R.id.turn).isEnabled = !busy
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
        val renderer = liveStamp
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
        val location = source.position()
        val numberPeople = numberPeople
        // The photo is turned like the screen, also when the phone lies flat or the screen is held in landscape.
        val upright = camera.cameraInfo?.getSensorRotationDegrees(ViewCompat.getDisplay(preview)?.rotation ?: Surface.ROTATION_0)
        shutter.isEnabled = recording != null
        // Quiet on a silenced phone, and while filming, where the click would be in the video.
        val click = recording == null && getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_NORMAL
        camera.takePicture(saver, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureStarted() {
                main.post { if (click && !isDestroyed) sound.play(MediaActionSound.SHUTTER_CLICK) }
            }

            override fun onCaptureSuccess(image: ImageProxy) {
                val result = runCatching { image.use { stampAndSave(it, upright ?: it.imageInfo.rotationDegrees, photoStamp, location, numberPeople) } }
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

    private fun stampAndSave(image: ImageProxy, rotation: Int, stamp: Stamp, location: Location?, numberPeople: Boolean): Uri {
        val raw = image.toBitmap()
        val crop = image.cropRect
        val turn = Matrix().apply { postRotate(rotation.toFloat()) }
        var photo = Bitmap.createBitmap(raw, crop.left, crop.top, crop.width(), crop.height(), turn, true)
        if (!photo.isMutable) photo = photo.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(photo)
        // Look before the stamp is on; people under the stamp get no number.
        val everybody = if (!numberPeople) emptyList() else {
            // Without numbers is better than no photo at all.
            runCatching { People.find(this, photo, People.PHOTO) }.onFailure { Log.e(TAG, "Face search failed", it) }.getOrDefault(emptyList())
        }
        val renderer = StampRenderer()
        renderer.draw(canvas, photo.width, photo.height, stamp)
        if (numberPeople) {
            val faces = everybody.filterNot { renderer.area.contains(it.x / photo.width, it.y / photo.height) }
            People.drawNumbers(canvas, faces)
            val message = if (faces.isEmpty()) getString(R.string.no_people) else resources.getQuantityString(R.plurals.people, faces.size, faces.size)
            main.post { if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }

        val values = media("IMG", "image/jpeg", Environment.DIRECTORY_PICTURES).apply { if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("storage not available")
        try {
            contentResolver.openOutputStream(uri)!!.use { check(photo.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "storage full" } }
            contentResolver.openFileDescriptor(uri, "rw")!!.use { file ->
                ExifInterface(file.fileDescriptor).apply {
                    val taken = stamp.time.format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US))
                    setAttribute(ExifInterface.TAG_DATETIME, taken)
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, taken)
                    setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                    setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                    // Same words as on the picture, typed details included.
                    val text = (listOf(stamp.title) + stamp.lines).filter { it.isNotEmpty() }.joinToString("\n")
                    setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, Metadata.exif(text))
                    setAttribute(ExifInterface.TAG_USER_COMMENT, Metadata.exif(text))
                    setAttribute(ExifInterface.TAG_XMP, Metadata.xmp(text))
                    location?.let {
                        setLatLong(it.latitude, it.longitude)
                        if (it.hasAltitude()) setAltitude(it.altitude)
                    }
                    saveAttributes()
                }
            }
            if (Build.VERSION.SDK_INT >= 29) contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            // Without this, size and place stay empty in the photo list and some galleries hide the photo.
            else @Suppress("DEPRECATION") MediaScannerConnection.scanFile(applicationContext, arrayOf(values.getAsString(MediaStore.MediaColumns.DATA)), null, null)
            return uri
        } catch (e: Throwable) {
            contentResolver.delete(uri, null, null) // only the half-written file made above
            throw e
        }
    }

    @Suppress("DEPRECATION") // Android 9 and older want the full path
    private fun media(prefix: String, mime: String, folder: String) = ContentValues().apply {
        val name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US))
        put(MediaStore.MediaColumns.DISPLAY_NAME, "${prefix}_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/GeoStamp")
        else {
            val place = File(Environment.getExternalStoragePublicDirectory(folder), "GeoStamp").apply { mkdirs() }
            put(MediaStore.MediaColumns.DATA, File(place, "${prefix}_$name.${if (mime == "video/mp4") "mp4" else "jpg"}").path)
        }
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
            .setLocation(source.position())
            .build()
        // Turning the phone restarts the screen, which would cut the video.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        recording = camera.startRecording(output, AudioConfig.create(granted(RECORD_AUDIO)), ContextCompat.getMainExecutor(this)) { event ->
            status.contentDescription = null
            status.text = DateUtils.formatElapsedTime(event.recordingStats.recordedDurationNanos / 1_000_000_000)
            if (event is VideoRecordEvent.Finalize) {
                recording = null
                applyTurn()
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
        val thumbnail = runCatching { thumbnail(uri) }.getOrNull()
        if (thumbnail != null) last.setImageBitmap(thumbnail) else last.setImageResource(R.drawable.ic_photo)
    }

    @Suppress("DEPRECATION") // loadThumbnail needs Android 10
    private fun thumbnail(uri: Uri): Bitmap? = when {
        Build.VERSION.SDK_INT >= 29 -> contentResolver.loadThumbnail(uri, Size(192, 192), null)
        contentResolver.getType(uri)?.startsWith("video") == true ->
            MediaStore.Video.Thumbnails.getThumbnail(contentResolver, ContentUris.parseId(uri), MediaStore.Video.Thumbnails.MINI_KIND, null)
        else -> MediaStore.Images.Thumbnails.getThumbnail(contentResolver, ContentUris.parseId(uri), MediaStore.Images.Thumbnails.MINI_KIND, null)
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
        val TURNS = listOf(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR to R.string.turn_auto,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE to R.string.turn_landscape,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to R.string.turn_portrait,
        )
    }
}
