package com.emerge.app.monitoring

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.emerge.app.EmergeApplication
import com.emerge.app.MainActivity
import com.emerge.app.analysis.CognitiveAnalyzer
import com.emerge.app.analysis.EventSemantics
import com.emerge.app.data.BrowseEvent
import com.emerge.app.ui.StatisticsPeriod
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private data class OverlayAnalysisInput(
    val events: List<BrowseEvent>,
    val semantics: List<EventSemantics>,
    val generation: Long,
    val minute: Long
)

private sealed interface RefreshOutcome {
    data object Hide : RefreshOutcome
    data object PrivatePage : RefreshOutcome
    data class Active(
        val packageName: String,
        val windowId: Int,
        val bounds: Rect,
        val sensitiveInput: Boolean,
        val text: String
    ) : RefreshOutcome
}

private data class AppliedOverlayGeometry(
    val width: Int,
    val height: Int,
    val x: Int,
    val y: Int,
    val carrierWidth: Int,
    val carrierHeight: Int,
    val carrierTop: Int,
    val panelTop: Int,
    val panelHeight: Int,
    val dockSide: OverlayDockSide,
    val tucked: Boolean
)

/** Mounted only in an explicitly selected, unlocked foreground application. */
class MonitorAccessibilityBridge(private val service: AccessibilityService, private val app: EmergeApplication) {
    private companion object {
        const val IDLE_TUCK_DELAY_MS = 4500L
        const val PREF_DOCK_SIDE = "dock_side"
        const val PREF_ANCHOR_RATIO = "anchor_y_ratio"
    }

    private val monitor get() = app.monitor
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager = service.getSystemService(WindowManager::class.java)
    private val overlayPrefs by lazy { service.getSharedPreferences("monitor_overlay", Context.MODE_PRIVATE) }
    private var rootView: FrameLayout? = null
    private var bubble: FrameLayout? = null
    private var bubbleValue: TextView? = null
    private var bubbleDrawable: MonitorCocoonDrawable? = null
    private var scanAnimator: ValueAnimator? = null
    private var shareAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null
    private var idleTuckJob: Job? = null
    private var dockSide: OverlayDockSide = OverlayDockSide.RIGHT
    private var isTucked = false
    private var bubbleAnchorY = dp(260)
    private var overlayPresentation = MonitorOverlayPresentation()
    private var panelFinding: MonitorFinding? = null
    private var dragging = false
    private val appLabels = mutableMapOf<String, String>()
    private var panel: ScrollView? = null
    private var panelAutomatic = false
    private var detail: TextView? = null
    private var expandDetail: Button? = null
    private var detailExpanded = false
    private var displayedFindingId: String? = null
    private var concentrationCard: LinearLayout? = null
    private var concentrationTrack: LinearLayout? = null
    private var concentrationFill: View? = null
    private var concentrationSpacer: View? = null
    private var secondaryActionRow: LinearLayout? = null
    private val detailValues = mutableMapOf<String, TextView>()
    private val detailRows = mutableListOf<LinearLayout>()
    private val actions = mutableListOf<Button>()
    private var closePanel: Job? = null
    private var revision = 0L
    private val screenScope = MonitorScreenScope()
    private val sampling = FrameSamplingPolicy()
    private val screenTextRecognizer = ScreenTextRecognizer()
    private var lastMaterial: Pair<String, BrowseEvent>? = null
    private var sensitiveInputVisible = false
    private var lastContentRefresh = -400L
    private var shotPending = false
    private val localThumbnails = LocalThumbnailCapture(service, app, scope) { shotPending }
    val captureRevision: Long get() = localThumbnails.revision
    fun observed(event: BrowseEvent, hint: com.emerge.app.capture.WorkHint, window: Int, revision: Long) =
        localThumbnails.observed(event, hint, window, revision)
    fun invalidateCapture() = localThumbnails.invalidate()
    fun blockPrivatePage() { sensitiveInputVisible = true; clearScreen(); hide() }
    private var windowId = -1
    private var bounds = Rect()
    private val refreshMutex = Mutex()
    private val refreshInFlight = AtomicBoolean(false)
    private var lastLayout: AppliedOverlayGeometry? = null
    private val position = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT; x = 0; y = 260 }

    fun start() {
        monitor.bindManual { scope.launch { refresh(); if (monitor.config.value.visual) screenshot(true) else monitor.submitCurrentText() } }
        observeOverlayPresentation()
        scope.launch {
            combine(monitor.state, monitor.config, app.captureSettings.enabled, app.captureSettings.allowedPackages) { state, config, enabled, packages ->
                Triple(state, config, enabled && state.currentPackage in packages)
            }
                .collect { (state, config, enabled) ->
                    if (!enabled || !config.bubble || state.currentPackage.isBlank()) hide()
                    else {
                        show()
                        if (shotPending && Build.VERSION.SDK_INT < 34) rootView?.visibility = View.INVISIBLE
                        renderOverlay()
                        val finding = state.findings.firstOrNull { it.contextToken == state.contextToken && state.contextToken.isNotBlank() }
                        if (finding != null && monitor.consumeAlert(finding)) expand(finding, automatic = true)
                    }
                }
        }
        scope.launch {
            while (isActive) {
                refresh()
                val config = monitor.config.value
                if (config.visual && app.audioCoordinator.settings.config.value.enabled) screenshot(false)
                delay(2000)
            }
        }
    }

    /** Read-only UI projection; sampling, saved records, and monitoring decisions are untouched. */
    private fun observeOverlayPresentation() {
        scope.launch {
            val selectedApp = combine(monitor.state.map { it.currentPackage }.distinctUntilChanged(),
                app.captureSettings.allowedPackages) { packageName, packages -> packageName.isNotBlank() && packageName in packages
            }.distinctUntilChanged()
            val active = combine(app.captureSettings.enabled, monitor.config.map { it.bubble }.distinctUntilChanged(), selectedApp) {
                enabled, bubbleEnabled, selected -> enabled && bubbleEnabled && selected
            }.distinctUntilChanged()
            val minute = flow {
                while (currentCoroutineContext().isActive) {
                    emit(System.currentTimeMillis() / 60_000L)
                    delay(60_000L - System.currentTimeMillis() % 60_000L)
                }
            }
            combine(app.observedEvents, app.observedSemantics, active, minute) { events, semantics, enabled, at ->
                if (enabled) OverlayAnalysisInput(events, semantics, app.repository.captureGeneration, at) else null
            }.distinctUntilChanged { previous, current ->
                when {
                    previous === current -> true
                    previous == null || current == null -> false
                    else -> previous.minute == current.minute && previous.generation == current.generation &&
                        previous.semantics == current.semantics && sameOverlayDisplayEvents(previous.events, current.events)
                }
            }.collectLatest { input ->
                overlayPresentation = MonitorOverlayPresentation()
                renderOverlay()
                if (input == null || input.events.isEmpty()) return@collectLatest
                delay(500)
                try {
                    val presentation = withContext(Dispatchers.Default) {
                        val report = CognitiveAnalyzer().analyze(input.events, StatisticsPeriod.WEEK,
                            System.currentTimeMillis(), checkCancellation = { coroutineContext.ensureActive() }, semantics = input.semantics)
                        coroutineContext.ensureActive()
                        monitorOverlayPresentation(report, input.events)
                    }
                    if (input.generation == app.repository.captureGeneration && app.captureSettings.enabled.value && monitor.config.value.bubble) {
                        overlayPresentation = presentation
                        renderOverlay()
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    android.util.Log.w("EmergeOverlay", "Display analysis unavailable", error)
                }
            }
        }
    }
    fun onEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventPackage = event.packageName?.toString().orEmpty()
        if (eventPackage == service.packageName ||
            eventPackage == "com.android.systemui" ||
            eventPackage == "com.vivo.upslide" ||
            eventPackage.startsWith("com.android.inputmethod") ||
            eventPackage.contains("keyboard", ignoreCase = true)
        ) return
        localThumbnails.invalidate()
        if (event.eventType in setOf(AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
            revision++
            // Revoke screen binding immediately; do not wait for the next periodic sample.
            monitor.revokeScreen()
            sampling.observeContext("", SystemClock.elapsedRealtime())
            if (panelAutomatic) collapsePanel()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventPackage.isNotBlank() &&
            eventPackage !in app.captureSettings.allowedPackages.value
        ) {
            if (!dragging) {
                clearScreen()
                hide()
            } else {
                requestRefresh()
            }
            return
        }
        // Payment dialogs can replace content without changing the window id.
        val now = SystemClock.elapsedRealtime()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && now - lastContentRefresh >= 400) {
            lastContentRefresh = now
            requestRefresh()
        }
    }
    private fun samplingScope(): String = monitor.state.value.contextToken.let {
        if (it.isBlank()) "" else "$it:${monitor.samplingRevision}"
    }
    private fun clearScreen() {
        localThumbnails.invalidate()
        monitor.clearScreen()
        sampling.observeContext("", SystemClock.elapsedRealtime())
        lastMaterial = null
    }
    private fun requestRefresh() {
        if (dragging || !refreshInFlight.compareAndSet(false, true)) return
        scope.launch {
            try {
                refresh()
            } finally {
                refreshInFlight.set(false)
            }
        }
    }
    @Suppress("DEPRECATION")
    private suspend fun refresh(force: Boolean = false) {
        refreshMutex.withLock {
            if (!force && dragging) return
            val outcome = withContext(Dispatchers.Default) {
                val power = service.getSystemService(android.os.PowerManager::class.java)
                val lock = service.getSystemService(android.app.KeyguardManager::class.java)
                if (!app.captureSettings.enabled.value || !power.isInteractive || lock.isKeyguardLocked) {
                    return@withContext RefreshOutcome.Hide
                }
                val root = service.rootInActiveWindow ?: return@withContext RefreshOutcome.Hide
                try {
                    val name = root.packageName?.toString().orEmpty()
                    if (name == service.packageName || name !in app.captureSettings.allowedPackages.value ||
                        name.startsWith("com.android.inputmethod") || name.contains("keyboard", true) || name == "com.android.systemui") {
                        return@withContext RefreshOutcome.Hide
                    }
                    val activeWindowId = root.windowId
                    val rootBounds = Rect()
                    root.getBoundsInScreen(rootBounds)
                    val privacy = com.emerge.app.capture.PagePrivacyGuard.inspect(root, rootBounds)
                    if (privacy.blockText) return@withContext RefreshOutcome.PrivatePage
                    val (texts, sensitive) = visibleText(root, rootBounds)
                    val (structureText, text) = texts
                    if (com.emerge.app.capture.WorkIdentityExtractor.isRecommendationList(name, structureText)) {
                        return@withContext RefreshOutcome.Hide
                    }
                    RefreshOutcome.Active(name, activeWindowId, rootBounds, sensitive, text)
                } finally {
                    root.recycle()
                }
            }
            if (!force && dragging) return
            when (outcome) {
                RefreshOutcome.Hide -> { clearScreen(); hide() }
                RefreshOutcome.PrivatePage -> blockPrivatePage()
                is RefreshOutcome.Active -> {
                    windowId = outcome.windowId
                    bounds.set(outcome.bounds)
                    sensitiveInputVisible = outcome.sensitiveInput
                    val token = screenScope.token(outcome.packageName, outcome.windowId, revision, outcome.text)
                    monitor.setScreen(outcome.packageName, outcome.text, token)
                    sampling.observeContext(samplingScope(), SystemClock.elapsedRealtime())
                }
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun visibleText(root: AccessibilityNodeInfo, screenBounds: Rect): Pair<Pair<String, String>, Boolean> {
        val lines = linkedSetOf<String>(); var count = 0; var characters = 0
        val content = linkedSetOf<String>()
        var sensitive = false
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (++count > 1500 || depth > 40) { sensitive = true; return }
            val rectangle = Rect(); node.getBoundsInScreen(rectangle)
            if (node.isPassword || node.isEditable) {
                if (node.isVisibleToUser && Rect.intersects(rectangle, screenBounds)) sensitive = true
                return
            }
            if (node.isVisibleToUser && Rect.intersects(rectangle, screenBounds)) {
                if (characters < 6000) {
                    com.emerge.app.capture.PlatformTextCleaner.nodeText(node.text?.toString()?.take(2000).orEmpty(),
                        node.contentDescription?.toString()?.take(2000).orEmpty(), node.viewIdResourceName.orEmpty())
                        .lines().filter(String::isNotBlank).forEach(content::add)
                }
                listOf(node.text, node.contentDescription).forEach { value ->
                    val line = value?.toString()?.trim()?.take(2000)
                    if (characters < 6000 && !line.isNullOrBlank() && lines.add(line)) characters += line.length
                }
            }
            for (i in 0 until node.childCount) {
                if (count >= 1500) { sensitive = true; break }
                node.getChild(i)?.let { child -> try { visit(child, depth + 1) } finally { child.recycle() } }
            }
        }
        visit(root, 0)
        return (lines.joinToString("\n").take(6000) to content.joinToString("\n").take(6000)) to sensitive
    }

    @Suppress("DEPRECATION")
    private fun screenshot(manual: Boolean) {
        val state = monitor.state.value
        if (state.currentPackage.isBlank() || !app.captureSettings.enabled.value || !monitor.config.value.visual || shotPending || localThumbnails.pending) return
        if (sensitiveInputVisible) { monitor.notice("输入区域可见，已跳过画面采样"); return }
        if (!monitor.canSampleFrame(manual)) {
            if (manual) monitor.notice("待处理内容已满，本次未核查")
            return
        }
        if (!sampling.shouldCapture(SystemClock.elapsedRealtime(), monitor.config.value.frameIntervalSeconds, manual, false)) return
        if (Build.VERSION.SDK_INT < 30) { monitor.notice("Android 10 当前仅支持文字与播放音频；关键画面需要 Android 11+"); return }
        screenshotSupported(manual)
    }

    @androidx.annotation.RequiresApi(30)
    private fun screenshotSupported(manual: Boolean) {
        val state = monitor.state.value
        if (!app.audioCoordinator.settings.config.value.enabled) { monitor.notice("请先配置并启用支持视觉模型的云端网关"); return }
        val permission = app.captureSettings.permissionToken(state.currentPackage) ?: return
        val capturedWindow = windowId
        val capturedBounds = Rect(bounds)
        val token = state.contextToken
        val sampleScope = samplingScope()
        val capturedWork = localThumbnails.currentEvent(state.currentPackage, capturedWindow)
        val captureRevision = localThumbnails.revision
        val generation = app.repository.captureGeneration
        val at = System.currentTimeMillis()
        // On Android 11–13 the API captures a display: avoid input methods and another focused window.
        if (Build.VERSION.SDK_INT < 34 && service.windows.any {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                    (it.isFocused && it.id != capturedWindow)
            }) { monitor.notice("当前有输入法或其他窗口遮挡，已跳过画面采样"); return }
        shotPending = true; sampling.started(SystemClock.elapsedRealtime())
        if (Build.VERSION.SDK_INT < 34) rootView?.visibility = View.INVISIBLE
        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onFailure(errorCode: Int) {
                shotPending = false; rootView?.visibility = View.VISIBLE
                monitor.notice("此画面暂不可采集（系统代码 $errorCode），未进行视觉核查")
            }
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val hardware = result.hardwareBuffer
                // Enter try/finally even when the service was stopped before this callback arrived.
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        ensureActive()
                        refresh(force = true)
                        if (sensitiveInputVisible || samplingScope() != sampleScope || windowId != capturedWindow ||
                            !app.captureSettings.isPermissionCurrent(state.currentPackage, permission)) return@launch
                        val parent = capturedWork?.takeIf { localThumbnails.revision == captureRevision }
                            ?.takeIf { app.repository.findEvent(it.id)?.workKey == it.workKey }
                        val previous = if (manual) null else sampling.previousFingerprint(SystemClock.elapsedRealtime())
                        val prepared = withContext(Dispatchers.Default) {
                            val wrapped = Bitmap.wrapHardwareBuffer(hardware, result.colorSpace)
                            try {
                                val bitmap = wrapped?.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext null
                                try {
                                    val region = if (Build.VERSION.SDK_INT >= 34) null else capturedBounds
                                    val encoded = MonitorFrameEncoder.encode(bitmap, region, previous)
                                    val recognized = if (encoded.image == null) "" else try {
                                        screenTextRecognizer.recognize(bitmap, region)
                                    } catch (error: Exception) {
                                        currentCoroutineContext().ensureActive()
                                        android.util.Log.w("EmergeCapture", "Screen OCR failed", error)
                                        ""
                                    }
                                    encoded to recognized
                                }
                                finally { bitmap.recycle() }
                            } finally { wrapped?.recycle() }
                        }
                        refresh(force = true)
                        if (prepared == null || sensitiveInputVisible || samplingScope() != sampleScope || localThumbnails.revision != captureRevision || windowId != capturedWindow ||
                            !app.captureSettings.isPermissionCurrent(state.currentPackage, permission)) return@launch
                        val (encoded, recognized) = prepared
                        sampling.sampled(sampleScope, encoded.image == null)
                        val image = encoded.image ?: return@launch
                        val rawExtra = ScreenTextMaterial.additionalText(recognized, state.screenText)
                        val extra = if (rawExtra.isBlank()) "" else app.cleanCaptureText(rawExtra, state.currentPackage, generation) {
                            app.captureSettings.isPermissionCurrent(state.currentPackage, permission)
                        }
                        val material = if (extra.isBlank()) null else {
                            val retained = lastMaterial?.takeIf { it.first == sampleScope && it.second.visibleText == extra &&
                                at - it.second.timestamp in 0 until 300_000L }?.second
                            if (retained != null && app.repository.findEvent(retained.id) == retained) retained else {
                                val event = ScreenTextMaterial.event(state.currentPackage, extra, at, parent)
                                app.repository.saveCapture(event, false, generation) {
                                    app.captureSettings.isPermissionCurrent(state.currentPackage, permission)
                                }?.let { event.copy(id = it).also { saved -> lastMaterial = sampleScope to saved } }
                            }
                        }
                        if (app.repository.captureGeneration != generation || samplingScope() != sampleScope ||
                            !app.captureSettings.isPermissionCurrent(state.currentPackage, permission)) return@launch
                        val accepted = monitor.submitFrame(state.currentPackage, state.screenText, image, token, at, manual, material, boundParent = parent) { success ->
                            scope.launch { sampling.completed(sampleScope, encoded.fingerprint, success, SystemClock.elapsedRealtime()) }
                        }
                        if (!accepted) sampling.completed(sampleScope, encoded.fingerprint, false, SystemClock.elapsedRealtime())
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        monitor.notice("画面采样未完成：${e.message?.take(80).orEmpty()}")
                    } finally { hardware.close(); shotPending = false; rootView?.visibility = View.VISIBLE }
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) service.takeScreenshotOfWindow(capturedWindow, service.mainExecutor, callback)
            else service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
        } catch (_: Exception) {
            shotPending = false; rootView?.visibility = View.VISIBLE; monitor.notice("系统拒绝画面采集，请检查辅助功能授权")
        }
    }
    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).roundToInt()

    private fun activeCarrierSize(): Pair<Int, Int> {
        val paint = bubbleValue?.paint ?: return dp(56) to dp(76)
        val width = maxOf(dp(56), ceil(paint.measureText("100%")).toInt() + dp(24))
        val textHeight = ceil(paint.fontMetrics.bottom - paint.fontMetrics.top).toInt()
        val height = maxOf(dp(76), textHeight + dp(52), (width * 1.32f).roundToInt())
        return width to height
    }

    private fun tuckedCarrierSize(): Pair<Int, Int> = dp(24) to dp(64)

    private fun loadOverlayPosition() {
        dockSide = when (overlayPrefs.getString(PREF_DOCK_SIDE, null)) {
            OverlayDockSide.LEFT.name -> OverlayDockSide.LEFT
            else -> OverlayDockSide.RIGHT
        }
    }

    private fun loadAnchorY(availableHeight: Int, carrierHeight: Int): Int {
        val savedRatio = overlayPrefs.getFloat(PREF_ANCHOR_RATIO, -1f)
        return monitorOverlayAnchorYFromRatio(savedRatio, availableHeight, carrierHeight, bubbleAnchorY)
    }

    private fun saveOverlayPosition(side: OverlayDockSide, ratio: Float) {
        overlayPrefs.edit()
            .putString(PREF_DOCK_SIDE, side.name)
            .putFloat(PREF_ANCHOR_RATIO, ratio.coerceIn(0f, 1f))
            .apply()
    }

    private fun overlaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1) to
                (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        }
        val metrics = service.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun overlayEdgeMargin(side: OverlayDockSide = dockSide): Int {
        val gestureInset = if (Build.VERSION.SDK_INT >= 30) {
            val insets = manager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemGestures()
            )
            if (side == OverlayDockSide.LEFT) insets.left else insets.right
        } else 0
        return maxOf(dp(26), gestureInset.coerceAtMost(dp(32)))
    }

    private fun cancelSnapAnimation() {
        snapAnimator?.cancel()
        snapAnimator = null
    }

    private fun cancelIdleTuck() {
        idleTuckJob?.cancel()
        idleTuckJob = null
    }

    private fun scheduleIdleTuck() {
        cancelIdleTuck()
        if (rootView == null || dragging || isTucked || panel?.visibility == View.VISIBLE || monitor.state.value.busy) {
            return
        }
        idleTuckJob = scope.launch {
            delay(IDLE_TUCK_DELAY_MS)
            idleTuckJob = null
            if (rootView != null && !dragging && !isTucked && panel?.visibility != View.VISIBLE && !monitor.state.value.busy) {
                setTucked(true, animate = true)
            }
        }
    }

    private fun setTucked(tucked: Boolean, animate: Boolean) {
        val view = rootView ?: return
        if (tucked && (panel?.visibility == View.VISIBLE || dragging)) return
        cancelSnapAnimation()
        if (tucked == isTucked) {
            layoutOverlay(force = true)
            return
        }
        val (screenWidth, screenHeight) = overlaySize()
        val availableWidth = (screenWidth - dp(8)).coerceAtLeast(1)
        val availableHeight = (screenHeight - dp(16)).coerceAtLeast(1)
        val (activeW, activeH) = activeCarrierSize()
        val clampedActiveW = activeW.coerceIn(1, availableWidth)
        val clampedActiveH = activeH.coerceIn(1, availableHeight)

        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            isTucked = tucked
            bubbleDrawable?.tuckProgress = if (tucked) 1f else 0f
            bubbleValue?.alpha = if (tucked) 0f else 1f
            layoutOverlay(force = true)
            return
        }

        val edgeX = if (dockSide == OverlayDockSide.LEFT) 0 else (screenWidth - clampedActiveW).coerceAtLeast(0)
        val activeX = monitorOverlayDockedX(screenWidth, clampedActiveW, overlayEdgeMargin(dockSide), dockSide, tucked = false)
        val startTuck = bubbleDrawable?.tuckProgress ?: if (isTucked) 1f else 0f

        if (!tucked) {
            // Wake: expand window frame at the flush edge first so the ear never jumps, then glide out.
            isTucked = false
            val anchor = bubbleAnchorY.coerceIn(0, (availableHeight - clampedActiveH).coerceAtLeast(0))
            bubbleAnchorY = anchor
            bubble?.let { b ->
                b.layoutParams = FrameLayout.LayoutParams(
                    clampedActiveW,
                    clampedActiveH,
                    if (dockSide == OverlayDockSide.LEFT) Gravity.LEFT else Gravity.RIGHT
                )
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(clampedActiveW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(clampedActiveH, View.MeasureSpec.EXACTLY)
            )
            position.width = clampedActiveW
            position.height = clampedActiveH
            position.x = edgeX
            position.y = anchor
            lastLayout = null
            bubbleDrawable?.tuckProgress = startTuck
            bubbleValue?.alpha = 1f - startTuck
            runCatching { manager.updateViewLayout(view, position) }
        } else {
            isTucked = true
        }

        val fromX = if (tucked) position.x else edgeX
        val toX = if (tucked) edgeX else activeX
        val fromTuck = startTuck
        val toTuck = if (tucked) 1f else 0f

        var cancelled = false
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (tucked) 260L else 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                if (rootView !== view) {
                    anim.cancel()
                    return@addUpdateListener
                }
                val f = anim.animatedValue as Float
                val currentTuck = fromTuck + (toTuck - fromTuck) * f
                bubbleDrawable?.tuckProgress = currentTuck
                bubbleValue?.alpha = (1f - currentTuck * 1.25f).coerceIn(0f, 1f)
                val nextX = (fromX + (toX - fromX) * f).roundToInt()
                if (nextX != position.x) {
                    position.x = nextX
                    lastLayout = null
                    runCatching { manager.updateViewLayout(view, position) }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    snapAnimator = null
                    if (!cancelled && rootView === view && !dragging) {
                        layoutOverlay(force = true)
                    }
                }
            })
            start()
        }
    }

    private fun layoutOverlay(force: Boolean = false) {
        val view = rootView ?: return
        if (dragging && !force) return
        val (screenWidth, screenHeight) = overlaySize()
        val availableWidth = (screenWidth - dp(8)).coerceAtLeast(1)
        val availableHeight = (screenHeight - dp(16)).coerceAtLeast(1)
        val expanded = panel?.visibility == View.VISIBLE
        if (expanded) isTucked = false
        val effectiveTucked = isTucked && !expanded
        val (rawCarrierW, rawCarrierH) = if (effectiveTucked) tuckedCarrierSize() else activeCarrierSize()
        val carrierWidth = rawCarrierW.coerceAtMost(availableWidth)
        val carrierHeight = rawCarrierH.coerceAtMost(availableHeight)
        val width = dp((296 * service.resources.configuration.fontScale.coerceIn(1f, 1.4f)).roundToInt())
            .coerceIn(carrierWidth, availableWidth)
        val stacked = service.resources.configuration.fontScale > 1.3f || width < dp(296)
        detailRows.forEach { row ->
            val orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (row.orientation != orientation) {
                row.orientation = orientation
                row.getChildAt(0).layoutParams = LinearLayout.LayoutParams(
                    if (stacked) LinearLayout.LayoutParams.MATCH_PARENT else dp(84), LinearLayout.LayoutParams.WRAP_CONTENT)
                row.getChildAt(1).layoutParams = LinearLayout.LayoutParams(
                    if (stacked) LinearLayout.LayoutParams.MATCH_PARENT else 0, LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (stacked) 0f else 1f).apply {
                    if (stacked) topMargin = dp(4) else marginStart = dp(10)
                }
            }
        }
        secondaryActionRow?.let { row ->
            val targetOrientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (row.orientation != targetOrientation && row.childCount >= 2) {
                row.orientation = targetOrientation
                row.getChildAt(0).layoutParams = LinearLayout.LayoutParams(
                    if (stacked) LinearLayout.LayoutParams.MATCH_PARENT else 0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (stacked) 0f else 1f
                )
                row.getChildAt(1).layoutParams = LinearLayout.LayoutParams(
                    if (stacked) LinearLayout.LayoutParams.MATCH_PARENT else 0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    if (stacked) 0f else 1f
                ).apply {
                    if (stacked) topMargin = dp(8) else marginStart = dp(8)
                }
            }
        }
        if (expanded) panel?.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((availableHeight - carrierHeight - dp(8)).coerceAtLeast(0), View.MeasureSpec.AT_MOST))
        val layout = monitorOverlayLayout(
            viewportWidth = availableWidth,
            viewportHeight = availableHeight,
            carrierWidth = carrierWidth,
            carrierHeight = carrierHeight,
            panelWidth = width,
            anchorY = bubbleAnchorY,
            panelContentHeight = if (expanded) panel?.measuredHeight ?: 0 else 0,
            gap = dp(8),
            expanded = expanded
        )
        val maxX = (screenWidth - layout.width).coerceAtLeast(0)
        val targetX = if (dragging) position.x.coerceIn(0, maxX)
            else monitorOverlayDockedX(screenWidth, layout.width, overlayEdgeMargin(dockSide), dockSide, effectiveTucked)
        val next = AppliedOverlayGeometry(
            width = layout.width,
            height = layout.height,
            x = targetX,
            y = layout.top,
            carrierWidth = layout.carrierWidth,
            carrierHeight = layout.carrierHeight,
            carrierTop = layout.carrierTop,
            panelTop = layout.panelTop,
            panelHeight = layout.panelHeight,
            dockSide = dockSide,
            tucked = effectiveTucked
        )
        bubbleDrawable?.dockSide = dockSide
        bubbleDrawable?.tuckProgress = if (effectiveTucked) 1f else 0f
        bubbleValue?.alpha = if (effectiveTucked) 0f else 1f
        if (!force && next == lastLayout) return
        bubbleAnchorY = layout.top + layout.carrierTop
        val carrierGravity = if (dockSide == OverlayDockSide.LEFT) Gravity.LEFT else Gravity.RIGHT
        bubble?.let { b ->
            val lp = (b.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(layout.carrierWidth, layout.carrierHeight, carrierGravity)
            if (lp.width != layout.carrierWidth || lp.height != layout.carrierHeight ||
                lp.gravity != carrierGravity || lp.topMargin != layout.carrierTop) {
                lp.width = layout.carrierWidth
                lp.height = layout.carrierHeight
                lp.gravity = carrierGravity
                lp.topMargin = layout.carrierTop
                b.layoutParams = lp
            }
        }
        panel?.let { p ->
            val lp = (p.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(layout.width, layout.panelHeight)
            if (lp.width != layout.width || lp.height != layout.panelHeight || lp.topMargin != layout.panelTop) {
                lp.width = layout.width
                lp.height = layout.panelHeight
                lp.topMargin = layout.panelTop
                p.layoutParams = lp
            }
        }
        view.measure(View.MeasureSpec.makeMeasureSpec(layout.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(layout.height, View.MeasureSpec.EXACTLY))
        position.width = layout.width
        position.height = layout.height
        position.x = targetX
        position.y = layout.top
        lastLayout = next
        if (layout.width > 0 && layout.height > 0) {
            view.systemGestureExclusionRects = listOf(Rect(0, 0, layout.width, layout.height))
        }
        runCatching { manager.updateViewLayout(view, position) }
    }

    private fun collapsePanel(scheduleIdle: Boolean = true) {
        closePanel?.cancel()
        detailExpanded = false
        panel?.apply {
            animate().cancel()
            alpha = 1f; scaleX = 1f; scaleY = 1f; translationY = 0f; visibility = View.GONE
        }
        bubble?.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        bubbleDrawable?.let { it.update(it.share, it.accentColor, it.busy, false, dockSide) }
        layoutOverlay()
        if (scheduleIdle) scheduleIdleTuck()
    }

    private fun show() {
        if (rootView != null) return
        loadOverlayPosition()
        isTucked = false
        val textColor = Color.rgb(9, 9, 11)
        val mutedColor = Color.rgb(113, 113, 122)
        val borderColor = Color.rgb(228, 228, 231)
        val panelBorderColor = Color.rgb(220, 223, 230)
        val secondaryColor = Color.rgb(244, 244, 245)
        val surfaceMutedColor = Color.rgb(250, 250, 250)
        val hairlineColor = Color.rgb(235, 236, 239)
        val dangerTextColor = Color.rgb(185, 28, 28)
        val dangerBgColor = Color.rgb(254, 242, 242)
        val dangerBorderColor = Color.rgb(254, 202, 202)
        val view = FrameLayout(service).apply {
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
            }
        }
        val cocoonDrawable = MonitorCocoonDrawable(service.resources.displayMetrics.density).apply {
            dockSide = this@MonitorAccessibilityBridge.dockSide
        }
        bubbleDrawable = cocoonDrawable
        val rippleMask = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(Color.WHITE)
        }
        val ball = FrameLayout(service).apply {
            clipToOutline = true
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x1409090B),
                cocoonDrawable,
                rippleMask)
            isClickable = true
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                    info.addAction(if (panel?.visibility == View.VISIBLE && !panelAutomatic)
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                    else AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND)
                }

                override fun performAccessibilityAction(host: View, action: Int, arguments: Bundle?): Boolean {
                    if (action == AccessibilityNodeInfo.ACTION_EXPAND || action == AccessibilityNodeInfo.ACTION_COLLAPSE) {
                        if (isTucked) {
                            cancelIdleTuck()
                            cancelSnapAnimation()
                            isTucked = false
                            cocoonDrawable.tuckProgress = 0f
                            bubbleValue?.alpha = 1f
                        }
                        return host.performClick()
                    }
                    return super.performAccessibilityAction(host, action, arguments)
                }
            }
        }
        val value = TextView(service).apply {
            textSize = 13f; gravity = Gravity.CENTER
            typeface = Typeface.create("monospace", Typeface.BOLD)
            letterSpacing = -0.04f
            includeFontPadding = false
            fontFeatureSettings = "tnum"
            setPadding(0, dp(10), 0, 0)
            setSingleLine(true)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        ball.addView(value, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val initialGravity = if (dockSide == OverlayDockSide.LEFT) Gravity.LEFT else Gravity.RIGHT
        view.addView(ball, FrameLayout.LayoutParams(dp(56), dp(76), initialGravity))
        val box = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(15), dp(15), dp(15), dp(15))
        }
        val scroll = ScrollView(service).apply {
            visibility = View.GONE
            isFillViewport = false
            clipToOutline = true
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat(); setColor(Color.WHITE); setStroke(dp(1), panelBorderColor)
            }
            addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val stackedFields = service.resources.configuration.fontScale > 1.3f
        fun createFieldRow(container: LinearLayout, title: String, prominent: Boolean = false, verticalPadDp: Int = 5) {
            val row = LinearLayout(service).apply {
                orientation = if (stackedFields) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (prominent) Gravity.CENTER_VERTICAL else Gravity.TOP
                setPadding(0, dp(verticalPadDp), 0, dp(verticalPadDp))
                isScreenReaderFocusable = true
            }
            val caption = TextView(service).apply {
                text = title; textSize = 12f; setTextColor(mutedColor)
                setLineSpacing(dp(2).toFloat(), 1f)
            }
            row.addView(caption, LinearLayout.LayoutParams(
                if (stackedFields) LinearLayout.LayoutParams.MATCH_PARENT else dp(84), LinearLayout.LayoutParams.WRAP_CONTENT))
            val valueView = TextView(service).apply {
                textSize = if (prominent) 22f else 13.5f
                setTextColor(textColor)
                typeface = Typeface.create(if (prominent) "monospace" else "sans-serif-medium",
                    if (prominent) Typeface.BOLD else Typeface.NORMAL)
                fontFeatureSettings = "tnum"
                setLineSpacing(dp(3).toFloat(), 1f)
            }
            row.addView(valueView, LinearLayout.LayoutParams(
                if (stackedFields) LinearLayout.LayoutParams.MATCH_PARENT else 0, LinearLayout.LayoutParams.WRAP_CONTENT,
                if (stackedFields) 0f else 1f).apply {
                if (stackedFields) topMargin = dp(4) else marginStart = dp(10)
            })
            detailValues[title] = valueView
            detailRows += row
            container.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val heroCard = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(secondaryColor); setStroke(dp(1), borderColor)
            }
        }
        createFieldRow(heroCard, "观点集中度 · 近7天", prominent = true, verticalPadDp = 0)
        val track = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            clipToOutline = true
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat(); setColor(hairlineColor)
            }
        }
        val fill = View(service).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat(); setColor(mutedColor)
            }
        }
        val spacer = View(service)
        track.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0f))
        track.addView(spacer, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        heroCard.addView(track, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply {
            topMargin = dp(8)
        })
        concentrationCard = heroCard
        concentrationTrack = track
        concentrationFill = fill
        concentrationSpacer = spacer
        box.addView(heroCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val metricsCard = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(surfaceMutedColor); setStroke(dp(1), hairlineColor)
            }
        }
        fun addMetricDivider() {
            metricsCard.addView(View(service).apply { setBackgroundColor(hairlineColor) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, dp(1) / 2)).apply {
                    topMargin = dp(2); bottomMargin = dp(2)
                })
        }
        createFieldRow(metricsCard, "当前应用", verticalPadDp = 5)
        addMetricDivider()
        createFieldRow(metricsCard, "当前话题", verticalPadDp = 5)
        addMetricDivider()
        createFieldRow(metricsCard, "重复依据", verticalPadDp = 5)
        addMetricDivider()
        createFieldRow(metricsCard, "内容情绪", verticalPadDp = 5)
        box.addView(metricsCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        val label = TextView(service).apply {
            visibility = View.GONE
            textSize = 13.5f; setTextColor(textColor); fontFeatureSettings = "tnum"
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setLineSpacing(dp(4).toFloat(), 1f)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(secondaryColor); setStroke(dp(1), borderColor)
            }
        }
        box.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        fun buildButton(
            title: String,
            bgColor: Int,
            fgColor: Int,
            strokeColor: Int? = null,
            rippleArgb: Int = 0x1409090B,
            minHeightDp: Int = 44,
            textSizeSp: Float = 13.5f,
            panelAction: Boolean = true,
            action: () -> Unit
        ): Button {
            val button = Button(service).apply {
                text = title; textSize = textSizeSp; minHeight = dp(minHeightDp); minWidth = 0; isAllCaps = false
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fgColor)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                backgroundTintList = null; stateListAnimator = null; elevation = 0f
                val fillDrawable = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat(); setColor(bgColor)
                    if (strokeColor != null) setStroke(dp(1), strokeColor)
                }
                val mask = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.WHITE) }
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(rippleArgb), fillDrawable, mask)
                setOnClickListener { action() }
            }
            if (panelAction) actions += button
            return button
        }
        val detailToggle = buildButton(
            title = "展开",
            bgColor = secondaryColor,
            fgColor = mutedColor,
            strokeColor = borderColor,
            minHeightDp = 40,
            textSizeSp = 12.5f,
            panelAction = false
        ) {
            detailExpanded = !detailExpanded
            if (detailExpanded) {
                closePanel?.cancel()
                panelAutomatic = false
                actions.forEach { it.visibility = View.VISIBLE }
                secondaryActionRow?.visibility = View.VISIBLE
            }
            renderOverlay()
        }.apply { visibility = View.GONE }
        box.addView(detailToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        val primaryBtn = buildButton(
            title = "核查当前内容",
            bgColor = textColor,
            fgColor = Color.WHITE,
            rippleArgb = 0x22FFFFFF,
            minHeightDp = 46,
            textSizeSp = 14f
        ) {
            monitor.checkCurrent()
        }
        box.addView(primaryBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val secRow = LinearLayout(service).apply {
            orientation = if (stackedFields) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        val historyBtn = buildButton(
            title = "查看核查记录 →",
            bgColor = secondaryColor,
            fgColor = textColor,
            strokeColor = borderColor,
            minHeightDp = 44,
            textSizeSp = 13f
        ) {
            service.startActivity(Intent(service, MainActivity::class.java).putExtra("monitor_discover", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)); collapsePanel()
        }
        val pauseBtn = buildButton(
            title = "暂停记录",
            bgColor = dangerBgColor,
            fgColor = dangerTextColor,
            strokeColor = dangerBorderColor,
            rippleArgb = 0x1ADC2626,
            minHeightDp = 44,
            textSizeSp = 13f
        ) {
            app.captureSettings.setEnabled(false); app.audioCoordinator.stopAll(); hide()
        }
        secRow.addView(historyBtn, LinearLayout.LayoutParams(
            if (stackedFields) LinearLayout.LayoutParams.MATCH_PARENT else 0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            if (stackedFields) 0f else 1f
        ))
        secRow.addView(pauseBtn, LinearLayout.LayoutParams(
            if (stackedFields) LinearLayout.LayoutParams.MATCH_PARENT else 0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            if (stackedFields) 0f else 1f
        ).apply {
            if (stackedFields) topMargin = dp(8) else marginStart = dp(8)
        })
        secondaryActionRow = secRow
        box.addView(secRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        view.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT))
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f; var dragMaxX = 0; var dragMaxY = 0
        var moved = false; var wasTuckedAtDown = false
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        ball.setOnClickListener {
            ball.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (scroll.visibility == View.VISIBLE && !panelAutomatic) collapsePanel()
            else expand(monitor.state.value.findings.firstOrNull {
                it.contextToken == monitor.state.value.contextToken && it.contextToken.isNotBlank()
            }, false)
        }
        ball.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelIdleTuck()
                    cancelSnapAnimation()
                    wasTuckedAtDown = isTucked
                    val (sw, sh) = overlaySize()
                    val availableHeight = (sh - dp(16)).coerceAtLeast(1)
                    dragMaxX = (sw - position.width).coerceAtLeast(0)
                    dragMaxY = (availableHeight - position.height).coerceAtLeast(0)
                    startX = position.x + ball.left; startY = bubbleAnchorY
                    touchX = event.rawX; touchY = event.rawY; moved = false
                    ball.drawableHotspotChanged(event.x, event.y); ball.isPressed = true
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        ball.animate().cancel()
                        ball.animate().scaleX(0.93f).scaleY(0.93f).setDuration(80L).start()
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX; val dy = event.rawY - touchY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        ball.isPressed = false
                        dragging = true
                        if (scroll.visibility == View.VISIBLE) {
                            collapsePanel(scheduleIdle = false)
                        }
                        val (sw, sh) = overlaySize()
                        val availableWidth = (sw - dp(8)).coerceAtLeast(1)
                        val availableHeight = (sh - dp(16)).coerceAtLeast(1)
                        val (rawW, rawH) = activeCarrierSize()
                        val activeW = rawW.coerceIn(1, availableWidth)
                        val activeH = rawH.coerceIn(1, availableHeight)
                        if (isTucked || scroll.visibility == View.VISIBLE || position.width != activeW || position.height != activeH) {
                            isTucked = false
                            cocoonDrawable.tuckProgress = 0f
                            value.alpha = 1f
                            val edgeX = if (dockSide == OverlayDockSide.LEFT) 0 else (sw - activeW).coerceAtLeast(0)
                            val anchor = bubbleAnchorY.coerceIn(0, (availableHeight - activeH).coerceAtLeast(0))
                            ball.layoutParams = FrameLayout.LayoutParams(
                                activeW,
                                activeH,
                                if (dockSide == OverlayDockSide.LEFT) Gravity.LEFT else Gravity.RIGHT
                            )
                            view.measure(
                                View.MeasureSpec.makeMeasureSpec(activeW, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(activeH, View.MeasureSpec.EXACTLY)
                            )
                            position.width = activeW
                            position.height = activeH
                            if (wasTuckedAtDown) {
                                position.x = edgeX
                            }
                            position.y = anchor
                            bubbleAnchorY = anchor
                            lastLayout = null
                            runCatching { manager.updateViewLayout(view, position) }
                        }
                        dragMaxX = (sw - activeW).coerceAtLeast(0)
                        dragMaxY = (availableHeight - activeH).coerceAtLeast(0)
                        startX = position.x
                        startY = position.y
                    }
                    if (moved) {
                        val (sw, _) = overlaySize()
                        val nx = (startX + dx.toInt()).coerceIn(0, dragMaxX)
                        val ny = (startY + dy.toInt()).coerceIn(0, dragMaxY)
                        cocoonDrawable.dockSide = monitorOverlaySnapSide(nx + position.width / 2, sw)
                        if (nx != position.x || ny != position.y) {
                            position.x = nx
                            position.y = ny
                            bubbleAnchorY = ny
                            lastLayout = null
                            runCatching { manager.updateViewLayout(view, position) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    ball.isPressed = false
                    val wasMoved = moved
                    dragging = false
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        ball.animate().cancel()
                        ball.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    }
                    if (!wasMoved) {
                        if (wasTuckedAtDown) {
                            ball.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            setTucked(false, animate = true)
                            scheduleIdleTuck()
                        } else {
                            ball.performClick()
                        }
                    } else {
                        val (sw, sh) = overlaySize()
                        val availableWidth = (sw - dp(8)).coerceAtLeast(1)
                        val availableHeight = (sh - dp(16)).coerceAtLeast(1)
                        val (rawW, rawH) = activeCarrierSize()
                        val activeW = rawW.coerceIn(1, availableWidth)
                        val activeH = rawH.coerceIn(1, availableHeight)
                        val newSide = monitorOverlaySnapSide(position.x + activeW / 2, sw)
                        dockSide = newSide
                        cocoonDrawable.dockSide = newSide
                        val clampedAnchor = bubbleAnchorY.coerceIn(0, (availableHeight - activeH).coerceAtLeast(0))
                        bubbleAnchorY = clampedAnchor
                        saveOverlayPosition(newSide, monitorOverlayAnchorRatio(clampedAnchor, availableHeight, activeH))
                        ball.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

                        val fromX = position.x
                        val toX = monitorOverlayDockedX(sw, activeW, overlayEdgeMargin(newSide), newSide, tucked = false)
                        if (fromX != toX && ValueAnimator.areAnimatorsEnabled()) {
                            var cancelled = false
                            snapAnimator = ValueAnimator.ofInt(fromX, toX).apply {
                                duration = 220L
                                interpolator = DecelerateInterpolator()
                                addUpdateListener { anim ->
                                    if (rootView !== view) {
                                        anim.cancel()
                                        return@addUpdateListener
                                    }
                                    position.x = anim.animatedValue as Int
                                    lastLayout = null
                                    runCatching { manager.updateViewLayout(view, position) }
                                }
                                addListener(object : AnimatorListenerAdapter() {
                                    override fun onAnimationCancel(animation: Animator) {
                                        cancelled = true
                                    }

                                    override fun onAnimationEnd(animation: Animator) {
                                        snapAnimator = null
                                        if (!cancelled && rootView === view && !dragging) {
                                            layoutOverlay(force = true)
                                            scheduleIdleTuck()
                                        }
                                    }
                                })
                                start()
                            }
                        } else {
                            layoutOverlay(force = true)
                            scheduleIdleTuck()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    ball.isPressed = false
                    val wasDragging = dragging
                    dragging = false
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        ball.animate().cancel()
                        ball.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    }
                    if (wasDragging) {
                        layoutOverlay(force = true)
                        scheduleIdleTuck()
                    } else if (!isTucked && scroll.visibility != View.VISIBLE) {
                        scheduleIdleTuck()
                    }
                    true
                }
                else -> false
            }
        }
        try {
            val (_, screenHeight) = overlaySize()
            val availableHeight = (screenHeight - dp(16)).coerceAtLeast(1)
            val (_, rawH) = activeCarrierSize()
            bubbleAnchorY = loadAnchorY(availableHeight, rawH.coerceAtMost(availableHeight))
            manager.addView(view, position); rootView = view; bubble = ball; bubbleValue = value; panel = scroll; detail = label
            expandDetail = detailToggle
            renderOverlay()
            layoutOverlay(force = true)
            scheduleIdleTuck()
        }
        catch (_: Exception) { monitor.notice("悬浮球无法显示，请检查辅助功能服务状态") }
    }

    @Suppress("DEPRECATION")
    private fun appLabel(packageName: String): String = appLabels.getOrPut(packageName) {
        runCatching { service.packageManager.getApplicationLabel(service.packageManager.getApplicationInfo(packageName, 0)).toString() }
            .getOrDefault(packageName)
    }

    private fun updateBubbleScanAnimation(busy: Boolean) {
        val drawable = bubbleDrawable ?: return
        if (busy && ValueAnimator.areAnimatorsEnabled()) {
            if (scanAnimator == null) {
                scanAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1400L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        drawable.scanPhase = anim.animatedValue as Float
                    }
                    start()
                }
            }
        } else {
            scanAnimator?.cancel()
            scanAnimator = null
            drawable.scanPhase = 0f
        }
    }

    private fun renderOverlay() {
        val share = overlayPresentation.concentration?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        val theme = concentrationThemeOrDefault(share)
        val value = share?.let { String.format(java.util.Locale.CHINA, "%.0f%%", it * 100) } ?: "—"
        val accent = theme?.colorArgb ?: Color.rgb(161, 161, 170)
        val valueColor = if (share != null) accent else Color.rgb(113, 113, 122)
        val state = monitor.state.value
        val isExpanded = panel?.visibility == View.VISIBLE
        if (state.busy && isTucked && !dragging) {
            setTucked(false, animate = true)
        } else if (!state.busy && !isTucked && !isExpanded && !dragging && idleTuckJob == null && snapAnimator == null) {
            scheduleIdleTuck()
        }
        bubbleValue?.text = if (value.endsWith("%")) {
            SpannableString(value).apply {
                setSpan(RelativeSizeSpan(0.72f), value.length - 1, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else value
        bubbleValue?.setTextColor(valueColor)
        val previousTarget = bubbleDrawable?.share
        val previousDisplay = bubbleDrawable?.displayShare
        bubbleDrawable?.update(share, accent, state.busy, isExpanded, dockSide)
        if (share == null) {
            shareAnimator?.cancel()
            shareAnimator = null
            bubbleDrawable?.displayShare = null
        } else if (previousTarget != share) {
            shareAnimator?.cancel()
            val start = previousDisplay ?: share
            if (rootView != null && start != share && ValueAnimator.areAnimatorsEnabled()) {
                shareAnimator = ValueAnimator.ofFloat(start, share).apply {
                    duration = 320L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { anim -> bubbleDrawable?.displayShare = anim.animatedValue as Float }
                    start()
                }
            } else {
                bubbleDrawable?.displayShare = share
            }
        }
        updateBubbleScanAnimation(state.busy)
        bubble?.contentDescription = "观点集中度，近7天，$value"
        actions.firstOrNull()?.apply {
            isEnabled = !state.busy
            alpha = if (state.busy) 0.58f else 1f
            text = if (state.busy) "核查中" else "核查当前内容"
        }
        if (panel?.visibility != View.VISIBLE) return
        val current = overlayPresentation.current(state.currentPackage, state.screenText)
        val currentFindings = state.findings.filter { it.contextToken.isNotBlank() && it.contextToken == state.contextToken }
        val finding = currentFindings.firstOrNull { it.id == panelFinding?.id } ?: currentFindings.firstOrNull()
        if (displayedFindingId != finding?.id) {
            detailExpanded = false
            displayedFindingId = finding?.id
        }
        val topic = current?.topic ?: finding?.topic?.takeIf { it.isNotBlank() } ?: "—"
        detailValues["当前应用"]?.text = appLabel(state.currentPackage)
        detailValues["观点集中度 · 近7天"]?.apply {
            text = value
            setTextColor(accent)
        }
        (concentrationCard?.background as? GradientDrawable)?.apply {
            setColor(theme?.backgroundArgb ?: Color.rgb(244, 244, 245))
            setStroke(dp(1), theme?.borderArgb ?: Color.rgb(228, 228, 231))
        }
        val clampedShare = share?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        if (clampedShare == null) {
            concentrationTrack?.visibility = View.GONE
        } else {
            concentrationTrack?.visibility = View.VISIBLE
            (concentrationFill?.background as? GradientDrawable)?.setColor(accent)
            val fillWeight = clampedShare.coerceAtLeast(0.02f)
            concentrationFill?.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, fillWeight)
            concentrationSpacer?.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - fillWeight).coerceAtLeast(0f))
        }
        detailValues["当前话题"]?.text = topic
        detailValues["重复依据"]?.text = current?.repeatedMaterials?.let { "$it 条" } ?: "—"
        detailValues["内容情绪"]?.text = current?.emotions?.takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: "—"
        detail?.visibility = if (finding == null) View.GONE else View.VISIBLE
        val findingText = monitorOverlayFindingText(finding, detailExpanded)
        val palette = findingCardPalette(finding?.verdict, share?.let { it * 100f })
        detail?.apply {
            (background as? GradientDrawable)?.apply {
                setColor(palette.backgroundColor)
                setStroke(dp(1), palette.borderColor)
            }
            val raw = findingText.text
            val firstBreak = raw.indexOf('\n')
            if (firstBreak > 0) {
                text = SpannableString(raw).apply {
                    setSpan(ForegroundColorSpan(palette.accentColor), 0, firstBreak, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(StyleSpan(Typeface.BOLD), 0, firstBreak, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else {
                text = raw
            }
        }
        expandDetail?.apply {
            text = if (detailExpanded) "收起" else "展开"
            visibility = if (findingText.expandable) View.VISIBLE else View.GONE
        }
        layoutOverlay()
    }

    private fun expand(finding: MonitorFinding?, automatic: Boolean) {
        cancelIdleTuck()
        cancelSnapAnimation()
        isTucked = false
        bubbleDrawable?.tuckProgress = 0f
        bubbleValue?.alpha = 1f
        val opening = panel?.visibility != View.VISIBLE
        if (opening || panelFinding?.id != finding?.id) detailExpanded = false
        panelFinding = finding
        panelAutomatic = automatic
        actions.forEach { it.visibility = if (automatic) View.GONE else View.VISIBLE }
        secondaryActionRow?.visibility = if (automatic) View.GONE else View.VISIBLE
        panel?.visibility = View.VISIBLE
        panel?.scrollTo(0, 0)
        renderOverlay()
        bubble?.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        if (opening && ValueAnimator.areAnimatorsEnabled()) panel?.apply {
            animate().cancel()
            alpha = 0f
            scaleX = 0.94f
            scaleY = 0.94f
            translationY = dp(6).toFloat()
            animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
        }
        closePanel?.cancel()
        if (automatic) closePanel = scope.launch {
            delay(monitor.config.value.displaySeconds * 1000L)
            collapsePanel()
        }
    }
    private fun hide() {
        cancelIdleTuck()
        cancelSnapAnimation()
        scanAnimator?.cancel(); scanAnimator = null
        shareAnimator?.cancel(); shareAnimator = null
        bubble?.animate()?.cancel()
        panel?.animate()?.cancel()
        closePanel?.cancel(); rootView?.let { runCatching { manager.removeView(it) } }
        rootView = null; bubble = null; bubbleValue = null; bubbleDrawable = null
        panel = null; detail = null; concentrationCard = null; concentrationTrack = null
        concentrationFill = null; concentrationSpacer = null; secondaryActionRow = null
        expandDetail = null; detailExpanded = false; displayedFindingId = null
        panelFinding = null; dragging = false; isTucked = false; lastLayout = null; actions.clear(); detailValues.clear(); detailRows.clear()
    }
    fun onConfigurationChanged() {
        if (rootView == null) return
        val expanded = panel?.visibility == View.VISIBLE
        val automatic = panelAutomatic
        val finding = panelFinding
        hide()
        show()
        if (expanded) expand(finding, automatic)
    }
    fun interrupt() { clearScreen(); hide() }
    fun stop() { monitor.bindManual(null); clearScreen(); scope.cancel(); screenTextRecognizer.close(); hide() }
}
