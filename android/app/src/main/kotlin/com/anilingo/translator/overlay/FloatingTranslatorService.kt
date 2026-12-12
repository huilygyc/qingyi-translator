package com.anilingo.translator.overlay

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.anilingo.translator.MainActivity
import com.anilingo.translator.engine.MobileAudioEngine
import com.anilingo.translator.engine.MobileOcrEngine
import com.anilingo.translator.engine.MobileTranslator
import com.anilingo.translator.model.AppStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * System-wide Floating Lyrics & Screen/Audio Real-time Translator Service.
 * Android 14/15/16 (targetSdk 36) compliant:
 * - Invokes MediaProjection#createVirtualDisplay strictly ONCE per projection token.
 * - Uses ImageReader.OnImageAvailableListener + frame cache so paused/static video & manga screens capture reliably.
 * - Handles portrait/landscape rotation via VirtualDisplay#resize + setSurface without recreating VirtualDisplay.
 */
class FloatingTranslatorService : Service() {

    companion object {
        private const val TAG = "FloatingTranslatorSvc"

        const val ACTION_START_OVERLAY = "com.anilingo.action.START_OVERLAY"
        const val ACTION_STOP_OVERLAY = "com.anilingo.action.STOP_OVERLAY"
        const val ACTION_GRANT_PROJECTION = "com.anilingo.action.GRANT_PROJECTION"
        const val ACTION_START_REGION_PICKER = "com.anilingo.action.START_REGION_PICKER"
        const val ACTION_START_SNIP = "com.anilingo.action.START_SNIP"
        const val ACTION_TOGGLE_LIVE_SCREEN = "com.anilingo.action.TOGGLE_LIVE_SCREEN"
        const val ACTION_TOGGLE_AUDIO = "com.anilingo.action.TOGGLE_AUDIO"
        const val ACTION_UNLOCK_TOUCH = "com.anilingo.action.UNLOCK_TOUCH"
        const val ACTION_RESET_POSITION = "com.anilingo.action.RESET_POSITION"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_AFTER_PROJECTION = "extra_after_projection"

        private const val NOTIF_CHANNEL_ID = "anilingo_floating_channel"
        private const val NOTIF_ID = 2026
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private val ocrEngine = MobileOcrEngine()
    private lateinit var audioEngine: MobileAudioEngine

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var rootContainer: LinearLayout? = null
    private var toolbarScroll: HorizontalScrollView? = null
    private var lyricsView: LyricsCanvasView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var unlockBadgeView: TextView? = null
    private var unlockBadgeParams: WindowManager.LayoutParams? = null

    private var pickerView: RegionPickerOverlayView? = null
    private var editCardView: View? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var vdWidth = 0
    private var vdHeight = 0
    private var vdDpi = 0

    private val frameLock = Any()
    private var latestFrameBitmap: Bitmap? = null
    @Volatile
    private var latestFrameSeq: Long = 0L

    private var screenLoopJob: Job? = null
    private var autoHideJob: Job? = null
    private var prevClearJob: Job? = null
    private var freezeChipView: TextView? = null
    private var liveChipView: TextView? = null
    private var audioChipView: TextView? = null
    private var historyBrowseIdx: Int = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppStateBus.init(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        captureThread = HandlerThread("QingYiScreenCap").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        audioEngine = MobileAudioEngine(this, serviceScope) { src, orig ->
            serviceScope.launch {
                val trans = MobileTranslator.translate(orig)
                AppStateBus.publishSubtitle(src, orig, trans)
            }
        }
        createNotificationChannel()
        startSafeForeground(includeMediaProjection = false, includeMicrophone = false)
        setupFloatingLyricsOverlay()
        observeReactiveState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_OVERLAY -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_GRANT_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val followUp = intent.getStringExtra(EXTRA_AFTER_PROJECTION) ?: "live_screen"
                if (code == Activity.RESULT_OK && data != null) {
                    initMediaProjection(code, data, followUp)
                }
            }
            ACTION_START_REGION_PICKER -> showRegionPicker("mark_region")
            ACTION_START_SNIP -> {
                if (mediaProjection == null || virtualDisplay == null) {
                    requestProjectionViaActivity("snip")
                } else {
                    showRegionPicker("snip")
                }
            }
            ACTION_TOGGLE_LIVE_SCREEN -> toggleLiveScreen()
            ACTION_TOGGLE_AUDIO -> toggleAudio()
            ACTION_UNLOCK_TOUCH -> setClickThroughLock(false)
            ACTION_RESET_POSITION -> resetOverlayToBottomCenter()
        }
        // START_NOT_STICKY guarantees Android never re-delivers an already-consumed MediaProjection token
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncVirtualDisplayOrientationIfNeeded()
        // Keep floating subtitle comfortably inside the new portrait/landscape screen bounds
        val container = rootContainer ?: return
        val params = overlayParams ?: return
        val (sw, sh, _) = getRealScreenMetrics()
        params.x = params.x.coerceIn(0, (sw - dp(120f)).coerceAtLeast(0))
        params.y = params.y.coerceIn(dp(24f), (sh - dp(96f)).coerceAtLeast(dp(24f)))
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun startSafeForeground(includeMediaProjection: Boolean, includeMicrophone: Boolean): Boolean {
        val notif = buildNotification()
        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val wantMic = includeMicrophone && hasMicPerm

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                var fgType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (includeMediaProjection) fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (wantMic) fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIF_ID, notif, fgType)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                var fgType = 0
                if (includeMediaProjection) fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                if (wantMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (fgType != 0) startForeground(NOTIF_ID, notif, fgType) else startForeground(NOTIF_ID, notif)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (se: SecurityException) {
            Log.e(TAG, "startForeground failed (proj=$includeMediaProjection, mic=$wantMic)", se)
            // Fall back safely to SPECIAL_USE so service stays alive instead of crashing
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                } else {
                    startForeground(NOTIF_ID, notif)
                }
            }
            false
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                NOTIF_CHANNEL_ID,
                "轻译悬浮字幕服务",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(chan)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val unlockIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingTranslatorService::class.java).apply { action = ACTION_UNLOCK_TOUCH },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIF_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_sort_alphabetically)
            .setContentTitle("轻译 正在运行")
            .setContentText("点击返回控制面板 · 若开启穿透锁定可点下方解锁")
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(null, "解锁悬浮窗穿透", unlockIntent).build()
            )
            .setOngoing(true)
            .build()
    }

    private fun dp(v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun getRealScreenMetrics(): Triple<Int, Int, Int> {
        val dpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Triple(bounds.width().coerceAtLeast(320), bounds.height().coerceAtLeast(320), dpi)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels.coerceAtLeast(320), dm.heightPixels.coerceAtLeast(320), dm.densityDpi.coerceAtLeast(160))
        }
    }

    private fun setupFloatingLyricsOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            AppStateBus.setStatus("请先授予全局悬浮窗权限")
            stopSelf()
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val barScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 255, 255, 255))
                cornerRadius = dp(16f).toFloat()
                setStroke(dp(1f), Color.parseColor("#CBD5E1"))
            }
            setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
        }

        val barRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionChip(label: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#1E293B"))
                textSize = 12f
                setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                setOnClickListener { onClick() }
            }
        }

        barRow.addView(makeActionChip("‹") { scrubHistory(-1) })
        barRow.addView(makeActionChip("›") { scrubHistory(1) })
        barRow.addView(makeActionChip("框选") { showRegionPicker("mark_region") })
        val liveChip = makeActionChip("盯屏") { toggleLiveScreen() }
        liveChipView = liveChip
        barRow.addView(liveChip)
        barRow.addView(makeActionChip("截屏") {
            if (mediaProjection == null || virtualDisplay == null) {
                requestProjectionViaActivity("snip")
            } else {
                showRegionPicker("snip")
            }
        })
        val audChip = makeActionChip("听译") { toggleAudio() }
        audioChipView = audChip
        barRow.addView(audChip)
        barRow.addView(makeActionChip("A-") { stepOverlayFontSize(-2f) })
        barRow.addView(makeActionChip("A+") { stepOverlayFontSize(2f) })
        barRow.addView(makeActionChip("复制") {
            val txt = AppStateBus.currentTranslated.value
            if (txt.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("QingYiSubtitle", txt))
                Toast.makeText(this, "已复制译文", Toast.LENGTH_SHORT).show()
            }
        })
        val fChip = makeActionChip("冻住") {
            val next = !AppStateBus.subtitleFrozen.value
            AppStateBus.setSubtitleFrozen(next)
            if (!next) historyBrowseIdx = -1
            Toast.makeText(this, if (next) "字幕已冻住" else "已恢复实时更新", Toast.LENGTH_SHORT).show()
        }
        freezeChipView = fChip
        barRow.addView(fChip)
        barRow.addView(makeActionChip("主题") {
            val preset = AppStateBus.cycleNextPreset(this)
            Toast.makeText(this, "主题：${preset.title}", Toast.LENGTH_SHORT).show()
        })
        barRow.addView(makeActionChip("改词") { showFloatingEditDialog() })
        barRow.addView(makeActionChip("穿透") { setClickThroughLock(true) })
        barRow.addView(makeActionChip("关闭") { stopSelf() })
        barScroll.addView(barRow)

        val lView = LyricsCanvasView(this).apply {
            originalText = AppStateBus.currentOriginal.value
            translatedText = AppStateBus.currentTranslated.value
            glossaryTerms = AppStateBus.glossary.value.values.toList()
            styleConfig = AppStateBus.style.value
        }

        container.addView(
            barScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4f)
            }
        )
        container.addView(
            lView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val (sw, sh, _) = getRealScreenMetrics()
        val savedStyle = AppStateBus.style.value
        val defaultX = (sw * 0.05f).toInt()
        val defaultY = (sh * 0.62f).toInt()
        val initX = if (savedStyle.overlayX >= 0) savedStyle.overlayX.coerceIn(0, (sw - dp(120f)).coerceAtLeast(0)) else defaultX
        val initY = if (savedStyle.overlayY >= 0) savedStyle.overlayY.coerceIn(dp(24f), (sh - dp(96f)).coerceAtLeast(dp(24f))) else defaultY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
        }

        // Drag to move with magnetic horizontal center snap + tap to toggle mini-toolbar
        var downRawX = 0f
        var downRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var moved = false
        var wasSnapped = false

        lView.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startWinX = params.x
                    startWinY = params.y
                    moved = false
                    wasSnapped = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downRawX).toInt()
                    val dy = (ev.rawY - downRawY).toInt()
                    if (abs(dx) > dp(5f) || abs(dy) > dp(5f)) moved = true
                    if (moved) {
                        val (curSw, curSh, _) = getRealScreenMetrics()
                        var nx = (startWinX + dx).coerceIn(0, (curSw - container.width).coerceAtLeast(0))
                        val ny = (startWinY + dy).coerceIn(dp(20f), (curSh - container.height).coerceAtLeast(dp(20f)))
                        val centerX = ((curSw - container.width) / 2).coerceAtLeast(0)
                        val snapped = abs(nx - centerX) <= dp(14f)
                        if (snapped) {
                            nx = centerX
                            if (!wasSnapped) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        }
                        wasSnapped = snapped
                        lView.showCenterSnapGuide = snapped
                        params.x = nx
                        params.y = ny
                        runCatching { windowManager.updateViewLayout(container, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lView.showCenterSnapGuide = false
                    if (moved) {
                        AppStateBus.saveOverlayPosition(this, params.x, params.y)
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        barScroll.visibility = if (barScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(container, params)
        rootContainer = container
        toolbarScroll = barScroll
        lyricsView = lView
        overlayParams = params
        AppStateBus.setOverlayRunning(true)
    }

    private fun observeReactiveState() {
        serviceScope.launch {
            AppStateBus.currentOriginal.collectLatest { orig ->
                lyricsView?.originalText = orig
            }
        }
        serviceScope.launch {
            AppStateBus.currentTranslated.collectLatest { trans ->
                lyricsView?.let { lv ->
                    lv.translatedText = trans
                    lv.animate().cancel()
                    lv.alpha = 0.25f
                    lv.translationY = dp(6f).toFloat()
                    lv.animate().alpha(1f).translationY(0f).setDuration(160L).start()
                }
                autoHideJob?.cancel()
                val sec = AppStateBus.style.value.autoHideSeconds
                if (sec > 0 && trans.isNotBlank() && !AppStateBus.subtitleFrozen.value) {
                    autoHideJob = serviceScope.launch {
                        delay(sec * 1000L)
                        if (toolbarScroll?.visibility != View.VISIBLE && !AppStateBus.subtitleFrozen.value) {
                            lyricsView?.animate()?.alpha(0f)?.setDuration(300L)?.start()
                        }
                    }
                }
            }
        }
        serviceScope.launch {
            AppStateBus.previousTranslated.collectLatest { prev ->
                lyricsView?.previousTranslatedText = prev
                prevClearJob?.cancel()
                if (prev.isNotBlank()) {
                    prevClearJob = serviceScope.launch {
                        delay(3200L)
                        AppStateBus.clearPreviousTranslated()
                    }
                }
            }
        }
        serviceScope.launch {
            AppStateBus.recentLines.collectLatest { list ->
                lyricsView?.danmakuLines = list
            }
        }
        serviceScope.launch {
            AppStateBus.subtitleFrozen.collectLatest { frozen ->
                freezeChipView?.text = if (frozen) "已冻住" else "冻住"
                freezeChipView?.setTextColor(Color.parseColor(if (frozen) "#2563EB" else "#1E293B"))
                if (frozen) {
                    autoHideJob?.cancel()
                    lyricsView?.animate()?.alpha(1f)?.setDuration(120L)?.start()
                }
            }
        }
        serviceScope.launch {
            AppStateBus.style.collectLatest { st ->
                lyricsView?.styleConfig = st
            }
        }
        serviceScope.launch {
            AppStateBus.glossary.collectLatest { g ->
                lyricsView?.glossaryTerms = g.values.toList()
            }
        }
        serviceScope.launch {
            AppStateBus.liveScreenActive.collectLatest { active ->
                liveChipView?.text = if (active) "停屏" else "盯屏"
                liveChipView?.setTextColor(Color.parseColor(if (active) "#DC2626" else "#1E293B"))
            }
        }
        serviceScope.launch {
            AppStateBus.liveAudioActive.collectLatest { active ->
                audioChipView?.text = if (active) "停听" else "听译"
                audioChipView?.setTextColor(Color.parseColor(if (active) "#DC2626" else "#1E293B"))
            }
        }
    }

    private fun stepOverlayFontSize(deltaSp: Float) {
        val next = (AppStateBus.style.value.baseFontSp + deltaSp).coerceIn(14f, 36f)
        AppStateBus.updateStyle(this) { it.copy(baseFontSp = next) }
        Toast.makeText(this, "字号 ${next.toInt()} sp", Toast.LENGTH_SHORT).show()
    }

    private fun scrubHistory(step: Int) {
        val ring = AppStateBus.history.value.takeLast(25)
        if (ring.isEmpty()) {
            Toast.makeText(this, "暂无历史台词可回看", Toast.LENGTH_SHORT).show()
            return
        }
        val nextIdx = if (historyBrowseIdx < 0) {
            if (step > 0) return
            (ring.size - 2).coerceAtLeast(0)
        } else {
            historyBrowseIdx + step
        }
        if (nextIdx >= ring.size) {
            historyBrowseIdx = -1
            val latest = ring.last()
            lyricsView?.originalText = latest.original
            lyricsView?.translatedText = latest.translated
            Toast.makeText(this, "已回到最新台词", Toast.LENGTH_SHORT).show()
            return
        }
        historyBrowseIdx = nextIdx.coerceAtLeast(0)
        val rec = ring[historyBrowseIdx]
        lyricsView?.let { lv ->
            lv.originalText = rec.original
            lv.translatedText = rec.translated
            lv.animate().cancel()
            lv.alpha = 1f
        }
        autoHideJob?.cancel()
        Toast.makeText(this, "回看历史 ${historyBrowseIdx + 1} / ${ring.size}", Toast.LENGTH_SHORT).show()
    }

    private fun resetOverlayToBottomCenter() {
        val container = rootContainer ?: return
        val params = overlayParams ?: return
        val (sw, sh, _) = getRealScreenMetrics()
        val targetW = if (container.width > 0) container.width else (sw * 0.90f).toInt()
        val targetH = if (container.height > 0) container.height else dp(120f)
        params.x = ((sw - targetW) / 2).coerceAtLeast(0)
        params.y = (sh - targetH - dp(68f)).coerceAtLeast(dp(40f))
        runCatching { windowManager.updateViewLayout(container, params) }
        AppStateBus.saveOverlayPosition(this, params.x, params.y)
        Toast.makeText(this, "悬浮字幕已复位到底部居中", Toast.LENGTH_SHORT).show()
    }

    private fun setClickThroughLock(locked: Boolean) {
        val container = rootContainer ?: return
        val params = overlayParams ?: return
        AppStateBus.updateStyle(this) { it.copy(lockedClickThrough = locked) }

        if (locked) {
            toolbarScroll?.visibility = View.GONE
            params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            runCatching { windowManager.updateViewLayout(container, params) }
            showEdgeUnlockBadge()
            Toast.makeText(this, "已开启穿透锁定，点击右侧「解锁」按钮即可恢复", Toast.LENGTH_SHORT).show()
        } else {
            params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            runCatching { windowManager.updateViewLayout(container, params) }
            removeEdgeUnlockBadge()
            Toast.makeText(this, "悬浮字幕已解锁", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showEdgeUnlockBadge() {
        if (unlockBadgeView != null) return
        val badge = TextView(this).apply {
            text = "解锁"
            textSize = 11.5f
            setTextColor(Color.parseColor("#2563EB"))
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 255, 255, 255))
                cornerRadius = dp(14f).toFloat()
                setStroke(dp(1f), Color.parseColor("#93C5FD"))
            }
            setOnClickListener { setClickThroughLock(false) }
        }
        val bParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(6f)
            y = (resources.displayMetrics.heightPixels * 0.45f).toInt()
        }
        // Vertically draggable edge unlock pill so it never blocks video player controls
        var downY = 0f
        var startY = 0
        var dragged = false
        badge.setOnClickListener(null)
        badge.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    startY = bParams.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dy) > dp(6f)) dragged = true
                    if (dragged) {
                        val (_, sh, _) = getRealScreenMetrics()
                        bParams.y = (startY + dy).coerceIn(dp(48f), (sh - dp(96f)).coerceAtLeast(dp(48f)))
                        runCatching { windowManager.updateViewLayout(badge, bParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) setClickThroughLock(false)
                    true
                }
                else -> false
            }
        }
        runCatching {
            windowManager.addView(badge, bParams)
            unlockBadgeView = badge
            unlockBadgeParams = bParams
        }
    }

    private fun removeEdgeUnlockBadge() {
        unlockBadgeView?.let { runCatching { windowManager.removeView(it) } }
        unlockBadgeView = null
    }

    // --- MediaProjection Screen Capture & Snip OCR (Android 14/15/16 Safe Single-VirtualDisplay) ---
    private fun requestProjectionViaActivity(followUp: String) {
        val actIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("request_projection", followUp)
        }
        startActivity(actIntent)
    }

    private fun requestAudioPermViaActivity() {
        val actIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("request_audio_permission", true)
        }
        startActivity(actIntent)
    }

    private fun releaseProjectionResources() {
        stopLiveScreenCapture(updateStatus = false)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null
        vdWidth = 0
        vdHeight = 0
        vdDpi = 0
        synchronized(frameLock) {
            latestFrameBitmap?.recycle()
            latestFrameBitmap = null
        }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun initMediaProjection(resultCode: Int, data: Intent, followUp: String) {
        try {
            releaseProjectionResources()
            val needMic = followUp == "internal_audio"
            val fgOk = startSafeForeground(includeMediaProjection = true, includeMicrophone = needMic)
            if (!fgOk) {
                AppStateBus.setStatus("录屏权限初始化失败，请重试")
                Toast.makeText(this, "无法启动录屏前台服务，请重新点击开始翻译授权", Toast.LENGTH_LONG).show()
                return
            }

            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(resultCode, data)
            if (proj == null) {
                AppStateBus.setStatus("获取屏幕捕获授权失败")
                Toast.makeText(this, "屏幕捕获授权失效，请重新尝试", Toast.LENGTH_SHORT).show()
                return
            }

            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    serviceScope.launch {
                        stopLiveScreenCapture(updateStatus = true)
                        if (AppStateBus.engineConfig.value.audioSource == "internal" && AppStateBus.liveAudioActive.value) {
                            audioEngine.stopAll()
                            AppStateBus.setLiveAudioActive(false)
                        }
                        runCatching { virtualDisplay?.release() }
                        virtualDisplay = null
                        runCatching {
                            imageReader?.setOnImageAvailableListener(null, null)
                            imageReader?.close()
                        }
                        imageReader = null
                        synchronized(frameLock) {
                            latestFrameBitmap?.recycle()
                            latestFrameBitmap = null
                        }
                        mediaProjection = null
                        startSafeForeground(includeMediaProjection = false, includeMicrophone = AppStateBus.liveAudioActive.value)
                    }
                }
            }, captureHandler)

            mediaProjection = proj
            // Create VirtualDisplay STRICTLY ONCE for this MediaProjection instance!
            createSingleVirtualDisplay(proj)

            when (followUp) {
                "snip" -> showRegionPicker("snip")
                "internal_audio" -> startAudioInternalMode()
                else -> startLiveScreenLoop()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "initMediaProjection failed", t)
            releaseProjectionResources()
            AppStateBus.setStatus("屏幕捕获启动失败：${t.localizedMessage ?: "请重新授权"}")
            Toast.makeText(this, "屏幕捕获启动失败，请重新点击授权", Toast.LENGTH_LONG).show()
        }
    }

    private fun attachImageReader(w: Int, h: Int): ImageReader {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r -> onImageFrameAvailable(r) }, captureHandler)
        return reader
    }

    private fun onImageFrameAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val imgW = image.width
            val imgH = image.height
            if (imgW <= 0 || imgH <= 0 || pixelStride <= 0) return

            val rowPadding = rowStride - pixelStride * imgW
            val paddedW = imgW + rowPadding / pixelStride
            val rawBmp = Bitmap.createBitmap(paddedW, imgH, Bitmap.Config.ARGB_8888)
            rawBmp.copyPixelsFromBuffer(buffer)
            val cleanBmp = if (paddedW != imgW) {
                val trimmed = Bitmap.createBitmap(rawBmp, 0, 0, imgW, imgH)
                rawBmp.recycle()
                trimmed
            } else {
                rawBmp
            }
            synchronized(frameLock) {
                latestFrameBitmap?.recycle()
                latestFrameBitmap = cleanBmp
                latestFrameSeq++
            }
        } catch (t: Throwable) {
            Log.w(TAG, "onImageFrameAvailable error", t)
        } finally {
            runCatching { image.close() }
        }
    }

    private fun createSingleVirtualDisplay(proj: MediaProjection) {
        val (w, h, dpi) = getRealScreenMetrics()
        val reader = attachImageReader(w, h)
        val vd = proj.createVirtualDisplay(
            "AniLingoScreenCap",
            w,
            h,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
        imageReader = reader
        virtualDisplay = vd
        vdWidth = w
        vdHeight = h
        vdDpi = dpi
    }

    /**
     * Safely updates VirtualDisplay geometry after portrait/landscape rotation using resize() + setSurface().
     * NEVER calls MediaProjection#createVirtualDisplay a second time (Android 14/15/16 requirement).
     */
    private fun syncVirtualDisplayOrientationIfNeeded() {
        val vd = virtualDisplay ?: return
        val (w, h, dpi) = getRealScreenMetrics()
        if (w == vdWidth && h == vdHeight && dpi == vdDpi) return
        try {
            val oldReader = imageReader
            val newReader = attachImageReader(w, h)
            vd.resize(w, h, dpi)
            vd.setSurface(newReader.surface)
            imageReader = newReader
            vdWidth = w
            vdHeight = h
            vdDpi = dpi
            runCatching {
                oldReader?.setOnImageAvailableListener(null, null)
                oldReader?.close()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "syncVirtualDisplayOrientationIfNeeded failed", t)
        }
    }

    private fun grabCroppedScreenBitmap(normRect: RectF): Bitmap? {
        synchronized(frameLock) {
            val src = latestFrameBitmap ?: return null
            if (src.isRecycled || src.width < 24 || src.height < 24) return null
            val left = (normRect.left * src.width).toInt().coerceIn(0, src.width - 20)
            val top = (normRect.top * src.height).toInt().coerceIn(0, src.height - 20)
            val right = (normRect.right * src.width).toInt().coerceIn(left + 16, src.width)
            val bottom = (normRect.bottom * src.height).toInt().coerceIn(top + 16, src.height)
            return runCatching {
                Bitmap.createBitmap(src, left, top, right - left, bottom - top)
            }.getOrNull()
        }
    }

    private fun toggleLiveScreen() {
        if (AppStateBus.liveScreenActive.value) {
            stopLiveScreenCapture(updateStatus = true)
        } else {
            if (mediaProjection == null || virtualDisplay == null) {
                requestProjectionViaActivity("live_screen")
            } else {
                startLiveScreenLoop()
            }
        }
    }

    private fun startLiveScreenLoop() {
        if (mediaProjection == null || virtualDisplay == null) {
            requestProjectionViaActivity("live_screen")
            return
        }
        screenLoopJob?.cancel()
        ocrEngine.resetDedup()
        syncVirtualDisplayOrientationIfNeeded()
        AppStateBus.setLiveScreenActive(true)
        AppStateBus.setStatus("正在实时监控屏幕字幕区域")
        toolbarScroll?.visibility = View.GONE
        Toast.makeText(this, "实时屏幕翻译已开启，切换到视频或漫画画面即可翻译", Toast.LENGTH_SHORT).show()

        screenLoopJob = serviceScope.launch {
            while (isActive && AppStateBus.liveScreenActive.value) {
                if (mediaProjection == null || virtualDisplay == null) {
                    stopLiveScreenCapture(updateStatus = true)
                    break
                }
                syncVirtualDisplayOrientationIfNeeded()
                val interval = AppStateBus.engineConfig.value.pollIntervalMs.coerceIn(350L, 2500L)
                val norm = AppStateBus.captureRegionNorm.value
                val crop = withContext(Dispatchers.Default) { grabCroppedScreenBitmap(norm) }
                if (crop != null) {
                    try {
                        val changed = ocrEngine.hasFrameChanged(crop)
                        if (changed) {
                            val lang = AppStateBus.engineConfig.value.sourceLang
                            val raw = ocrEngine.recognizeBitmap(crop, lang)
                            if (raw.isNotBlank() && ocrEngine.isDistinctNewSubtitle(raw, AppStateBus.currentTranslated.value)) {
                                val trans = MobileTranslator.translate(raw)
                                AppStateBus.publishSubtitle("screen", raw, trans)
                            }
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "live screen OCR/translate tick failed", t)
                    } finally {
                        if (!crop.isRecycled) crop.recycle()
                    }
                }
                delay(interval)
            }
        }
    }

    private fun stopLiveScreenCapture(updateStatus: Boolean = true) {
        screenLoopJob?.cancel()
        screenLoopJob = null
        AppStateBus.setLiveScreenActive(false)
        if (updateStatus) {
            AppStateBus.setStatus("已停止屏幕实时盯屏")
        }
    }

    private fun showRegionPicker(mode: String) {
        if (pickerView != null) return
        toolbarScroll?.visibility = View.GONE
        val pView = RegionPickerOverlayView(
            context = this,
            mode = mode,
            onSelected = { normRect ->
                removeRegionPicker()
                if (mode == "mark_region") {
                    AppStateBus.updateCaptureRegion(this, normRect)
                    Toast.makeText(this, "已保存实时字幕区域", Toast.LENGTH_SHORT).show()
                    if (mediaProjection != null && virtualDisplay != null && !AppStateBus.liveScreenActive.value) {
                        startLiveScreenLoop()
                    }
                } else {
                    performOneShotSnipTranslate(normRect)
                }
            },
            onCancel = { removeRegionPicker() }
        )
        val pParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(pView, pParams)
        pickerView = pView
    }

    private fun removeRegionPicker() {
        pickerView?.let { runCatching { windowManager.removeView(it) } }
        pickerView = null
    }

    private fun performOneShotSnipTranslate(normRect: RectF) {
        if (mediaProjection == null || virtualDisplay == null) {
            requestProjectionViaActivity("snip")
            return
        }
        serviceScope.launch {
            syncVirtualDisplayOrientationIfNeeded()
            // Hide overlay and wait briefly for RegionPickerOverlayView + subtitle to clear from SurfaceFlinger
            rootContainer?.visibility = View.INVISIBLE
            delay(90L)
            val seqBefore = latestFrameSeq
            var waited = 0L
            while (waited < 260L && (latestFrameSeq == seqBefore || latestFrameBitmap == null)) {
                delay(35L)
                waited += 35L
            }
            val crop = withContext(Dispatchers.Default) { grabCroppedScreenBitmap(normRect) }
            rootContainer?.visibility = View.VISIBLE

            if (crop == null) {
                Toast.makeText(this@FloatingTranslatorService, "画面尚未就绪，请稍等半秒后重试", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val orig = try {
                ocrEngine.recognizeBitmap(crop, AppStateBus.engineConfig.value.sourceLang)
            } finally {
                if (!crop.isRecycled) crop.recycle()
            }
            if (orig.isBlank()) {
                Toast.makeText(this@FloatingTranslatorService, "选区内未检测到可识别文字", Toast.LENGTH_SHORT).show()
                return@launch
            }
            AppStateBus.setStatus("正在翻译：${orig.take(16)}")
            val trans = MobileTranslator.translate(orig, forceRefresh = true)
            AppStateBus.publishSubtitle("snip", orig, trans)
            AppStateBus.setStatus("截屏翻译完成")
        }
    }

    // --- Audio Real-time Translation (Mic + Internal Device Playback) ---
    private fun toggleAudio() {
        if (AppStateBus.liveAudioActive.value) {
            audioEngine.stopAll()
            AppStateBus.setLiveAudioActive(false)
            AppStateBus.setStatus("已停止声音实时听译")
            startSafeForeground(includeMediaProjection = mediaProjection != null, includeMicrophone = false)
            return
        }

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            requestAudioPermViaActivity()
            return
        }

        val mode = AppStateBus.engineConfig.value.audioSource
        if (mode == "internal") {
            val cfg = AppStateBus.engineConfig.value
            if (cfg.pcLanUrl.isBlank() && (cfg.whisperCloudBase.isBlank() || cfg.whisperCloudKey.isBlank())) {
                Toast.makeText(
                    this,
                    "手机系统内录需先在「偏好设置」填写电脑端局域网地址，或切回「麦克风说话」模式",
                    Toast.LENGTH_LONG
                ).show()
            }
            if (mediaProjection == null) {
                requestProjectionViaActivity("internal_audio")
            } else {
                startAudioInternalMode()
            }
        } else {
            val fgOk = startSafeForeground(includeMediaProjection = mediaProjection != null, includeMicrophone = true)
            if (!fgOk) {
                Toast.makeText(this, "请先授予麦克风录音权限后再开启声音听译", Toast.LENGTH_LONG).show()
                requestAudioPermViaActivity()
                return
            }
            AppStateBus.setLiveAudioActive(true)
            audioEngine.startMicrophoneRecognition()
        }
    }

    private fun startAudioInternalMode() {
        val fgOk = startSafeForeground(includeMediaProjection = true, includeMicrophone = true)
        if (!fgOk) {
            Toast.makeText(this, "内录权限未就绪，请先授予录音和录屏权限", Toast.LENGTH_LONG).show()
            return
        }
        AppStateBus.setLiveAudioActive(true)
        audioEngine.startInternalAudioCapture(mediaProjection)
    }

    // --- Floating Inline Subtitle Editor & Glossary Quick-Add right over Anime Player ---
    private fun showFloatingEditDialog() {
        if (editCardView != null) return
        toolbarScroll?.visibility = View.GONE

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(16f))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(16f).toFloat()
                setStroke(dp(1f), Color.parseColor("#CBD5E1"))
            }
        }

        val title = TextView(this).apply {
            text = "修改当前字幕"
            textSize = 15f
            setTextColor(Color.parseColor("#0F172A"))
        }
        card.addView(title)

        val transInput = EditText(this).apply {
            setText(AppStateBus.currentTranslated.value)
            setTextColor(Color.parseColor("#0F172A"))
            hint = "修改中文译文"
            setHintTextColor(Color.parseColor("#94A3B8"))
        }
        card.addView(transInput)

        val glossRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val srcInput = EditText(this).apply {
            hint = "外语原词"
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dstInput = EditText(this).apply {
            hint = "固定译名"
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        glossRow.addView(srcInput)
        glossRow.addView(dstInput)
        card.addView(glossRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val btnCancel = TextView(this).apply {
            text = "取消"
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            setOnClickListener { closeFloatingEditDialog() }
        }
        val btnSave = TextView(this).apply {
            text = "保存修改"
            setTextColor(Color.WHITE)
            setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = dp(9f).toFloat()
            }
            setOnClickListener {
                val gs = srcInput.text.toString().trim()
                val gd = dstInput.text.toString().trim()
                var updatedTrans = transInput.text.toString().trim()
                if (gs.isNotEmpty() && gd.isNotEmpty()) {
                    AppStateBus.putGlossaryTerm(this@FloatingTranslatorService, gs, gd)
                    MobileTranslator.clearCache()
                    updatedTrans = updatedTrans.replace(gs, gd)
                }
                AppStateBus.editCurrentSubtitle(AppStateBus.currentOriginal.value, updatedTrans)
                closeFloatingEditDialog()
            }
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnSave)
        card.addView(btnRow)

        val eParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.88f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply {
            dimAmount = 0.45f
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        windowManager.addView(card, eParams)
        editCardView = card
    }

    private fun closeFloatingEditDialog() {
        editCardView?.let { runCatching { windowManager.removeView(it) } }
        editCardView = null
    }

    override fun onDestroy() {
        audioEngine.stopAll()
        removeRegionPicker()
        closeFloatingEditDialog()
        removeEdgeUnlockBadge()
        rootContainer?.let { runCatching { windowManager.removeView(it) } }
        releaseProjectionResources()
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        AppStateBus.setOverlayRunning(false)
        AppStateBus.setLiveAudioActive(false)
        serviceScope.cancel()
        super.onDestroy()
    }
}
