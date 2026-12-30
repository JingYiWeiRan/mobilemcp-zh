package labs.magi.mobilemcp

import android.animation.LayoutTransition
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Which hub actions count as "the agent is operating the phone" for the on-screen
 * indicator. Pure status queries are excluded so idle polling does not flash it.
 */
object ControlActions {
    private val exact = setOf(
        "shell.run",
        "mailbox.list",
        "notifications.list",
        "notifications.open", "notifications.act", "notifications.dismiss",
        "device.batch",
    )
    private val prefixes = listOf("screen.", "interact.", "apps.", "system.")

    fun isControlAction(action: String): Boolean =
        action in exact || prefixes.any { action.startsWith(it) }

    /**
     * Reads prompt too (owner asked to see 读取 as well): notifications.list
     * shows 读取通知/读取验证码 and screen.* shows 查看屏幕. The one silent
     * exception is the otpPermission status check, like device.status/info.
     */
    fun isControlAction(action: String, params: org.json.JSONObject): Boolean =
        isControlAction(action) &&
            !(action == "notifications.list" && params.optBoolean("otpPermission", false))
}

/**
 * When the fake island must yield to the real system island: a verification
 * code or incoming call is shown by vivo's atomic island in the same spot,
 * and our pill would cover it (owner could not read his own codes).
 */
object IslandYield {
    const val YIELD_MS = 8_000L

    fun shouldYield(category: String?, hasFullScreenIntent: Boolean, hasOtp: Boolean): Boolean =
        hasOtp || hasFullScreenIntent ||
            category == android.app.Notification.CATEGORY_CALL ||
            category == android.app.Notification.CATEGORY_ALARM

    fun isSuppressed(nowMs: Long, suppressUntilMs: Long): Boolean = nowMs < suppressUntilMs
}

/** Pure positioning maths for the fake island, kept testable. */
object IslandPosition {
    /** Owner-tuned defaults (v0.6.18): 30dp tall, 6dp below centre row, 240dp wide. */
    const val DEFAULT_HEIGHT_DP = 30
    const val DEFAULT_OFFSET_Y_DP = 6
    const val PILL_WIDTH_DP = 240
    const val PILL_MIN_WIDTH_DP = 120

    /**
     * Horizontal placement is NOT computed here: the overlay window uses
     * Gravity.TOP or Gravity.CENTER_HORIZONTAL, so WindowManager keeps the
     * wrap-content window's centre on the screen centre at every width —
     * including mid-animation while the pill expands/shrinks. (The old
     * cutout-centre x maths put the pill off-centre whenever the punch
     * hole was not centred, and width changes grew rightward between
     * reposition callbacks.) params.x is then purely the owner's optional
     * calibration offset, 0 by default = strictly centred.
     *
     * Vertical origin (px) that puts the pill centre on [centreY] (cutout
     * centre row / status-bar mid-height) plus calibration. Allow a few px
     * above the top edge so a tall pill can centre on a short status bar
     * instead of hanging below it; never fully off-screen.
     */
    fun windowY(centreY: Int, pillCentreInWindowY: Int, offsetYPx: Int): Int =
        (centreY - pillCentreInWindowY + offsetYPx).coerceAtLeast(-pillCentreInWindowY / 2)

    /**
     * Default pill height (dp) from the status-bar height: the real island
     * sits inside the status-bar row, about as tall as the clock text, so
     * ~86% of the bar height, clamped to a sane range. Owner can override
     * with an explicit dp value in settings.
     */
    fun defaultHeightDp(statusBarDp: Int): Int =
        (statusBarDp * 86 / 100).coerceIn(22, 32)
}

/**
 * Cutout avoidance inside the pill (pure maths, testable). The pill stays
 * strictly screen-centred; inside it, content splits around the camera
 * punch hole like the real island: badge/status in the left segment,
 * intent + takeover button in the right segment, and the cutout area is
 * plain black pill so the hole blends in. No text ever sits under the hole.
 * All values px, x relative to the pill's left edge.
 */
object CutoutLayout {
    data class Segments(
        /** Right edge the left segment (badge) must not cross. */
        val leftLimit: Int,
        /** Left edge where the right segment (intent/button) may start. */
        val rightStart: Int,
        /** False when the hole is too far left to fit the badge beside it. */
        val badgeFitsLeft: Boolean,
    )

    fun segments(
        screenWidthPx: Int,
        pillWidthPx: Int,
        cutoutLeftPx: Int,
        cutoutRightPx: Int,
        marginPx: Int,
        badgeEndPx: Int,
    ): Segments {
        val pillLeft = (screenWidthPx - pillWidthPx) / 2
        val cutL = cutoutLeftPx - pillLeft
        val cutR = cutoutRightPx - pillLeft
        return Segments(
            leftLimit = cutL - marginPx,
            rightStart = cutR + marginPx,
            badgeFitsLeft = badgeEndPx <= cutL - marginPx,
        )
    }
}


/**
 * Adaptive pill sizing (v0.6.19): width follows content (150..240dp),
 * badge hugs the cutout's left edge and intent hugs its right edge —
 * the two segments cluster around the hole instead of pinning to the
 * pill ends with a big empty black middle. Pill stays screen-centred,
 * so width = 2 * max(left extent, right extent) from screen centre.
 */
object IslandLayout {
    data class Plan(val pillWidthPx: Int, val pillLeftPx: Int, val badgeStartPx: Int, val labelStartPx: Int, val labelWidthPx: Int)
    /** Native atomic island proportions (owner reference): pill ~45% of screen
     * width, rounded-square icon at the left end, short status text at the
     * right end, black middle wrapping the cutout. Centred on the cutout. */
    fun plan(screenWidthPx:Int, cutoutLeftPx:Int?, cutoutRightPx:Int?, offsetXPx:Int,
             badgePx:Int, textPx:Int, marginPx:Int, padPx:Int, minWidthPx:Int, maxWidthPx:Int): Plan {
        val w = (screenWidthPx * 45 / 100).coerceIn(minWidthPx, maxWidthPx)
        val centre = if (cutoutLeftPx!=null && cutoutRightPx!=null) (cutoutLeftPx+cutoutRightPx)/2 else screenWidthPx/2
        val pillLeft = centre - w/2 + offsetXPx
        val badgeStart = padPx/2
        val labelW = minOf(textPx, w - badgeStart - badgePx - marginPx - padPx).coerceAtLeast(1)
        val labelStart = w - padPx - labelW
        return Plan(w, pillLeft, badgeStart, labelStart, labelW)
    }
    /** Native island keeps the full text and scrolls it inside the pill
     * (marquee) when it does not fit, instead of truncating. */
    fun shortIntent(text:String): String = text
}

/**
 * Fake atomic island: a black pill hugging the status-bar camera cutout
 * while hub control actions arrive, showing the current intent (what the
 * agent is doing, e.g. 打开支付宝 / 点击「我的」) next to the M badge and
 * status dot, with the takeover/hand-back button inside the pill. The real
 * vivo atomic island is package-whitelist gated (verified on device: full
 * superx protocol is silently ignored for this app), so this overlay mimics
 * its look and motion instead — elastic expand on appear, cross-fade on
 * intent change, shrink away [HIDE_DELAY_MS] after the last action. Uses
 * TYPE_ACCESSIBILITY_OVERLAY; not focusable, wrap-content so only the pill
 * itself (mostly the button) intercepts touches. Connection status and the
 * permanent takeover entry live in the shade via [StatusNotification],
 * which still carries the superx extras (harmless if ignored).
 */
class ControlIndicator(private val svc: MobileAccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var view: View? = null
    /** Pill currently shrinking away; a new pulse must not stack a second window over it (flicker). */
    private var shrinkingView: View? = null
    private var islandView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var badgeView: View? = null
    private var widthAnimator: ValueAnimator? = null
    private var lastPlan: IslandLayout.Plan? = null
    private var dot: View? = null
    private var dotBackground: GradientDrawable? = null
    private var breathing: ObjectAnimator? = null
    private var generation = 0
    @Volatile private var controlling = false
    /** While in the future, the pill stays hidden so the real island can show codes/calls. */
    @Volatile private var suppressUntilMs = 0L
    private val hideRunnable = Runnable {
        controlling = false
        removeView()
        StatusNotification.endControl(svc)
    }

    init {
        // No always-on floating window: connection status lives in the
        // persistent shade notification; this capsule is temporary.
        StatusNotification.refresh(svc)
    }

    /**
     * Toggle user takeover from the button beside the capsule or the app
     * UI. While taken over the Dispatcher rejects control actions and the
     * shade notification carries the hand-back button.
     */
    fun setTakeover(on: Boolean) = TakeoverController.set(svc, on)

    /**
     * Yield to the real atomic island: hide immediately (no shrink animation
     * lingering over the code) and stay hidden [IslandYield.YIELD_MS], even
     * if control actions keep arriving. Safe from any thread.
     */
    fun yieldToSystemIsland() {
        suppressUntilMs = System.currentTimeMillis() + IslandYield.YIELD_MS
        handler.post {
            handler.removeCallbacks(hideRunnable)
            controlling = false
            removeView(animated = false)
            StatusNotification.endControl(svc)
        }
    }

    private fun suppressed(): Boolean =
        IslandYield.isSuppressed(System.currentTimeMillis(), suppressUntilMs)

    /** Rebuild the pill (height changed) and show it as a preview. */
    fun previewIsland() {
        suppressUntilMs = 0L // owner explicitly previewing in-app
        handler.post {
            handler.removeCallbacks(hideRunnable)
            removeView(animated = false)
            showNotice("仿岛位置预览")
        }
    }

    /** Re-apply position after the owner changes calibration offsets. */
    fun refreshPosition() {
        handler.post {
            val v = view ?: return@post
            val params = windowParams ?: return@post
            label?.let { lastPlan = planFor(it.text.toString(), it) }
            applyPosition(v, params)
            try {
                svc.getSystemService(WindowManager::class.java).updateViewLayout(v, params)
            } catch (_: Exception) {
                // Window is going away; the next pulse rebuilds it positioned.
            }
        }
    }

    /** Apply a takeover change to the overlay (called by [TakeoverController]). */
    fun applyTakeover(on: Boolean) {
        handler.post {
            handler.removeCallbacks(hideRunnable)
            controlling = false
            if (on && !suppressed()) {
                svc.cursor.dismiss()
                // Brief confirmation row, then it hides like any other
                // capsule; hand-back stays in the shade notification.
                showTakeover()
                handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
            } else {
                removeView(animated = true)
            }
            StatusNotification.refresh(svc)
        }
    }

    private fun showTakeover() {
        if (view == null) addView(TakeoverState.capsuleText(true, ""))
        setDot(takeover = true)
        setButton(takeover = true)
        setLabel(TakeoverState.capsuleText(true, ""))
    }

    /** Takeover lives in the shade notification; the island shows intent only. */
    private fun setButton(takeover: Boolean) {}

    /** Show the capsule with [intent] (or update its text) and restart the auto-hide timer. Safe from any thread. */
    fun pulse(intent: String) {
        if (Prefs.takeover(svc)) return
        if (suppressed()) {
            // Yielding to the real island (code/call): shade status only.
            StatusNotification.showIntent(svc, intent)
            return
        }
        handler.post {
            if (suppressed()) return@post
            handler.removeCallbacks(hideRunnable)
            controlling = true
            if (view == null) addView(intent)
            setDot(takeover = false)
            setButton(takeover = false)
            setLabel(intent)
            if (view != null) handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
        }
        StatusNotification.showIntent(svc, intent)
    }

    /**
     * Brief capsule notice for events the owner should see (e.g. 验证码已转发
     * 给智能体 — act only, never the code). Shows even while taken over.
     */
    fun showNotice(text: String) {
        if (suppressed()) return
        handler.post {
            if (suppressed()) return@post
            handler.removeCallbacks(hideRunnable)
            if (view == null) addView(text)
            val takeover = Prefs.takeover(svc)
            setDot(takeover = takeover)
            setButton(takeover = takeover)
            setLabel(text)
            if (view != null) handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
        }
    }

    /**
     * 询问 mode prompt: show an approval card under the island and block the
     * calling (action) thread until the owner taps 允许/拒绝 or it times out.
     * Returns true only on explicit approval.
     */
    fun requestApproval(intent: String): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicBoolean(false)
        suppressUntilMs = 0L // the owner must see this prompt
        handler.post {
            handler.removeCallbacks(hideRunnable)
            if (view == null) addView("请求控制手机")
            setDot(takeover = false)
            setLabel("请求控制手机")
            val wm = svc.getSystemService(WindowManager::class.java)
            fun cardButton(text: String, primary: Boolean, onClick: () -> Unit) = Button(svc).apply {
                this.text = text
                textSize = 15f
                isAllCaps = false
                setTextColor(if (primary) Color.WHITE else Color.rgb(0xE8, 0xEC, 0xF2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (primary) Color.rgb(0xFF, 0x6B, 0x35) else Color.rgb(0x26, 0x2A, 0x33))
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                setOnClickListener { onClick() }
            }
            val card = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(16))
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.rgb(0x1C, 0x1E, 0x24))
                    setStroke(dp(1), Color.argb(0x33, 0xFF, 0xFF, 0xFF))
                }
                addView(TextView(svc).apply {
                    text = "智能体请求控制手机"
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(0xF2, 0xF4, 0xF8))
                })
                addView(TextView(svc).apply {
                    text = "想先$intent。允许后本次会话内自动操作，3 分钟没操作自动关闭，下次再问。"
                    textSize = 13.5f
                    setTextColor(Color.rgb(0x9A, 0xA3, 0xB2))
                    setPadding(0, dp(6), 0, dp(14))
                })
                addView(LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(cardButton("拒绝", false) { result.set(false); latch.countDown() })
                    addView(View(svc).apply { layoutParams = LinearLayout.LayoutParams(dp(10), 1) })
                    addView(cardButton("允许", true) { result.set(true); latch.countDown() })
                })
            }
            val params = WindowManager.LayoutParams(
                dp(320), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(Prefs.islandOffsetY(svc) + Prefs.islandHeightDp(svc).let { if (it == 0) 30 else it } + 14)
            }
            try {
                wm.addView(card, params)
                card.alpha = 0f; card.translationY = -dp(8).toFloat()
                card.animate().alpha(1f).translationY(0f).setDuration(240).start()
                Thread {
                    latch.await(APPROVAL_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    handler.post {
                        try { wm.removeView(card) } catch (_: Exception) {}
                        handler.postDelayed(hideRunnable, HIDE_DELAY_MS)
                    }
                }.start()
            } catch (_: Exception) {
                latch.countDown()
            }
        }
        latch.await(APPROVAL_TIMEOUT_MS + 2_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        return result.get()
    }

    /** Remove the capsule immediately, e.g. when the service unbinds. Safe from any thread. */
    fun dismiss() {
        val work = Runnable {
            handler.removeCallbacks(hideRunnable)
            controlling = false
            removeView(animated = false)
            StatusNotification.endControl(svc)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) work.run() else handler.post(work)
    }

    private fun addView(initialText: String = "操作手机") {
        shrinkingView?.let { old ->
            old.animate().cancel()
            try { svc.getSystemService(WindowManager::class.java).removeView(old) } catch (_: Exception) {}
            shrinkingView = null
        }
        val capsule = buildCapsule(initialText)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Strictly screen-centred horizontally: WindowManager centres
            // the wrap-content window, so the pill centre stays on the
            // screen centre at every width, animation frames included.
            // params.x/y are then just calibration offsets (x default 0).
            gravity = Gravity.TOP or Gravity.START
        }
        windowParams = params
        applyPosition(capsule, params)
        capsule.addOnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            // Scale about the pill centre so expand/shrink never drifts.
            v.pivotX = lastPlan?.let { dp(12) + it.pillWidthPx/2f } ?: ((right-left)/2f)
            v.pivotY = (bottom - top) / 2f
            if (bottom - top != oldBottom - oldTop) {
                val p = windowParams
                if (view === v && p != null) {
                    applyPosition(v, p)
                    try {
                        svc.getSystemService(WindowManager::class.java).updateViewLayout(v, p)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        try {
            svc.getSystemService(WindowManager::class.java).addView(capsule, params)
            view = capsule
            generation++
            // Elastic expand from a small pill around the cutout, island-style.
            capsule.alpha = 0f
            capsule.scaleX = 0.45f
            capsule.scaleY = 0.75f
            capsule.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(340)
                .setInterpolator(OvershootInterpolator(1.1f)).start()
        } catch (e: Exception) {
            // Service is going away or the window token is stale; the next pulse retries.
            view = null
        }
    }

    private fun removeView(animated: Boolean = true) {
        val current = view ?: return
        view = null
        islandView = null
        windowParams = null
        label?.animate()?.cancel()
        label = null
        badgeView = null
        widthAnimator?.cancel(); widthAnimator = null
        dot = null
        dotBackground = null
        breathing?.cancel()
        breathing = null
        val gen = ++generation
        var detached = false
        val detach = {
            if (!detached) {
                detached = true
                if (shrinkingView === current) shrinkingView = null
                // Invisible before detach: no alpha snap-back frame.
                current.visibility = View.INVISIBLE
                try {
                    svc.getSystemService(WindowManager::class.java).removeView(current)
                } catch (e: Exception) {
                    // Already detached (e.g. service died first).
                }
            }
        }
        if (animated) {
            shrinkingView = current
            // Stop layout transitions redrawing mid-shrink (flicker source).
            (current as? FrameLayout)?.getChildAt(0)?.let { (it as? FrameLayout)?.layoutTransition = null }
            current.animate().cancel()
            current.animate().alpha(0f).scaleX(0.5f).scaleY(0.75f).setDuration(200)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { if (generation == gen) detach() }
                .start()
            // Safety: never leave a faded ghost window behind.
            handler.postDelayed({ if (generation == gen) detach() }, 400)
        } else {
            detach()
        }
    }

    /** Cross-fade the label on intent changes; width animates via LayoutTransition. */
    private fun setLabel(rawText: String) {
        val text = IslandLayout.shortIntent(rawText)
        val l = label ?: return
        if (l.text.toString() == text) return
        relayoutFor(text)
        l.animate().alpha(0.35f).setDuration(90).withEndAction {
            l.text = text
            l.isSelected = true
            l.animate().alpha(1f).setDuration(140).start()
        }.start()
    }

    /** Animate pill width + segment positions to fit [text]; centre fixed by gravity. */
    private fun relayoutFor(text: String) {
        val island = islandView ?: return
        val l = label ?: return
        val badge = badgeView ?: return
        val plan = planFor(text, l)
        val fromW = island.layoutParams.width
        val fromBadge = (badge.layoutParams as FrameLayout.LayoutParams).marginStart
        val fromLabel = (l.layoutParams as FrameLayout.LayoutParams).marginStart
        val fromLabelW = l.layoutParams.width
        val fromX = windowParams?.x ?: 0
        lastPlan = plan
        widthAnimator?.cancel()
        widthAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                fun mix(f: Int, to: Int) = (f + (to - f) * t).toInt()
                island.layoutParams = island.layoutParams.apply { width = mix(fromW, plan.pillWidthPx) }
                badge.layoutParams = (badge.layoutParams as FrameLayout.LayoutParams).apply { marginStart = mix(fromBadge, plan.badgeStartPx) }
                l.layoutParams = (l.layoutParams as FrameLayout.LayoutParams).apply {
                    marginStart = mix(fromLabel, plan.labelStartPx); width = mix(fromLabelW, plan.labelWidthPx)
                }
                island.requestLayout()
                windowParams?.let { wp -> wp.x = mix(fromX, plan.pillLeftPx - dp(12))
                    try { svc.getSystemService(WindowManager::class.java).updateViewLayout(view, wp) } catch (_: Exception) {} }
            }
            start()
        }
    }

    private fun planFor(text: String, l: TextView): IslandLayout.Plan {
        val heightDp = islandHeightDp()
        val screenW = svc.resources.displayMetrics.widthPixels
        val cutout = cutoutRect()
        val textPx = l.paint.measureText(text).toInt()
        return IslandLayout.plan(
            screenWidthPx = screenW,
            cutoutLeftPx = cutout?.left, cutoutRightPx = cutout?.right,
            offsetXPx = (Prefs.islandOffsetX(svc) * svc.resources.displayMetrics.density).toInt(),
            badgePx = dp(heightDp - 8), textPx = textPx,
            marginPx = dp(7), padPx = dp(10),
            minWidthPx = dp(IslandPosition.PILL_MIN_WIDTH_DP),
            maxWidthPx = minOf(dp(IslandPosition.PILL_WIDTH_DP), (screenW * 0.72).toInt()),
        )
    }

    /** Breathing red/orange dot while controlling; steady green while taken over. */
    private fun setDot(takeover: Boolean) {
        val d = dot ?: return
        dotBackground?.setColor(
            if (takeover) Color.rgb(0x30, 0xD1, 0x58) else Color.rgb(0xFF, 0x6B, 0x35),
        )
        if (takeover) {
            breathing?.cancel()
            breathing = null
            d.alpha = 1f
            d.scaleX = 1f
            d.scaleY = 1f
        } else if (breathing == null) {
            breathing = ObjectAnimator.ofFloat(d, View.ALPHA, 1f, 0.45f).apply {
                duration = 850
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    /** Pill height in dp: owner override, else derived from status-bar height. */
    private fun islandHeightDp(): Int {
        val override = Prefs.islandHeightDp(svc)
        if (override > 0) return override
        val statusBarDp = (statusBarHeightPx() / svc.resources.displayMetrics.density).toInt()
        return IslandPosition.defaultHeightDp(statusBarDp)
    }

    private fun buildCapsule(initialText: String): View {
        val heightDp = islandHeightDp()
        val textSp = (heightDp * 0.44f).coerceIn(10f, 13f)
        val badgePx = dp(heightDp - 8) // native-style rounded-square icon
        val badge = FrameLayout(svc).apply {
            layoutParams = FrameLayout.LayoutParams(badgePx, badgePx, Gravity.START or Gravity.CENTER_VERTICAL)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(7).toFloat()
                setColor(Color.rgb(0xFF, 0x7A, 0x45))
            }
            addView(TextView(svc).apply {
                text = "M"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp - 3f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            })
            val dotView = View(svc).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(0xFF, 0x6B, 0x35))
                    setStroke(dp(1), Color.BLACK)
                }.also { dotBackground = it }
                layoutParams = FrameLayout.LayoutParams(dp(6), dp(6), Gravity.BOTTOM or Gravity.END)
            }
            dot = dotView
            addView(dotView)
        }
        badgeView = badge
        val label = TextView(svc).apply {
            text = IslandLayout.shortIntent(initialText)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
            letterSpacing = 0.02f
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            includeFontPadding = false
        }
        this.label = label
        val plan = planFor(IslandLayout.shortIntent(initialText), label)
        lastPlan = plan
        (badge.layoutParams as FrameLayout.LayoutParams).marginStart = plan.badgeStartPx
        label.layoutParams = FrameLayout.LayoutParams(
            plan.labelWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.START or Gravity.CENTER_VERTICAL,
        ).apply { marginStart = plan.labelStartPx }
        val island = FrameLayout(svc).apply {
            layoutParams = FrameLayout.LayoutParams(plan.pillWidthPx, dp(heightDp))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(0xF2, 0x00, 0x00, 0x00))
            }
            elevation = dp(10).toFloat()
            addView(badge)
            addView(label)
        }
        islandView = island
        return FrameLayout(svc).apply {
            setPadding(dp(12), dp(2), dp(12), dp(10))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(island)
        }
    }

    /**
     * Vertical centre (px) the pill sits on: the top camera cutout's centre
     * row when reported, else status-bar mid-height. Horizontal centre is
     * always the screen centre (CENTER_HORIZONTAL gravity) — never the
     * cutout's x, which is off-centre on punch-hole devices.
     */
    /** Top camera punch-hole rect in screen px, or null when none reported. */
    private fun cutoutRect(): android.graphics.Rect? {
        val statusBar = statusBarHeightPx()
        return try {
            val wm = svc.getSystemService(WindowManager::class.java)
            wm.currentWindowMetrics.windowInsets.displayCutout?.boundingRects.orEmpty()
                .filter { it.top <= statusBar + dp(12) && it.width() in 1..dp(160) && it.height() in 1..dp(80) }
                .minByOrNull { it.top }
        } catch (_: Exception) {
            null
        }
    }

    private fun islandCentreYPx(): Int =
        cutoutRect()?.centerY() ?: statusBarHeightPx() / 2

    private fun statusBarHeightPx(): Int {
        val id = svc.resources.getIdentifier("status_bar_height", "dimen", "android")
        val h = if (id > 0) svc.resources.getDimensionPixelSize(id) else 0
        return if (h in dp(16)..dp(64)) h else dp(28)
    }

    /**
     * params.x = owner's horizontal calibration only (0 = strictly screen
     * centred via gravity); params.y centres the pill on the status-bar row.
     */
    private fun applyPosition(window: View, params: WindowManager.LayoutParams) {
        val density = svc.resources.displayMetrics.density
        val island = islandView
        val pillCentreY = if (island != null && island.height > 0) {
            window.paddingTop + island.top + island.height / 2
        } else {
            dp(2) + dp(islandHeightDp()) / 2
        }
        params.x = (lastPlan?.pillLeftPx ?: (svc.resources.displayMetrics.widthPixels/2)) - dp(12)
        params.y = IslandPosition.windowY(
            centreY = islandCentreYPx(),
            pillCentreInWindowY = pillCentreY,
            offsetYPx = (Prefs.islandOffsetY(svc) * density).toInt(),
        )
    }

    private fun dp(value: Int): Int =
        (value * svc.resources.displayMetrics.density).toInt()

    companion object {
        const val APPROVAL_TIMEOUT_MS = 45_000L
        const val HIDE_DELAY_MS = 6_000L
    }
}
