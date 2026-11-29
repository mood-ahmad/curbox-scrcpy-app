package neth.iecal.curbox.utils.privileged.adb

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Navigates Android Settings toward the Wireless Debugging pairing dialog
 * during an explicit CurBox Direct Access setup session.
 *
 * Navigation is disabled by default, restricted to Android Settings, and
 * enabled only during an explicitly armed Direct Access pairing session.
 *
 * Passes are driven both by Accessibility events and by a timer owned by the
 * service, because a static Settings page may not emit another event.
 */
object AdbWirelessDebuggingAccessibilityNavigator {

    private const val TAG = "DirectADB-Nav"

    private const val MIN_STEP_INTERVAL_MS = 450L
    private const val MAX_SCROLLS = 60
    private const val SCROLL_SETTLE_MS = 1_100L
    private const val STALL_RESET_MS = 12_000L
    private const val MAX_RECOVERIES = 6
    private val DEVELOPER_OPTIONS_LABELS = listOf(
        "developer options", "خيارات المطور", "خيارات المطوّر", "options pour les développeurs",
        "opciones de desarrollador", "entwickleroptionen", "opções do desenvolvedor",
        "для разработчиков", "geliştirici seçenekleri", "opzioni sviluppatore",
        "开发者选项", "開發人員選項", "開発者向けオプション", "개발자 옵션", "opsi developer",
        "ontwikkelaarsopties", "opcje programisty", "डेवलपर विकल्प", "параметри розробника",
        "tùy chọn nhà phát triển", "گزینه‌های برنامه‌نویس"
    )
    private const val HINT_AFTER_MS = 12_000L

    private val armed = AtomicBoolean(false)

    private val allowedSettingsPackages = setOf("com.android.settings", "com.samsung.android.settings", "com.google.android.settings")

    /** Gestures, toasts, highlight and logging supplied by the service. */
    interface Host {
        fun tap(x: Int, y: Int): Boolean
        fun swipeUp(): Boolean

        /** Small content swipe: forward moves the list down (finger up). */
        fun swipeSmall(forward: Boolean): Boolean = if (forward) swipeUp() else false
        fun toast(message: String)
        fun highlight(left: Int, top: Int, right: Int, bottom: Int)
        fun log(message: String)

        /** Reopens Android's Developer options when the user wandered off. */
        fun openDeveloperOptions(): Boolean = false

        /** Developer options asking Settings to scroll to the Wireless debugging row. */
        fun openDeveloperOptionsAtWireless(): Boolean = false

        /** Direct jump to the Wireless debugging page (no labels needed). */
        fun openWirelessDebugging(): Boolean = false

        /** Enable-only mode: Wireless debugging is confirmed on. */
        fun wirelessEnabled() {}
    }

    @Volatile
    var host: Host? = null

    @Volatile private var armedAt = 0L
    @Volatile private var lastStepAt = 0L
    @Volatile private var scrollCount = 0
    @Volatile private var lastScrollAt = 0L
    @Volatile private var cycles = 0
    @Volatile private var routeStage = 0
    @Volatile private var settleSig = 0
    @Volatile private var settleSince = 0L
    @Volatile private var lastGuidedAt = 0L
    @Volatile private var lastRouteAt = 0L
    @Volatile private var stallCount = 0
    @Volatile private var noMoveCount = 0
    @Volatile private var scrollMethod = 0
    @Volatile private var blindSwipes = 0
    @Volatile private var lastRowTapAt = 0L
    @Volatile private var rowTapVerified = true
    @Volatile private var rowDumpedFor = ""
    @Volatile private var lastSignature = 0
    @Volatile private var switchClicks = 0
    @Volatile private var hintCount = 0
    @Volatile private var lastHintAt = 0L
    @Volatile private var lastLoggedState = ""
    @Volatile private var passCount = 0
    @Volatile private var reversed = false
    @Volatile private var subPageClicks = 0
    @Volatile private var lastSubClickAt = 0L
    @Volatile private var screenClass = ""
    @Volatile private var lastProgressAt = 0L
    @Volatile private var recoveries = 0
    @Volatile private var lastRecoveryAt = 0L
    @Volatile private var pairClickedAt = 0L
    @Volatile var enableOnly = false
        private set
    private val codeRegex = Regex("^\\d{3}\\s?\\d{3}$")

    /** Forget per-screen attempt limits so no screen is ever a dead end. */
    private fun resetAttempts(reason: String) {
        scrollCount = 0
        scrollMethod = 0
        stallCount = 0
        noMoveCount = 0
        blindSwipes = 0
        lastSignature = 0
        rowAttempts = 0
        structuralPairClicks = 0
        subPageClicks = 0
        reversed = false
        lastSubClickAt = 0L
        note("attempts reset: $reason")
    }

    /**
     * The screen the user is on now, decided fresh on every pass so out of
     * order user actions (switching things on, opening other pages) are just
     * another starting point.
     */
    private fun classify(root: UiNode): String {
        val matcher = WirelessDebuggingNodeMatcher
        if (matcher.findByLabels(root, matcher.pairByCodeLabels, matcher.PAIR_BY_CODE_KEY) != null) return "PAIR"
        if (matcher.findAllowButton(root) != null) return "ALLOW"
        if (matcher.allTexts(root).any { codeRegex.matches(matcher.normalizeDigits(it).trim()) }) return "CODE"
        val wd = matcher.findWirelessRow(root)
        val devPage = looksLikeDeveloperOptions(root)
        if (wd != null) return if (devPage) "LIST_ROW" else "SUB"
        // Language independent: a page with exactly one switch that is not
        // the Developer options list is the Wireless debugging page.
        if (devPage) return "DEVLIST"
        if (matcher.countCheckable(root) == 1 &&
            matcher.countClickableRows(root) >= 1 && matcher.hasSettingsListId(root)
        ) return "SUB"
        return "OTHER"
    }

    /**
     * True on the Developer options page itself. Beyond the known markers it
     * also recognises the page by its own title plus a switch (the master
     * Developer options switch), which works in any language and on short
     * top-of-list views where fewer than three switches are visible. The
     * navigator must never click anything blind on this page: its only
     * switch there is the master switch, and toggling it turns Developer
     * options off and closes the page.
     */
    private fun looksLikeDeveloperOptions(root: UiNode): Boolean {
        val matcher = WirelessDebuggingNodeMatcher
        if (matcher.isDeveloperList(root)) return true
        if (matcher.countCheckable(root) < 1) return false
        val titles = DEVELOPER_OPTIONS_LABELS.map { matcher.normalize(it) }
        return matcher.allTexts(root).any { matcher.normalize(it) in titles }
    }

    /** Navigate only far enough to make sure Wireless debugging is on. */
    fun armEnableOnly() {
        arm()
        enableOnly = true
        note("armed (enable only)")
    }

    fun arm() {
        enableOnly = false
        scrollCount = 0
        scrollMethod = 0
        gapTaps = 0
        keyJumps = 0
        lastGapTapAt = 0L
        lastScrollAt = 0L
        cycles = 0
        routeStage = 0
        lastRouteAt = 0L
        stallCount = 0
        noMoveCount = 0
        blindSwipes = 0
        lastSignature = 0
        switchClicks = 0
        rowAttempts = 0
        hintCount = 0
        lastHintAt = 0L
        lastLoggedState = ""
        passCount = 0
        reversed = false
        subPageClicks = 0
        lastSubClickAt = 0L
        lastStepAt = 0L
        screenClass = ""
        pairClickedAt = 0L
        recoveries = 0
        lastRecoveryAt = 0L
        armedAt = System.currentTimeMillis()
        lastProgressAt = armedAt
        armed.set(true)
        note("armed")
    }

    fun disarm() {
        if (armed.getAndSet(false)) {
            note("disarmed by ${NavLog.caller()}")
        }
    }

    fun isArmed(): Boolean = armed.get()

    private fun note(message: String) {
        Log.i(TAG, message)
        try {
            host?.log(message)
        } catch (_: Throwable) {
        }
    }

    /**
     * One bounded navigation pass. Returns true when an action was performed.
     */
    fun navigate(
        packageName: CharSequence?,
        root: AccessibilityNodeInfo?
    ): Boolean {
        if (!armed.get()) return false

        // The package must come from the window whose tree we read. The event
        // package can name Settings while rootInActiveWindow is still Horus,
        // and Horus's own "Wireless Debugging is enabled." text then looked
        // like the row (the tap landed inside Horus).
        val currentPackage = (root?.packageName ?: packageName)?.toString() ?: return false

        if (currentPackage !in allowedSettingsPackages) {
            logOnce("ignored package=$currentPackage (armed, waiting for Settings)")
            return false
        }

        val currentRoot = root ?: run {
            logOnce("no root window")
            return false
        }

        val now = System.currentTimeMillis()
        if (now - lastStepAt < MIN_STEP_INTERVAL_MS) {
            // Content-change events during a swipe: never throttle away a
            // pass that can already see the Wireless debugging row.
            val seen = try {
                WirelessDebuggingNodeMatcher.findWirelessRow(AccessibilityUiNode(currentRoot)) != null
            } catch (_: Throwable) { false }
            if (!seen || now - lastStepAt < 120L) return false
        }
        lastStepAt = now

        return try {
            step(AccessibilityUiNode(currentRoot), now)
        } catch (t: Throwable) {
            note("step failed: ${t.javaClass.simpleName} ${t.message}")
            false
        }
    }

    private fun recoverToDeveloperOptions(root: UiNode, now: Long) {
        if (now - lastRecoveryAt < 6_000L || recoveries >= MAX_RECOVERIES) return
        lastRecoveryAt = now
        recoveries++
        val ok = try {
            (recoveries % 2 == 1 && host?.openWirelessDebugging() == true) ||
                host?.openDeveloperOptions() == true
        } catch (_: Throwable) { false }
        note("recovery #$recoveries: reopened Developer options ok=$ok")
        resetAttempts("recovery")
    }

    private fun logOnce(state: String) {
        if (state != lastLoggedState) {
            lastLoggedState = state
            note(state)
        }
    }

    private fun step(root: UiNode, now: Long): Boolean {
        val matcher = WirelessDebuggingNodeMatcher
        passCount++
        captureConnectHint(matcher.allTexts(root))
        if (passCount <= 3 || passCount % 8 == 0) {
            note(
                "pass #$passCount list=${looksLikeDeveloperOptions(root)} " +
                    "switches=${matcher.countCheckable(root)} texts=" +
                    matcher.allTexts(root).take(25)
            )
        }

        // Every pass starts by re-detecting the screen. A new screen or a
        // long stall resets all attempt limits, so nothing stays stuck.
        val cls = classify(root)
        if (passCount > 20) {
            note("p#" + passCount + " cls=" + cls + " scrolls=" + scrollCount)
        }
        if (passCount <= 20) {
            note(
                "decision pass #$passCount cls=$cls enableOnly=$enableOnly " +
                    "wdRow=${matcher.findWirelessRow(root) != null} " +
                    "pairRow=${matcher.findByLabels(root, matcher.pairByCodeLabels, matcher.PAIR_BY_CODE_KEY) != null} " +
                    "devEntry=${matcher.findByLabels(root, DEVELOPER_OPTIONS_LABELS) != null}"
            )
        }
        if (cls != screenClass) {
            note("screen $screenClass -> $cls")
            dumpTree(root, "screen=$cls")
            screenClass = cls
            lastProgressAt = now
            lastRowTapAt = 0L
            resetAttempts("screen changed")
        } else if (now - lastProgressAt > STALL_RESET_MS) {
            lastProgressAt = now
            resetAttempts("no progress for ${STALL_RESET_MS / 1000}s")
            if (cls == "OTHER" || cls == "PAIR") recoverToDeveloperOptions(root, now)
        }

        // A tap on the row that changed nothing is worth saying out loud: it
        // means the row was found but the tap did not open it.
        if (lastRowTapAt != 0L && !rowTapVerified && now - lastRowTapAt > 2_500L) {
            rowTapVerified = true
            note("row tap had no effect after 2.5s, still $cls")
        }

        // 1. Pair with pairing code: the goal of navigation.
        val pairNode = matcher.findByLabels(
            root,
            matcher.pairByCodeLabels,
            matcher.PAIR_BY_CODE_KEY
        )
        if (enableOnly) {
            // Already on (pairing row, code dialog, or allow prompt visible)?
            if (cls == "PAIR" || cls == "CODE") {
                note("enable-only: Wireless debugging already on")
                host?.wirelessEnabled()
                return true
            }
        }
        if (cls == "CODE") {
            // The pairing dialog with its code is open: the extractor reads it.
            lastProgressAt = now
            return false
        }
        if (pairNode != null && now - pairClickedAt > 6_000L &&
            activate(pairNode, "pair-by-code")
        ) {
            // Stay armed until the code is delivered, so a dismissed dialog
            // is simply opened again.
            pairClickedAt = now
            return true
        }

        // 2. "Allow wireless debugging on this network?" prompt.
        val allow = matcher.findAllowButton(root)
        if (allow != null && allow.click()) {
            note("clicked Allow button")
            return true
        }

        // 3. The Wireless debugging row (Developer options). Once it is
        // visible, never scroll again: keep trying to open it.
        val wdNode = matcher.findWirelessRow(root)
        if (wdNode != null && passCount <= 40) {
            note("match: wireless row by rule=${matcher.lastRule} node=[${describe(wdNode)}]")
        } else if (wdNode == null && passCount <= 40) {
            note("no match for wireless row cls=$cls; nearest labels=" +
                matcher.allTexts(root).filter { it.contains("debug", true) || it.contains("wireless", true) || it.contains("wi-fi", true) }.take(8))
        }
        if (wdNode == null && cls == "SUB") {
            if (enableOnSubPage(root, now)) return true
            if (structuralPairRow(root, now)) return true
        }
        if (wdNode != null) {
            if (looksLikeDeveloperOptions(root)) {
                return openWirelessDebugging(root, wdNode)
            }
            // Sub page with Wireless debugging off: switch it on, then wait
            // for the pairing row (or the Allow prompt) to appear.
            if (enableOnSubPage(root, now)) return true
        }

        // 4. Wrong page (Settings home, System, About...): go to Developer options.
        val devEntry = matcher.findByLabels(root, DEVELOPER_OPTIONS_LABELS)
        if (devEntry != null && !looksLikeDeveloperOptions(root)) {
            val own = matcher.normalize(devEntry.text)
            if (DEVELOPER_OPTIONS_LABELS.any { matcher.normalize(it) == own } &&
                activate(devEntry, "developer-options-entry")
            ) {
                return true
            }
        }

        // 5a. Row not visible on the Developer options list: try the direct
        // routes first (no swipes), each once, each logged, then fall back to
        // scrolling. Chain: (1) Settings highlight-key jump, (2) direct
        // Wireless debugging activity, (3) small gesture swipes, (4) node
        // scroll actions on the list.
        if (cls == "DEVLIST" && wdNode == null && routeStage < 2 && now - lastRouteAt > 2_500L) {
            lastRouteAt = now
            // The key jump is tried up to 3 times (each time Settings gets
            // time to scroll and highlight the row by itself) before the
            // direct activity route is tried.
            val stage = if (keyJumps < 3) { keyJumps++; 0 } else routeStage++
            if (stage == 0 && keyJumps >= 3) routeStage = 1
            val ok = try {
                if (stage == 0) host?.openDeveloperOptionsAtWireless() == true
                else host?.openWirelessDebugging() == true
            } catch (_: Throwable) { false }
            note("route ${stage + 1}/4 ${if (stage == 0) "settings-highlight-key" else "direct-activity"} launched=$ok")
            if (ok) {
                lastScrollAt = now
                return true
            }
        }

        // The Wireless debugging row can be missing from the accessibility
        // tree (hidden or data-sensitive rows). Its neighbours are not: the
        // row sits directly above "Disable adb authorisation timeout". When
        // that anchor is visible, tap the middle of the gap above it.
        if (cls == "DEVLIST" && wdNode == null && gapTaps < 3 && now - lastGapTapAt > 2_500L) {
            val tap = gapRowTap(root)
            if (tap != null) {
                gapTaps++
                lastGapTapAt = now
                val ok = host?.tap(tap[0], tap[1]) == true
                note("gap tap: wireless row missing from tree, tapped gap above adb timeout row at ${tap[0]},${tap[1]} ok=$ok (try $gapTaps)")
                if (ok) return true
            }
        }

        // The debug app picker is never where we want to be.
        if (cls == "OTHER" && matcher.allTexts(root).any { matcher.normalize(it) == "select debug app" } &&
            now - lastRecoveryAt > 3_000L
        ) {
            note("on the debug app picker by mistake, going back to Developer options")
            recoverToDeveloperOptions(root, now)
            return true
        }

        // Nothing matched on the developer options list: dump what the list
        // actually exposes, once per screen, so a Samsung or OEM tree can be
        // read from the Event Log instead of guessed at.
        if (wdNode == null && looksLikeDeveloperOptions(root)) {
            dumpRows(root, cls)
        }

        // 5. Not visible yet: scroll the list in small steps, one at a time.
        // Wait for the previous scroll to settle so the next decision is made
        // on a fresh screen and a fast list never carries the row past us.
        // Settled means: at least 0.7 s since the last scroll AND the visible
        // texts unchanged for 0.5 s (or 2.5 s passed, so a live-updating
        // screen can never block navigation forever).
        val sigNow = WirelessDebuggingNodeMatcher.signature(root)
        if (sigNow != settleSig) {
            settleSig = sigNow
            settleSince = now
        }
        if (now - lastScrollAt < 350L) { logOnce("waiting: scroll lock (${now - lastScrollAt} ms since last scroll)"); return false }
        if (now - settleSince < 300L && now - lastScrollAt < 1_000L) { logOnce("waiting: screen still changing"); return false }
        val scrolled = scrollStep(root, now)
        if (!scrolled && (scrollCount >= MAX_SCROLLS || stallCount >= 6)) {
            recoverToDeveloperOptions(root, now)
        }
        return scrolled
    }

    @Volatile private var gapTaps = 0
    @Volatile private var keyJumps = 0
    @Volatile private var lastGapTapAt = 0L

    /** Centre of the empty gap above the adb authorisation timeout row, or null. */
    private fun gapRowTap(root: UiNode): IntArray? {
        val m = WirelessDebuggingNodeMatcher
        val rootB = root.bounds()
        data class T(val top: Int, val bottom: Int, val left: Int, val right: Int, val text: String)
        val items = ArrayList<T>()
        fun visit(n: UiNode?, d: Int) {
            if (n == null || d > 48) return
            val t = n.text?.trim().orEmpty()
            if (t.isNotEmpty()) {
                val b = n.bounds()
                if (b[2] > b[0] && b[3] > b[1] && b[0] >= 0 && b[2] <= rootB[2]) {
                    items.add(T(b[1], b[3], b[0], b[2], m.normalize(t)))
                }
            }
            for (i in 0 until n.childCount) visit(n.child(i), d + 1)
        }
        visit(root, 0)
        val anchor = items.firstOrNull {
            it.text.startsWith("disable adb author") && it.text.contains("timeout")
        } ?: return null
        val prevBottom = items.filter { it.bottom <= anchor.top && it.top > rootB[1] + 400 }
            .maxOfOrNull { it.bottom } ?: return null
        val gap = anchor.top - prevBottom
        if (gap < 60) return null
        val y = (prevBottom + anchor.top) / 2
        val x = (rootB[0] + rootB[2]) / 2
        return intArrayOf(x, y)
    }

    @Volatile private var rowAttempts = 0
    @Volatile private var structuralPairClicks = 0

    /**
     * Label-free fallback on the Wireless debugging page (switch on): after a
     * short stall, try the clickable text rows in order, each a bounded number
     * of times. Opening the wrong row is recovered by the stall logic.
     */
    private fun structuralPairRow(root: UiNode, now: Long): Boolean {
        if (now - lastProgressAt < 8_000L || structuralPairClicks >= 3) return false
        if (now - pairClickedAt < 6_000L) return false
        val rows = WirelessDebuggingNodeMatcher.clickableTextRows(root)
        val target = rows.getOrNull(structuralPairClicks) ?: return false
        structuralPairClicks++
        pairClickedAt = now
        note("structural pair row attempt #$structuralPairClicks")
        return target.click()
    }

    private fun enableOnSubPage(root: UiNode, now: Long): Boolean {
        val off = WirelessDebuggingNodeMatcher.uncheckedSwitches(root)
        if (off.isEmpty()) {
            logOnce("sub page: switch already on, waiting for pairing row")
            if (enableOnly) {
                host?.wirelessEnabled()
                return true
            }
            return false
        }
        if (subPageClicks >= 4 || now - lastSubClickAt < 2500L) return false
        subPageClicks++
        lastSubClickAt = now
        val target = off[0]
        val ok = target.forceClick() ||
            WirelessDebuggingNodeMatcher.clickableAncestor(target)?.click() == true ||
            run {
                val b = target.bounds()
                b[2] > b[0] && b[3] > b[1] &&
                    host?.tap((b[0] + b[2]) / 2, (b[1] + b[3]) / 2) == true
            }
        note("sub page: switch was off, turning on attempt=$subPageClicks ok=$ok")
        return ok
    }

    private fun describe(node: UiNode): String {
        val b = node.bounds()
        return "text=${node.text} desc=${node.contentDescription} id=${node.viewId} " +
            "class=${node.className} clickable=${node.isClickable} " +
            "enabled=${node.isEnabled} bounds=${b.joinToString(",")}"
    }

    private fun openWirelessDebugging(root: UiNode, wdNode: UiNode): Boolean {
        val matcher = WirelessDebuggingNodeMatcher
        val attempt = rowAttempts++

        if (attempt == 0) {
            val chain = StringBuilder()
            var current: UiNode? = wdNode
            var depth = 0
            while (current != null && depth < 8) {
                chain.append("[").append(describe(current)).append("] ")
                current = current.parent
                depth++
            }
            note("Wireless debugging row found; chain: $chain")
            note("all texts: " + matcher.allTexts(root).take(60))
        }

        if (attempt >= 12) {
            logOnce("row attempts exhausted")
            val b = (matcher.clickableAncestor(wdNode) ?: wdNode).bounds()
            host?.highlight(b[0], b[1], b[2], b[3])
            return false
        }

        val clickable = matcher.clickableAncestor(wdNode)

        // showOnScreen() makes Settings scroll the list. Only ask for it when
        // the row is really cut off, otherwise the list moves under the tap
        // and the user sees a scroll for nothing.
        val rb = wdNode.bounds()
        val rootB = root.bounds()
        val fullyVisible = rb[2] > rb[0] && rb[3] > rb[1] &&
            rb[1] >= rootB[1] && rb[3] <= rootB[3] && rb[0] >= rootB[0] && rb[2] <= rootB[2]
        if (!fullyVisible) {
            note("row attempt $attempt row cut off rowBounds=${rb.joinToString(",")} root=${rootB.joinToString(",")}: showOnScreen")
            wdNode.showOnScreen()
        } else if (attempt == 0) {
            note("row fully visible rowBounds=${rb.joinToString(",")} root=${rootB.joinToString(",")}: tapping without scrolling")
        }

        val ok = when (attempt % 3) {
            0 -> {
                // Every clickable ancestor, nearest first.
                var current: UiNode? = wdNode
                var clicked = false
                var depth = 0
                while (current != null && depth <= WirelessDebuggingNodeMatcher.MAX_DEPTH) {
                    // A checkable node is the on/off switch: never click it here.
                    if (!current.isCheckable && current.click()) {
                        clicked = true
                        break
                    }
                    current = current.parent
                    depth++
                }
                note("row attempt $attempt ancestor-click ok=$clicked")
                clicked
            }
            1 -> {
                // The row's own centre first: the label node sits inside the
                // preference row, so its centre is a safe point even when the
                // row itself is not the clickable node.
                val own = wdNode.bounds()
                val ancestor = clickable?.bounds()
                val b = if (own[2] > own[0] && own[3] > own[1]) own else (ancestor ?: own)
                val tapped =
                    b[2] > b[0] && b[3] > b[1] &&
                        host?.tap((b[0] + b[2]) / 2, (b[1] + b[3]) / 2) == true
                if (tapped) {
                    lastRowTapAt = System.currentTimeMillis()
                    rowTapVerified = false
                }
                note(
                    "row attempt $attempt gesture-tap ok=$tapped rowBounds=${own.joinToString(",")} " +
                        "ancestorBounds=${ancestor?.joinToString(",") ?: "-"}"
                )
                tapped
            }
            else -> {
                var current: UiNode? = wdNode
                var forced = false
                var depth = 0
                while (current != null && depth <= 6 && !forced) {
                    forced = current.forceClick()
                    current = current.parent
                    depth++
                }
                note("row attempt $attempt force-click ok=$forced")
                forced
            }
        }

        if (attempt == 5 || attempt == 11) {
            host?.toast("Tap \"Wireless debugging\"")
            val b = (clickable ?: wdNode).bounds()
            host?.highlight(b[0], b[1], b[2], b[3])
        }
        return ok
    }

    /** Click strategies: node click, ancestor click, then a gesture tap. */
    private fun activate(node: UiNode, what: String): Boolean {
        if (node.click()) {
            note("clicked $what (node)")
            return true
        }

        val ancestor = WirelessDebuggingNodeMatcher.clickableAncestor(node)
        if (ancestor != null && ancestor.click()) {
            note("clicked $what (ancestor)")
            return true
        }

        val b = (ancestor ?: node).bounds()
        if (b[2] > b[0] && b[3] > b[1]) {
            val tapped = host?.tap((b[0] + b[2]) / 2, (b[1] + b[3]) / 2) == true
            note("tapped $what by gesture ok=$tapped bounds=${b.joinToString(",")}")
            if (tapped) return true
            host?.highlight(b[0], b[1], b[2], b[3])
        }
        return false
    }

    /**
     * Last resort when every automatic route failed: tell the user plainly
     * what to do by hand. The navigator stays armed, so the moment the row
     * is visible (or the user opens it) the normal logic continues.
     */
    private fun guided(now: Long) {
        if (now - lastGuidedAt < 15_000L) return
        lastGuidedAt = now
        note("guided fallback: all automatic routes failed, asking the user to scroll to Wireless debugging and tap it")
        host?.toast("Scroll to \"Wireless debugging\" and tap it. Horus will continue from there.")
    }

    /**
     * Logs what a screen actually exposes, once per screen class: text,
     * content description, clickable flag and bounds. Navigation failures on
     * an OEM build are almost always a structure difference, and this is the
     * evidence that names it.
     */
    private val ipPortRegex = Regex("(?<![\\d.])(\\d{1,3}(?:\\.\\d{1,3}){3}):(\\d{4,5})(?!\\d)")
    private var lastHintPort = 0

    /**
     * Reads the "IP address and port" row of the Wireless debugging screen.
     * The value is only a candidate for the connect step, which probes it
     * before use. The pairing dialog shows a port too; it fails the probe and
     * is ignored.
     */
    private fun captureConnectHint(texts: List<String>) {
        for (t in texts) {
            if (!t.contains(':')) continue
            val m = ipPortRegex.find(t) ?: continue
            val port = m.groupValues[2].toIntOrNull() ?: continue
            if (port != lastHintPort) {
                lastHintPort = port
                AdbConnectHint.setPort(port)
                note("connect hint: port " + port + " read from the screen")
            }
            return
        }
    }

    /** Full node dump (class, text, desc, id, flags, bounds), in chunks of 12 lines. */
    private fun dumpTree(root: UiNode, tag: String) {
        val rows = ArrayList<String>()
        fun visit(node: UiNode?, depth: Int) {
            if (node == null || depth > 30 || rows.size >= 90) return
            val text = node.text?.trim().orEmpty()
            val desc = node.contentDescription?.trim().orEmpty()
            val interesting = text.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isScrollable
            if (interesting) {
                rows.add(
                    "d$depth ${node.className?.toString()?.substringAfterLast('.')} " +
                        "t=${text.ifEmpty { "-" }} c=${desc.ifEmpty { "-" }} " +
                        "id=${node.viewId?.substringAfter("id/") ?: "-"} " +
                        "clk=${node.isClickable} en=${node.isEnabled} scr=${node.isScrollable} " +
                        node.bounds().joinToString(",")
                )
            }
            for (i in 0 until node.childCount) visit(node.child(i), depth + 1)
        }
        visit(root, 0)
        rows.chunked(12).forEachIndexed { i, c -> note("tree dump $tag part ${i + 1}: " + c.joinToString(" ; ")) }
    }

    private fun dumpRows(root: UiNode, cls: String) {
        if (rowDumpedFor == cls) return
        rowDumpedFor = cls
        val rows = ArrayList<String>()
        fun visit(node: UiNode?, depth: Int) {
            if (node == null || depth > WirelessDebuggingNodeMatcher.MAX_DEPTH || rows.size >= 40) return
            val text = node.text?.trim().orEmpty()
            val desc = node.contentDescription?.trim().orEmpty()
            if (text.isNotEmpty() || desc.isNotEmpty()) {
                val b = node.bounds()
                rows.add(
                    "${text.ifEmpty { "-" }}|${desc.ifEmpty { "-" }}|" +
                        "clk=${node.isClickable}|${b.joinToString(",")}"
                )
            }
            for (i in 0 until node.childCount) visit(node.child(i), depth + 1)
        }
        visit(root, 0)
        note("row dump ($cls) count=${rows.size}: " + rows.joinToString(" ; "))
    }

    private fun rowsSummary(root: UiNode): String {
        val m = WirelessDebuggingNodeMatcher
        val rows = mutableListOf<String>()
        fun visit(n: UiNode?, d: Int) {
            if (n == null || d > WirelessDebuggingNodeMatcher.MAX_DEPTH) return
            val t = n.text?.trim().orEmpty()
            val c = n.contentDescription?.trim().orEmpty()
            if (t.isNotEmpty() || c.isNotEmpty()) {
                val id = n.viewId?.substringAfter("id/").orEmpty()
                rows.add(
                    buildString {
                        append(t)
                        if (c.isNotEmpty() && c != t) append(" {").append(c).append("}")
                        if (id.isNotEmpty()) append(" #").append(id)
                        if (n.isCheckable) append(if (n.isChecked) " [on]" else " [off]")
                    }
                )
            }
            for (i in 0 until n.childCount) visit(n.child(i), d + 1)
        }
        visit(root, 0)
        return "rows(${rows.size})=" + rows.take(40) + " switches=" + m.countCheckable(root)
    }

    private fun scrollStep(root: UiNode, now: Long): Boolean {
        val signature = WirelessDebuggingNodeMatcher.signature(root)
        val movedSinceLastScroll = signature != lastSignature
        if (movedSinceLastScroll) {
            stallCount = 0
            noMoveCount = 0
            blindSwipes = 0
        } else if (scrollCount > 0) {
            stallCount++
            noMoveCount++
            // The last scroll did not move the list: change the method
            // (accessibility action, small gesture, larger gesture) instead of
            // repeating the one that does nothing on this device.
            scrollMethod = (scrollMethod + 1) % 3
            note("scroll did not move the list, next method=" + scrollMethod + " (0=node action,1=small swipe,2=large swipe)")
        }
        lastSignature = signature

        if (now - armedAt > HINT_AFTER_MS && now - lastHintAt > HINT_AFTER_MS && hintCount < 3) {
            hintCount++
            lastHintAt = now
            host?.toast("Scroll down and tap \"Wireless debugging\"")
        }

        // Nothing moved after a scroll: either the list ends here or the
        // screen does not scroll at all. Try the other direction once, then
        // stop. Swiping over a screen that never changes is what the user
        // sees as the app scrolling on nothing.
        if (noMoveCount >= 6) {
            if (cycles == 0 && !reversed) {
                cycles++
                reversed = true
                stallCount = 0
                noMoveCount = 0
                note("nothing moved on scroll: trying the other direction once")
            } else {
                val stuckOn = WirelessDebuggingNodeMatcher.bestScrollable(root)
                val stuckDesc = if (stuckOn == null) "none" else describe(stuckOn)
                logOnce("screen did not move on scroll, stopping the scroll search scrollable=$stuckDesc")
                guided(now)
                return false
            }
        }

        if (stallCount >= 6) {
            // End of the list in this direction without the row: turn around
            // and walk back in small steps, one round trip at most.
            cycles++
            if (cycles > 1) {
                logOnce("list exhausted without the row after $cycles turns")
                guided(now)
                return false
            }
            reversed = !reversed
            stallCount = 0
            note("edge reached without the row (turn #$cycles), now scrolling ${if (reversed) "up" else "down"}")
        }

        if (scrollCount >= MAX_SCROLLS) {
            logOnce("scroll limit reached")
            guided(now)
            return false
        }

        val scrollable = WirelessDebuggingNodeMatcher.bestScrollable(root)

        // The row is somewhere in this tree: opening it is the job, not
        // scrolling past it.
        if (WirelessDebuggingNodeMatcher.findWirelessRow(root) != null) {
            logOnce("row is visible on this screen, not scrolling")
            return false
        }

        // No scrollable container on this screen. One blind swipe to be sure,
        // then stop instead of swiping a static page over and over.
        if (scrollable == null) {
            if (blindSwipes >= 1) {
                logOnce("no scrollable content on this screen, stopping the scroll search")
                guided(now)
                return false
            }
            blindSwipes++
        }

        note(
            "scroll reason: wdRow=null cls=$screenClass scrollable=" +
                (scrollable?.let { describe(it) } ?: "none") +
                " reversed=$reversed cycles=$cycles scrollCount=$scrollCount " +
                "texts=" + WirelessDebuggingNodeMatcher.allTexts(root).take(40)
        )
        scrollCount++
        val forward = !reversed
        // Small gesture steps first (a page-sized scroll can jump over the
        // row); the accessibility scroll action only as a fallback.
        // Every step is a small gesture (about 22% of the screen height), so
        // consecutive screens overlap by roughly 78% and no row can pass
        // unseen. The page-sized accessibility scroll is used only when the
        // gesture could not be dispatched at all.
        // After two full round trips of gestures, alternate to node scroll actions.
        // Accessibility scroll action first (no coordinates, works in any
        // size, density, orientation); a gesture only when the action fails.
        val method = scrollMethod
        val nodeOk = method == 0 &&
            (if (forward) scrollable?.scrollForward() == true else scrollable?.scrollBackward() == true)
        val ok = when {
            nodeOk -> true
            method == 2 && forward -> host?.swipeUp() == true
            else -> host?.swipeSmall(forward) == true
        }
        lastScrollAt = now

        note(
            "scroll #$scrollCount dir=${if (forward) "down" else "up"} via=${if (nodeOk) "node-action" else if (method == 2 && forward) "large-swipe" else "small-swipe"} stall=$stallCount ok=$ok " +
                "scrollable=${scrollable?.className} " + rowsSummary(root)
        )
        return ok
    }

    /** Adapter from AccessibilityNodeInfo to the JVM-testable UiNode. */
    internal class AccessibilityUiNode(
        private val node: AccessibilityNodeInfo
    ) : UiNode {
        override val text: String? get() = node.text?.toString()
        override val contentDescription: String? get() = node.contentDescription?.toString()
        override val viewId: String? get() = node.viewIdResourceName
        override val className: String? get() = node.className?.toString()
        override val isClickable: Boolean get() = node.isClickable
        override val isEnabled: Boolean get() = node.isEnabled
        override val isScrollable: Boolean get() = node.isScrollable
        override val isCheckable: Boolean get() = node.isCheckable
        override val isChecked: Boolean get() = node.isChecked
        override val childCount: Int get() = node.childCount
        override val parent: UiNode?
            get() = node.parent?.let { AccessibilityUiNode(it) }

        override fun child(index: Int): UiNode? =
            node.getChild(index)?.let { AccessibilityUiNode(it) }

        override fun bounds(): IntArray {
            val r = Rect()
            node.getBoundsInScreen(r)
            return intArrayOf(r.left, r.top, r.right, r.bottom)
        }

        override fun click(): Boolean =
            node.isClickable && node.isEnabled &&
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        override fun scrollForward(): Boolean =
            node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)

        override fun forceClick(): Boolean =
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        override fun showOnScreen(): Boolean =
            node.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id
            )

        override fun scrollBackward(): Boolean =
            node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)

        override fun scrollDown(): Boolean =
            node.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            )
    }
}
