package com.jingshu.adguard.service

import android.accessibilityservice.*
import android.content.Intent
import android.content.res.Configuration
import android.graphics.*
import android.hardware.display.DisplayManager
import android.os.*
import android.util.Log
import android.view.accessibility.*
import androidx.core.os.HandlerCompat
import com.jingshu.adguard.BuildConfig
import com.jingshu.adguard.data.*
import com.jingshu.adguard.data.db.JingShuDatabase
import com.jingshu.adguard.data.model.*
import com.jingshu.adguard.data.prefs.*
import com.jingshu.adguard.engine.*
import com.jingshu.adguard.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class AdGuardAccessibilityService : AccessibilityService() {
    data class ServiceRuntimeState(val isRunning: Boolean = false, val isProtecting: Boolean = false)
    private data class Observation(val pkg: String, val statType: StatType, val goneType: StatType, val id: Long, val popupKey: PopupSessionState.Key? = null)

    private val tag = "AdGuardService"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null
    @Volatile private var workerHandler: Handler? = null
    @Volatile private var connectionGeneration = 0L
    @Volatile private var selfPackageName = ""

    // Lock-minimal reusable slot for coalescing non-state-changed events without Pair/Runnable allocs.
    private val eventLock = Any()
    private var pendingPackage: String? = null
    private var pendingEventType: Int = 0
    private var pendingWindowId: Int = ServiceFastPath.NO_WINDOW_ID
    private var pendingGeneration: Long = 0L
    private var pendingScheduled: Boolean = false
    private val drainPendingEvent = Runnable {
        val pkg: String?
        val type: Int
        val winId: Int
        val gen: Long
        synchronized(eventLock) {
            pkg = pendingPackage
            type = pendingEventType
            winId = pendingWindowId
            gen = pendingGeneration
            pendingPackage = null
            pendingScheduled = false
        }
        if (pkg != null && gen == connectionGeneration && isRunning) {
            runNodeTraversal("event", pkg, recordWork = true) { handleAccessibilityEvent(pkg, type, winId) }
        }
    }

    private var scope: CoroutineScope? = null
    private val ruleEngine by lazy { RuleEngine.getInstance() }
    private lateinit var prefs: PrefsManager
    private lateinit var db: JingShuDatabase
    private lateinit var diagnosticStore: DiagnosticStore
    @Volatile private var activeSettings: ServiceSettings? = null
    @Volatile private var cachedScreenBounds: ScreenBounds? = null
    @Volatile private var cachedDensity: Float = 0f
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshDisplayMetrics()
        override fun onDisplayRemoved(displayId: Int) = refreshDisplayMetrics()
        override fun onDisplayChanged(displayId: Int) = refreshDisplayMetrics()
    }

    private var baseEventTypes: Int = ALL_SUPPORTED_EVENT_TYPES
    @Volatile private var appliedEventTypes: Int = -1
    private val fastPath = ServiceFastPath()

    private val diagnosticTimes = LinkedHashMap<String, Long>()
    private var lastDiagScene: String? = null
    private var lastDiagPkg: String? = null
    private var lastDiagDisc: String? = null
    private var lastDiagAt: Long = 0L

    private var skipPollToken = 0
    private var skipPollRemaining = 0
    private var skipPollPackage: String? = null
    private var skipPollStartedAt = 0L
    private var lastSplashInspectedAt = 0L
    private var lastSplashInspectedPackage: String? = null

    private val skipSession = SkipSessionState()
    private val popupSession = PopupSessionState()
    private val eventWorkLimiter = TraversalWorkLimiter()
    private val tmpRect = Rect()
    private var lastGestureTapAt = 0L
    private var guardRetryScheduled = false

    companion object {
        private const val AD_OUTCOME_OBSERVE_DELAY_MS = 700L
        private const val ALL_SUPPORTED_EVENT_TYPES =
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED
        private val SKIP_POLL_MSG_TOKEN = Any()
        private val SUBSCRIPTION_MSG_TOKEN = Any()

        @Volatile var isRunning = false
            private set
        @Volatile var isProtecting = false
            private set
        private val _runtimeState = MutableStateFlow(ServiceRuntimeState())
        val runtimeState: StateFlow<ServiceRuntimeState> = _runtimeState.asStateFlow()
        private fun updateRuntimeState(running: Boolean, protecting: Boolean) {
            isRunning = running
            isProtecting = protecting
            _runtimeState.value = ServiceRuntimeState(running, protecting)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        tearDown(workerOnly = true)
        connectionGeneration++
        val gen = connectionGeneration
        selfPackageName = packageName
        activeSettings = null
        appliedEventTypes = -1
        baseEventTypes = runCatching { serviceInfo?.eventTypes }
            .getOrNull()
            ?.takeIf { it != 0 }
            ?: ALL_SUPPORTED_EVENT_TYPES
        fastPath.reset()
        fastPath.setSelfPackage(selfPackageName)
        prefs = PrefsManager(this)
        db = JingShuDatabase.getInstance(this)
        diagnosticStore = DiagnosticStore(this)
        registerDisplayListener()

        val thread = HandlerThread("AdGuardWorker").apply { start() }
        val initHandler = Handler(thread.looper)
        // Queue startup IPC & rule loading as the very first FIFO task on workerThread
        // so it completes before any event handler executes while keeping Main thread IPC-free.
        initHandler.post {
            if (gen != connectionGeneration) return@post
            fastPath.updateDynamicProtected(SystemPackageResolver.resolve(this))
            refreshDisplayMetrics()
            runCatching { ruleEngine.loadBundledRules() }
                .onSuccess { Log.i(tag, "Loaded ${ruleEngine.getRuleCount()} bundled rules") }
                .onFailure { Log.e(tag, "load rules failed", it) }
            if (BuildConfig.DEBUG) {
                val sys = android.content.res.Resources.getSystem().displayMetrics
                val app = resources.displayMetrics
                Log.i(tag, "screen-metrics full=${currentScreenBounds()} system=${sys.widthPixels}x${sys.heightPixels} app=${app.widthPixels}x${app.heightPixels} systemDensity=${sys.density} appDensity=${app.density}")
            }
        }
        workerThread = thread
        workerHandler = initHandler

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        updateRuntimeState(running = true, protecting = false)
        loadSettings(newScope)
        Log.i(tag, "AdGuard service connected")
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayMetrics()
    }

    private fun registerDisplayListener() {
        if (displayListenerRegistered) return
        runCatching {
            val dm = getSystemService(DisplayManager::class.java) ?: return
            dm.registerDisplayListener(displayListener, mainHandler)
            displayManager = dm
            displayListenerRegistered = true
        }
    }

    private fun unregisterDisplayListener() {
        if (!displayListenerRegistered) return
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        displayListenerRegistered = false
        displayManager = null
    }

    private fun refreshDisplayMetrics() {
        cachedScreenBounds = DeviceScreenBounds.read(this)
        cachedDensity = resources.displayMetrics.density.takeIf { it > 0f }
            ?: android.content.res.Resources.getSystem().displayMetrics.density
    }

    private fun currentScreenBounds(): ScreenBounds? =
        cachedScreenBounds ?: DeviceScreenBounds.read(this).also { cachedScreenBounds = it }

    private fun currentDensity(): Float =
        cachedDensity.takeIf { it > 0f }
            ?: (resources.displayMetrics.density.takeIf { it > 0f }
                ?: android.content.res.Resources.getSystem().displayMetrics.density).also { cachedDensity = it }

    private fun loadSettings(scope: CoroutineScope) {
        scope.launch(Dispatchers.Main.immediate) {
            prefs.serviceSettings.collect { settings ->
                // Pause automatic actions on failed read while retaining last switches.
                activeSettings = settings
                if (settings == null) Log.e(tag, "settings read failed; automatic actions paused")
                val protecting = isRunning && settings?.protection?.enabled == true
                updateRuntimeState(running = isRunning, protecting = protecting)
                syncEventSubscription()
                if (!protecting) {
                    if (GuardForegroundService.isRunning) GuardForegroundService.stop(this@AdGuardAccessibilityService)
                } else if (!GuardForegroundService.isRunning && !GuardForegroundService.start(this@AdGuardAccessibilityService) && !guardRetryScheduled) {
                    guardRetryScheduled = true
                    val gen = connectionGeneration
                    mainHandler.postDelayed({
                        guardRetryScheduled = false
                        if (gen == connectionGeneration && isProtecting && !GuardForegroundService.isRunning) {
                            GuardForegroundService.start(this@AdGuardAccessibilityService)
                        }
                    }, 10_000L)
                }
            }
        }
    }

    private fun syncEventSubscription() {
        val desired = fastPath.desiredEventTypes(
            isProtecting = isProtecting,
            canSkipSplash = canSkipSplash(),
            canClosePopup = canClosePopup()
        ) and baseEventTypes
        if (desired == appliedEventTypes) return
        appliedEventTypes = desired
        val gen = connectionGeneration
        val apply = Runnable {
            if (gen != connectionGeneration || !isRunning) return@Runnable
            val target = appliedEventTypes
            if (target < 0) return@Runnable
            runCatching {
                val info = serviceInfo ?: return@runCatching
                if (info.eventTypes != target) {
                    info.eventTypes = target
                    setServiceInfo(info)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply.run()
        } else {
            mainHandler.removeCallbacksAndMessages(SUBSCRIPTION_MSG_TOKEN)
            HandlerCompat.postDelayed(mainHandler, apply, SUBSCRIPTION_MSG_TOKEN, 0L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!isRunning || !isProtecting) return
        val eventType = event.eventType
        if (!EventFilter.isHandledEventType(eventType)) return
        val rawPkg = event.packageName ?: return
        val handler = workerHandler ?: return
        val windowId = event.windowId
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!fastPath.shouldForwardToWorker(
                    rawPackageName = rawPkg,
                    eventType = eventType,
                    windowId = windowId,
                    canClosePopup = canClosePopup(),
                    canSkipSplash = canSkipSplash()
                )
            ) return
            val pkg = rawPkg.toString()
            val gen = connectionGeneration
            var postNow = false
            synchronized(eventLock) {
                pendingPackage = pkg
                pendingEventType = eventType
                pendingWindowId = windowId
                pendingGeneration = gen
                if (!pendingScheduled) {
                    pendingScheduled = true
                    postNow = true
                }
            }
            if (postNow) handler.post(drainPendingEvent)
            return
        }
        val pkg = rawPkg.toString()
        val gen = connectionGeneration
        handler.post {
            if (gen == connectionGeneration && isRunning) {
                runNodeTraversal("event", pkg, recordWork = true) { handleAccessibilityEvent(pkg, eventType, windowId) }
            }
        }
    }

    private fun onTraversalLimit(error: NodeTraversalLimit) {
        val msg = "incomplete window tree; automatic action abandoned: ${error.message}"
        Log.w(tag, msg)
        (error.context.windowPackage ?: error.context.eventPackage)?.takeIf { ::diagnosticStore.isInitialized }?.let {
            diagnostic("tree-${error.context.scene}", it, error.reason.reasonCode, error.reason.reasonCode, writeLog = false) { msg }
        }
    }

    private fun runNodeTraversal(scene: String, eventPackage: String? = null, recordWork: Boolean = false, block: () -> Unit) {
        val startedAt = if (recordWork) MonotonicClock.elapsedMs() else 0L
        try { NodeFinder.withTraversalBudget(NodeTraversalContext(scene, eventPackage), block) }
        catch (error: NodeTraversalLimit) { onTraversalLimit(error) }
        catch (error: Exception) { Log.e(tag, "window action abandoned after node access failure", error) }
        finally { if (recordWork) eventWorkLimiter.record(MonotonicClock.elapsedMs() - startedAt) }
    }

    private fun handleAccessibilityEvent(packageName: String, eventType: Int, eventWindowId: Int) {
        val decision = EventFilter.evaluate(packageName, eventType)
        if (!decision.process) return
        if (decision.startedSession) resetSessions().also { Log.i(tag, "session-start pkg=$packageName") }

        val settings = activeSettings
        val skipEnabled = settings?.protection?.splashSkip == true
        val popupEnabled = settings?.protection?.popupClose == true
        val isSystemUi = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && ServiceFastPath.isSystemUiPackage(packageName)
        if (isSystemUi) {
            fastPath.onSystemUiOverlay()
            syncEventSubscription()
            return
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            fastPath.clearTransientOverlay()
        }

        val forbidden = packageName == selfPackageName || fastPath.isPackageForbidden(packageName)
        val splashSeek = skipEnabled && !forbidden && skipSession.shouldSeekSkip(packageName) && EventFilter.isSplashWindowActive(packageName)
        fastPath.updateForegroundState(
            packageName = packageName,
            forbidden = forbidden,
            splashSeekActive = splashSeek,
            waitingPopupPackage = popupSession.waitingPackageOrNull(),
            waitingPopupWindowId = popupSession.waitingWindowIdOrNone()
        )
        syncEventSubscription()

        if (settings == null || !(skipEnabled || popupEnabled) || forbidden) return
        if (!eventWorkLimiter.allowsWork()) return

        // Pre-IPC work gate: skip rootInActiveWindow when no action or observation can run.
        val hasPopupPresence = popupSession.hasTrackedPackage(packageName)
        if (!splashSeek && !popupEnabled && !hasPopupPresence) return
        if (!splashSeek && eventWindowId >= 0 && popupSession.isWaitingForWindow(packageName, eventWindowId)) {
            if (popupEnabled) reportPopupRejection(packageName, DiagnosticReasons.POPUP_WAITING)
            return
        }

        val activeRoot = activeWindowRoot(packageName) ?: return
        EventFilter.clearTransientOverlay()
        fastPath.clearTransientOverlay()

        val density = currentDensity()
        val screen = currentScreenBounds()
        val activeWindowId = activeRoot.windowId

        var popupStillExhausted = false
        if (popupSession.needsPresenceObservation(packageName, activeWindowId)) {
            val present = NodeFinder.findPopupCloseCandidate(activeRoot, density) != null
            NodeFinder.checkTraversalBudget()
            popupSession.onWindowObserved(packageName, activeWindowId, present)
            if (present && popupSession.isExhaustedForWindow(packageName, activeWindowId)) {
                popupStillExhausted = true
            }
        }

        var cachedWindowText: String? = null
        fun windowText(): String = cachedWindowText ?: NodeFinder.collectWindowText(activeRoot).also { cachedWindowText = it }

        val handled = if (ruleEngine.hasRulesFor(packageName, eventType)) {
            ruleEngine.match(packageName, eventType, ::windowText).any {
                isRuleActive(it, packageName) && executeAction(it, activeRoot, packageName, windowText(), screen, density)
            }
        } else {
            false
        } || (isSplashSeekAllowed(packageName) && run {
            startSkipPolling(packageName)
            lastSplashInspectedAt = MonotonicClock.elapsedMs()
            lastSplashInspectedPackage = packageName
            val rejection = trySkipSplashAd(activeRoot, packageName, screen, density)
            if (rejection != null) {
                diagnostic("splash", packageName, rejection) {
                    val preview = if (BuildConfig.DEBUG) oneLine(windowText()) else "[redacted]"
                    "splash-miss pkg=$packageName event=$eventType reason=$rejection text=$preview"
                }
            }
            rejection == null
        })

        if (!handled && popupEnabled) {
            when {
                popupSession.isWaitingForWindow(packageName, activeWindowId) -> {
                    reportPopupRejection(packageName, DiagnosticReasons.POPUP_WAITING)
                }
                popupStillExhausted || popupSession.isExhaustedForWindow(packageName, activeWindowId) -> {
                    reportPopupRejection(packageName, DiagnosticReasons.POPUP_EXHAUSTED)
                }
                else -> {
                    tryClosePopupAd(activeRoot, windowText(), packageName, screen, density)
                }
            }
        }
    }

    private fun reportPopupRejection(pkg: String, reason: String) =
        diagnostic("popup", pkg, reason, reason) { "popup-miss pkg=$pkg reason=$reason" }

    private fun canDispatchPopup(pkg: String, node: AccessibilityNodeInfo): Boolean {
        val status = popupSession.dispatchStatus(PopupSessionState.Key(pkg, node.windowId, node))
        status.reasonCode?.let { reportPopupRejection(pkg, it) }
        return status == PopupSessionState.DispatchStatus.READY
    }

    private fun canSkipSplash() = activeSettings?.protection?.splashSkip == true
    private fun canClosePopup() = activeSettings?.protection?.popupClose == true
    private fun isSplashSeekAllowed(pkg: String) = canSkipSplash() && skipSession.shouldSeekSkip(pkg) && EventFilter.isSplashWindowActive(pkg)
    private fun isRuleActive(rule: Rule, pkg: String) = if (rule.ruleType == RuleType.SPLASH_AD) isSplashSeekAllowed(pkg) else canClosePopup()

    private fun diagnostic(
        scene: String,
        pkg: String,
        reason: String,
        discriminator: String = "",
        writeLog: Boolean = true,
        throttle: Boolean = true,
        logLine: () -> String
    ) {
        if (throttle) {
            val now = MonotonicClock.elapsedMs()
            if (scene == lastDiagScene && pkg == lastDiagPkg && discriminator == lastDiagDisc && now - lastDiagAt < 5_000L) {
                return
            }
            val tKey = "$scene:$pkg:$discriminator"
            val prev = diagnosticTimes[tKey]
            if (prev != null && now - prev < 5_000L) {
                lastDiagScene = scene
                lastDiagPkg = pkg
                lastDiagDisc = discriminator
                lastDiagAt = prev
                return
            }
            diagnosticTimes[tKey] = now
            lastDiagScene = scene
            lastDiagPkg = pkg
            lastDiagDisc = discriminator
            lastDiagAt = now
            if (diagnosticTimes.size > 128) diagnosticTimes.remove(diagnosticTimes.keys.first())
        }
        if (writeLog) Log.i(tag, logLine())
        val entry = DiagnosticStore.Entry(System.currentTimeMillis(), pkg, scene, reason, EventFilter.splashWindowElapsedMs())
        diagnosticStore.enqueue(entry)
    }

    private fun oneLine(text: String, limit: Int = 80) = if (BuildConfig.DEBUG) text.replace('\n', ' ').replace('\r', ' ').trim().take(limit) else "[redacted]"

    private fun resetSkipPoll() {
        skipPollToken++
        skipPollPackage = null
        workerHandler?.removeCallbacksAndMessages(SKIP_POLL_MSG_TOKEN)
    }

    private fun resetSessions() {
        resetSkipPoll()
        skipSession.onNewForegroundSession()
        popupSession.reset()
        lastSplashInspectedAt = 0L
        lastSplashInspectedPackage = null
        fastPath.updateWaitingPopup(null, ServiceFastPath.NO_WINDOW_ID)
    }

    private fun startSkipPolling(packageName: String) {
        if (!skipSession.shouldSeekSkip(packageName) || skipPollPackage == packageName) return
        skipPollToken++
        skipPollRemaining = SkipPollPlan.MAX_TRIES
        skipPollPackage = packageName
        skipPollStartedAt = MonotonicClock.elapsedMs()
        scheduleSkipPoll(packageName, skipPollToken)
    }

    private fun canContinueSkipPoll(packageName: String, token: Int): Boolean {
        if (token != skipPollToken || !skipSession.shouldSeekSkip(packageName)) return false
        if (canSkipSplash() && EventFilter.isSplashWindowActive(packageName)) return true
        reportSkipPollGiveUp(packageName)
        return false
    }

    private fun scheduleSkipPoll(packageName: String, token: Int, overrideDelayMs: Long = -1L) {
        if (!canContinueSkipPoll(packageName, token)) return
        if (skipPollRemaining <= 0) return reportSkipPollGiveUp(packageName)
        val attemptNumber = SkipPollPlan.MAX_TRIES - skipPollRemaining + 1
        val delayMs = if (overrideDelayMs > 0L) overrideDelayMs else SkipPollPlan.intervalForAttempt(attemptNumber)
        val handler = workerHandler ?: return
        val gen = connectionGeneration
        HandlerCompat.postDelayed(handler, {
            if (gen != connectionGeneration || !isRunning || !canContinueSkipPoll(packageName, token)) return@postDelayed
            if (fastPath.isPackageForbidden(packageName)) {
                skipPollPackage = null
                return@postDelayed
            }
            val now = MonotonicClock.elapsedMs()
            val deferMs = ServiceFastPath.pollDeferDelayMs(now, lastSplashInspectedAt, lastSplashInspectedPackage == packageName)
            if (deferMs > 0L) {
                scheduleSkipPoll(packageName, token, overrideDelayMs = deferMs)
                return@postDelayed
            }
            if (skipPollRemaining <= 0) {
                reportSkipPollGiveUp(packageName)
                return@postDelayed
            }
            skipPollRemaining--
            lastSplashInspectedAt = now
            lastSplashInspectedPackage = packageName
            runNodeTraversal("poll", packageName) {
                try {
                    val root = activeWindowRoot(packageName)
                    if (root != null && trySkipSplashAd(root, packageName, currentScreenBounds(), currentDensity()) == null) {
                        diagnostic("poll-ok", packageName, DiagnosticReasons.SKIP_DISPATCHED) {
                            "skip-via-poll pkg=$packageName elapsed=${MonotonicClock.elapsedMs() - skipPollStartedAt}ms"
                        }
                    } else {
                        scheduleSkipPoll(packageName, token)
                    }
                } catch (e: NodeTraversalLimit) {
                    onTraversalLimit(e)
                    scheduleSkipPoll(packageName, token)
                } catch (e: Exception) {
                    skipPollPackage = null
                    Log.e(tag, "skip polling failed", e)
                }
            }
        }, SKIP_POLL_MSG_TOKEN, delayMs)
    }

    private fun reportSkipPollGiveUp(packageName: String) {
        if (skipPollPackage != packageName) return
        skipPollPackage = null
        fastPath.updateSplashSeekActive(false)
        syncEventSubscription()
        if (skipSession.shouldSeekSkip(packageName)) {
            diagnostic("poll-end", packageName, DiagnosticReasons.POLL_EXHAUSTED) {
                "skip-poll-ended pkg=$packageName attempts=${SkipPollPlan.MAX_TRIES - skipPollRemaining} elapsed=${MonotonicClock.elapsedMs() - skipPollStartedAt}ms（未完成跳过）"
            }
        }
    }

    private fun activeWindowRoot(packageName: String): AccessibilityNodeInfo? =
        runCatching { rootInActiveWindow }.getOrNull()?.takeIf { ServiceFastPath.charSeqEquals(it.packageName, packageName) }

    private fun findSafeRuleTarget(
        rule: Rule,
        root: AccessibilityNodeInfo,
        windowText: String,
        packageName: String,
        screen: ScreenBounds?,
        density: Float
    ): AccessibilityNodeInfo? =
        NodeFinder.findTargets(root, rule.matchConditions, screen, density)
            .firstOrNull { passesSafety(rule.ruleType, root, it, windowText, packageName, screen, density) }

    private fun executeAction(
        rule: Rule,
        rootNode: AccessibilityNodeInfo,
        packageName: String,
        windowText: String,
        screen: ScreenBounds?,
        density: Float
    ): Boolean {
        val safeTarget = findSafeRuleTarget(rule, rootNode, windowText, packageName, screen, density) ?: return false.also {
            if (BuildConfig.DEBUG) Log.i(tag, "rule ${rule.ruleId} target(s) rejected or missing")
        }
        val delay = rule.action.delayMs
        if (delay <= 0L) return performRuleAction(rule, safeTarget, packageName)
        Log.i(tag, "rule ${rule.ruleId} scheduled click after ${delay}ms")
        scheduleDelayedAction(rule, packageName, delay, 2)
        return true
    }

    private fun scheduleDelayedAction(rule: Rule, packageName: String, delayMs: Long, attemptsLeft: Int) {
        val gen = connectionGeneration
        workerHandler?.postDelayed({
            if (gen != connectionGeneration || !isRunning) return@postDelayed
            if (!isRuleActive(rule, packageName) || fastPath.isPackageForbidden(packageName)) return@postDelayed
            runNodeTraversal("delayed-action", packageName) {
                val freshRoot = activeWindowRoot(packageName) ?: return@runNodeTraversal
                val freshText = NodeFinder.collectWindowText(freshRoot)
                if (!ruleEngine.conditionsMatchFor(rule, freshText)) {
                    if (BuildConfig.DEBUG) Log.i(tag, "rule ${rule.ruleId} delayed: window no longer matches")
                    return@runNodeTraversal
                }
                val freshTarget = findSafeRuleTarget(rule, freshRoot, freshText, packageName, currentScreenBounds(), currentDensity())
                if (freshTarget == null) {
                    if (BuildConfig.DEBUG) Log.i(tag, "rule ${rule.ruleId} delayed target rejected or missing")
                    return@runNodeTraversal
                }
                if (!performRuleAction(rule, freshTarget, packageName) && attemptsLeft > 0) {
                    scheduleDelayedAction(rule, packageName, 300L, attemptsLeft - 1)
                }
            }
        }, delayMs)
    }

    private fun performRuleAction(rule: Rule, targetNode: AccessibilityNodeInfo, packageName: String): Boolean {
        val isPopup = rule.ruleType == RuleType.POPUP_AD
        fun exec(safety: (AccessibilityNodeInfo, AccessibilityNodeInfo, String) -> Boolean): Boolean = when (rule.action.type) {
            ActionType.CLICK -> performClick(targetNode, packageName, needWindowText = isPopup, safetyPolicy = safety)
            ActionType.DISMISS -> currentAdTarget(targetNode, packageName, needWindowText = isPopup, safetyPolicy = safety) != null &&
                targetNode.performAction(AccessibilityNodeInfo.ACTION_DISMISS)
        }
        return if (isPopup) dispatchPopupAction(packageName, targetNode, ::exec)
        else exec { r, n, t -> passesSafety(RuleType.SPLASH_AD, r, n, t, packageName) }.also {
            if (it) onActionSucceeded(StatType.AD_SKIPPED, packageName, targetNode)
        }
    }

    private fun dispatchPopupAction(pkg: String, target: AccessibilityNodeInfo, dispatch: ((AccessibilityNodeInfo, AccessibilityNodeInfo, String) -> Boolean) -> Boolean): Boolean {
        if (!canDispatchPopup(pkg, target)) return false
        var safetyRejected = false
        val ok = dispatch { r, n, t -> passesSafety(RuleType.POPUP_AD, r, n, t, pkg).also { if (!it) safetyRejected = true } }
        if (ok) onActionSucceeded(StatType.AD_POPUP_CLOSED, pkg, target)
        else if (!safetyRejected) reportPopupRejection(pkg, DiagnosticReasons.POPUP_CLICK_NOT_DISPATCHED)
        return ok
    }

    private fun passesSafety(
        ruleType: RuleType,
        root: AccessibilityNodeInfo,
        node: AccessibilityNodeInfo,
        windowText: String,
        packageName: String,
        screen: ScreenBounds? = currentScreenBounds(),
        density: Float = currentDensity()
    ): Boolean {
        if (ruleType == RuleType.SPLASH_AD) {
            return NodeFinder.isSafeSkipTarget(root, node, density) && NodeFinder.hasSplashAdEvidence(root, node, screen, density)
        }
        val rejection = NodeFinder.popupCloseRejection(root, node, windowText, screen, density)
        val reason = if (rejection == PopupCloseRejection.NO_CLOSE_SEMANTIC) PopupCloseRejection.SEMANTIC_MISMATCH.reasonCode else rejection?.reasonCode
        reason?.let { reportPopupRejection(packageName, it) }
        return rejection == null
    }

    private fun trySkipSplashAd(rootNode: AccessibilityNodeInfo, packageName: String, screen: ScreenBounds?, density: Float): String? {
        val search = NodeFinder.inspectSplashSkip(rootNode, screen, density)
        val skipBtn = search.target ?: return search.rejectionReason ?: DiagnosticReasons.NO_SKIP_SEMANTIC_NODE
        if (BuildConfig.DEBUG) {
            Log.i(tag, "splash-skip attempt pkg=$packageName elapsed=${EventFilter.splashWindowElapsedMs()}ms node=\"${oneLine((skipBtn.text ?: skipBtn.contentDescription)?.toString().orEmpty(), 24)}\" id=${skipBtn.viewIdResourceName}")
        } else {
            Log.i(tag, "splash-skip attempt pkg=$packageName elapsed=${EventFilter.splashWindowElapsedMs()}ms")
        }
        if (!performClick(skipBtn, packageName, needWindowText = false) { r, n, t -> passesSafety(RuleType.SPLASH_AD, r, n, t, packageName, screen, density) }) {
            return DiagnosticReasons.CLICK_NOT_ACCEPTED
        }
        Log.i(tag, "Splash ad skipped: $packageName")
        onActionSucceeded(StatType.AD_SKIPPED, packageName)
        return null
    }

    private fun tryClosePopupAd(
        rootNode: AccessibilityNodeInfo,
        windowText: String,
        packageName: String,
        screen: ScreenBounds? = currentScreenBounds(),
        density: Float = currentDensity()
    ): Boolean {
        val search = NodeFinder.inspectPopupCloseButton(rootNode, windowText, screen, density)
        val closeBtn = search.target ?: return false.also { search.rejections.forEach { it.reasonCode?.let { r -> reportPopupRejection(packageName, r) } } }
        return dispatchPopupAction(packageName, closeBtn) { safety ->
            performClick(closeBtn, packageName, needWindowText = true, safetyPolicy = safety).also { if (it) Log.i(tag, "Popup ad closed: $packageName") }
        }
    }

    private fun currentAdTarget(
        node: AccessibilityNodeInfo,
        packageName: String,
        needWindowText: Boolean,
        safetyPolicy: (AccessibilityNodeInfo, AccessibilityNodeInfo, String) -> Boolean
    ): AccessibilityNodeInfo? {
        if (!runCatching { node.refresh() }.getOrDefault(false)) return null
        NodeFinder.invalidateSnapshots()
        if (!node.isVisibleToUser || !node.isEnabled || node.windowId < 0 || !ServiceFastPath.charSeqEquals(node.packageName, packageName)) return null
        val active = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        if (!ServiceFastPath.charSeqEquals(active.packageName, packageName) || active.windowId != node.windowId) return null
        // Capture snapshot before hasDangerousAncestor so ancestor checks resolve from the snapshot with 0 node.parent IPCs.
        NodeFinder.ensureSnapshot(active)
        if (NodeFinder.hasDangerousAncestor(node)) return null
        val windowText = if (needWindowText) NodeFinder.collectWindowText(active) else ""
        val safe = safetyPolicy(active, node, windowText)
        NodeFinder.checkTraversalBudget()
        return active.takeIf { safe }
    }

    private fun supportsClickAction(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable) return true
        val actions = runCatching { node.actionList }.getOrNull() ?: return false
        for (i in 0 until actions.size) {
            if (actions[i].id == AccessibilityNodeInfo.ACTION_CLICK) return true
        }
        return false
    }

    private fun performClick(
        node: AccessibilityNodeInfo,
        packageName: String,
        needWindowText: Boolean,
        safetyPolicy: (AccessibilityNodeInfo, AccessibilityNodeInfo, String) -> Boolean
    ): Boolean {
        var active = currentAdTarget(node, packageName, needWindowText, safetyPolicy) ?: return false
        var mutated = false
        if (supportsClickAction(node)) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            mutated = true
        }
        val ancestor = NodeFinder.clickableAncestor(node)?.takeIf { it.isEnabled && it.isVisibleToUser && it.windowId == node.windowId && supportsClickAction(it) }
        if (ancestor != null) {
            if (mutated) active = currentAdTarget(node, packageName, needWindowText, safetyPolicy) ?: return false
            if (ancestor.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            mutated = true
        }
        val elapsed = EventFilter.splashWindowElapsedMs()
        if (!GestureGate.allowsGesture(EventFilter.hasForegroundSession(), elapsed)) {
            return false.also { Log.i(tag, "gesture deferred (window warming up ${elapsed}ms): $packageName") }
        }
        // Check gesture cooldown BEFORE a 3rd currentAdTarget full capture and windows IPC.
        if (MonotonicClock.elapsedMs() - lastGestureTapAt < 250L) return false
        if (mutated) active = currentAdTarget(node, packageName, needWindowText, safetyPolicy) ?: return false
        return dispatchTapGesture(node, active, packageName)
    }

    private fun dispatchTapGesture(node: AccessibilityNodeInfo, active: AccessibilityNodeInfo, packageName: String): Boolean {
        val rect = tmpRect
        node.getBoundsInScreen(rect)
        val left = rect.left
        val top = rect.top
        val right = rect.right
        val bottom = rect.bottom
        if (right <= left || bottom <= top) return false
        val screen = currentScreenBounds()
        if (screen == null || !screen.containsCenter(left, top, right, bottom)) {
            return false.also { Log.w(tag, "refuse off-screen gesture: rect=[$left,$top,$right,$bottom] screen=${screen ?: "unavailable"} $packageName") }
        }
        val centerX = (left + right) / 2
        val centerY = (top + bottom) / 2
        val exactCenterX = (left + right) * 0.5f
        val exactCenterY = (top + bottom) * 0.5f
        val winList = runCatching { windows }.getOrNull() ?: return false
        val winRect = tmpRect
        val canTap = AdGestureSafety.canTapIndexed(
            targetWindowId = node.windowId,
            activeWindowId = active.windowId,
            x = centerX,
            y = centerY,
            count = winList.size,
            idAt = { winList[it].id },
            layerAt = { winList[it].layer },
            containsAt = { idx, x, y ->
                winList[idx].getBoundsInScreen(winRect)
                x >= winRect.left && x < winRect.right && y >= winRect.top && y < winRect.bottom
            }
        )
        if (!canTap) {
            return false.also { Log.i(tag, "gesture skipped: target window obscured or changed; pkg=$packageName") }
        }
        val now = MonotonicClock.elapsedMs()
        if (now - lastGestureTapAt < 250L) return false
        lastGestureTapAt = now
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(exactCenterX, exactCenterY) }, 0L, 60L))
            .build()
        NodeFinder.checkTraversalBudget()
        val cb = object : GestureResultCallback() {
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(tag, "gesture cancelled by system: pkg=$packageName")
            }
        }
        return dispatchGesture(gesture, cb, workerHandler).also { ok ->
            Log.i(tag, if (ok) "click by gesture: $packageName @$centerX,$centerY size=${right - left}x${bottom - top}" else "gesture dispatch refused: $packageName")
        }
    }

    private fun onActionSucceeded(statType: StatType, pkg: String, popupTarget: AccessibilityNodeInfo? = null) {
        recordStat(statType, pkg)
        val obs = when {
            statType == StatType.AD_SKIPPED -> {
                if (skipPollPackage == pkg) resetSkipPoll()
                skipSession.markDispatched(pkg)?.let { Observation(pkg, statType, StatType.AD_SKIP_TARGET_GONE, it) }.also {
                    fastPath.updateSplashSeekActive(isSplashSeekAllowed(pkg))
                    syncEventSubscription()
                }
            }
            statType == StatType.AD_POPUP_CLOSED && popupTarget != null -> {
                val key = PopupSessionState.Key(pkg, popupTarget.windowId, popupTarget)
                popupSession.markDispatched(key)?.let { Observation(pkg, statType, StatType.AD_POPUP_TARGET_GONE, it, key) }.also {
                    fastPath.updateWaitingPopup(popupSession.waitingPackageOrNull(), popupSession.waitingWindowIdOrNone())
                }
            }
            else -> return
        }
        val reason = if (statType == StatType.AD_SKIPPED) DiagnosticReasons.SKIP_DISPATCHED else DiagnosticReasons.CLOSE_DISPATCHED
        diagnostic("action", pkg, reason, throttle = false) { "ad action accepted: pkg=$pkg reason=$reason" }
        if (activeSettings?.showToast != false) {
            toast("${if (statType == StatType.AD_SKIPPED) "已尝试跳过广告" else "已尝试关闭广告"} · ${AppLabelCache.getOrLoad(this, pkg)}")
        }
        obs?.let { scheduleObservation(it, AD_OUTCOME_OBSERVE_DELAY_MS) }
    }

    private fun scheduleObservation(obs: Observation, delayMs: Long) {
        val gen = connectionGeneration
        workerHandler?.postDelayed({
            if (gen != connectionGeneration || !isRunning) return@postDelayed
            val stillAwaiting = obs.popupKey?.let { popupSession.isAwaiting(it, obs.id) }
                ?: skipSession.isAwaitingResult(obs.pkg, obs.id)
            if (!stillAwaiting) return@postDelayed
            runNodeTraversal("outcome", obs.pkg) {
                val complete = try { verifyObservation(obs) }
                catch (e: NodeTraversalLimit) { false.also { onTraversalLimit(e) } }
                catch (e: Exception) { false.also { Log.e(tag, "ad outcome observation failed", e) } }
                if (complete) {
                    syncAfterObservation(obs.pkg)
                    return@runNodeTraversal
                }
                val recovery = obs.popupKey?.let { popupSession.onUnavailable(it, obs.id).name }
                    ?: skipSession.onObservationUnavailable(obs.pkg, obs.id).name
                val kind = if (obs.popupKey != null) "popup" else "skip"
                when (recovery) {
                    "RECHECK" -> scheduleObservation(obs, 500L)
                    "RELEASED" -> {
                        Log.i(tag, "$kind observation unavailable; wait released: pkg=${obs.pkg}")
                        if (obs.popupKey == null && isSplashSeekAllowed(obs.pkg) && !fastPath.isPackageForbidden(obs.pkg)) {
                            startSkipPolling(obs.pkg)
                        }
                    }
                    "EXHAUSTED" -> {
                        Log.i(tag, "$kind observation unavailable after limit: pkg=${obs.pkg}")
                        if (obs.popupKey != null) reportPopupRejection(obs.pkg, DiagnosticReasons.POPUP_EXHAUSTED)
                    }
                }
                syncAfterObservation(obs.pkg)
            }
        }, delayMs)
    }

    private fun syncAfterObservation(pkg: String) {
        fastPath.updateWaitingPopup(popupSession.waitingPackageOrNull(), popupSession.waitingWindowIdOrNone())
        fastPath.updateSplashSeekActive(isSplashSeekAllowed(pkg))
        syncEventSubscription()
    }

    private fun verifyObservation(obs: Observation): Boolean {
        if (!isRunning || !(obs.popupKey?.let { popupSession.isAwaiting(it, obs.id) } ?: skipSession.isAwaitingResult(obs.pkg, obs.id))) return true
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val activePkg = root?.packageName?.toString()
        if (activePkg != obs.pkg) return false
        obs.popupKey?.let { key ->
            val activeWindowId = root.windowId
            // Avoid getWindows() Binder IPC when the popup window is still the active window.
            val ids = if (activeWindowId == key.windowId) null else runCatching {
                val winList = windows ?: return@runCatching null
                HashSet<Int>(winList.size * 2).also { set ->
                    for (i in 0 until winList.size) set.add(winList[i].id)
                }
            }.getOrNull()
            when (PopupOutcomeDecision.evaluateWindowState(obs.pkg, key.windowId, activePkg, activeWindowId, ids)) {
                PopupOutcomeDecision.WindowCheckResult.UNAVAILABLE -> return false
                PopupOutcomeDecision.WindowCheckResult.TARGET_WINDOW_GONE -> return true.also { if (popupSession.onGone(key, obs.id)) recordTargetGone(obs) }
                PopupOutcomeDecision.WindowCheckResult.SAME_ACTIVE_WINDOW -> Unit
            }
        }
        val density = currentDensity()
        val screen = currentScreenBounds()
        val stillVisible = if (obs.popupKey != null) NodeFinder.findPopupCloseCandidate(root, density) != null
        else NodeFinder.findSkipButton(root, screen, requireAdEvidence = false, density = density) != null
        if (!stillVisible) {
            if (obs.popupKey?.let { popupSession.onGone(it, obs.id) } ?: skipSession.onTargetGone(obs.pkg, obs.id)) recordTargetGone(obs)
            return true
        }
        val forbidden = fastPath.isPackageForbidden(obs.pkg)
        if (obs.popupKey != null) {
            if (!popupSession.onStillVisible(obs.popupKey, obs.id)) {
                Log.w(tag, "popup target still visible after bounded retries: pkg=${obs.pkg}")
                reportPopupRejection(obs.pkg, DiagnosticReasons.POPUP_EXHAUSTED)
            } else if (canClosePopup() && !forbidden) {
                tryClosePopupAd(root, NodeFinder.collectWindowText(root), obs.pkg, screen, density)
            }
        } else if (!skipSession.onTargetStillVisible(obs.pkg, obs.id)) {
            diagnostic("skip-retry-end", obs.pkg, DiagnosticReasons.TARGET_STILL_VISIBLE) { "skip target still visible after bounded retries: pkg=${obs.pkg}" }
        } else if (isSplashSeekAllowed(obs.pkg) && !forbidden && trySkipSplashAd(root, obs.pkg, screen, density) != null) {
            startSkipPolling(obs.pkg)
        }
        return true
    }

    private fun recordTargetGone(obs: Observation) {
        recordStat(obs.goneType, obs.pkg)
        diagnostic("outcome", obs.pkg, DiagnosticReasons.TARGET_GONE) { "ad target gone after action: pkg=${obs.pkg} type=${obs.statType}" }
    }

    private fun toast(message: String) {
        if (activeSettings?.showToast == false) return
        val show = { runCatching { android.widget.Toast.makeText(this, "净手：$message", android.widget.Toast.LENGTH_SHORT).show() }.onFailure { Log.w(tag, "toast failed: ${it.message}") } }
        if (Looper.myLooper() == Looper.getMainLooper()) show() else mainHandler.post { show() }
    }

    private fun recordStat(type: StatType, packageName: String) {
        scope?.launch { runCatchingCancellable { db.statDao().insert(StatRecord(type = type, appPackage = packageName)) }.onFailure { Log.e(tag, "record stat failed", it) } }
    }

    override fun onInterrupt() { Log.w(tag, "AdGuard service interrupted") }

    override fun onUnbind(intent: Intent?): Boolean {
        tearDown()
        Log.i(tag, "AdGuard service unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDown()
        Log.i(tag, "AdGuard service destroyed")
        super.onDestroy()
    }

    private fun tearDown(workerOnly: Boolean = false) {
        synchronized(eventLock) {
            pendingPackage = null
            pendingScheduled = false
        }
        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        if (workerOnly) return
        connectionGeneration++
        updateRuntimeState(running = false, protecting = false)
        activeSettings = null
        appliedEventTypes = -1
        cachedScreenBounds = null
        cachedDensity = 0f
        unregisterDisplayListener()
        guardRetryScheduled = false
        if (GuardForegroundService.isRunning) GuardForegroundService.stop(this)
        mainHandler.removeCallbacksAndMessages(null)
        if (::diagnosticStore.isInitialized) diagnosticStore.flushAsync()
        scope?.coroutineContext?.get(Job)?.cancel()
        scope = null
        EventFilter.reset()
        resetSessions()
        fastPath.reset()
        fastPath.setSelfPackage(selfPackageName)
    }
}
