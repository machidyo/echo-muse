package jp.nuits.echomuse.ui

import android.Manifest
import jp.nuits.echomuse.R
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.content.IntentFilter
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
import android.os.BatteryManager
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
import jp.nuits.echomuse.board.BoardDay
import jp.nuits.echomuse.board.bucketizeCalendarEvents
import jp.nuits.echomuse.board.CalendarCardDisplay
import jp.nuits.echomuse.board.calendarCardDisplay
import jp.nuits.echomuse.board.calendarTabDisplay
import jp.nuits.echomuse.board.CalendarTabDisplay
import jp.nuits.echomuse.board.calendarTimeLabel
import jp.nuits.echomuse.board.IcsFeedPolicy
import jp.nuits.echomuse.board.IcsUrlReject
import jp.nuits.echomuse.board.IcsUrlsValidation
import jp.nuits.echomuse.board.validateCalendarUrlsText
import jp.nuits.echomuse.board.weatherKind
import jp.nuits.echomuse.board.weatherText
import jp.nuits.echomuse.protocol.AvatarAssets
import jp.nuits.echomuse.protocol.GadgetStateStore
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.echomuse.wakeword.WakeSensitivity
import jp.nuits.echomuse.web.QrCode
import java.time.LocalDate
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

    // Web setup page screen (PIN / QR / URL), shown only while a
    // web setup session runs; see EchoMuseRuntime.startWebSetup.
    private lateinit var webSetupOverlay: FrameLayout
    private lateinit var webSetupPinText: TextView
    private lateinit var webSetupUrlText: TextView
    private lateinit var webSetupQrView: ImageView
    private lateinit var webSetupRemainText: TextView
    private lateinit var webSetupScreenStatus: TextView
    private var webSetupQrForUrl: String? = null
    private var webSetupQrPx: Int = 264

    // Standby views
    private lateinit var micState: TextView
    private lateinit var talk: TextView
    private lateinit var walk: StandbyMotion
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var pinnedNoticeView: TextView
    private lateinit var standbyNightBtn: View
    // Portrait only: the ImageView inside the night button, swapped
    // between moon/sun by the shared render code (the button itself
    // is a FrameLayout there, not a TextView).
    private var portraitNightIcon: ImageView? = null
    private lateinit var standbyPrimaryCard: FrameLayout
    private lateinit var standbyAvatarImage: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    private lateinit var standbyPrimaryTitle: TextView

    // v7 board views (weather / warnings / railway info)
    private lateinit var standbyPortrait: FrameLayout
    private lateinit var standbyAvatarRim: View
    private lateinit var clockGroup: FrameLayout
    private lateinit var precipPanel: FrameLayout
    private lateinit var precipTextView: TextView
    private lateinit var weeklyPanel: FrameLayout
    private lateinit var weeklyColumns: List<WeeklyColumn>
    private lateinit var infoBand: InfoBandView
    private var bandJob: Job? = null
    private var bandSignature: String? = null
    private var lastWeeklyKey: String? = null
    private var lastPrecipText: String? = null

    // 横画面（Echo）のシンプル表示: 今日（17時以降は明日）の天気パネル。
    private lateinit var weatherPanel: FrameLayout
    private lateinit var weatherTitle: TextView
    private lateinit var weatherIcon: WeatherIconView
    private lateinit var weatherTemps: TextView
    private var lastWeatherKey: String? = null

    // v9.2 landscape (Echo) calendar card: a fixed-height card in
    // the portrait group between the avatar and the weekly panel.
    // The portrait group is what the burn-in walk moves, so the
    // card swaps sides together with the avatar. While the card is
    // shown the avatar element shrinks to about 2/3; while the card
    // is hidden the layout is exactly the traditional one. Only
    // built in the landscape layout; the phone uses the portrait
    // stack's own calendar card instead.
    private lateinit var landscapeCalCard: FrameLayout
    private lateinit var landscapeCalViewport: FrameLayout
    private lateinit var landscapeCalRows: LinearLayout
    private lateinit var landscapeCalFade: View
    private lateinit var landscapeCalThumb: View
    private lateinit var landscapeCalTabToday: TextView
    private lateinit var landscapeCalTabTomorrow: TextView
    private var landscapeCalShown = false
    private var landscapeCalBand = false
    private var lastLandscapeCalKey: String? = null
    private var landscapeCalJob: Job? = null

    private class WeeklyColumn(
        val root: FrameLayout,
        val date: TextView,
        val weekday: TextView,
        val icon: WeatherIconView,
        val temps: TextView,
    )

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
    private lateinit var sensitivityCaption: TextView
    private lateinit var sensitivityButtons: Map<WakeSensitivity, TextView>
    private var sensitivityDimmed = false
    private lateinit var sessionLimitButtons: Map<Int, TextView>
    private lateinit var kioskSwitch: android.widget.Switch
    private lateinit var diagLogSwitch: android.widget.Switch
    private lateinit var boardSwitch: android.widget.Switch
    private lateinit var weeklyHeading: TextView
    private lateinit var regionPrefButton: TextView
    private lateinit var regionAreaButton: TextView
    private lateinit var regionCityButton: TextView
    private lateinit var callRemainingText: TextView
    private lateinit var calendarStatus: TextView

    // v9 portrait (phone) standby: widget-style card stack. Only built
    // when the display is taller than wide; the Echo keeps the fixed
    // 960x480 layout and none of these views exist there.
    private var portraitMode = false
    private lateinit var heroCityText: TextView
    private lateinit var weatherCard: FrameLayout
    private lateinit var todayHeading: TextView
    private lateinit var todayIcon: WeatherIconView
    private lateinit var todayCondText: TextView
    private lateinit var todayTempMaxText: TextView
    private lateinit var todayTempMinText: TextView
    private lateinit var calendarCard: FrameLayout
    private lateinit var calendarRows: LinearLayout
    private lateinit var portraitCalTabToday: TextView
    private lateinit var portraitCalTabTomorrow: TextView
    private var lastCalendarKey: String? = null

    // Calendar card day tab (both layouts): 0 = today, 1 =
    // tomorrow. The selection is anchored to the date it was made
    // on; when the date rolls over the card falls back to today.
    private var calTabOffset = 0
    private var calTabAnchor: LocalDate? = null

    /** The day the calendar card's tabs currently select; resets
     *  the selection to today when the date has rolled over. */
    private fun calTabSelectedDate(today: LocalDate): LocalDate {
        if (calTabAnchor != today) {
            calTabAnchor = today
            calTabOffset = 0
        }
        return today.plusDays(calTabOffset.toLong())
    }

    private fun selectCalTab(offset: Int) {
        calTabOffset = offset
        calTabAnchor = LocalDate.now()
        lastCalendarKey = null
        lastLandscapeCalKey = null
        if (portraitMode) updateCalendarCard() else updateLandscapeCalendarCard()
    }

    /** Tab look: the selected day reads mint and bold on a faint
     *  mint pill; the other day stays dim. */
    private fun styleCalTab(tab: TextView, selected: Boolean, radiusPx: Float) {
        if (selected) {
            tab.setTextColor(mint)
            tab.setTypeface(tab.typeface, android.graphics.Typeface.BOLD)
            tab.background = roundedBg(0x2E3DD598, radiusPx, 0, 0)
        } else {
            tab.setTextColor(0xFF8A94AC.toInt())
            tab.setTypeface(tab.typeface, android.graphics.Typeface.NORMAL)
            tab.background = null
        }
    }

    // Charge-priority brightness cap (portrait only): while plugged
    // in, if the battery level is nevertheless falling, the window
    // brightness is capped so charging wins (the P803 MonitorKeeper
    // idea). The hub-side 40%/80% plug loop stays in charge of the
    // charge cycle itself; this only trades brightness for charge.
    private var lastBatterySampleMs = 0L
    private val batterySamples = ArrayDeque<Triple<Long, Int, Boolean>>()
    private var chargeCapActive = false
    private var lastChargeCapApplied: Boolean? = null

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FMT = DateTimeFormatter.ofPattern("M月d日　EEEE", Locale.JAPANESE)
        // 横画面（Echo）のシンプル表示用: 曜日は「（火）」の形で日付の直後に付ける。
        private val LANDSCAPE_DATE_FMT = DateTimeFormatter.ofPattern("M月d日（E）", Locale.JAPANESE)
        // この時刻から天気パネルを明日の天気に切り替える。
        private const val WEATHER_SWITCH_HOUR = 17
        private const val REQ_PERMISSIONS = 2001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        val dm = resources.displayMetrics
        portraitMode = dm.heightPixels > dm.widthPixels
        if (portraitMode) EchoMuseRuntime.setPhoneMode(true)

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
                if (portraitMode) {
                    // No burn-in walk on the phone: the card stack
                    // reflows instead, and the panel is the user's
                    // own phone screen.
                    updateCalendarCard()
                    tickBatteryMonitor()
                } else {
                    walk.tick(standbyContainer.isShown && hasWindowFocus() && settingsOverlay.visibility != View.VISIBLE &&
                        webSetupOverlay.visibility != View.VISIBLE,
                        EchoMuseRuntime.state.value.nightDimEnabled)
                    // Timed events drop off the card as they end;
                    // the updater is key-guarded, so this is cheap.
                    updateLandscapeCalendarCard()
                }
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
        if (portraitMode) EchoMuseRuntime.setAppForeground(true)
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
        if (::webSetupOverlay.isInitialized && webSetupOverlay.visibility == View.VISIBLE) {
            EchoMuseRuntime.stopWebSetup()
            webSetupOverlay.visibility = View.GONE
            return
        }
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
        // Phone mode: wake-word detection pauses while the activity
        // is not in the foreground. On the Echo (landscape) the
        // resident activity does not pause in normal operation.
        if (portraitMode) EchoMuseRuntime.setAppForeground(false)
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

        standbyContainer = if (portraitMode) buildPortraitStandbyLayout() else buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        settingsOverlay = buildSettingsOverlay()
        webSetupOverlay = buildWebSetupOverlay()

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
        rootFrame.addView(webSetupOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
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

    // Round icon button whose glyph is truly centered: an ImageView
    // centered inside a FrameLayout. A compound drawable on an
    // otherwise empty TextView is drawn at the left edge instead of
    // the center (measured on the phone: the glyph sat ~25-35px left
    // of the circle center), so the portrait header buttons and the
    // portrait settings close button use this instead of roundButton.
    private fun centeredIconButton(
        id: Int,
        desc: String,
        iconPx: Int,
        radiusPx: Float,
        action: () -> Unit,
    ): FrameLayout {
        val btn = FrameLayout(this).apply {
            background = roundedBg(0x12FFFFFF, radiusPx, 0x2BFFFFFF, 1)
            contentDescription = desc
            isClickable = true
            setOnClickListener { action() }
        }
        val iv = ImageView(this).apply { setImageResource(id) }
        btn.addView(iv, FrameLayout.LayoutParams(iconPx, iconPx).apply { gravity = Gravity.CENTER })
        return btn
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
        // 横画面（Echo）はシンプル表示: キャラ、時刻・日付、天気、設定ボタンだけ。
        // ロゴ、夜間モードボタン、これから2時間の天気、話すボタン、週間予報は
        // 縦画面（スマホ）のレイアウトにだけある。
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
        clockGroup = clock
        // 横の余白は 左:中央:右 = 3:2:3（時刻の文字幅 約438 + キャラ 340 の残り 182 を 68/46/68）。
        // 時刻の枠は文字より左右 21 ほど広く取り、折り返さないようにしている。
        panel.place(clock, 47, 39, 480, 393)
        clock.pivotY = 197f
        clock.pivotX = 240f
        val portrait = FrameLayout(context).apply {
            clipChildren = false
        }
        standbyPortrait = portrait
        panel.place(portrait, 552, 52, 340, 340)
        val rim = View(context).apply { background = roundedBg(0x75FFFFFF, 162f) }
        standbyAvatarRim = rim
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
        // v9.2: calendar card under the avatar. A child of the
        // portrait group, so the burn-in walk carries it together
        // with the avatar. Hidden (and the avatar at full size)
        // until a feed state worth showing arrives;
        // applyLandscapeCalendarLayout owns its geometry: shown, the
        // avatar element shrinks to 208px and this card takes the
        // freed space at (-52, 198, 418, 148). シンプル表示では左の
        // 天気パネル（右端 487）に重ならないよう、元の 452 幅から狭めている。
        landscapeCalCard = FrameLayout(context).apply {
            background = roundedBg(0xF21A2138.toInt(), 18f, 0xFF343E5C.toInt(), 2)
            clipChildren = true
            visibility = View.GONE
            val calTitle = label("予定", 15).apply {
                setTextColor(0xFFB4C1DF.toInt())
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            place(calTitle, 16, 6, 120, 22)
            // Day tabs at the right of the title: the card shows
            // one day at a time (today by default).
            landscapeCalTabToday = label("今日", 15).apply {
                gravity = Gravity.CENTER
                setOnClickListener { selectCalTab(0) }
            }
            place(landscapeCalTabToday, 258, 6, 68, 22)
            landscapeCalTabTomorrow = label("明日", 15).apply {
                gravity = Gravity.CENTER
                setOnClickListener { selectCalTab(1) }
            }
            place(landscapeCalTabTomorrow, 330, 6, 68, 22)
            landscapeCalViewport = FrameLayout(context).apply { clipChildren = true }
            addView(
                landscapeCalViewport,
                FrameLayout.LayoutParams(386, 108).apply { leftMargin = 16; topMargin = 34 },
            )
            landscapeCalRows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            landscapeCalViewport.addView(
                landscapeCalRows,
                FrameLayout.LayoutParams(386, WRAP_CONTENT),
            )
            // Overflow hints: a bottom fade inside the viewport and
            // a thin scrollbar on the card's right edge. Both stay
            // hidden unless the rows overflow (see the scroll job).
            landscapeCalFade = View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x001A2138, 0xF21A2138.toInt()),
                )
                visibility = View.GONE
            }
            addView(
                landscapeCalFade,
                FrameLayout.LayoutParams(386, 22).apply { leftMargin = 16; topMargin = 120 },
            )
            landscapeCalThumb = View(context).apply {
                background = roundedBg(0x96FFFFFF.toInt(), 2f)
                visibility = View.GONE
            }
            addView(
                landscapeCalThumb,
                FrameLayout.LayoutParams(5, 40).apply { leftMargin = 408; topMargin = 40 },
            )
        }
        portrait.place(landscapeCalCard, -52, 198, 418, 148)
        standbyPrimaryTitle = label("", 23, true).apply {
            setTextColor(ink)
            setPadding(44, 0, 44, 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, MATCH_PARENT, MATCH_PARENT)
        // 状態表示（「Muse 再接続中...」や残り利用枠）はキャラの下。キャラのグループの子なので
        // 左右入れ替えにも追従する。
        pinnedNoticeView = label("", 18)
        portrait.place(pinnedNoticeView, -40, 346, 420, 32)
        walk = StandbyMotion(panel, lake, shade, portrait, clock, listOf(micState),
            portraitDx = -484f, clockDx = 386f)
        // Bottom info band (weather advisories/warnings marquee),
        // fixed outside the moving panel. Hidden unless there is info.
        infoBand = InfoBandView(context)
        place(infoBand, 0, 444, 960, 36)
    }

    // ---- v9 portrait (phone) standby layout ----
    // Widget-style vertical stack of cards, built only when the
    // display is taller than wide. Cards insert/remove themselves
    // and everything below shifts (LinearLayout), so no band-offset
    // juggling like the fixed landscape layout needs. The shared
    // render code drives the same fields (clock, avatar, talk,
    // precip panel, weekly columns, warning band) in both layouts.
    // Sizes follow the approved mock at a 1080px-wide reference and
    // scale with the actual width.
    private fun buildPortraitStandbyLayout(): FrameLayout {
        val dm = resources.displayMetrics
        val u = dm.widthPixels / 1080f
        fun px(v: Int): Int = (v * u).toInt()
        val cardBg = 0xE61B2342.toInt()
        val root = FrameLayout(this)
        val stack = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(stack, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        stack.setPadding(px(40), px(30), px(40), px(40))
        fun addToStack(view: View, heightPx: Int, bottomPx: Int) {
            view.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, heightPx)
                .apply { bottomMargin = bottomPx }
            stack.addView(view)
        }

        // Header: brand + mic state on the left, night / settings
        // round buttons on the right.
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val brand = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        brand.addView(label("Echo Muse", px(40), true).apply {
            icon(R.drawable.ic_wave, px(52), mint)
            gravity = Gravity.CENTER_VERTICAL
        })
        micState = label("", px(30), true).apply {
            setPadding(px(16), 0, 0, 0)
            setOnClickListener { EchoMuseRuntime.toggleSoftwareMicMuted() }
        }
        brand.addView(micState)
        header.addView(brand, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        header.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        // The moon glyph occupies a smaller fraction of its vector
        // viewport than the gear glyph (~85% vs ~91% measured), so
        // the moon gets a slightly larger box to match the gear's
        // visual size.
        val nightBtn = centeredIconButton(R.drawable.ic_moon, "夜間モード", px(46), px(44).toFloat()) {
            EchoMuseRuntime.toggleNightDim()
        }
        portraitNightIcon = nightBtn.getChildAt(0) as ImageView
        standbyNightBtn = nightBtn
        header.addView(standbyNightBtn, LinearLayout.LayoutParams(px(96), px(96)).apply { marginEnd = px(20) })
        val gearBtn = centeredIconButton(R.drawable.ic_gear, "設定", px(44), px(44).toFloat()) {
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
        }
        header.addView(gearBtn, LinearLayout.LayoutParams(px(96), px(96)))
        addToStack(header, px(110), px(24))

        // Hero card: lake background, big clock, avatar circle.
        val hero = FrameLayout(this).apply {
            background = roundedBg(0xFF0A1536.toInt(), px(42).toFloat())
            outlineProvider = roundedOutline(px(42).toFloat())
            clipToOutline = true
        }
        val lake = ImageView(this).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        hero.addView(lake, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val shadeView = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xB30A1536.toInt(), 0x000A1536),
            )
        }
        hero.addView(shadeView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        clockTextView = label("", px(190)).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            letterSpacing = -0.04f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        hero.place(clockTextView, px(48), px(36), px(600), px(210))
        dateTextView = label("", px(46)).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        hero.place(dateTextView, px(52), px(258), px(560), px(60))
        heroCityText = label("", px(42)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(0xFFD4DAEF.toInt())
        }
        hero.place(heroCityText, px(52), px(330), px(560), px(56))
        pinnedNoticeView = label("", px(30)).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(0xFFFF949A.toInt())
        }
        hero.place(pinnedNoticeView, px(52), px(398), px(580), px(48))
        val avatarFrame = FrameLayout(this).apply { clipChildren = false }
        standbyPortrait = avatarFrame
        hero.place(avatarFrame, px(648), px(80), px(330), px(330))
        val rim = View(this).apply { background = roundedBg(0x75FFFFFF, px(165).toFloat()) }
        avatarFrame.place(rim, 0, 0, px(330), px(330))
        standbyPrimaryCard = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                // Same circular touch guard as the landscape card:
                // touches outside the disc fall through to the
                // burn-in walk (unused on the phone) instead of
                // starting a call.
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    val dx = ev.x - width / 2f
                    val dy = ev.y - height / 2f
                    if (kotlin.math.hypot(dx, dy) > width / 2f) return false
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            background = roundedBg(Color.WHITE, px(159).toFloat())
            outlineProvider = roundedOutline(px(159).toFloat())
            clipToOutline = true
            contentDescription = "Muse と話す"
        }
        avatarFrame.place(standbyPrimaryCard, px(10), px(10), px(310), px(310))
        standbyAvatarImage = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, px(12), px(24), px(286), px(286))
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, px(12), px(24), px(286), px(286))
        standbyPrimaryTitle = label("", px(40), true).apply {
            setTextColor(ink)
            setPadding(px(30), 0, px(30), 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addToStack(hero, px(500), px(30))
        clockGroup = hero

        // Talk button (full-width pill; renderStandby styles it).
        talk = label("", px(54), true).apply {
            setTextColor(ink)
            setOnClickListener { standbyPrimaryCard.performClick() }
        }
        addToStack(talk, px(124), px(30))

        // Warning card: the shared InfoBandView, shown as a static
        // rounded card by restartBand's portrait branch.
        infoBand = InfoBandView(this)
        infoBand.label.isSingleLine = false
        infoBand.label.gravity = Gravity.CENTER
        infoBand.label.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(40).toFloat())
        infoBand.visibility = View.GONE
        addToStack(infoBand, px(132), px(30))

        // Today's weather card (precipitation panel lives inside).
        weatherCard = FrameLayout(this).apply {
            background = roundedBg(cardBg, px(42).toFloat(), 0x2BFFFFFF, 1)
            visibility = View.GONE
        }
        todayHeading = label("今日の天気", px(36)).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        weatherCard.place(todayHeading, px(40), px(26), px(920), px(48))
        todayIcon = WeatherIconView(this)
        weatherCard.place(todayIcon, px(40), px(92), px(120), px(120))
        todayCondText = label("", px(64), true).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        weatherCard.place(todayCondText, px(180), px(92), px(430), px(120))
        todayTempMaxText = label("", px(52), true).apply {
            setTextColor(0xFFFFAB91.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        weatherCard.place(todayTempMaxText, px(600), px(92), px(190), px(120))
        todayTempMinText = label("", px(52), true).apply {
            setTextColor(0xFF8ECBFF.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        weatherCard.place(todayTempMinText, px(790), px(92), px(170), px(120))
        val divider = View(this).apply { setBackgroundColor(0x21FFFFFF) }
        weatherCard.place(divider, px(40), px(236), px(920), px(2))
        precipPanel = FrameLayout(this).apply { visibility = View.GONE }
        val precipTitle = label("これから2時間", px(34), true).apply {
            setTextColor(0xFF7DE8D4.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        precipPanel.place(precipTitle, 0, 0, px(600), px(44))
        precipTextView = label("", px(44)).apply {
            gravity = Gravity.START or Gravity.TOP
            isSingleLine = false
        }
        precipPanel.place(precipTextView, 0, px(50), px(920), px(96))
        weatherCard.place(precipPanel, px(40), px(256), px(920), px(150))
        addToStack(weatherCard, px(430), px(30))

        // Weekly forecast card (shared panel/columns).
        weeklyPanel = FrameLayout(this).apply {
            background = roundedBg(cardBg, px(42).toFloat(), 0x2BFFFFFF, 1)
            visibility = View.GONE
        }
        weeklyHeading = label("週間予報", px(34)).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        weeklyPanel.place(weeklyHeading, px(40), px(24), px(920), px(44))
        val colW = px(131)
        weeklyColumns = (0 until 7).map { i ->
            val col = FrameLayout(this)
            val weekdayTv = label("", px(40), true)
            col.place(weekdayTv, 0, 0, colW, px(52))
            val dateTv = label("", px(26)).apply { setTextColor(0xFFB4C1DF.toInt()) }
            col.place(dateTv, 0, px(54), colW, px(36))
            val iconView = WeatherIconView(this)
            col.place(iconView, (colW - px(72)) / 2, px(96), px(72), px(72))
            val tempsTv = label("", px(32))
            col.place(tempsTv, 0, px(176), colW, px(44))
            weeklyPanel.place(col, px(40) + i * colW, px(80), colW, px(224))
            WeeklyColumn(col, dateTv, weekdayTv, iconView, tempsTv)
        }
        addToStack(weeklyPanel, px(330), px(30))

        // Calendar card (ICS). Hidden — frame and all — while no
        // feed is configured; updateCalendarCard rebuilds the rows
        // (events / 今日の予定無し / 取得失敗) and resizes the card.
        calendarCard = FrameLayout(this).apply {
            background = roundedBg(cardBg, px(42).toFloat(), 0x2BFFFFFF, 1)
            visibility = View.GONE
        }
        val calTitle = label("予定", px(36)).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        calendarCard.place(calTitle, px(40), px(26), px(300), px(48))
        // Day tabs at the right of the title: the card shows one
        // day at a time (today by default), same as the Echo's
        // landscape card.
        portraitCalTabToday = label("今日", px(34)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { selectCalTab(0) }
        }
        calendarCard.place(portraitCalTabToday, px(620), px(26), px(170), px(48))
        portraitCalTabTomorrow = label("明日", px(34)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { selectCalTab(1) }
        }
        calendarCard.place(portraitCalTabTomorrow, px(800), px(26), px(170), px(48))
        calendarRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        calendarCard.addView(
            calendarRows,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                leftMargin = px(40)
                topMargin = px(86)
                rightMargin = px(40)
            },
        )
        addToStack(calendarCard, px(120), px(30))

        walk = StandbyMotion(stack, lake, shadeView, avatarFrame, hero, listOf(standbyNightBtn, gearBtn, brand), talk)
        return root
    }

    /** Portrait-only board extras: the hero city/temperature line
     *  and today's weather card, driven from renderBoard. */
    private fun renderPortraitBoardExtras(st: EchoMuseUiState) {
        val board = st.board
        val region = st.boardRegion
        val enabled = st.boardEnabled && region != null
        val heroText = when {
            !enabled || region == null -> ""
            board.currentTempC != null -> region.cityName + "　" + board.currentTempC + "°"
            else -> region.cityName
        }
        if (heroCityText.text.toString() != heroText) heroCityText.text = heroText
        val today = if (enabled) board.weekly.firstOrNull() else null
        val showWeather = enabled && (today != null || board.precipText != null)
        weatherCard.visibility = if (showWeather) View.VISIBLE else View.GONE
        if (showWeather && today != null) {
            todayIcon.kind = weatherKind(today.weatherCode)
            val cond = weatherText(today.weatherCode)
            if (todayCondText.text.toString() != cond) todayCondText.text = cond
            val maxT = if (today.tempMax != null) "最高 ${today.tempMax}°" else ""
            val minT = if (today.tempMin != null) "最低 ${today.tempMin}°" else ""
            if (todayTempMaxText.text.toString() != maxT) todayTempMaxText.text = maxT
            if (todayTempMinText.text.toString() != minT) todayTempMinText.text = minT
        }
        updateCalendarCard()
    }

    /** Rebuilds the calendar card's rows from the current state.
     *  The display follows the fetch status (see calendarCardDisplay):
     *  hidden only while no ICS address is set (or the first fetch
     *  has not resolved yet); a failed fetch shows 取得失敗 in the
     *  frame; otherwise the selected day tab's rows (see
     *  calendarTabDisplay) — one day at a time, today by default. */
    private fun updateCalendarCard() {
        if (!portraitMode || !::calendarCard.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val zone = java.time.ZoneId.systemDefault()
        val nowLdt = LocalDateTime.now()
        val today = nowLdt.toLocalDate()
        val selected = calTabSelectedDate(today)
        val groups = if (st.calendarIcsSet) {
            bucketizeCalendarEvents(st.calendarEvents, nowLdt, zone)
        } else {
            emptyList()
        }
        val display = calendarCardDisplay(st.calendarFetchStatus, groups, today)
        val key = today.toString() + "|" + st.calendarFetchStatus.name + "|tab=" + selected + "|" +
            groups.joinToString("|") { g ->
                g.dayLabel + g.events.joinToString(",") { e -> e.startMs.toString() + ":" + e.summary }
            }
        if (key == lastCalendarKey) return
        lastCalendarKey = key
        calendarRows.removeAllViews()
        if (display is CalendarCardDisplay.Hidden) {
            calendarCard.visibility = View.GONE
            return
        }
        val u = resources.displayMetrics.widthPixels / 1080f
        fun px(v: Int): Int = (v * u).toInt()
        styleCalTab(portraitCalTabToday, calTabOffset == 0, px(24).toFloat())
        styleCalTab(portraitCalTabTomorrow, calTabOffset == 1, px(24).toFloat())
        var rows = 0
        fun noteRow(text: String, color: Int) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(
                label(text, px(38)).apply {
                    setTextColor(color)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                },
                LinearLayout.LayoutParams(0, px(64), 1f),
            )
            calendarRows.addView(row)
            rows++
        }
        when (display) {
            is CalendarCardDisplay.Hidden -> Unit
            is CalendarCardDisplay.FetchFailed ->
                noteRow("取得失敗", 0xFFFF949A.toInt())
            is CalendarCardDisplay.Events -> {
                when (val tab = calendarTabDisplay(display.groups, selected, today)) {
                    is CalendarTabDisplay.Events -> {
                        val dayStartMs = tab.group.date.atStartOfDay(zone).toInstant().toEpochMilli()
                        for (e in tab.group.events) {
                            if (rows >= 6) break
                            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                            // All-day events get a faint mint wash
                            // across the row, like the landscape
                            // card, so they read as day-spanning at
                            // a glance; the 終日 label stays.
                            if (e.allDay) {
                                row.setPadding(px(12), 0, px(12), 0)
                                row.background = roundedBg(0x2A3DD598, px(14).toFloat(), 0, 0)
                            }
                            row.addView(
                                label(calendarTimeLabel(e, dayStartMs, zone), px(36)).apply {
                                    setTextColor(0xFFB4C1DF.toInt())
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    isSingleLine = true
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                },
                                LinearLayout.LayoutParams(px(270), px(64)),
                            )
                            row.addView(
                                label(e.summary, px(38)).apply {
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                },
                                LinearLayout.LayoutParams(0, px(64), 1f),
                            )
                            calendarRows.addView(row)
                            rows++
                        }
                    }
                    is CalendarTabDisplay.Empty -> noteRow(tab.label, Color.WHITE)
                }
            }
        }
        val lp = calendarCard.layoutParams as LinearLayout.LayoutParams
        val newH = px(86) + rows * px(64) + px(26)
        if (lp.height != newH) {
            lp.height = newH
            calendarCard.layoutParams = lp
        }
        calendarCard.visibility = View.VISIBLE
    }

    /** Charge-priority monitor (portrait only, ~15s cadence from
     *  the clock job). While the phone is plugged in but the battery
     *  level is still falling versus a sample at least 4 minutes
     *  old, the charge is losing to the display: cap the window
     *  brightness (applied in renderState) until it recovers. The
     *  plug-side 40%/80% charge loop is untouched. */
    private fun tickBatteryMonitor() {
        val now = System.currentTimeMillis()
        if (now - lastBatterySampleMs < 15_000L) return
        lastBatterySampleMs = now
        try {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level < 0 || scale <= 0) return
            val pct = level * 100 / scale
            batterySamples.addLast(Triple(now, pct, plugged))
            while (batterySamples.size > 24) batterySamples.removeFirst()
            val ref = batterySamples.firstOrNull { now - it.first >= 240_000L }
            val draining = plugged && ref != null && ref.third && pct < ref.second
            if (draining != chargeCapActive) {
                chargeCapActive = draining
                EchoMuseRuntime.diagLog("Diag: ChargePriority cap -> " + draining + " (level=" + pct + "%)")
                lastChargeCapApplied = null
                renderState(EchoMuseRuntime.state.value)
            }
        } catch (_: Exception) {
            // Battery sampling is best-effort only.
        }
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
        // Layout metrics. The landscape Echo canvas is a fixed
        // 960x480 and keeps the exact sizes below; on a portrait
        // phone the overlay fills the whole screen and every size
        // scales with the display width (same 1080px reference as
        // the portrait standby) so rows, text and touch targets
        // feel phone-sized instead of a small landscape window
        // floating at the top-left.
        val dm = resources.displayMetrics
        val pu = if (portraitMode) dm.widthPixels / 1080f else 1f
        fun spx(v: Int): Int = if (portraitMode) (v * pu).toInt() else v
        val canvasW = if (portraitMode) dm.widthPixels else 960
        val canvasH = if (portraitMode) dm.heightPixels else 480
        val marginX = if (portraitMode) spx(56) else 40
        val contentW = canvasW - marginX * 2
        val titleSize = if (portraitMode) spx(52) else 30
        val headerY = if (portraitMode) spx(48) else 28
        val headerH = if (portraitMode) spx(84) else 54
        val closeSize = if (portraitMode) spx(96) else 54
        val rowTitleSize = if (portraitMode) spx(40) else 22
        val rowH = if (portraitMode) spx(100) else 38
        val rowPitch = if (portraitMode) spx(130) else 46
        val firstRowY = if (portraitMode) spx(176) else 96
        val optTextSize = if (portraitMode) spx(36) else 19
        val optH = if (portraitMode) spx(76) else 36
        val optPadX = if (portraitMode) spx(36) else 24
        val optPadCompact = if (portraitMode) spx(24) else 16
        val optMargin = if (portraitMode) spx(20) else 14
        val optRadius = if (portraitMode) spx(38).toFloat() else 24f
        val statusSize = if (portraitMode) spx(32) else 17
        val switchW = if (portraitMode) spx(150) else 80
        val switchH = if (portraitMode) spx(72) else 36
        val switchMinW = if (portraitMode) spx(130) else 70
        val contentH = if (portraitMode) firstRowY + rowPitch * 12 + rowH + spx(70) else 580
        // Rows live in a scrollable content frame so the list can
        // grow past the 480px-tall landscape canvas (v9 adds the
        // calendar row at the bottom); the header stays pinned
        // above it and the first rows keep their exact positions.
        val content = FrameLayout(context)
        val scroll = ScrollView(context)
        scroll.addView(content, FrameLayout.LayoutParams(canvasW, contentH))
        place(scroll, 0, 0, canvasW, canvasH)
        // Opaque strip behind the pinned header so scrolled rows
        // do not slide under the title and close button (the title
        // band ends above firstRowY, so the first row never touches
        // it either).
        place(View(context).apply { setBackgroundColor(0xFF11172E.toInt()) }, 0, 0, canvasW, firstRowY)
        place(label("設定", titleSize, true), marginX, headerY, if (portraitMode) spx(240) else 62, headerH)
        if (portraitMode) {
            place(
                centeredIconButton(R.drawable.ic_close, "閉じる", spx(44), spx(48).toFloat()) {
                    overlay.visibility = View.GONE
                },
                canvasW - marginX - closeSize, headerY + (headerH - closeSize) / 2, closeSize, closeSize,
            )
        } else {
            place(roundButton(R.drawable.ic_close, "閉じる") { overlay.visibility = View.GONE }, 866, 28, 54, 54)
        }
        var rowIndex = 0
        // divider=false makes the row a continuation line of the
        // group above it (portrait two-line groups): no separator
        // is drawn above it, so the group reads as one block.
        fun row(title: String, divider: Boolean = true): LinearLayout {
            val y = firstRowY + rowIndex * rowPitch
            rowIndex++
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(title, rowTitleSize).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, rowH, 1f))
            content.place(line, marginX, y, contentW, rowH)
            if (divider && y > firstRowY) content.place(View(context).apply { setBackgroundColor(0x21FFFFFF) }, marginX, y, contentW, 1)
            return line
        }
        fun LinearLayout.option(name: String, padX: Int = optPadX, action: () -> Unit): TextView {
            val button = label(name, optTextSize, true).apply {
                setPadding(padX, 0, padX, 0)
                background = roundedBg(0x12FFFFFF, optRadius, 0x2BFFFFFF, 1)
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, optH).apply { marginStart = optMargin })
            return button
        }
        val modes = row("通話モード")
        modeButtons = listOf("音声", "映像").mapIndexed { index, name ->
            modes.option(name) {
                if (EchoMuseRuntime.state.value.videoCallEnabled != (index == 1)) EchoMuseRuntime.toggleVideoCallMode()
            }
        }
        wakeSwitch = android.widget.Switch(context).apply {
            contentDescription = "Hey Muse の音声待受"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setWakeWordEnabled(isChecked) }
        }
        // Wake word and its sensitivity form one group. Landscape
        // keeps them on a single row: label, then the control
        // group (the on/off toggle first, then the sensitivity
        // caption and its chips) right-aligned like every other
        // row -- the title label keeps its weight and pushes the
        // group to the right end, the label text itself staying
        // left-aligned. Portrait is too narrow for all of it on
        // one line, so the group takes two lines with no divider
        // between them: label + toggle on the first, caption +
        // chips (right-aligned) on the second. While the toggle
        // is off the chips are dimmed and disabled (see
        // renderSettings).
        val wake = row("Hey Muse で呼び出す")
        wake.addView(wakeSwitch, switchW, switchH)
        val sensitivityLine = if (portraitMode) row("", divider = false) else wake
        sensitivityCaption = label("感度", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        sensitivityLine.addView(sensitivityCaption, LinearLayout.LayoutParams(WRAP_CONTENT, rowH).apply { marginStart = optMargin })
        sensitivityButtons = mapOf(WakeSensitivity.LOW to "低", WakeSensitivity.DEFAULT to "標準",
            WakeSensitivity.HIGH to "高").mapValues { (level, name) ->
            sensitivityLine.option(name, optPadCompact) { EchoMuseRuntime.setWakeSensitivity(level) }
        }
        // Pairing: landscape is one row (label, status, button).
        // Portrait splits it the same way as the wake group --
        // label + re-pair button on the first line, the status
        // text on its own divider-less second line -- so neither
        // the label nor the status is squeezed off the row.
        val pairing = row("Bluetooth ペアリング")
        pairStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        if (portraitMode) {
            pairing.option("再ペアリング") {
                overlay.visibility = View.GONE
                EchoMuseRuntime.openSetupStep(2)
            }
            row("", divider = false).addView(pairStatus)
        } else {
            pairing.addView(pairStatus)
            pairing.option("再ペアリング") {
                overlay.visibility = View.GONE
                EchoMuseRuntime.openSetupStep(2)
            }
        }
        val token = row("SDKトークン")
        tokenStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        token.addView(tokenStatus)
        token.option("変更") {
            overlay.visibility = View.GONE
            showTokenInputDialog()
        }
        // Session limit: five chips do not fit beside the label
        // in portrait, so there the first two chips stay on the
        // label line and the remaining three move to a
        // divider-less second line (right-aligned, like the wake
        // group). Landscape keeps all five on the one row.
        val sessionLimit = row("セッション上限")
        val sessionEntries = listOf(300 to "5分", 600 to "10分", 900 to "15分",
            1800 to "30分", 3600 to "60分")
        sessionLimitButtons = if (portraitMode) {
            val firstLine = sessionEntries.take(2).associate { (sec, name) ->
                sec to sessionLimit.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
            }
            val sessionSub = row("", divider = false)
            val secondLine = sessionEntries.drop(2).associate { (sec, name) ->
                sec to sessionSub.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
            }
            firstLine + secondLine
        } else {
            sessionEntries.associate { (sec, name) ->
                sec to sessionLimit.option(name) { EchoMuseRuntime.setSessionLimitSec(sec) }
            }
        }
        kioskSwitch = android.widget.Switch(context).apply {
            contentDescription = "常時全面"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setKioskEnabled(isChecked) }
        }
        row("常時全面").addView(kioskSwitch, switchW, switchH)
        diagLogSwitch = android.widget.Switch(context).apply {
            contentDescription = "診断ログ"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setWakeDiagLogEnabled(isChecked) }
        }
        row("診断ログ").addView(diagLogSwitch, switchW, switchH)
        boardSwitch = android.widget.Switch(context).apply {
            contentDescription = "天気・警報"
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = switchMinW
            setOnClickListener { EchoMuseRuntime.setBoardEnabled(isChecked) }
        }
        row("天気・警報").addView(boardSwitch, switchW, switchH)
        // Board region: three cycle buttons (prefecture / forecast
        // area / municipality). Each tap advances that stage; the
        // weather board stays empty until a region is selected.
        val region = row("天気の地域")
        regionPrefButton = region.option("") { EchoMuseRuntime.cycleBoardRegionPref() }.apply {
            contentDescription = "地域・都道府県"
        }
        regionAreaButton = region.option("") { EchoMuseRuntime.cycleBoardRegionArea() }.apply {
            contentDescription = "地域・予報エリア"
        }
        regionCityButton = region.option("") { EchoMuseRuntime.cycleBoardRegionCity() }.apply {
            contentDescription = "地域・市町村"
        }
        // Calendar card feeds (ICS addresses). The addresses are
        // secrets and live only in the on-device preferences; the
        // row shows just whether any are set. With none set (or no
        // events today/tomorrow) the standby calendar card is
        // completely hidden. The same row also opens the web setup
        // page: the device serves a small LAN page for a few
        // minutes so the ICS addresses can be pasted from a phone
        // or PC browser, and the PIN/QR/URL screen replaces the
        // settings overlay while the session runs.
        val calendar = row("カレンダー")
        calendarStatus = label("", statusSize).apply { setTextColor(0xFFB4C1DF.toInt()) }
        calendar.addView(calendarStatus)
        calendar.option("設定") {
            overlay.visibility = View.GONE
            showCalendarInputDialog()
        }
        calendar.option("Webから設定") {
            overlay.visibility = View.GONE
            EchoMuseRuntime.startWebSetup()
            webSetupOverlay.visibility = View.VISIBLE
        }
    }

    /** The web setup screen: while a web setup session runs, this
     *  replaces everything else and shows the session's PIN, the
     *  access URL as text (for typing into a PC browser) and a QR
     *  code of the URL only (for a phone). The PIN never appears
     *  on the standby screen. Closing the screen stops the server. */
    private fun buildWebSetupOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        val dm = resources.displayMetrics
        val pu = if (portraitMode) dm.widthPixels / 1080f else 1f
        fun spx(v: Int): Int = if (portraitMode) (v * pu).toInt() else v
        val canvasW = if (portraitMode) dm.widthPixels else 960
        val marginX = if (portraitMode) spx(56) else 40
        val titleSize = if (portraitMode) spx(52) else 30
        place(label("Web設定ページ", titleSize, true).apply { gravity = Gravity.CENTER_VERTICAL },
            marginX, if (portraitMode) spx(48) else 28, if (portraitMode) spx(500) else 300,
            if (portraitMode) spx(84) else 54)
        if (portraitMode) {
            place(
                centeredIconButton(R.drawable.ic_close, "閉じる", spx(44), spx(48).toFloat()) {
                    EchoMuseRuntime.stopWebSetup()
                    overlay.visibility = View.GONE
                },
                canvasW - marginX - spx(96), spx(42), spx(96), spx(96),
            )
        } else {
            place(roundButton(R.drawable.ic_close, "閉じる") {
                EchoMuseRuntime.stopWebSetup()
                overlay.visibility = View.GONE
            }, 866, 28, 54, 54)
        }
        val noteText = "同じWi-FiにつながったスマホやPCのブラウザでURLを開き、PINを入力してください。PINはこの画面だけに表示されます。"
        if (portraitMode) {
            val qrSize = spx(600)
            webSetupQrPx = qrSize
            webSetupQrView = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
            place(webSetupQrView, (canvasW - qrSize) / 2, spx(220), qrSize, qrSize)
            place(label("PIN", spx(40)).apply { setTextColor(0xFFB4C1DF.toInt()) },
                0, spx(880), canvasW, spx(56))
            webSetupPinText = label("", spx(120), true)
            place(webSetupPinText, 0, spx(946), canvasW, spx(150))
            place(label("アクセス用URL", spx(40)).apply { setTextColor(0xFFB4C1DF.toInt()) },
                0, spx(1130), canvasW, spx(56))
            webSetupUrlText = label("", spx(44)).apply { typeface = Typeface.MONOSPACE }
            place(webSetupUrlText, 0, spx(1196), canvasW, spx(64))
            webSetupRemainText = label("", spx(44))
            place(webSetupRemainText, 0, spx(1300), canvasW, spx(64))
            webSetupScreenStatus = label("", spx(40)).apply { setTextColor(mint) }
            place(webSetupScreenStatus, 0, spx(1390), canvasW, spx(60))
            place(label(noteText, spx(34)).apply { setTextColor(0xFF94A3B8.toInt()) },
                marginX, spx(1520), canvasW - marginX * 2, spx(130))
        } else {
            webSetupQrPx = 264
            webSetupQrView = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
            place(webSetupQrView, 56, 120, 264, 264)
            place(label("PIN", 20).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFFB4C1DF.toInt())
            }, 380, 108, 200, 30)
            webSetupPinText = label("", 68, true).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
            place(webSetupPinText, 380, 138, 520, 88)
            place(label("アクセス用URL", 20).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFFB4C1DF.toInt())
            }, 380, 238, 300, 30)
            webSetupUrlText = label("", 23).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                typeface = Typeface.MONOSPACE
            }
            place(webSetupUrlText, 380, 270, 540, 40)
            webSetupRemainText = label("", 24).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
            place(webSetupRemainText, 380, 326, 300, 36)
            webSetupScreenStatus = label("", 22).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(mint)
            }
            place(webSetupScreenStatus, 380, 366, 400, 34)
            place(label(noteText, 16).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(0xFF94A3B8.toInt())
            }, 56, 404, 850, 56)
        }
    }

    /** Renders a QR code of [text] (with its quiet zone) into a
     *  bitmap of about [targetPx] pixels square. */
    private fun qrBitmap(text: String, targetPx: Int): Bitmap {
        val modules = QrCode.encodeText(text)
        val n = modules.size
        val quiet = 4
        val scale = maxOf(1, targetPx / (n + quiet * 2))
        val size = (n + quiet * 2) * scale
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { color = Color.BLACK }
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (modules[y][x]) {
                    canvas.drawRect(
                        ((x + quiet) * scale).toFloat(), ((y + quiet) * scale).toFloat(),
                        ((x + quiet + 1) * scale).toFloat(), ((y + quiet + 1) * scale).toFloat(),
                        paint,
                    )
                }
            }
        }
        return bmp
    }

    private fun renderWebSetup(st: EchoMuseUiState) {
        if (!::webSetupOverlay.isInitialized) return
        webSetupScreenStatus.text = st.webSetupStatusText
        if (st.webSetupActive) {
            webSetupPinText.text = st.webSetupPin
            webSetupUrlText.text = st.webSetupUrl
            val sec = st.webSetupRemainingSec
            webSetupRemainText.text = "残り %d:%02d".format(sec / 60, sec % 60)
            if (st.webSetupUrl.isNotEmpty() && webSetupQrForUrl != st.webSetupUrl) {
                webSetupQrForUrl = st.webSetupUrl
                try {
                    webSetupQrView.setImageBitmap(qrBitmap(st.webSetupUrl, webSetupQrPx))
                } catch (e: Exception) {
                    EchoMuseRuntime.diagLog("Diag: WebSetup QR failed: " + e.message)
                }
            }
        } else {
            // The session is over: the PIN and URL are dead, so the
            // screen keeps only the outcome line.
            webSetupRemainText.text = ""
            webSetupPinText.text = "------"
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

    /** ICS address editor for the standby calendar card. The
     *  addresses are secrets (anyone holding one can read that
     *  calendar): they are stored only in the on-device preferences
     *  and are never written to code, logs, or the repository. */
    private fun showCalendarInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val note = TextView(this).apply {
            text = "表示したいカレンダーのICSアドレスを、1行に1つ貼ってください（httpsのみ、最大${IcsFeedPolicy.MAX_URL_LINES}件、1件${IcsFeedPolicy.MAX_URL_LINE_CHARS}文字・合計${IcsFeedPolicy.MAX_URL_TOTAL_CHARS}文字まで）。今日と明日の予定を表示します。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "https://example.com/calendar/basic.ics"
            setText(EchoMuseRuntime.calendarIcsUrlsText())
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            minLines = 3
            maxLines = 6
        }
        val counter = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        fun rejectMessage(reason: IcsUrlReject): String = when (reason) {
            IcsUrlReject.NOT_HTTPS -> "https のアドレスだけ使えます"
            IcsUrlReject.HAS_USER_INFO -> "認証情報を含むアドレスは使えません"
            IcsUrlReject.MALFORMED -> "アドレスの形式が正しくありません"
            IcsUrlReject.NON_PUBLIC_HOST -> "プライベートなアドレスは使えません"
            IcsUrlReject.TOO_MANY_LINES -> "最大 ${IcsFeedPolicy.MAX_URL_LINES} 件までです"
            IcsUrlReject.LINE_TOO_LONG -> "1件は ${IcsFeedPolicy.MAX_URL_LINE_CHARS} 文字までです"
            IcsUrlReject.TOTAL_TOO_LONG -> "合計 ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS} 文字までです"
        }
        fun refreshCounter() {
            val text = input.text.toString()
            val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            val total = lines.sumOf { it.length }
            when (val v = validateCalendarUrlsText(text)) {
                is IcsUrlsValidation.Ok -> {
                    counter.text = "残り ${IcsFeedPolicy.MAX_URL_TOTAL_CHARS - total} 文字（${lines.size} / ${IcsFeedPolicy.MAX_URL_LINES} 件）"
                    counter.setTextColor(0xFF94A3B8.toInt())
                }
                is IcsUrlsValidation.Ng -> {
                    counter.text = rejectMessage(v.reason)
                    counter.setTextColor(0xFFFF949A.toInt())
                }
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                refreshCounter()
            }

            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        container.addView(note)
        container.addView(input)
        container.addView(counter)
        refreshCounter()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("予定カレンダー (ICS)")
            .setView(container)
            .setPositiveButton("保存", null)
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.show()
        // Save only while the input validates; an invalid input
        // keeps the dialog open with the reason shown under the
        // field. The runtime setter re-validates as a backstop, so
        // no path can store an address the policy rejects.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (EchoMuseRuntime.setCalendarIcsUrls(input.text.toString())) {
                dialog.dismiss()
            } else {
                refreshCounter()
            }
        }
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
        val dateText = (if (portraitMode) DATE_FMT else LANDSCAPE_DATE_FMT).format(now)
        if (clockTextView.text.toString() != timeText) {
            if (portraitMode) {
                clockTextView.text = timeText
            } else {
                // コロンはベースライン基準だと数字より下に寄るので、数字の縦中央まで持ち上げる。
                val styled = android.text.SpannableString(timeText)
                val colon = timeText.indexOf(':')
                if (colon >= 0) {
                    styled.setSpan(CenteredColonSpan(), colon, colon + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                clockTextView.text = styled
            }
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
        if (portraitMode) {
            // Charge-priority cap (see tickBatteryMonitor): night dim
            // always wins; during a call the cap never applies.
            val cap = chargeCapActive && !applyLowBrightness && stage != ScreenStage.CALL
            if (lastChargeCapApplied != cap) {
                lastChargeCapApplied = cap
                if (cap) {
                    val lp = window.attributes
                    lp.screenBrightness = 0.30f
                    window.attributes = lp
                } else if (!applyLowBrightness) {
                    val lp = window.attributes
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                }
            }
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
        if (::webSetupOverlay.isInitialized && webSetupOverlay.visibility == View.VISIBLE) renderWebSetup(st)
        applyKioskMode(st.kioskEnabled)
    }

    // Kiosk (always-foreground): pin this task while the setting is on. The in-app
    // settings overlay stays reachable, so the user can turn it off at any time.
    // On builds where lock task is unavailable this silently falls back to normal.
    private fun applyKioskMode(enabled: Boolean) {
        // Phones never pin the app: the user must be able to leave
        // the standby screen and use the phone normally.
        if (portraitMode) return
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
        if (portraitMode) renderPortraitStandbyControls(st, muted, blocked) else renderLandscapeMicState(st, muted)
        // キャラの下（縦画面では時計の下）の 1 行: お知らせ > 未接続時の状態 > 接続中は Muse の残り利用枠。
        val notice = st.pinnedNotice.ifEmpty { if (!st.linkConnected) st.linkStatusText else usageText(st) }
        if (pinnedNoticeView.text.toString() != notice) pinnedNoticeView.text = notice
        renderStandbyAvatar(st)
        renderBoard(st)
    }

    private fun usageText(st: EchoMuseUiState): String {
        val usage = st.usage?.takeIf { st.usageOwnerKey == st.pairedOwnerKey } ?: return ""
        val waiting = if (usage.isStale(System.currentTimeMillis())) "（更新待ち）" else ""
        return "残り ${usage.remainingPercent}%$waiting"
    }

    // 横画面（Echo）: マイクがONの間は何も出さず、OFFのときだけ戻し方を添えて表示する。
    private fun renderLandscapeMicState(st: EchoMuseUiState, muted: Boolean) {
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
    }

    // 縦画面（スマホ）: 話すボタン、マイク表示、夜間モードボタン。
    private fun renderPortraitStandbyControls(st: EchoMuseUiState, muted: Boolean, blocked: Boolean) {
        talk.isEnabled = !blocked
        val action = when (st.errorSeverity) {
            ErrorSeverity.AUTH_REQUIRED -> "再ペアリングを開始"
            ErrorSeverity.NETWORK_WARNING -> "再接続"
            else -> when {
                !blocked -> "タップして話す"
                st.softwareMicMuted && !st.hardwareMicMuted -> "マイクアイコンをタップでON"
                else -> "本体上部のボタンでマイクをON"
            }
        }
        if (talk.text != action) {
            talk.text = action
            val inset = if (blocked || st.errorSeverity != ErrorSeverity.NONE) 0 else 109
            talk.setPadding(inset, 0, inset, 0)
            talk.background = roundedBg(if (blocked) 0x20FFFFFF else mint, 37f)
            talk.setTextColor(if (blocked) Color.WHITE else ink)
            if (blocked || st.errorSeverity != ErrorSeverity.NONE) talk.setCompoundDrawables(null, null, null, null)
            else talk.icon(R.drawable.ic_mic, 30, ink)
        }
        if (micState.tag != muted) {
            micState.tag = muted
            micState.text = if (muted) "マイクOFF" else ""
            micState.contentDescription = if (muted) "マイクOFF" else "マイクON"
            micState.setTextColor(0xFFFF949A.toInt())
            micState.icon(if (muted) R.drawable.ic_muted else R.drawable.ic_mic, 25,
                if (muted) 0xFFFF949A.toInt() else mint)
        }
        if (standbyNightBtn.tag != st.nightDimEnabled) {
            standbyNightBtn.tag = st.nightDimEnabled
            val nightIconRes = if (st.nightDimEnabled) R.drawable.ic_sun else R.drawable.ic_moon
            if (portraitMode) {
                // Portrait button is a FrameLayout with a centered
                // ImageView; also keeps the glyph at the portrait
                // size instead of the landscape 26px.
                portraitNightIcon?.setImageResource(nightIconRes)
            } else {
                (standbyNightBtn as TextView).icon(nightIconRes, 26)
            }
            standbyNightBtn.contentDescription = if (st.nightDimEnabled) "通常の明るさ" else "夜間モード"
        }
    }

    private fun renderStandbyAvatar(st: EchoMuseUiState) {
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
    }

    // ---- Standby board (weather / warnings) ----

    private fun renderBoard(st: EchoMuseUiState) {
        val board = st.board
        val enabled = st.boardEnabled && st.boardRegion != null
        val heading = st.boardRegion?.heading ?: ""
        if (::weeklyHeading.isInitialized && weeklyHeading.text.toString() != heading) {
            weeklyHeading.text = heading
        }
        renderWeather(st)
        // これから2時間の天気と週間予報は縦画面（スマホ）にだけある。
        val precip = if (enabled) board.precipText else null
        if (::precipPanel.isInitialized && precip != lastPrecipText) {
            lastPrecipText = precip
            precipPanel.visibility = if (precip.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (!precip.isNullOrEmpty()) precipTextView.text = precip
        }
        val days: List<BoardDay> = if (enabled) board.weekly else emptyList()
        val weeklyKey = days.joinToString("|") {
            it.dateLabel + it.weekdayLabel + it.weatherCode + it.tempMax + "/" + it.tempMin
        }
        if (::weeklyPanel.isInitialized && weeklyKey != lastWeeklyKey) {
            lastWeeklyKey = weeklyKey
            weeklyPanel.visibility = if (days.isEmpty()) View.GONE else View.VISIBLE
            days.take(7).forEachIndexed { i, day ->
                val col = weeklyColumns[i]
                col.root.visibility = View.VISIBLE
                col.date.text = day.dateLabel
                col.weekday.text = day.weekdayLabel
                col.weekday.setTextColor(
                    when (day.weekdayLabel) {
                        "日" -> 0xFFFF949A.toInt()
                        "土" -> 0xFF8ECBFF.toInt()
                        else -> Color.WHITE
                    }
                )
                col.icon.kind = weatherKind(day.weatherCode)
                col.temps.text = if (day.tempMax != null || day.tempMin != null) {
                    "${day.tempMax?.toString() ?: "—"}°/${day.tempMin?.toString() ?: "—"}°"
                } else {
                    "—"
                }
            }
            for (i in days.size until weeklyColumns.size) {
                weeklyColumns[i].root.visibility = View.INVISIBLE
            }
        }
        val warnText = if (enabled) board.warningText else null
        val signature = listOf(
            warnText, board.warningLevel, board.specialWarning,
        ).joinToString("||")
        if (signature != bandSignature) {
            bandSignature = signature
            restartBand(warnText, board.warningLevel, board.specialWarning)
        }
        if (portraitMode) renderPortraitBoardExtras(st) else updateLandscapeCalendarCard()
    }

    // 横画面（Echo）のシンプル表示では、時計グループ（下端 432）もキャラ下の 1 行（下端 430）も
    // 情報帯（上端 444）に届かないので、帯の表示に合わせた位置調整は不要。

    // 17時までは今日、17時からは明日の天気を出す。時刻で切り替わるので、
    // 状態の更新時だけでなく時計の更新からも呼ぶ。横画面（Echo）にだけある。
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
        landscapeCalBand = segments.isNotEmpty()
        if (segments.isEmpty()) {
            infoBand.visibility = View.GONE
            infoBand.alpha = 1f
            return
        }
        infoBand.setBandStyle(level == BoardAlertLevel.WARNING)
        infoBand.alpha = 1f
        infoBand.visibility = View.VISIBLE
        if (portraitMode) {
            // Phone: the warning is a static card inserted into the
            // stack; the cards below simply shift down. No marquee
            // (the label wraps) and no band offsets.
            val bg = if (level == BoardAlertLevel.WARNING) 0xFFC62828.toInt() else 0xFFF59E0B.toInt()
            infoBand.background = roundedBg(bg, 36f)
            infoBand.setSegmentText(segments.joinToString("　"))
            infoBand.setCentered(true)
            return
        }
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

    // ---- Landscape (Echo) calendar card ----

    private fun setLandscapeLp(view: View, x: Int, y: Int, w: Int, h: Int) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.leftMargin == x && lp.topMargin == y && lp.width == w && lp.height == h) return
        lp.leftMargin = x
        lp.topMargin = y
        lp.width = w
        lp.height = h
        view.layoutParams = lp
    }

    /**
     * Applies the avatar / card geometry for the calendar card's
     * shown state. Hidden: the exact traditional layout (rim 324 at
     * (8,8), disc 318 at (11,11)). Shown: the avatar element scales
     * to 208/318 (rim 214 at (33,-17), disc 208 at (36,-14), so the
     * disc spans panel y 10..218) and the card takes (…, 198, 452,
     * H) in portrait-group coordinates (panel y 222..222+H). H is
     * 152 normally; while the info band is up, the weekly panel's
     * top rises to panel y=334, so the card compresses to 110 (its
     * bottom, panel y=332, stays above it) — the disc keeps the
     * specified size in both states, and the rows scroll inside
     * the smaller window. The band offsets are re-applied because
     * their targets depend on the shown state.
     */
    private fun applyLandscapeCalendarLayout(shown: Boolean) {
        landscapeCalShown = shown
        if (shown) {
            // The halo and the rim scale and move with the avatar
            // element: same center (140, 90) as the shrunk card,
            // sizes in the full layout's proportions.
            setLandscapeLp(standbyAvatarRim, 33, -17, 214, 214)
            standbyAvatarRim.background = roundedBg(0x75FFFFFF, 107f)
            setLandscapeLp(standbyPrimaryCard, 36, -14, 208, 208)
            standbyPrimaryCard.background = roundedBg(Color.WHITE, 104f)
            standbyPrimaryCard.outlineProvider = roundedOutline(104f)
            setLandscapeLp(standbyAvatarImage, 9, 19, 190, 190)
            setLandscapeLp(standbyAvatarVideo, 9, 19, 190, 190)
            standbyPrimaryTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
            standbyPrimaryTitle.setPadding(29, 0, 29, 0)
        } else {
            setLandscapeLp(standbyAvatarRim, 8, 8, 324, 324)
            standbyAvatarRim.background = roundedBg(0x75FFFFFF, 162f)
            setLandscapeLp(standbyPrimaryCard, 11, 11, 318, 318)
            standbyPrimaryCard.background = roundedBg(Color.WHITE, 159f)
            standbyPrimaryCard.outlineProvider = roundedOutline(159f)
            setLandscapeLp(standbyAvatarImage, 14, 29, 290, 290)
            setLandscapeLp(standbyAvatarVideo, 14, 29, 290, 290)
            standbyPrimaryTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 23f)
            standbyPrimaryTitle.setPadding(44, 0, 44, 0)
        }
        // シンプル表示ではカードの下端（パネル y=398）が情報帯（上端 444）に届かないので、
        // 帯の有無で高さを変えない。下の 1 行（状態表示）の分だけ元の 152 より低い。
        val cardH = 148
        setLandscapeLp(landscapeCalCard, -52, 198, 418, cardH)
        val viewH = cardH - 40
        val vpLp = landscapeCalViewport.layoutParams as FrameLayout.LayoutParams
        if (vpLp.height != viewH) {
            vpLp.height = viewH
            landscapeCalViewport.layoutParams = vpLp
        }
        val fadeLp = landscapeCalFade.layoutParams as FrameLayout.LayoutParams
        val fadeTop = 34 + viewH - 22
        if (fadeLp.topMargin != fadeTop) {
            fadeLp.topMargin = fadeTop
            landscapeCalFade.layoutParams = fadeLp
        }
    }

    // Event text matches the weekly forecast's date labels (15px),
    // as does the time column. All-day events get a faint mint
    // wash across the row so they read as day-spanning at a
    // glance, distinct from timed rows; the 終日 label stays.
    private fun landscapeCalEventRow(time: String, title: String, allDay: Boolean): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        if (allDay) {
            row.setPadding(6, 0, 6, 0)
            row.background = roundedBg(0x2A3DD598, 6f, 0, 0)
        }
        row.addView(
            label(time, 15).apply {
                setTextColor(0xFFB4C1DF.toInt())
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(128, 27),
        )
        row.addView(
            label(title, 15).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, 27, 1f),
        )
        return row
    }

    private fun landscapeCalNoteRow(text: String, color: Int): LinearLayout {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(
            label(text, 15).apply {
                setTextColor(color)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, 27, 1f),
        )
        return row
    }

    /**
     * Rebuilds the landscape calendar card from the current state.
     * The display decision is the shared calendarCardDisplay (the
     * same four states as the phone's card); the card shows one
     * day at a time — the tab selection from
     * calTabSelectedDate — and calendarTabDisplay picks that
     * day's rows or its empty label. The auto-scroll restarts
     * with each rebuild, so it always applies to the selected
     * day's list. Key-guarded: it only rebuilds when the display
     * actually changes, so the per-second clock tick can call it
     * freely.
     */
    private fun updateLandscapeCalendarCard() {
        if (portraitMode || !::landscapeCalCard.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val zone = java.time.ZoneId.systemDefault()
        val nowLdt = LocalDateTime.now()
        val today = nowLdt.toLocalDate()
        val selected = calTabSelectedDate(today)
        val groups = if (st.calendarIcsSet) {
            bucketizeCalendarEvents(st.calendarEvents, nowLdt, zone)
        } else {
            emptyList()
        }
        val display = calendarCardDisplay(st.calendarFetchStatus, groups, today)
        val key = today.toString() + "|" + st.calendarFetchStatus.name + "|" +
            landscapeCalBand + "|tab=" + selected + "|" +
            groups.joinToString("|") { g ->
                g.dayLabel + g.events.joinToString(",") { e -> e.startMs.toString() + ":" + e.summary }
            }
        if (key == lastLandscapeCalKey) return
        lastLandscapeCalKey = key
        val show = display !is CalendarCardDisplay.Hidden
        applyLandscapeCalendarLayout(show)
        if (!show) {
            landscapeCalCard.visibility = View.GONE
            stopLandscapeCalScroll()
            return
        }
        styleCalTab(landscapeCalTabToday, calTabOffset == 0, 11f)
        styleCalTab(landscapeCalTabTomorrow, calTabOffset == 1, 11f)
        landscapeCalRows.removeAllViews()
        landscapeCalRows.translationY = 0f
        when (display) {
            is CalendarCardDisplay.Hidden -> Unit
            is CalendarCardDisplay.FetchFailed ->
                landscapeCalRows.addView(landscapeCalNoteRow("取得失敗", 0xFFFF949A.toInt()))
            is CalendarCardDisplay.Events -> {
                when (val tab = calendarTabDisplay(display.groups, selected, today)) {
                    is CalendarTabDisplay.Events -> {
                        val dayStartMs = tab.group.date.atStartOfDay(zone).toInstant().toEpochMilli()
                        for (e in tab.group.events.take(12)) {
                            landscapeCalRows.addView(
                                landscapeCalEventRow(
                                    calendarTimeLabel(e, dayStartMs, zone),
                                    e.summary,
                                    e.allDay,
                                )
                            )
                        }
                    }
                    is CalendarTabDisplay.Empty ->
                        landscapeCalRows.addView(landscapeCalNoteRow(tab.label, Color.WHITE))
                }
            }
        }
        landscapeCalCard.visibility = View.VISIBLE
        landscapeCalCard.post { restartLandscapeCalScroll() }
    }

    private fun stopLandscapeCalScroll() {
        landscapeCalJob?.cancel()
        landscapeCalJob = null
        if (::landscapeCalRows.isInitialized) landscapeCalRows.translationY = 0f
        if (::landscapeCalThumb.isInitialized) landscapeCalThumb.visibility = View.GONE
        if (::landscapeCalFade.isInitialized) landscapeCalFade.visibility = View.GONE
    }

    /**
     * Auto-scroll for the landscape calendar card: when the rows
     * overflow the fixed frame, the content slowly scrolls up —
     * this is a standby display, so nobody swipes it — with a pause
     * at both ends, then loops. The bottom fade and the scrollbar
     * thumb keep the overflow perceptible while parked at the top.
     */
    private fun restartLandscapeCalScroll() {
        stopLandscapeCalScroll()
        if (landscapeCalCard.visibility != View.VISIBLE) return
        // The rows container is measured AT_MOST the viewport, so
        // its measured height never exceeds the frame even when
        // the rows overflow — v9.2 read exactly that height, got
        // maxOff = 0 on every rebuild, and the scroll job (and
        // the fade/thumb) never started. Row heights are fixed
        // at 27px, so the content height is computed from the row
        // count, and the viewport height from its layout params.
        val contentH = landscapeCalRows.childCount * 27
        val viewH = (landscapeCalViewport.layoutParams as FrameLayout.LayoutParams).height
        val maxOff = contentH - viewH
        if (maxOff <= 0) return
        landscapeCalFade.visibility = View.VISIBLE
        // Scrollbar track: y 40 .. card bottom - 6.
        val trackTop = 40
        val trackH = landscapeCalCard.height - 46
        val thumbH = maxOf(18, viewH * trackH / contentH)
        val thumbLp = landscapeCalThumb.layoutParams as FrameLayout.LayoutParams
        thumbLp.height = thumbH
        thumbLp.topMargin = trackTop
        landscapeCalThumb.layoutParams = thumbLp
        landscapeCalThumb.visibility = View.VISIBLE
        fun placeThumb(off: Float) {
            val lp = landscapeCalThumb.layoutParams as FrameLayout.LayoutParams
            val y = trackTop + ((trackH - thumbH) * off / maxOff).toInt()
            if (lp.topMargin != y) {
                lp.topMargin = y
                landscapeCalThumb.layoutParams = lp
            }
        }
        landscapeCalJob = uiScope.launch {
            suspend fun pause(ms: Long) {
                var waited = 0L
                while (waited < ms) {
                    val chunk = minOf(200L, ms - waited)
                    delay(chunk)
                    waited += chunk
                }
            }
            while (isActive) {
                if (!standbyContainer.isShown) {
                    pause(400L)
                    continue
                }
                landscapeCalRows.translationY = 0f
                placeThumb(0f)
                pause(2_000L)
                var off = 0f
                val stepMs = 33L
                val stepPx = 30f * stepMs / 1000f // ~30 px/s upward scroll
                while (isActive && off < maxOff) {
                    if (!standbyContainer.isShown) break
                    off = minOf(maxOff.toFloat(), off + stepPx)
                    landscapeCalRows.translationY = -off
                    placeThumb(off)
                    delay(stepMs)
                }
                if (off >= maxOff) pause(1_500L)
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
                setupHelp.text = "・「Hey Muse」と話しかけるか、待機画面のキャラクターをタップするとリアルタイム音声対話が始まります。\n" +
                    "・「さようなら」と言うか右下の「終了」を押すと待機時計に戻ります。"
            }
        }
    }

    private fun renderSettings(st: EchoMuseUiState) {
        // Matches the option-button corner radius used when the
        // overlay was built (larger on the portrait phone layout).
        val optRadius = if (portraitMode) resources.displayMetrics.widthPixels / 1080f * 38f else 24f
        fun TextView.selectOption(selected: Boolean) {
            if (tag == selected) return
            tag = selected
            isSelected = selected
            setTextColor(if (selected) ink else Color.WHITE)
            background = if (selected) roundedBg(mint, optRadius) else roundedBg(0x12FFFFFF, optRadius, 0x2BFFFFFF, 1)
        }
        wakeSwitch.isChecked = st.wakeWordEnabled
        // The sensitivity chips only mean something while the wake
        // word is on: with it off they are greyed out and do not
        // take taps. The dim state is part of each chip's render
        // key (not a one-shot override after selectOption), so a
        // later render can never repaint the selected chip back to
        // mint while the toggle is off -- that was the bug behind
        // "OFFにしてもグレーアウトしない": the flip-only override
        // was undone by the next render's selectOption call.
        sensitivityDimmed = !st.wakeWordEnabled
        sensitivityCaption.setTextColor(if (sensitivityDimmed) 0xFF5B6B8C.toInt() else 0xFFB4C1DF.toInt())
        fun TextView.selectSensitivity(selected: Boolean) {
            val key: Any = if (sensitivityDimmed) "dim" else selected
            if (tag == key) return
            tag = key
            isSelected = selected && !sensitivityDimmed
            isEnabled = !sensitivityDimmed
            isClickable = !sensitivityDimmed
            when {
                sensitivityDimmed -> {
                    setTextColor(0xFF5B6B8C.toInt())
                    background = roundedBg(0x08FFFFFF, optRadius, 0x14FFFFFF, 1)
                }
                selected -> {
                    setTextColor(ink)
                    background = roundedBg(mint, optRadius)
                }
                else -> {
                    setTextColor(Color.WHITE)
                    background = roundedBg(0x12FFFFFF, optRadius, 0x2BFFFFFF, 1)
                }
            }
        }
        sensitivityButtons.forEach { (level, button) -> button.selectSensitivity(level == st.wakeSensitivity) }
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
            btn.background = roundedBg(mint, optRadius)
        }
        tokenStatus.text = if (st.hasSdkToken) "登録済み" else "未登録"
        pairStatus.text = st.bleName + " ・ " + if (st.isPaired) st.linkStatusText else "未接続"
        calendarStatus.text = if (st.calendarIcsSet) "設定済み" else "未設定"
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
