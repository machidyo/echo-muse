package jp.nuits.echomuse.ui

import android.Manifest
import jp.nuits.echomuse.R
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import jp.nuits.echomuse.board.BoardAlertLevel
import jp.nuits.echomuse.board.weatherKind
import jp.nuits.echomuse.protocol.AvatarAssets
import jp.nuits.echomuse.protocol.GadgetStateStore
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.echomuse.wakeword.WakeSensitivity
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

class PerimeterFrameView(context: android.content.Context) : View(context) {
    enum class SignalMode {
        OFF,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        WARNING,
        ERROR,
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val strokeWidthPx = dp(9f)
    private var mode: SignalMode = SignalMode.OFF
    private var dimFactor: Float = 1f
    private var countdownEnd = 0L
    private val border = Path()
    private val remainingBorder = Path()
    private val measure = PathMeasure()
    private var phaseStartMs = System.currentTimeMillis()

    fun setCountdown(seconds: Int) {
        if (seconds == 0 && countdownEnd == 0L) return
        if (seconds > 0 && countdownEnd != 0L) return
        countdownEnd = if (seconds == 0) 0L else android.os.SystemClock.uptimeMillis() + seconds * 1000L
        invalidate()
    }

    fun setSignal(newMode: SignalMode, nightDim: Boolean) {
        val changed = mode != newMode || dimFactor != (if (nightDim) 0.55f else 1f)
        mode = newMode
        dimFactor = if (nightDim) 0.55f else 1f
        if (changed) {
            phaseStartMs = System.currentTimeMillis()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == SignalMode.OFF) return

        val now = System.currentTimeMillis()
        val t = (now - phaseStartMs) / 1000.0
        val half = strokeWidthPx / 2f
        rect.set(half, half, width - half, height - half)

        val baseColor = when (mode) {
            SignalMode.OFF -> return
            SignalMode.CONNECTING -> 0xFF38BDF8.toInt() // Sky Blue
            SignalMode.LISTENING -> 0xFF00D4FF.toInt() // Bright Cyan
            SignalMode.THINKING -> 0xFFA78BFA.toInt() // Violet
            SignalMode.SPEAKING -> 0xFF34D399.toInt() // Emerald
            SignalMode.WARNING -> 0xFFF59E0B.toInt() // Amber
            SignalMode.ERROR -> 0xFFEF4444.toInt() // Coral Red
        }

        val pulse = when (mode) {
            SignalMode.CONNECTING -> (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 2 * PI / 1.4))).toFloat()
            SignalMode.SPEAKING -> (0.65 + 0.35 * (0.5 + 0.5 * sin(t * 2 * PI / 0.9))).toFloat()
            SignalMode.THINKING -> 0.55f
            else -> 0.95f
        }
        val alpha = (255 * pulse * dimFactor).toInt().coerceIn(40, 255)
        strokePaint.strokeWidth = strokeWidthPx
        strokePaint.color = (baseColor and 0x00FFFFFF) or (alpha shl 24)
        if (countdownEnd != 0L && mode == SignalMode.LISTENING) {
            val fraction = ((countdownEnd - android.os.SystemClock.uptimeMillis()) / 5000f).coerceIn(0f, 1f)
            border.rewind()
            border.addRoundRect(rect, dp(10f), dp(10f), Path.Direction.CW)
            measure.setPath(border, true)
            remainingBorder.rewind()
            measure.getSegment(0f, measure.length * fraction, remainingBorder, true)
            strokePaint.color = 0x40FFD38A
            canvas.drawPath(border, strokePaint)
            strokePaint.color = 0xFFFFD38A.toInt()
            canvas.drawPath(remainingBorder, strokePaint)
            if (fraction > 0f) postInvalidateDelayed(33L)
            return
        }
        canvas.drawRoundRect(rect, dp(10f), dp(10f), strokePaint)

        if (mode == SignalMode.THINKING) {
            val cycle = ((t % 1.2) / 1.2).toFloat()
            val pos = if (cycle < 0.5f) cycle * 2f else (1f - cycle) * 2f
            val bandW = width * 0.28f
            val left = pos * (width - bandW)
            sweepPaint.color = (0xFFC4B5FD.toInt() and 0x00FFFFFF) or ((240 * dimFactor).toInt() shl 24)
            canvas.drawRoundRect(left, 0f, left + bandW, strokeWidthPx * 1.15f, dp(4f), dp(4f), sweepPaint)
        }

        if (mode == SignalMode.CONNECTING || mode == SignalMode.THINKING || mode == SignalMode.SPEAKING) {
            postInvalidateDelayed(33L)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class StageVisualizerView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase: CallPhase = CallPhase.LISTENING
    private var smoothedLevel = 0.15f

    fun updateState(callPhase: CallPhase, micRms: Int) {
        phase = callPhase
        val norm = (micRms / 1800f).coerceIn(0.08f, 1.0f)
        smoothedLevel = smoothedLevel * 0.55f + norm * 0.45f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val t = System.currentTimeMillis() / 1000.0

        when (phase) {
            CallPhase.LISTENING -> {
                paint.color = Color.WHITE
                val barW = dp(9f)
                val gap = dp(9f)
                val maxH = dp(112f).coerceAtMost(height * 0.78f)
                val minH = dp(22f)
                val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                val totalW = weights.size * barW + (weights.size - 1) * gap
                var x = cx - totalW / 2f
                for (i in weights.indices) {
                    val wave = (0.85 + 0.15 * sin(t * 7.0 + i * 0.9)).toFloat()
                    val h = (minH + (maxH - minH) * smoothedLevel * weights[i] * wave).coerceIn(minH, maxH)
                    canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
                    x += barW + gap
                }
                postInvalidateDelayed(40L)
            }
            CallPhase.THINKING -> {
                val r = dp(12f)
                val gap = dp(34f)
                for (i in -1..1) {
                    val pulse = (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 5.0 - i * 0.85))).toFloat()
                    val alpha = (255 * pulse).toInt().coerceIn(60, 255)
                    paint.color = (0xFFA78BFA.toInt() and 0x00FFFFFF) or (alpha shl 24)
                    val radius = r * (0.8f + 0.3f * pulse)
                    canvas.drawCircle(cx + i * gap, cy, radius, paint)
                }
                postInvalidateDelayed(40L)
            }
            else -> {
                val r = dp(24f)
                val pulse = (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.0))).toFloat()
                paint.color = (0xFF38BDF8.toInt() and 0x00FFFFFF) or ((220 * pulse).toInt() shl 24)
                canvas.drawCircle(cx, cy, r * (0.85f + 0.2f * pulse), paint)
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clockJob: Job? = null

    private lateinit var rootFrame: FrameLayout
    private lateinit var perimeterView: PerimeterFrameView
    private lateinit var dimScrimView: View

    // Mode containers
    private lateinit var standbyContainer: FrameLayout
    private lateinit var callContainer: FrameLayout
    private lateinit var setupContainer: FrameLayout
    private lateinit var settingsOverlay: FrameLayout

    // Standby views
    private lateinit var micState: TextView
    private lateinit var walk: StandbyMotion
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var pinnedNoticeView: TextView
    private lateinit var standbyPrimaryCard: FrameLayout
    private lateinit var standbyAvatarImage: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    private lateinit var standbyPrimaryTitle: TextView

    // Board views (weather / warnings)
    private lateinit var weatherPanel: FrameLayout
    private lateinit var weatherTitle: TextView
    private lateinit var weatherIcon: WeatherIconView
    private lateinit var weatherTemps: TextView
    private lateinit var infoBand: InfoBandView
    private var bandJob: Job? = null
    private var bandSignature: String? = null
    private var lastWeatherKey: String? = null

    private lateinit var callHeaderText: TextView
    private lateinit var callLiveVideoView: TextureView
    private lateinit var callAvatarImage: ImageView
    private lateinit var stageVisualizer: StageVisualizerView
    private lateinit var captionScrollView: ScrollView
    private lateinit var captionTextView: TextView
    private lateinit var jumpLatestBtn: TextView
    private lateinit var bargeInBtn: TextView
    private lateinit var callName: TextView
    private lateinit var callMode: TextView

    // Avatar & live H.264 media state
    private var loadedStillKey: String? = null
    private var loadedStillBitmap: Bitmap? = null
    private lateinit var callAvatarVideo: TextureView
    private var clipPlayer: MediaPlayer? = null
    private var clipTarget: TextureView? = null
    private var playingClip: File? = null
    private var playingAssets: AvatarAssets? = null
    private var resumed = false
    private var callLiveSurface: Surface? = null
    private var lastLiveVideoW: Int = 0
    private var lastLiveVideoH: Int = 0

    // Setup views
    private lateinit var setupStepHeader: TextView
    private lateinit var setupCloseBtn: TextView
    private lateinit var setupTitle: TextView
    private lateinit var setupStatus: TextView
    private lateinit var setupPrimaryBtn: TextView
    private lateinit var setupSecondaryBtn: TextView
    private lateinit var setupHelpTitle: TextView
    private lateinit var setupHelp: TextView

    // Settings views
    private lateinit var tokenStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var wakeSwitch: android.widget.Switch
    private lateinit var modeButtons: List<TextView>
    private lateinit var sensitivityButtons: Map<WakeSensitivity, TextView>
    private lateinit var sessionLimitButtons: Map<Int, TextView>
    private lateinit var kioskSwitch: android.widget.Switch
    private lateinit var diagLogSwitch: android.widget.Switch
    private lateinit var boardSwitch: android.widget.Switch
    private lateinit var regionPrefButton: TextView
    private lateinit var regionAreaButton: TextView
    private lateinit var regionCityButton: TextView
    private lateinit var callRemainingText: TextView

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FMT = DateTimeFormatter.ofPattern("M月d日（E）", Locale.JAPANESE)

        // この時刻より前は今日、以降は明日の天気を表示する。
        private const val WEATHER_SWITCH_HOUR = 17
        private const val REQ_PERMISSIONS = 2001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        buildLayout()
        applyImmersiveFullscreen()
        window.decorView.post { applyImmersiveFullscreen() }
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            EchoMuseRuntime.state.collect { st ->
                renderState(st)
            }
        }
        clockJob = uiScope.launch {
            while (isActive) {
                updateClockText()
                updateCallRemainingText()
                walk.tick(standbyContainer.isShown && hasWindowFocus() && settingsOverlay.visibility != View.VISIBLE,
                    EchoMuseRuntime.state.value.nightDimEnabled)
                delay(1000L)
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ensureScreenUnlockedAndAwake()
        applyImmersiveFullscreen()
    }

    private fun ensureScreenUnlockedAndAwake() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        renderState(EchoMuseRuntime.state.value)
        applyImmersiveFullscreen()
        EchoMuseRuntime.refreshPermissions()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            settingsOverlay.visibility = View.GONE
            return
        }
        val st = EchoMuseRuntime.state.value
        when (st.effectiveStage) {
            ScreenStage.CALL -> {
                EchoMuseRuntime.hangupCall("back_button")
                return
            }
            ScreenStage.SETUP -> {
                if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
                    EchoMuseRuntime.openSetupStep(null)
                    return
                }
            }
            ScreenStage.STANDBY -> {
                // Resident smart-display screen: ignore stray Back gestures so the UI stays visible.
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
        walk.stop()
        releaseClip()
    }

    override fun onDestroy() {
        releaseClip()
        EchoMuseRuntime.attachVideoSurface(null)
        callLiveSurface?.release()
        callLiveSurface = null
        clockJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        val needed = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        EchoMuseRuntime.refreshPermissions()
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }

        standbyContainer = buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        settingsOverlay = buildSettingsOverlay()

        perimeterView = PerimeterFrameView(this)
        dimScrimView = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            isClickable = false
        }

        rootFrame.addView(standbyContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(callContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setupContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(perimeterView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(dimScrimView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(rootFrame)
        updateClockText()
    }

    private val mint = 0xFF9AF4E3.toInt()
    private val ink = 0xFF072E36.toInt()

    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.icon(id: Int, size: Int, color: Int = Color.WHITE) {
        val image = getDrawable(id)!!.mutate()
        image.setTint(color)
        image.setBounds(0, 0, size, size)
        compoundDrawablePadding = 10
        setCompoundDrawables(image, null, null, null)
    }

    // Pixel coordinates match the fixed 960 x 480 Echo Show panel.
    private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
        addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun roundButton(id: Int, description: String, action: () -> Unit) = label("", 1).apply {
        background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
        icon(id, 26)
        setPadding(14, 0, 14, 0)
        contentDescription = description
        setOnClickListener { action() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) walk.touch(true)
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            walk.touch(false)
        }
        return handled
    }

    private fun buildStandbyLayout() = FrameLayout(this).apply {
        val lake = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.FIT_XY
            translationX = 55f
        }
        place(lake, -67, -34, 1094, 548)
        val shade = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x000A1536, 0x9E0A1536.toInt(), 0xBB0B1639.toInt()))
            alpha = 0f
        }
        place(shade, 240, 0, 720, 480)
        val panel = FrameLayout(context).apply { clipChildren = false }
        addView(panel, MATCH_PARENT, MATCH_PARENT)
        // マイクOFFのときだけ出す表示。タップでソフトウェアミュートを切り替える。
        micState = label("", 17, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(0xFFFF949A.toInt())
            icon(R.drawable.ic_muted, 25, 0xFFFF949A.toInt())
            visibility = View.GONE
            setOnClickListener { EchoMuseRuntime.toggleSoftwareMicMuted() }
        }
        panel.place(micState, 64, 14, 370, 44)
        val gear = roundButton(R.drawable.ic_gear, "設定") {
            walk.stop()
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
        }
        // 設定ボタンは右上に固定。左右入れ替えでも動かさない。
        panel.place(gear, 890, 14, 54, 54)
        val clock = FrameLayout(context).apply {
            clipChildren = false
            clockTextView = label("", 200).apply {
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                letterSpacing = -0.04f
                maxLines = 1
            }
            // 時刻・日付・天気パネルは同じ幅の枠に置き、時刻と日付は中央で揃える。
            place(clockTextView, 0, 0, 480, 238)
            dateTextView = label("", 28)
            place(dateTextView, 0, 215, 480, 40)
            // 今日（17時以降は明日）の天気パネル。時計グループの子なので、
            // 焼き付き防止の左右入れ替えにも追従する。
            weatherPanel = FrameLayout(context).apply {
                background = roundedBg(0x730A1536, 16f)
                visibility = View.GONE
                weatherTitle = label("", 16, true).apply {
                    setTextColor(0xFF7DE8D4.toInt())
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
                place(weatherTitle, 16, 9, 380, 22)
                weatherIcon = WeatherIconView(context)
                place(weatherIcon, 16, 38, 56, 56)
                weatherTemps = label("", 27).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
                place(weatherTemps, 90, 38, 310, 56)
            }
            place(weatherPanel, 40, 289, 400, 104)
        }
        // 横の余白は 左:中央:右 = 3:2:3（時刻の文字幅 約438 + キャラ 340 の残り 182 を 68/46/68）。
        // 時刻の枠は文字より左右 21 ほど広く取り、折り返さないようにしている。
        panel.place(clock, 47, 39, 480, 393)
        clock.pivotY = 197f
        clock.pivotX = 240f
        val portrait = FrameLayout(context).apply {
            clipChildren = false
            background = roundedBg(0x17FFFFFF, 170f)
        }
        panel.place(portrait, 552, 52, 340, 340)
        val rim = View(context).apply { background = roundedBg(0x75FFFFFF, 162f) }
        portrait.place(rim, 8, 8, 324, 324)
        standbyPrimaryCard = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    kotlin.math.hypot(event.x - width / 2f, event.y - height / 2f) > width / 2f) return false
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            background = roundedBg(Color.WHITE, 159f)
            outlineProvider = roundedOutline(159f)
            clipToOutline = true
            contentDescription = "Muse と話す"
        }
        portrait.place(standbyPrimaryCard, 11, 11, 318, 318)
        standbyAvatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, 14, 29, 290, 290)
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, 14, 29, 290, 290)
        standbyPrimaryTitle = label("", 23, true).apply {
            setTextColor(ink)
            setPadding(44, 0, 44, 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, MATCH_PARENT, MATCH_PARENT)
        // 状態表示（「Muse 再接続中...」など）はキャラの下。キャラのグループの子なので
        // 左右入れ替えにも追従する。
        pinnedNoticeView = label("", 18)
        portrait.place(pinnedNoticeView, -40, 346, 420, 32)
        walk = StandbyMotion(panel, lake, shade, portrait, clock, listOf(micState))
        // Bottom info band (weather advisories/warnings marquee),
        // fixed outside the moving panel. Hidden unless there is info.
        infoBand = InfoBandView(context)
        place(infoBand, 0, 444, 960, 36)
    }

    private fun buildCallLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setBackgroundColor(0xFF11172E.toInt())
        callName = label("", 24, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            icon(R.drawable.ic_wave, 34, mint)
        }
        place(callName, 484, 28, 276, 54)
        callMode = label("", 18).apply { setTextColor(0xFFB4C1DF.toInt()); gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        place(callMode, 768, 28, 152, 54)
        callRemainingText = label("", 28, true).apply {
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(16, 0, 16, 0)
            background = roundedBg(0xB3000000.toInt(), 20f)
            visibility = View.INVISIBLE
        }
        place(callRemainingText, 24, 8, 248, 40)
        val orb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 396f
            setGradientCenter(.65f, .28f)
            colors = intArrayOf(0xFFD3FFF7.toInt(), 0xFF47C9D6.toInt(), 0xFF6158C7.toInt(), 0xFFFFABAF.toInt())
        }
        val callBodyFrame = FrameLayout(context).apply {
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
        }
        place(callBodyFrame, 30, 30, 420, 420)
        callLiveVideoView = TextureView(context).apply {
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    callLiveSurface?.release()
                    val surf = Surface(st)
                    callLiveSurface = surf
                    EchoMuseRuntime.attachVideoSurface(surf)
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    EchoMuseRuntime.attachVideoSurface(null)
                    callLiveSurface?.release()
                    callLiveSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        val videoBackdrop = View(context).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(videoBackdrop, MATCH_PARENT, MATCH_PARENT)
        callBodyFrame.place(callLiveVideoView, 35, 35, 350, 350)
        callAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        callBodyFrame.place(callAvatarImage, 19, 38, 382, 382)
        callAvatarVideo = avatarVideo()
        callBodyFrame.place(callAvatarVideo, 19, 38, 382, 382)
        stageVisualizer = StageVisualizerView(context).apply { background = orb }
        callBodyFrame.addView(stageVisualizer, MATCH_PARENT, MATCH_PARENT)
        callHeaderText = label("", 23, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(mint)
        }
        place(callHeaderText, 484, 88, 436, 58)
        captionScrollView = ScrollView(context).apply {
            setPadding(0, 6, 0, 6)
            isVerticalScrollBarEnabled = true
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_MOVE || ev.action == MotionEvent.ACTION_DOWN) {
                    userScrolledUp = true
                    jumpLatestBtn.visibility = View.VISIBLE
                    scheduleAutoScrollResume()
                }
                false
            }
            captionTextView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setLineSpacing(dp(6).toFloat(), 1.15f)
                setTextColor(0xFFFFFFFF.toInt())
            }
            addView(captionTextView, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        place(captionScrollView, 484, 146, 436, 220)
        jumpLatestBtn = TextView(context).apply {
            text = "↓ 最新へ"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF0B0E14.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = roundedBg(0xFF38BDF8.toInt(), dp(20).toFloat())
            visibility = View.GONE
            setOnClickListener {
                userScrolledUp = false
                visibility = View.GONE
                captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        place(jumpLatestBtn, 755, 308, 160, 54)
        bargeInBtn = label("割り込む", 22, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 32f)
            setOnClickListener {
                if (EchoMuseRuntime.state.value.callPhase == CallPhase.SPEAKING) EchoMuseRuntime.bargeInCall()
            }
        }
        place(bargeInBtn, 484, 382, 190, 64)
        val hangup = label("終了", 23, true).apply {
            background = roundedBg(0xFFFA686D.toInt(), 32f)
            setTextColor(0xFF240D14.toInt())
            icon(R.drawable.ic_phone, 26, 0xFF240D14.toInt())
            setPadding(33, 0, 33, 0)
            setOnClickListener { EchoMuseRuntime.hangupCall() }
        }
        place(hangup, 766, 382, 154, 64)
        callRemainingText.bringToFront()
    }

    private fun buildSetupLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setupStepHeader = label("", 30, true).apply { gravity = Gravity.CENTER_VERTICAL }
        place(setupStepHeader, 40, 28, 750, 54)
        setupCloseBtn = roundButton(R.drawable.ic_close, "待機へ戻る") { EchoMuseRuntime.openSetupStep(null) }
        place(setupCloseBtn, 866, 28, 54, 54)
        setupTitle = label("", 26, true)
        place(setupTitle, 40, 94, 880, 44)
        setupStatus = label("", 20).apply { setTextColor(mint) }
        place(setupStatus, 40, 140, 880, 74)
        setupHelpTitle = label("", 20, true)
        place(setupHelpTitle, 40, 218, 880, 36)
        setupHelp = label("", 19).apply {
            setTextColor(0xFFD4DAEF.toInt())
            setLineSpacing(6f, 1f)
        }
        place(setupHelp, 40, 256, 880, 108)
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER }
        setupSecondaryBtn = label("", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 30f, 0x2BFFFFFF, 1)
            setPadding(26, 0, 26, 0)
        }
        actions.addView(setupSecondaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 60).apply { marginEnd = 16 })
        setupPrimaryBtn = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(30, 0, 30, 0)
        }
        actions.addView(setupPrimaryBtn, WRAP_CONTENT, 60)
        place(actions, 40, 380, 880, 60)
    }

    private fun buildSettingsOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        place(label("設定", 30, true), 40, 28, 62, 54)
        place(roundButton(R.drawable.ic_close, "閉じる") { overlay.visibility = View.GONE }, 866, 28, 54, 54)
        fun row(title: String, y: Int): LinearLayout {
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(title, 22).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, 38, 1f))
            place(line, 40, y, 880, 38)
            if (y > 80) place(View(context).apply { setBackgroundColor(0x21FFFFFF) }, 40, y, 880, 1)
            return line
        }
        fun LinearLayout.option(name: String, action: () -> Unit): TextView {
            val button = label(name, 19, true).apply {
                setPadding(24, 0, 24, 0)
                background = roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, 36).apply { marginStart = 14 })
            return button
        }
        val modes = row("通話モード", 80)
        modeButtons = listOf("音声", "映像").mapIndexed { index, name ->
            modes.option(name) {
                if (EchoMuseRuntime.state.value.videoCallEnabled != (index == 1)) EchoMuseRuntime.toggleVideoCallMode()
            }
        }
        wakeSwitch = android.widget.Switch(context).apply {
            contentDescription = "Hey Muse の音声待受"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setWakeWordEnabled(isChecked) }
        }
        row("「Hey Muse」で呼び出す", 118).addView(wakeSwitch, 80, 36)
        val sensitivity = row("Hey Muse の感度", 156)
        sensitivityButtons = mapOf(WakeSensitivity.LOW to "低", WakeSensitivity.DEFAULT to "標準",
            WakeSensitivity.HIGH to "高").mapValues { (level, name) ->
            sensitivity.option(name) { EchoMuseRuntime.setWakeSensitivity(level) }
        }
        val pairing = row("Bluetooth ペアリング", 194)
        pairStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        pairing.addView(pairStatus)
        pairing.option("再ペアリング") {
            overlay.visibility = View.GONE
            EchoMuseRuntime.openSetupStep(2)
        }
        val token = row("SDKトークン", 232)
        tokenStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        token.addView(tokenStatus)
        token.option("変更") {
            overlay.visibility = View.GONE
            showTokenInputDialog()
        }
        val sessionLimit = row("セッション上限", 270)
        sessionLimitButtons = mapOf(300 to "5分", 600 to "10分", 900 to "15分",
            1800 to "30分", 3600 to "60分").mapValues { (sec, name) ->
            sessionLimit.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
        }
        kioskSwitch = android.widget.Switch(context).apply {
            contentDescription = "常時全面"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setKioskEnabled(isChecked) }
        }
        row("常時全面", 308).addView(kioskSwitch, 80, 36)
        diagLogSwitch = android.widget.Switch(context).apply {
            contentDescription = "診断ログ"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setWakeDiagLogEnabled(isChecked) }
        }
        row("診断ログ", 346).addView(diagLogSwitch, 80, 36)
        boardSwitch = android.widget.Switch(context).apply {
            contentDescription = "天気・警報"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setBoardEnabled(isChecked) }
        }
        row("天気・警報", 384).addView(boardSwitch, 80, 36)
        // Board region: three cycle buttons (prefecture / forecast
        // area / municipality). Each tap advances that stage; the
        // weather board stays empty until a region is selected.
        val region = row("天気の地域", 422)
        regionPrefButton = region.option("") { EchoMuseRuntime.cycleBoardRegionPref() }.apply {
            contentDescription = "地域・都道府県"
        }
        regionAreaButton = region.option("") { EchoMuseRuntime.cycleBoardRegionArea() }.apply {
            contentDescription = "地域・予報エリア"
        }
        regionCityButton = region.option("") { EchoMuseRuntime.cycleBoardRegionCity() }.apply {
            contentDescription = "地域・市町村"
        }
    }

    private fun showTokenInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(this).apply {
            text = "0 / 48 文字（先頭 mgst_）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "mgst_..."
            setText("mgst_")
            setSelection(text.length)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString()?.trim() ?: ""
                    val ok = GadgetStateStore.isValidSdkToken(str)
                    counterText.text = if (ok) "${str.length} / 48 文字 ✓ 有効な形式" else "${str.length} / 48 文字"
                    counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
                }
            })
        }
        container.addView(counterText)
        container.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Muse Gadget SDKトークンを入力")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val res = EchoMuseRuntime.setSdkToken(input.text.toString())
                if (res.isFailure) {
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("トークン形式エラー")
                        .setMessage(res.exceptionOrNull()?.message ?: "無効なトークンです")
                        .setPositiveButton("再入力") { _, _ -> showTokenInputDialog() }
                        .setNegativeButton("キャンセル", null)
                        .show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun updateCallRemainingText() {
        if (!::callRemainingText.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val endsAt = st.callEndsAtElapsedMs
        val text = if (st.callPhase != CallPhase.IDLE && endsAt > 0L) {
            val remainMs = (endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            val totalSec = (remainMs + 999L) / 1000L
            "残り %d:%02d".format(totalSec / 60, totalSec % 60)
        } else {
            ""
        }
        if (callRemainingText.text.toString() != text) {
            callRemainingText.text = text
        }
        callRemainingText.visibility = if (text.isEmpty()) View.INVISIBLE else View.VISIBLE
    }

    private fun updateClockText() {
        if (!::clockTextView.isInitialized) return
        val now = LocalDateTime.now()
        val timeText = TIME_FMT.format(now)
        val dateText = DATE_FMT.format(now)
        if (clockTextView.text.toString() != timeText) {
            // コロンはベースライン基準だと数字より下に寄るので、数字の縦中央まで持ち上げる。
            val styled = android.text.SpannableString(timeText)
            val colon = timeText.indexOf(':')
            if (colon >= 0) {
                styled.setSpan(CenteredColonSpan(), colon, colon + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            clockTextView.text = styled
        }
        if (dateTextView.text.toString() != dateText) {
            dateTextView.text = dateText
        }
        renderWeather(EchoMuseRuntime.state.value)
    }

    /** コロンの上下中心を、同じフォントの数字の上下中心に合わせる。 */
    private class CenteredColonSpan : android.text.style.MetricAffectingSpan() {
        private val bounds = android.graphics.Rect()

        override fun updateDrawState(tp: android.text.TextPaint) = shift(tp)

        override fun updateMeasureState(tp: android.text.TextPaint) = shift(tp)

        private fun shift(tp: android.text.TextPaint) {
            tp.getTextBounds("0", 0, 1, bounds)
            val digitCenter = bounds.exactCenterY()
            tp.getTextBounds(":", 0, 1, bounds)
            val colonCenter = bounds.exactCenterY()
            tp.baselineShift += Math.round(digitCenter - colonCenter)
        }
    }

    private fun scheduleAutoScrollResume() {
        lastAutoScrollResetJob?.cancel()
        lastAutoScrollResetJob = uiScope.launch {
            delay(4000L)
            userScrolledUp = false
            jumpLatestBtn.visibility = View.GONE
            captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private var lastAppliedDimBrightness: Boolean? = null
    private var lastRenderedStage: ScreenStage? = null

    private fun renderState(st: EchoMuseUiState) {
        val stage = st.effectiveStage
        if (stage != lastRenderedStage) {
            lastRenderedStage = stage
            applyImmersiveFullscreen()
            if (stage == ScreenStage.CALL) {
                // Always dismiss settings overlay when a call starts so the Hang-up button is never covered.
                settingsOverlay.visibility = View.GONE
                userScrolledUp = false
                jumpLatestBtn.visibility = View.GONE
                lastLiveVideoW = 0
                lastLiveVideoH = 0
            }
        }
        val applyLowBrightness = st.nightDimEnabled && stage != ScreenStage.CALL
        dimScrimView.visibility = if (applyLowBrightness) View.VISIBLE else View.GONE
        if (lastAppliedDimBrightness != applyLowBrightness) {
            lastAppliedDimBrightness = applyLowBrightness
            val lp = window.attributes
            lp.screenBrightness = if (applyLowBrightness) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }

        // Perimeter frame signal
        val sig = when {
            st.callPhase == CallPhase.CONNECTING || st.callPhase == CallPhase.WAKING_VM ->
                PerimeterFrameView.SignalMode.CONNECTING
            st.callPhase == CallPhase.LISTENING -> PerimeterFrameView.SignalMode.LISTENING
            st.callPhase == CallPhase.THINKING -> PerimeterFrameView.SignalMode.THINKING
            st.callPhase == CallPhase.SPEAKING -> PerimeterFrameView.SignalMode.SPEAKING
            st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> PerimeterFrameView.SignalMode.ERROR
            st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> PerimeterFrameView.SignalMode.WARNING
            else -> PerimeterFrameView.SignalMode.OFF
        }
        perimeterView.setSignal(sig, applyLowBrightness)
        perimeterView.setCountdown(if (sig == PerimeterFrameView.SignalMode.LISTENING) st.hangupSeconds else 0)

        standbyContainer.visibility = if (stage == ScreenStage.STANDBY) View.VISIBLE else View.GONE
        callContainer.visibility = if (stage == ScreenStage.CALL) View.VISIBLE else View.GONE
        setupContainer.visibility = if (stage == ScreenStage.SETUP) View.VISIBLE else View.GONE

        if (stage != ScreenStage.STANDBY) walk.stop()
        // The live H.264 decoder and local avatar clips share the hardware decoder.
        if (stage == ScreenStage.SETUP || (stage == ScreenStage.CALL && st.videoCallEnabled)) releaseClip()
        ensureStillBitmapLoaded(st.avatarAssets)

        when (stage) {
            ScreenStage.STANDBY -> renderStandby(st)
            ScreenStage.CALL -> renderCall(st)
            ScreenStage.SETUP -> renderSetup(st)
        }
        if (settingsOverlay.visibility == View.VISIBLE) renderSettings(st)
        applyKioskMode(st.kioskEnabled)
    }

    // Kiosk (always-foreground): pin this task while the setting is on. The in-app
    // settings overlay stays reachable, so the user can turn it off at any time.
    // On builds where lock task is unavailable this silently falls back to normal.
    private fun applyKioskMode(enabled: Boolean) {
        try {
            val am = getSystemService(ActivityManager::class.java) ?: return
            val locked = am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
            if (enabled && !locked) {
                try {
                    startLockTask()
                    EchoMuseRuntime.diagLog("Diag: Kiosk startLockTask ok")
                } catch (e: Exception) {
                    EchoMuseRuntime.diagLog("Diag: Kiosk startLockTask failed: " + e.message)
                }
            } else if (!enabled && locked) {
                try {
                    stopLockTask()
                    EchoMuseRuntime.diagLog("Diag: Kiosk stopLockTask ok")
                } catch (e: Exception) {
                    EchoMuseRuntime.diagLog("Diag: Kiosk stopLockTask failed: " + e.message)
                }
            }
        } catch (_: Exception) {
            // Lock task not permitted on this device/build: continue unpinned.
        }
    }

    private fun renderStandby(st: EchoMuseUiState) {
        val muted = st.hardwareMicMuted || st.softwareMicMuted
        val blocked = muted && st.errorSeverity == ErrorSeverity.NONE
        standbyPrimaryCard.isEnabled = !blocked
        // マイクがONの間は何も出さず、OFFのときだけ戻し方を添えて表示する。
        val micText = when {
            !muted -> ""
            st.hardwareMicMuted -> "マイクOFF（本体上部のボタンでON）"
            else -> "マイクOFF（タップでON）"
        }
        if (micState.text.toString() != micText) {
            micState.text = micText
            micState.contentDescription = micText
        }
        micState.visibility = if (muted) View.VISIBLE else View.GONE
        // キャラの下の 1 行: お知らせ > 未接続時の状態 > 接続中は Muse の残り利用枠。
        val notice = st.pinnedNotice.ifEmpty { if (!st.linkConnected) st.linkStatusText else usageText(st) }
        if (pinnedNoticeView.text.toString() != notice) pinnedNoticeView.text = notice
        val hasAvatar = st.errorSeverity == ErrorSeverity.NONE && st.avatarAssets.hasAnyMedia
        standbyPrimaryTitle.visibility = if (hasAvatar) View.GONE else View.VISIBLE
        if (hasAvatar) {
            if (loadedStillBitmap != null) {
                standbyAvatarImage.setImageBitmap(loadedStillBitmap)
                standbyAvatarImage.visibility = View.VISIBLE
            } else {
                standbyAvatarImage.visibility = View.GONE
            }
            showClip(standbyAvatarVideo, st.avatarAssets.idleClip, st.avatarAssets)
            standbyPrimaryCard.setOnClickListener {
                EchoMuseRuntime.startVoiceCall()
            }
            standbyPrimaryCard.setOnLongClickListener(null)
        } else {
            releaseClip()
            standbyAvatarVideo.visibility = View.GONE
            standbyAvatarImage.visibility = View.GONE
            standbyPrimaryTitle.text = st.errorMessage.ifEmpty { st.museName } +
                if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) "\n長押しでWi-Fi設定" else ""
            standbyPrimaryCard.setOnClickListener {
                when (st.errorSeverity) {
                    ErrorSeverity.AUTH_REQUIRED -> EchoMuseRuntime.openSetupStep(2)
                    ErrorSeverity.NETWORK_WARNING -> EchoMuseRuntime.reconnectNow()
                    else -> EchoMuseRuntime.startVoiceCall()
                }
            }
            standbyPrimaryCard.setOnLongClickListener(null)
            if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) {
                standbyPrimaryCard.setOnLongClickListener {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    true
                }
            }
        }
        renderBoard(st)
    }

    private fun usageText(st: EchoMuseUiState): String {
        val usage = st.usage?.takeIf { st.usageOwnerKey == st.pairedOwnerKey } ?: return ""
        val waiting = if (usage.isStale(System.currentTimeMillis())) "（更新待ち）" else ""
        return "残り ${usage.remainingPercent}%$waiting"
    }

    // ---- Standby board (weather / warnings) ----

    private fun renderBoard(st: EchoMuseUiState) {
        val board = st.board
        val enabled = st.boardEnabled && st.boardRegion != null
        renderWeather(st)
        val warnText = if (enabled) board.warningText else null
        val signature = listOf(
            warnText, board.warningLevel, board.specialWarning,
        ).joinToString("||")
        if (signature != bandSignature) {
            bandSignature = signature
            restartBand(warnText, board.warningLevel, board.specialWarning)
        }
    }

    // 左の時計グループ（下端 406）もキャラ表示（下端 410）も情報帯（上端 444）に
    // 届かないので、帯の表示に合わせた位置調整は不要。

    // 17時までは今日、17時からは明日の天気を出す。時刻で切り替わるので、
    // 状態の更新時だけでなく時計の更新からも呼ぶ。
    private fun renderWeather(st: EchoMuseUiState) {
        if (!::weatherPanel.isInitialized) return
        val days = if (st.boardEnabled && st.boardRegion != null) st.board.weekly else emptyList()
        val now = LocalDateTime.now()
        val showTomorrow = now.hour >= WEATHER_SWITCH_HOUR
        val target = now.toLocalDate().plusDays(if (showTomorrow) 1L else 0L)
        val day = days.firstOrNull { it.dateLabel == "${target.dayOfMonth}日" }
        val key = if (day == null) "" else "$showTomorrow|${day.weatherCode}|${day.tempMax}|${day.tempMin}"
        if (key == lastWeatherKey) return
        lastWeatherKey = key
        weatherPanel.visibility = if (day == null) View.GONE else View.VISIBLE
        if (day == null) return
        weatherTitle.text = if (showTomorrow) "明日の天気" else "今日の天気"
        weatherIcon.kind = weatherKind(day.weatherCode)
        weatherTemps.text = listOfNotNull(
            day.tempMax?.let { "最高 $it°" },
            day.tempMin?.let { "最低 $it°" },
        ).joinToString("　")
    }

    private fun restartBand(
        warnText: String?,
        level: BoardAlertLevel,
        special: Boolean,
    ) {
        bandJob?.cancel()
        bandJob = null
        val segments = ArrayList<String>()
        if (warnText != null) segments += warnText
        if (segments.isEmpty()) {
            infoBand.visibility = View.GONE
            infoBand.alpha = 1f
            return
        }
        infoBand.setBandStyle(level == BoardAlertLevel.WARNING)
        infoBand.alpha = 1f
        infoBand.visibility = View.VISIBLE
        bandJob = uiScope.launch {
            val t0 = SystemClock.uptimeMillis()
            suspend fun pause(ms: Long) {
                var waited = 0L
                while (waited < ms) {
                    val chunk = minOf(200L, ms - waited)
                    delay(chunk)
                    waited += chunk
                    if (special) {
                        infoBand.alpha =
                            if (((SystemClock.uptimeMillis() - t0) / 700L) % 2L == 0L) 1f else 0.5f
                    }
                }
            }
            var segIdx = 0
            while (isActive) {
                if (!standbyContainer.isShown) {
                    pause(400L)
                    continue
                }
                val text = segments[segIdx % segments.size]
                infoBand.setSegmentText(text)
                val textW = infoBand.textWidthPx()
                if (textW <= 960f - 48f) {
                    infoBand.setCentered(true)
                    pause(if (segments.size > 1) 6_000L else 1_000L)
                } else {
                    infoBand.setCentered(false)
                    infoBand.setScrollOffset(0f)
                    pause(2_000L)
                    val distance = textW - 960f + 64f
                    val stepMs = 33L
                    val stepPx = 60f * stepMs / 1000f // ~60 px/s marquee
                    var moved = 0f
                    while (isActive && moved < distance) {
                        moved += stepPx
                        infoBand.setScrollOffset(-moved.coerceAtMost(distance))
                        if (special) {
                            infoBand.alpha =
                                if (((SystemClock.uptimeMillis() - t0) / 700L) % 2L == 0L) 1f else 0.5f
                        }
                        delay(stepMs)
                    }
                    pause(1_200L)
                }
                segIdx++
            }
        }
    }

    private fun renderCall(st: EchoMuseUiState) {
        updateCallRemainingText()
        callName.text = st.museName
        callMode.text = when {
            !st.videoCallEnabled -> "音声通話"
            st.liveVideoActive -> "映像通話  •  LIVE"
            else -> "映像通話"
        }
        val countdown = st.callPhase == CallPhase.LISTENING && st.hangupSeconds > 0
        callHeaderText.setTextColor(if (countdown) 0xFFFFD38A.toInt() else mint)
        callHeaderText.text = when (st.callPhase) {
            CallPhase.CONNECTING -> "接続中"
            CallPhase.WAKING_VM -> "起動しています（通常5〜15秒）"
            CallPhase.LISTENING -> if (countdown) "あと${st.hangupSeconds}秒で終了　話すと続きます" else "聞いています"
            CallPhase.THINKING -> "考えています"
            CallPhase.SPEAKING -> "${st.museName} が話しています"
            CallPhase.IDLE -> ""
        }
        // Keep the surface attached while waiting for the first live frame.
        val live = st.videoCallEnabled && st.liveVideoActive
        callLiveVideoView.visibility = when {
            live -> View.VISIBLE
            st.videoCallEnabled -> View.INVISIBLE
            else -> View.GONE
        }
        if (live && st.liveVideoWidth > 0 && st.liveVideoHeight > 0 &&
            (st.liveVideoWidth != lastLiveVideoW || st.liveVideoHeight != lastLiveVideoH)) {
            lastLiveVideoW = st.liveVideoWidth
            lastLiveVideoH = st.liveVideoHeight
            applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
        }
        val assets = st.avatarAssets
        val clip = if (st.videoCallEnabled) null else when (st.callPhase) {
            CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip
            CallPhase.THINKING -> assets.workingClip
            else -> assets.idleClip
        }
        showClip(callAvatarVideo, clip, assets)
        val still = !live && loadedStillBitmap != null
        if (still) callAvatarImage.setImageBitmap(loadedStillBitmap)
        callAvatarImage.visibility = if (still) View.VISIBLE else View.GONE
        val visualize = !live && !still && clip == null
        stageVisualizer.visibility = if (visualize) View.VISIBLE else View.GONE
        if (visualize) stageVisualizer.updateState(st.callPhase, st.micRms)
        val transcript = st.transcriptText.ifBlank {
            if (st.callPhase == CallPhase.LISTENING) "どうぞ、お話しください。" else ""
        }
        if (transcript != lastRenderedTranscript) {
            lastRenderedTranscript = transcript
            captionTextView.text = transcript
            if (!userScrolledUp) captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
        bargeInBtn.visibility = if (st.callPhase == CallPhase.SPEAKING) View.VISIBLE else View.GONE
    }

    private fun renderSetup(st: EchoMuseUiState) {
        val step = st.effectiveSetupStep
        setupCloseBtn.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE

        setupPrimaryBtn.background = roundedBg(if (step == 2 && st.pairingWindowOpen) 0xFFF59E0B.toInt() else mint, 30f)
        when (step) {
            1 -> {
                setupStepHeader.text = "SDKトークン"
                setupTitle.text = "トークンの登録"
                setupStatus.text = if (st.hasSdkToken) {
                    "登録済み: ${st.sdkTokenMasked}\n(${st.sdkTokenFingerprint})"
                } else {
                    "gadgets.muse.ai の Settings > SDK tokens で発行した 48文字のトークン（mgst_...）を登録してください。"
                }
                if (st.hasSdkToken) {
                    setupPrimaryBtn.text = "次へ：ペアリング ▶"
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(2) }
                    setupSecondaryBtn.visibility = View.VISIBLE
                    setupSecondaryBtn.text = "変更"
                    setupSecondaryBtn.setOnClickListener { showTokenInputDialog() }
                } else {
                    setupPrimaryBtn.text = "画面でトークンを入力"
                    setupPrimaryBtn.setOnClickListener { showTokenInputDialog() }
                    setupSecondaryBtn.visibility = View.GONE
                }

                setupHelpTitle.text = "PCから登録する場合"
                setupHelp.text = "USBで接続し、リポジトリ直下で次のコマンドを実行します。\npwsh scripts/set-sdk-token.ps1 mgst_..."
            }
            2 -> {
                setupStepHeader.text = "Bluetooth ペアリング"
                setupTitle.text = "${st.bleName}"
                if (st.pairingWindowOpen) {
                    val mm = st.pairingRemainingSec / 60
                    val ss = st.pairingRemainingSec % 60
                    setupStatus.text = "📡 受付中（残り %02d:%02d）\n%s".format(mm, ss, st.pairingStatusText)
                    setupPrimaryBtn.text = "受付を停止"

                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.stopBlePairing() }
                } else {
                    setupStatus.text = st.pairingStatusText.ifEmpty { "受付を開始すると、10分間接続できます。" }
                    setupPrimaryBtn.text = "受付を開始（10分間）"
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.startBlePairing() }
                }
                setupSecondaryBtn.visibility = View.VISIBLE
                setupSecondaryBtn.text = "◀ トークン"
                setupSecondaryBtn.setOnClickListener {
                    EchoMuseRuntime.stopBlePairing()
                    EchoMuseRuntime.openSetupStep(1)
                }

                setupHelpTitle.text = "スマホの Muse アプリで接続"
                setupHelp.text = "Settings → Devices → Developer mode で「Allow community devices」を有効にします。\n" +
                    "「Add Device」から上のデバイスを選び、表示されたWi-Fiに接続してください。"
            }
            else -> {
                setupStepHeader.text = "接続完了"
                setupTitle.text = "✓ ${st.museName} とペアリング完了"
                setupStatus.text = "ノードID: ${st.nodeId}\n状態: ${st.linkStatusText}"
                setupPrimaryBtn.text = "スマートディスプレイを開始 ▶"

                setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(null) }
                setupSecondaryBtn.visibility = View.GONE

                setupHelpTitle.text = "使い方"
                setupHelp.text = "・「Hey Muse」と話しかけるか、待機画面の「話す」を押すとリアルタイム音声対話が始まります。\n" +
                    "・「さようなら」と言うか右下の「終了」を押すと待機時計に戻ります。"
            }
        }
    }

    private fun renderSettings(st: EchoMuseUiState) {
        fun TextView.selectOption(selected: Boolean) {
            if (tag == selected) return
            tag = selected
            isSelected = selected
            setTextColor(if (selected) ink else Color.WHITE)
            background = if (selected) roundedBg(mint, 24f) else roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
        }
        wakeSwitch.isChecked = st.wakeWordEnabled
        sensitivityButtons.forEach { (level, button) -> button.selectOption(level == st.wakeSensitivity) }
        modeButtons.forEachIndexed { i, button -> button.selectOption((i == 1) == st.videoCallEnabled) }
        sessionLimitButtons.forEach { (sec, button) -> button.selectOption(sec == st.sessionLimitSec) }
        kioskSwitch.isChecked = st.kioskEnabled
        diagLogSwitch.isChecked = st.wakeDiagLogEnabled
        boardSwitch.isChecked = st.boardEnabled
        val region = st.boardRegion
        regionPrefButton.text = region?.prefName ?: "未選択"
        regionAreaButton.text = region?.areaName ?: "—"
        regionCityButton.text = region?.cityName ?: "—"
        listOf(regionPrefButton, regionAreaButton, regionCityButton).forEach { btn ->
            btn.setTextColor(ink)
            btn.background = roundedBg(mint, 24f)
        }
        tokenStatus.text = if (st.hasSdkToken) "登録済み" else "未登録"
        pairStatus.text = st.bleName + " ・ " + if (st.isPaired) st.linkStatusText else "未接続"
    }

    private fun stillCacheKey(assets: AvatarAssets): String? {
        val file = assets.stillFile?.takeIf { it.isFile } ?: return null
        return "${assets.ownerKey}|${file.absolutePath}|${assets.revision}|${assets.stillVersion}|${file.lastModified()}|${file.length()}"
    }

    private fun ensureStillBitmapLoaded(assets: AvatarAssets) {
        val key = stillCacheKey(assets)
        if (key == loadedStillKey) return
        loadedStillKey = key
        val path = assets.stillFile?.takeIf { it.isFile }?.absolutePath
        loadedStillBitmap = if (path != null) {
            try {
                BitmapFactory.decodeFile(path)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun avatarVideo() = TextureView(this).apply {
        visibility = View.GONE
        isOpaque = false
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (resumed && view.isShown) renderState(EchoMuseRuntime.state.value)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                if (view === clipTarget) clipPlayer?.let { applyAspectFitMatrix(view, it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (view === clipTarget) releaseClip()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun showClip(view: TextureView, file: File?, assets: AvatarAssets) {
        view.visibility = if (file == null) View.GONE else View.VISIBLE
        if (view === clipTarget && playingClip == file && playingAssets == assets) return
        releaseClip()
        if (!resumed || file == null) return
        val texture = view.surfaceTexture ?: return
        val player = MediaPlayer()
        clipPlayer = player
        clipTarget = view
        playingClip = file
        playingAssets = assets
        try {
            player.setDataSource(file.absolutePath)
            val surface = Surface(texture)
            try {
                player.setSurface(surface)
            } finally {
                surface.release()
            }
            player.setVolume(0f, 0f)
            player.isLooping = true
            player.setOnVideoSizeChangedListener { mp, w, h ->
                if (mp === clipPlayer) applyAspectFitMatrix(view, w, h)
            }
            player.setOnPreparedListener { if (it === clipPlayer) it.start() }
            player.setOnErrorListener { mp, _, _ ->
                if (mp === clipPlayer) releaseClip()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            releaseClip()
        }
    }

    private fun releaseClip() {
        val player = clipPlayer
        clipPlayer = null
        clipTarget = null
        playingClip = null
        playingAssets = null
        player?.release()
    }

    private fun applyAspectFitMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = vw / vh
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(m)
    }

    private fun roundedOutline(radiusPx: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = 0,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
