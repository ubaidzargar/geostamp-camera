package app.geostamp.camera

import kotlin.math.abs
import androidx.camera.video.Recorder
import androidx.camera.core.DynamicRange
import androidx.camera.core.CameraInfo
import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.CAMERA
import android.Manifest.permission.RECORD_AUDIO
import android.Manifest.permission.WRITE_EXTERNAL_STORAGE
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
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
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.exifinterface.media.ExifInterface
import androidx.preference.PreferenceManager
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.opencv.core.Mat

/** What the strip under the picture offers. [vendor] is the phone maker's own version of it, when there is one. */
enum class Mode(val label: Int, val vendor: Int? = null) {
    NIGHT(R.string.mode_night, ExtensionMode.NIGHT),
    HDR(R.string.mode_hdr, ExtensionMode.HDR),
    PHOTO(R.string.mode_photo),
    VIDEO(R.string.mode_video),
    PORTRAIT(R.string.mode_portrait, ExtensionMode.BOKEH),
    PRO(R.string.mode_pro),
}

@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : AppCompatActivity() {
    private lateinit var source: StampSource
    private lateinit var camera: LifecycleCameraController
    private lateinit var effect: OverlayEffect
    private lateinit var status: TextView
    private lateinit var shutter: View
    private lateinit var mode: ImageButton
    private lateinit var flash: TextView
    private lateinit var wheel: ModeWheel
    private var lenses = emptyList<CameraInfo>()
    private lateinit var last: ImageButton
    private lateinit var preview: PreviewView
    private lateinit var numbers: NumbersView
    private lateinit var guides: GuidesView
    private lateinit var lightBar: SeekBar
    private lateinit var pro: ProPanel

    private val main = Handler(Looper.getMainLooper())
    private val overlayThread = HandlerThread("overlay").apply { start() }
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    private val saver = Executors.newSingleThreadExecutor()
    private val faceFinder = Executors.newSingleThreadExecutor()

    @Volatile private var stamp: Stamp? = null
    private var recording: Recording? = null
    private var shooting = Mode.PHOTO
    private val videoMode get() = shooting == Mode.VIDEO
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var timer = 0
    private var countdown = 0
    private var counting = false
    /** A photo is being taken, from the press to the last shot of a series. */
    private var busy = false
    /** The shutter was pressed while the camera was still busy: that photo comes next. */
    private var again = false
    private var filling: ObjectAnimator? = null
    private var waitStart = 0L

    /** How the phone is held, as a [Surface] rotation; null while it lies flat. */
    private var held: Int? = null
    private val settle = object : Runnable {
        override fun run() {
            // Turning restarts the screen, which would end these.
            if (recording != null || busy || counting) { main.postDelayed(this, 500); return }
            lying = held == null
            applyTurn()
        }
    }
    private val holding by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                held = if (degrees == ORIENTATION_UNKNOWN) null else Pictures.held(degrees)
                main.removeCallbacks(settle)
                if (lying != (held == null)) main.postDelayed(settle, 500)
            }
        }
    }

    private var front = false
    /** The separate wide lens, on phones that do not reach it by zooming out: its id and how wide it is. */
    private var wideLens: Pair<String, Float>? = null
    private var wide = false
    private var extensions: ExtensionsManager? = null
    private var usesVendor = false
    /** What the camera is set up for now, to leave it alone when nothing changed. */
    private var setUp: Any? = null
    private var zoomSteps = emptyList<Float>()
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
            stamp = currentStamp()
            main.postDelayed(this, 1000 - System.currentTimeMillis() % 1000)
        }
    }

    /** The stamp is at the other end than chosen in the settings, to keep faces free. */
    private var moved = false
    private var looks = 0
    /** How often in a row the live faces asked for the stamp to change ends. */
    private var asked = 0
    private fun currentStamp() = source.current().let { it.copy(top = it.top != moved) }

    /** [faces] and the box in parts of the same picture; [height] is how high that picture is. */
    private fun keepFacesFree(faces: List<People.Face>, box: RectF, height: Float) {
        val here = People.covered(faces, box.left, box.top, box.right, box.bottom)
        val there = People.covered(faces, box.left, height - box.bottom, box.right, height - box.top)
        val move = here > there
        // Away from a face soon, back to the chosen end only after a while: the stamp should not jump about.
        asked = if (move || (moved && there == 0)) asked + 1 else 0
        if (asked < if (move) 2 else 6) return
        asked = 0
        moved = !moved
        stamp = currentStamp()
    }

    /** Looks for faces in what the preview shows: a few times a second while numbering is on, else now and then for the place of the stamp. */
    private val watchFaces = object : Runnable {
        override fun run() {
            val picture = if (!videoMode) preview.bitmap else null
            if (picture == null) {
                tracker = People.Tracker()
                numbers.faces = emptyList()
                moved = false // a film keeps its stamp in one place
                asked = 0
                main.postDelayed(this, 500)
                return
            }
            // One thorough look, then two quick ones: as many as the numbers stay for a face that was missed.
            val sides = if (!numberPeople || looks++ % 3 == 0) People.LIVE else People.QUICK
            faceFinder.execute {
                // The picture lies in the middle of the view, in the shape of the photo.
                val long = this@MainActivity.shape
                val shape = if (long == null) picture.width / picture.height.toFloat() else if (picture.height > picture.width) 1 / long else long
                val width = minOf(picture.width.toFloat(), picture.height * shape)
                val left = (picture.width - width) / 2
                val top = (picture.height - width / shape) / 2
                val faces = runCatching { People.find(this@MainActivity, picture, sides) }.onFailure { Log.w(TAG, "Face search failed", it) }.getOrDefault(emptyList())
                    .map { it.copy(x = it.x - left, y = it.y - top) }
                val height = width / shape
                val area = liveStamp.area
                val box = RectF(area.left * width, area.top * height, area.right * width, area.bottom * height)
                val shown = faces.map { it.copy(x = it.x + left, y = it.y + top) }
                main.post {
                    if (!watching) return@post
                    if (!videoMode) keepFacesFree(faces, box, height)
                    numbers.faces = if (numberPeople && !videoMode) tracker.update(shown) else emptyList()
                    main.postDelayed(this, if (numberPeople) 15 else 500)
                }
            }
        }
    }
    private val showCamera = Runnable {
        if (isDestroyed || recording != null) return@Runnable
        preview.controller = null // or it keeps the old size
        preview.controller = camera
    }
    private val liveStamp = StampRenderer()
    private var watching = false
    private var tracker = People.Tracker()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTurn()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val topBar = findViewById<View>(R.id.top_bar) // only upright; there the picture runs on behind the status bar
            // In landscape the camera hole may lie between the two groups of buttons on the left.
            val dp = resources.displayMetrics.density
            val hole = insets.displayCutout?.boundingRects.orEmpty().filter { it.left == 0 }
            val fits = topBar == null && hole.all { it.top > 160 * dp && it.bottom < resources.displayMetrics.heightPixels - 160 * dp }
            findViewById<View>(R.id.side)?.updateLayoutParams { width = if (fits) maxOf(bars.left, (64 * dp).toInt()) else (64 * dp).toInt() }
            v.setPadding(if (fits) 0 else bars.left, if (topBar == null) bars.top else 0, bars.right, bars.bottom)
            topBar?.setPadding(0, bars.top, 0, 0)
            findViewById<View>(R.id.tools).updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = ((if (topBar == null) 8 else 56) * dp).toInt() + if (topBar == null) 0 else bars.top
            }
            insets
        }
        status = findViewById(R.id.status)
        shutter = findViewById(R.id.shutter)
        mode = findViewById(R.id.mode)
        flash = findViewById(R.id.flash)
        wheel = ModeWheel(findViewById(R.id.modes_scroll), findViewById(R.id.modes)) { choose(modes()[it]) }
        last = findViewById(R.id.last)
        last.clipToOutline = true // round, like its background
        source = StampSource(this)

        preview = findViewById(R.id.preview)
        numbers = findViewById(R.id.numbers)
        guides = findViewById(R.id.guides)
        lightBar = findViewById(R.id.light_bar)
        pro = ProPanel(findViewById(R.id.pro_items), findViewById(R.id.pro_bar), ::applyPro)
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Landscape is low: give the picture the height of the system bars too. A swipe brings them back.
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        camera = LifecycleCameraController(this)
        camera.isTapToFocusEnabled = false // ours also shows where, and can lock
        effect = stampEffect()
        camera.setEffects(setOf(effect))
        // Turning the phone starts this screen again: go on as it was.
        savedInstanceState?.run {
            shooting = Mode.entries[getInt("mode")]
            flashMode = getInt("flash")
            timer = getInt("timer")
            front = getBoolean("front")
            wide = getBoolean("wide")
            getString("wide_id")?.let { wideLens = it to getFloat("wide_ratio") }
            getString("last")?.let { showLast(Uri.parse(it)) }
        }
        setUpCamera()
        camera.bindToLifecycle(this)
        // The picture is cut to the size of the view, which still changes while the system bars go away: start when it stands still.
        preview.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                main.removeCallbacks(showCamera)
                main.postDelayed(showCamera, 200)
            }
        }
        // Posted: it can come in the middle of a layout, and the new buttons would stay blank.
        camera.zoomState.observe(this) { main.post { if (!isDestroyed) showZoom(it.minZoomRatio, it.maxZoomRatio, it.zoomRatio) } }
        camera.initializationFuture.addListener({ if (!isDestroyed) showControls() }, ContextCompat.getMainExecutor(this))
        findLenses()
        touchToFocus()

        shutter.setOnClickListener { press() }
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
        flash.setOnClickListener {
            // Video has a lamp: on or off. Photos can also leave it to the camera.
            when {
                noFlash != 0 -> toast(noFlash)
                videoMode -> flashMode = if (flashMode == ImageCapture.FLASH_MODE_ON) ImageCapture.FLASH_MODE_OFF else ImageCapture.FLASH_MODE_ON
                else -> flashMode = when (flashMode) {
                    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                    ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                    else -> ImageCapture.FLASH_MODE_OFF
                }
            }
            showControls()
        }
        findViewById<View>(R.id.timer).setOnClickListener {
            timer = TIMERS[(TIMERS.indexOf(timer) + 1) % TIMERS.size]
            showControls()
        }
        mode.setOnClickListener { takePhoto() }
        last.setOnClickListener { openLast() }
        findViewById<View>(R.id.settings).setOnClickListener {
            source.loadAllMaps() // so another map type is there at once when it is chosen
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        status.setOnClickListener {
            if (!granted(CAMERA)) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            else if (recording == null && !busy) switchMode()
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
        state.putInt("mode", shooting.ordinal)
        state.putInt("flash", flashMode)
        state.putInt("timer", timer)
        state.putBoolean("front", front)
        state.putBoolean("wide", wide)
        wideLens?.let { (id, ratio) -> state.putString("wide_id", id); state.putFloat("wide_ratio", ratio) }
        state.putString("last", lastUri?.toString())
    }

    override fun onStart() {
        super.onStart()
        source.start()
        holding.enable()
        main.postDelayed(settle, 1_000) // a phone that lies flat from the start says nothing
        main.post(tick)
        watching = true
        main.post(watchFaces)
        setUpCamera() // settings may have changed
        showControls()
        showPermissionState()
    }

    override fun onStop() {
        super.onStop()
        recording?.stop()
        stopCountdown()
        source.stop()
        holding.disable()
        again = false
        held = null
        main.removeCallbacks(settle)
        main.removeCallbacks(tick)
        watching = false
        main.removeCallbacks(watchFaces)
    }

    override fun onDestroy() {
        super.onDestroy()
        // No camera.unbind() here: it is app-wide and would switch off a newer screen. The lifecycle releases ours.
        main.removeCallbacks(showCamera)
        effect.close()
        overlayThread.quitSafely()
        source.close()
        faceFinder.shutdown()
        sound.release()
        if (!busy) saver.shutdown() // a photo that is still being made closes it afterwards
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

    /** The screen follows the phone. What is chosen with Turn counts while the phone lies flat and has no upright. */
    private fun applyTurn() { requestedOrientation = TURNS[if (lying) turn else 0].first }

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

    /** Why this mode or camera has no flash; 0 when it has one. */
    private val noFlash get() = when {
        shooting == Mode.NIGHT || shooting == Mode.HDR -> R.string.flash_not_series // several shots in a row
        camera.cameraInfo?.hasFlashUnit() == false -> R.string.flash_none
        else -> 0
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun showControls() {
        val filming = recording != null
        val free = !filming && !busy
        findViewById<View>(R.id.people).apply {
            isActivated = numberPeople
            contentDescription = getString(if (numberPeople) R.string.people_on else R.string.people_off)
            visibility = if (videoMode || !peopleFeature) View.GONE else View.VISIBLE // numbers are for photos only
        }
        shutter.isActivated = videoMode
        shutter.contentDescription = getString(if (filming) R.string.stop_recording else if (videoMode) R.string.start_recording else R.string.take_photo)
        mode.visibility = if (filming) View.VISIBLE else View.INVISIBLE // takes a photo while filming
        last.visibility = if (filming || lastUri == null) View.INVISIBLE else View.VISIBLE
        listOf(R.id.flip, R.id.turn, R.id.settings).forEach { findViewById<View>(it).isEnabled = free }

        val flashNow = if (noFlash != 0 || (videoMode && flashMode == ImageCapture.FLASH_MODE_AUTO)) ImageCapture.FLASH_MODE_OFF else flashMode
        flash.alpha = if (noFlash == 0) 1f else 0.4f
        val (picture, word, full) = when (flashNow) {
            ImageCapture.FLASH_MODE_ON -> Triple(R.drawable.ic_flash_on, R.string.on, R.string.flash_on)
            ImageCapture.FLASH_MODE_AUTO -> Triple(R.drawable.ic_flash_auto, R.string.mode_auto, R.string.flash_auto)
            else -> Triple(R.drawable.ic_flash_off, R.string.off, R.string.flash_off)
        }
        flash.setCompoundDrawablesWithIntrinsicBounds(0, picture, 0, 0)
        flash.setText(word)
        flash.contentDescription = getString(full)
        camera.imageCaptureFlashMode = if (videoMode) ImageCapture.FLASH_MODE_OFF else flashNow
        camera.enableTorch(flashNow == ImageCapture.FLASH_MODE_ON && videoMode)

        findViewById<TextView>(R.id.timer).apply {
            visibility = if (videoMode) View.INVISIBLE else View.VISIBLE
            text = if (timer == 0) getString(R.string.label_timer) else getString(R.string.seconds, timer)
            contentDescription = if (timer == 0) getString(R.string.timer_off) else getString(R.string.timer_on, timer)
        }
        guides.grid = !videoMode && prefs.getBoolean("grid", false)
        guides.shape = shape
        // Keep the buttons off the stamp.
        findViewById<View>(R.id.tools).apply {
            val edge = if (prefs.getString("position", "bottom") == "top") Gravity.BOTTOM else Gravity.TOP
            layoutParams = (layoutParams as FrameLayout.LayoutParams).also { it.gravity = edge or Gravity.CENTER_HORIZONTAL; it.bottomMargin = it.topMargin }
        }
        val lens = camera.cameraInfo
        findViewById<View>(R.id.pro).visibility = if (shooting == Mode.PRO && lens != null) View.VISIBLE else View.GONE
        if (shooting == Mode.PRO && lens != null) pro.fill(lens)
        showModes(free)
    }

    /** The strip with the modes this camera can do. */
    private fun showModes(free: Boolean) {
        val modes = modes()
        wheel.show(modes.map { m -> chip(getString(m.label), m == shooting, 14f) { choose(m) }.apply { isEnabled = free } }, modes.indexOf(shooting))
    }

    private fun modes() = Mode.entries.filter { it != Mode.PORTRAIT || hasVendor(it) } // only the phone maker's own can do portrait

    private fun choose(m: Mode) {
        if (recording != null || busy || m == shooting) return
        shooting = m
        setUpCamera()
        showControls()
    }

    private fun chip(words: String, chosen: Boolean, size: Float, click: () -> Unit) = TextView(this).apply {
        val dp = resources.displayMetrics.density
        text = words
        textSize = size
        gravity = Gravity.CENTER
        isSelected = chosen
        minWidth = (44 * dp).toInt()
        minHeight = (40 * dp).toInt()
        setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
        setTextColor(if (chosen) 0xFF2BE0AE.toInt() else 0xFFFFFFFF.toInt())
        if (chosen) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setOnClickListener { click() }
    }

    private fun flipCamera() {
        if (busy || !camera.initializationFuture.isDone) return
        if (!camera.hasCamera(if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA)) return
        front = !front
        wide = false
        if (shooting == Mode.PORTRAIT && !hasVendor(shooting)) shooting = Mode.PHOTO
        setUpCamera()
        showControls()
    }

    private val photoShape get() = prefs.getString("photo_shape", "full")
    /** The photo gets the shape of the space on the screen. Video keeps the usual 16:9. */
    private val fills get() = !videoMode && photoShape == "full"
    /** Long side by short side; null when the picture fills its space. */
    private val shape: Float? get() = if (fills) null else if (videoMode || photoShape == "16:9") 16 / 9f else 4 / 3f
    /** Whether the camera should give 16:9: that fits tall screens best, 4:3 the others. */
    private val wideShape: Boolean get() {
        val screen = resources.displayMetrics
        return shape?.let { it > 1.5f } ?: (maxOf(screen.widthPixels, screen.heightPixels) > 1.9f * minOf(screen.widthPixels, screen.heightPixels))
    }

    private fun plainSelector(): CameraSelector {
        val lens = wideLens?.first
        return when {
            front -> CameraSelector.DEFAULT_FRONT_CAMERA
            wide && lens != null -> CameraSelector.Builder().requireLensFacing(CameraSelector.LENS_FACING_BACK)
                .addCameraFilter { all -> all.filter { Camera2CameraInfo.from(it).cameraId == lens } }.build()
            else -> CameraSelector.DEFAULT_BACK_CAMERA
        }
    }

    private fun hasVendor(m: Mode): Boolean {
        if (m.vendor == null || (m != Mode.PORTRAIT && !prefs.getBoolean("vendor", true))) return false
        return runCatching { extensions?.isExtensionAvailable(plainSelector(), m.vendor) }.getOrNull() == true
    }

    /** Night and HDR of our own: several shots that become one photo. */
    private val takesSeries get() = (shooting == Mode.NIGHT || shooting == Mode.HDR) && !usesVendor

    /** Tells the camera what the chosen mode needs. Photos leave the video stream off: with it many phones give only small photos. */
    private fun setUpCamera() {
        val vendor = hasVendor(shooting)
        // Filling cuts the picture to the view, and the photo with it, so both stay the same.
        preview.scaleType = if (fills) PreviewView.ScaleType.FILL_CENTER else PreviewView.ScaleType.FIT_CENTER
        val lens = runCatching { plainSelector().filter(lenses).firstOrNull() }.getOrNull()
        val fullHd = lens != null && Quality.FHD in Recorder.getVideoCapabilities(lens).getSupportedQualities(DynamicRange.SDR)
        val wanted = listOf(shooting, front, wide, wideShape, vendor, videoMode && fullHd)
        if (wanted == setUp) return
        setUp = wanted
        usesVendor = vendor
        guides.hideFocus()
        findViewById<View>(R.id.light).visibility = View.GONE
        pro.reset()
        val plain = plainSelector()
        try {
            if (videoMode) camera.cameraSelector = plain // away from the phone maker's version first, that one cannot film
            camera.setEnabledUseCases(if (videoMode) CameraController.IMAGE_CAPTURE or CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE)
            camera.imageCaptureMode = if (takesSeries) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            val ratio = if (wideShape) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            camera.imageCaptureResolutionSelector = ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                // Film and photo are cut to what both show. A photo that is only nearly 16:9 makes the film too narrow for 1080p, and it drops to 720p.
                .apply { if (videoMode) setResolutionFilter { sizes, _ -> sizes.sortedByDescending { it.width * 9 == it.height * 16 } } }.build()
            // A preview that is too big would take room from the photo.
            val screen = if (wideShape) Size(1920, 1080) else Size(1440, 1080)
            camera.previewResolutionSelector = ResolutionSelector.Builder().setAspectRatioStrategy(ratio)
                // Not for video: it shares this stream and would drop to 720p.
                .apply { if (!videoMode) setResolutionStrategy(ResolutionStrategy(screen, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)) }.build()
            // With smaller sizes on the list too, the camera picks a stream that is too small for 1080p.
            if (videoMode) camera.videoCaptureQualitySelector = if (fullHd) QualitySelector.from(Quality.FHD) else QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
            if (!videoMode) camera.cameraSelector = if (vendor) extensions!!.getExtensionEnabledCameraSelector(plain, shooting.vendor!!) else plain
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not set up $wanted", e)
            usesVendor = false
            if (shooting == Mode.PORTRAIT) shooting = Mode.PHOTO
            runCatching { camera.cameraSelector = plain }.onFailure(::showError)
        }
    }

    /** Asks the phone for a separate wide lens and for the maker's own Night, HDR and Portrait. */
    private fun findLenses() {
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            val cameras = runCatching { provider.get() }.onFailure { Log.w(TAG, "No camera list", it) }.getOrNull()
            if (cameras == null || isDestroyed) return@addListener
            lenses = cameras.availableCameraInfos
            wideLens = cameras.availableCameraInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK && it.intrinsicZoomRatio < 0.95f }
                .minByOrNull { it.intrinsicZoomRatio }?.let { Camera2CameraInfo.from(it).cameraId to it.intrinsicZoomRatio }
            val found = ExtensionsManager.getInstanceAsync(this, cameras)
            found.addListener({
                extensions = runCatching { found.get() }.onFailure { Log.i(TAG, "No extensions", it) }.getOrNull()
                if (!isDestroyed && recording == null && !busy) { setUpCamera(); showControls() }
            }, ContextCompat.getMainExecutor(this))
            camera.zoomState.value?.let { showZoom(it.minZoomRatio, it.maxZoomRatio, it.zoomRatio) }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showZoom(min: Float, max: Float, ratio: Float) {
        val lens = if (front) null else wideLens?.second
        // Through the wide lens 1x means less; count from the main lens.
        val seen = if (wide && lens != null) ratio * lens else ratio
        zoomSteps = Zoom.steps(min, max, lens)
        val chosen = Zoom.current(zoomSteps, seen)
        val row = findViewById<LinearLayout>(R.id.zoom)
        row.visibility = if (zoomSteps.size > 1) View.VISIBLE else View.GONE
        row.removeAllViews()
        zoomSteps.forEachIndexed { i, step -> row.addView(chip(Zoom.label(if (i == chosen) seen else step), i == chosen, 13f) { zoomTo(step) }) }
    }

    private fun zoomTo(ratio: Float) {
        if (busy) return
        val state = camera.zoomState.value ?: return
        val toWide = !front && wideLens != null && state.minZoomRatio >= 0.95f && ratio < 0.95f
        if (toWide != wide) {
            if (recording != null) return // another lens would cut the video
            wide = toWide
            setUpCamera()
            showControls()
        }
        if (!toWide) camera.setZoomRatio(ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio))
    }

    /** Tap: focus and measure light there. Hold: the same, and keep it. Two fingers: zoom, done by CameraX. */
    private var twoFingers = false

    private fun touchToFocus() {
        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean { focusOn(e.x, e.y, false); return true }
            override fun onLongPress(e: MotionEvent) = focusOn(e.x, e.y, true)

            /** A swipe along the strip of modes goes to the next one. */
            override fun onFling(from: MotionEvent?, to: MotionEvent, speedX: Float, speedY: Float): Boolean {
                if (from == null || twoFingers) return false
                val x = to.x - from.x
                val y = to.y - from.y
                val upright = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
                val (along, across) = if (upright) x to y else y to x
                if (abs(along) < 60 * resources.displayMetrics.density || abs(along) < 2 * abs(across)) return false
                val modes = modes()
                modes.getOrNull(modes.indexOf(shooting) + if (along < 0) 1 else -1)?.let(::choose)
                return true
            }
        })
        @SuppressLint("ClickableViewAccessibility") // the view still gets every touch
        preview.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) twoFingers = false
            if (event.pointerCount > 1) twoFingers = true // zooming
            taps.onTouchEvent(event)
            view.onTouchEvent(event)
            true
        }
        lightBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, byUser: Boolean) {
                val range = camera.cameraInfo?.exposureState?.exposureCompensationRange ?: return
                if (byUser && !busy) camera.cameraControl?.setExposureCompensationIndex((range.lower + value).coerceIn(range.lower, range.upper))
            }
            override fun onStartTrackingTouch(bar: SeekBar) = main.removeCallbacks(hideLight)
            override fun onStopTrackingTouch(bar: SeekBar) { main.postDelayed(hideLight, 4_000) }
        })
    }

    private val hideLight = Runnable { findViewById<View>(R.id.light).visibility = View.GONE }

    private fun focusOn(x: Float, y: Float, lock: Boolean) {
        val control = camera.cameraControl ?: return
        if (busy || (!videoMode && !guides.picture().contains(x, y))) return // a video can have another shape
        val action = FocusMeteringAction.Builder(preview.meteringPointFactory.createPoint(x, y))
            .apply { if (lock) disableAutoCancel() else setAutoCancelDuration(5, TimeUnit.SECONDS) }.build()
        guides.focusing(x, y)
        // Also when the lens cannot focus: the light is measured there all the same.
        control.startFocusAndMetering(action).addListener({ if (!isDestroyed) guides.focused(lock) }, ContextCompat.getMainExecutor(this))
        if (lock) toast(R.string.focus_locked)

        val exposure = camera.cameraInfo?.exposureState ?: return
        if (shooting == Mode.PRO || !exposure.isExposureCompensationSupported) return
        val range = exposure.exposureCompensationRange
        lightBar.max = range.upper - range.lower
        lightBar.progress = exposure.exposureCompensationIndex - range.lower
        findViewById<View>(R.id.light).visibility = View.VISIBLE
        main.removeCallbacks(hideLight)
        main.postDelayed(hideLight, 4_000)
    }

    /** Hands the values from the Pro panel to the camera; what is on Auto stays with the camera. */
    private fun applyPro(values: ProPanel.Values?) {
        val control = camera.cameraControl ?: return
        val info = camera.cameraInfo ?: return
        val options = CaptureRequestOptions.Builder()
        if (values != null) {
            if (values.iso != null || values.time != null) {
                // The camera can only do both by itself or neither, so the other one gets a sensible value.
                val isos = Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                val times = Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                if (isos != null && times != null) {
                    options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    options.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isos.clamp(values.iso ?: 400))
                    options.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, times.clamp(values.time ?: 16_666_667L))
                }
            }
            if (values.focus != null) {
                options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, values.focus)
            }
            if (values.white != null) options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, values.white)
        }
        Camera2CameraControl.from(control).setCaptureRequestOptions(options.build())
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

    /** The shutter button, or a volume key. */
    private fun press() {
        when {
            videoMode -> toggleRecording()
            counting -> stopCountdown()
            busy -> again = !takesSeries
            timer > 0 -> { countdown = timer; counting = true; count.run() }
            else -> takePhoto()
        }
    }

    private val count = object : Runnable {
        override fun run() {
            guides.message = if (countdown > 0) "$countdown" else ""
            if (countdown-- > 0) main.postDelayed(this, 1000) else { stopCountdown(); takePhoto() }
        }
    }

    private fun stopCountdown() {
        main.removeCallbacks(count)
        countdown = 0
        counting = false
        if (!busy) guides.message = ""
    }

    override fun onKeyDown(key: Int, event: KeyEvent): Boolean {
        if (key != KeyEvent.KEYCODE_VOLUME_DOWN && key != KeyEvent.KEYCODE_VOLUME_UP) return super.onKeyDown(key, event)
        if (event.repeatCount == 0) press()
        return true
    }

    private fun takePhoto() {
        if (!granted(CAMERA) || busy) return
        val photoStamp = currentStamp()
        val location = source.position()
        val numberPeople = numberPeople
        // The photo is turned like the screen. A screen locked with Turn does not follow the phone, so there it goes by how the phone is held.
        val hold = held.takeIf { turn != 0 } ?: ViewCompat.getDisplay(preview)?.rotation ?: Surface.ROTATION_0
        val upright = camera.cameraInfo?.getSensorRotationDegrees(hold)
        // Quiet on a silenced phone, and while filming, where the click would be in the video.
        val click = recording == null && getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_NORMAL
        val look = when {
            shooting == Mode.PRO || usesVendor || !prefs.getBoolean("improve", true) -> null // the user, or the phone maker, did it already
            else -> Pictures.PLAIN
        }
        val shot = Shot(photoStamp, location, numberPeople, upright, click)
        if (takesSeries && recording == null) return takeSeries(shot, shooting == Mode.HDR)
        if (recording == null) setBusy(true)
        camera.takePicture(saver, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureStarted() = clickOnce(shot)

            override fun onCaptureSuccess(image: ImageProxy) {
                val photo = runCatching { image.use { upright(it, shot) } }
                main.post { setBusy(false) } // the next photo can be taken while this one is finished and saved
                val result = photo.mapCatching { stampAndSave(develop(it, look), shot) }
                main.post { result.onSuccess(::showLast).onFailure(::showError) }
            }

            override fun onError(e: ImageCaptureException) {
                main.post { setBusy(false); showError(e) }
            }
        })
    }

    /** What belongs to one press of the shutter. */
    private class Shot(val stamp: Stamp, val location: Location?, val numberPeople: Boolean, val rotation: Int?, var click: Boolean)

    private fun clickOnce(shot: Shot) {
        main.post {
            if (shot.click && !isDestroyed) sound.play(MediaActionSound.SHUTTER_CLICK)
            shot.click = false
        }
    }

    /** Fills the ring around the shutter while Night or HDR works; it goes by how long that took the last time. */
    private fun showWait(now: Boolean) {
        val ring = findViewById<ProgressBar>(R.id.wait)
        filling?.cancel()
        filling = null
        if (now && (shooting == Mode.NIGHT || shooting == Mode.HDR)) {
            waitStart = SystemClock.uptimeMillis()
            filling = ObjectAnimator.ofInt(ring, "progress", 0, 970).apply {
                duration = prefs.getLong("wait_$shooting", 6_000)
                interpolator = LinearInterpolator()
                start()
            }
            ring.visibility = View.VISIBLE
        } else {
            if (ring.visibility == View.VISIBLE) prefs.edit().putLong("wait_$shooting", SystemClock.uptimeMillis() - waitStart).apply()
            ring.visibility = View.INVISIBLE
        }
    }

    private fun setBusy(now: Boolean) {
        busy = now
        if (isDestroyed) {
            if (!now) saver.shutdown()
            return
        }
        shutter.isEnabled = !now || !takesSeries
        showWait(now)
        guides.message = ""
        showControls()
        if (!now && again) { again = false; press() }
    }

    /** Several shots in a row, made into one photo: equal ones for Night; normal, darker and lighter ones for HDR. */
    private fun takeSeries(shot: Shot, hdr: Boolean) {
        val control = camera.cameraControl ?: return
        val exposure = camera.cameraInfo?.exposureState ?: return
        val normal = exposure.exposureCompensationIndex
        val range = exposure.exposureCompensationRange
        val step = exposure.exposureCompensationStep.toFloat()
        val plan = if (hdr && exposure.isExposureCompensationSupported && step > 0) {
            val two = (2 / step).roundToInt()
            listOf(normal, range.clamp(normal - two), range.clamp(normal + two)).distinct()
        } else List(if (Runtime.getRuntime().maxMemory() < 400L shl 20) 4 else 6) { normal }
        val shots = mutableListOf<Mat>()
        var turn = 0

        setBusy(true)
        guides.message = getString(R.string.hold_still)
        // Turning the phone would restart the screen in the middle of it.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED

        fun finish(error: Throwable?) {
            if (hdr) runCatching { control.setExposureCompensationIndex(normal) }
            if (shots.isEmpty()) {
                applyTurn()
                setBusy(false)
                return showError(error ?: Exception("no picture"))
            }
            if (!isDestroyed) guides.message = getString(R.string.saving)
            saver.execute {
                val result = runCatching {
                    val rgb = if (shots.size == 1) shots.single() else Pictures.merge(shots, hdr)
                    Pictures.finish(rgb, if (hdr) Pictures.HDR else Pictures.NIGHT)
                    val flat = Pictures.toBitmap(rgb)
                    rgb.release()
                    stampAndSave(turned(flat, android.graphics.Rect(0, 0, flat.width, flat.height), turn), shot)
                }
                main.post {
                    if (!isDestroyed) applyTurn()
                    setBusy(false)
                    result.onSuccess(::showLast).onFailure(::showError)
                }
            }
        }

        fun next(i: Int) {
            if (i == plan.size) return finish(null)
            val shoot = Runnable {
                runCatching {
                    camera.takePicture(saver, object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureStarted() = clickOnce(shot)

                        override fun onCaptureSuccess(image: ImageProxy) {
                            val added = runCatching {
                                image.use {
                                    val raw = it.toBitmap()
                                    turn = Pictures.turn(shot.rotation, it.imageInfo.rotationDegrees, raw.width, raw.height)
                                    shots += Pictures.toMat(raw, it.cropRect)
                                    raw.recycle()
                                }
                            }
                            main.post { if (added.isSuccess) next(i + 1) else finish(added.exceptionOrNull()) }
                        }

                        // With what there is so far, a photo can still be made.
                        override fun onError(e: ImageCaptureException) { main.post { finish(e) } }
                    })
                }.onFailure(::finish)
            }
            if (!hdr || plan.size == 1) return shoot.run()
            // The answer comes when the camera has got used to the new brightness. Sometimes it never comes: then go on without it.
            var gone = false
            val go = Runnable { if (!gone) { gone = true; shoot.run() } }
            control.setExposureCompensationIndex(plan[i]).addListener(go, ContextCompat.getMainExecutor(this))
            main.postDelayed(go, 1_500)
        }
        next(0)
    }

    private fun turned(raw: Bitmap, crop: android.graphics.Rect, rotation: Int): Bitmap {
        val photo = Bitmap.createBitmap(raw, crop.left, crop.top, crop.width(), crop.height(), Matrix().apply { postRotate(rotation.toFloat()) }, true)
        return if (photo.isMutable) photo else photo.copy(Bitmap.Config.ARGB_8888, true)
    }

    private fun upright(image: ImageProxy, shot: Shot): Bitmap {
        val raw = image.toBitmap()
        return turned(raw, image.cropRect, Pictures.turn(shot.rotation, image.imageInfo.rotationDegrees, raw.width, raw.height))
    }

    /** Makes [photo] better when [look] asks for it. */
    private fun develop(photo: Bitmap, look: Pictures.Look?): Bitmap {
        // The plain photo is better than none.
        if (look != null) runCatching { Pictures.finish(photo, look) }.onFailure { Log.e(TAG, "Could not improve the photo", it) }
        return photo
    }

    private fun stampAndSave(photo: Bitmap, shot: Shot): Uri {
        val stamp = shot.stamp
        val location = shot.location
        val numberPeople = shot.numberPeople
        val canvas = Canvas(photo)
        // Look before the stamp is on, it keeps faces free where it can.
        val everybody = run {
            // Without numbers is better than no photo at all. Only for the stamp, one quick look is enough.
            runCatching { People.find(this, photo, if (numberPeople) People.PHOTO else People.LIVE) }.onFailure { Log.e(TAG, "Face search failed", it) }.getOrDefault(emptyList())
        }
        val renderer = StampRenderer()
        renderer.draw(canvas, photo.width, photo.height, stamp, everybody)
        if (numberPeople) {
            People.drawNumbers(canvas, everybody) // over the stamp too, or the count would be wrong
            val message = if (everybody.isEmpty()) getString(R.string.no_people) else resources.getQuantityString(R.plurals.people, everybody.size, everybody.size)
            main.post { if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }

        val values = media("IMG", "image/jpeg", Environment.DIRECTORY_PICTURES).apply { if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.IS_PENDING, 1) }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("storage not available")
        try {
            contentResolver.openOutputStream(uri)!!.use { check(photo.compress(Bitmap.CompressFormat.JPEG, 97, it)) { "storage full" } }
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
        if (recording == null) last.visibility = View.VISIBLE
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
        val TIMERS = listOf(0, 3, 10)
        /** Kept here because turning restarts the screen, and a new one that starts wrong would turn again. */
        private var lying = false

        val TURNS = listOf(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR to R.string.turn_auto,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE to R.string.turn_landscape,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to R.string.turn_portrait,
        )
    }
}
