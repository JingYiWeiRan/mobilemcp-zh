package labs.magi.mobilemcp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Virtual mouse cursor so the phone's owner can see how the agent taps and
 * swipes: an arrow glides to the target before a tap (with an expanding
 * ripple at the tap moment) and traces the path of swipes/drags with a
 * fading trail. Drawn on a full-screen TYPE_ACCESSIBILITY_OVERLAY that is
 * not touchable and not focusable, excluded from the accessibility tree so
 * screen snapshots stay clean. Hidden when idle; fades out ~1.5s after the
 * last action, and consecutive actions keep it moving without flicker.
 *
 * Timing: [tapAt] blocks the calling (action) thread only for the glide
 * (~120-320ms depending on distance) so the owner sees the cursor arrive
 * before the tap lands. [trace] blocks only for the glide to the start
 * point; the path animation then runs in parallel with the real gesture.
 */
class VirtualCursor(private val ctx: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var view: CursorView? = null
    private var animator: ValueAnimator? = null
    private var generation = 0
    @Volatile private var posX = -1f
    @Volatile private var posY = -1f
    @Volatile private var visible = false

    private val fadeRunnable = Runnable { fadeOut() }

    /**
     * Glide to (x, y), ripple, and return after the glide so the caller can
     * perform the tap with the cursor already on target. Blocks the caller
     * for at most ~320ms. Safe from any thread.
     */
    fun tapAt(x: Int, y: Int, longPress: Boolean = false, doubleTap: Boolean = false) {
        val glide = glideMs(x.toFloat(), y.toFloat())
        handler.post {
            cancelFade()
            ensureView()
            animateTo(x.toFloat(), y.toFloat(), glide) {
                view?.ripple(x.toFloat(), y.toFloat(), longPress)
                if (doubleTap) handler.postDelayed({ view?.ripple(x.toFloat(), y.toFloat(), false) }, 160)
                scheduleFade()
            }
        }
        Thread.sleep(glide)
    }

    /**
     * Glide to the first point (briefly blocking the caller), then trace
     * [points] over [durationMs] in parallel with the real gesture, leaving
     * a fading trail. Safe from any thread.
     */
    fun trace(points: List<Pair<Int, Int>>, durationMs: Long) {
        if (points.isEmpty()) return
        val (sx, sy) = points.first()
        val glide = min(glideMs(sx.toFloat(), sy.toFloat()), 220L)
        handler.post {
            cancelFade()
            ensureView()
            animateTo(sx.toFloat(), sy.toFloat(), glide) {
                view?.ripple(sx.toFloat(), sy.toFloat(), false)
                tracePath(points, max(durationMs, 120L))
            }
        }
        Thread.sleep(glide)
    }

    /** Remove the cursor immediately, e.g. when the service unbinds. Safe from any thread. */
    fun dismiss() {
        handler.post {
            generation++
            animator?.cancel()
            cancelFade()
            removeView()
        }
    }

    private fun glideMs(tx: Float, ty: Float): Long {
        if (!visible || posX < 0) return 300L
        val dist = hypot(tx - posX, ty - posY)
        return (120 + dist / 4).toLong().coerceIn(120L, 320L)
    }

    private fun animateTo(tx: Float, ty: Float, durationMs: Long, onArrive: () -> Unit) {
        val v = view ?: return
        val gen = ++generation
        animator?.cancel()
        // First appearance: start offset from the target so the glide is visible.
        val fromX = if (posX < 0) tx - dp(90) else posX
        val fromY = if (posY < 0) ty + dp(90) else posY
        posX = fromX; posY = fromY
        v.alpha = 1f
        visible = true
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                if (gen != generation) return@addUpdateListener
                val t = a.animatedValue as Float
                posX = fromX + (tx - fromX) * t
                posY = fromY + (ty - fromY) * t
                v.setCursor(posX, posY)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (gen == generation) onArrive()
                }
            })
            start()
        }
    }

    /** Animate along the polyline, distributing [durationMs] by segment length. Main thread only. */
    private fun tracePath(points: List<Pair<Int, Int>>, durationMs: Long) {
        val v = view ?: return
        if (points.size == 1) { scheduleFade(); return }
        val gen = ++generation
        animator?.cancel()
        val lengths = ArrayList<Double>()
        var total = 0.0
        for (i in 1 until points.size) {
            val len = hypot(
                (points[i].first - points[i - 1].first).toDouble(),
                (points[i].second - points[i - 1].second).toDouble(),
            )
            lengths.add(len); total += len
        }
        if (total == 0.0) { scheduleFade(); return }
        v.clearTrail()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                if (gen != generation) return@addUpdateListener
                var remaining = (a.animatedValue as Float) * total
                var i = 0
                while (i < lengths.size - 1 && remaining > lengths[i]) { remaining -= lengths[i]; i++ }
                val segLen = lengths[i]
                val t = if (segLen == 0.0) 0.0 else remaining / segLen
                posX = (points[i].first + (points[i + 1].first - points[i].first) * t).toFloat()
                posY = (points[i].second + (points[i + 1].second - points[i].second) * t).toFloat()
                v.setCursor(posX, posY, trail = true)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (gen == generation) scheduleFade()
                }
            })
            start()
        }
    }

    private fun scheduleFade() {
        handler.removeCallbacks(fadeRunnable)
        handler.postDelayed(fadeRunnable, LINGER_MS)
    }

    private fun cancelFade() = handler.removeCallbacks(fadeRunnable)

    private fun fadeOut() {
        val v = view ?: return
        val gen = ++generation
        animator?.cancel()
        animator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = FADE_MS
            addUpdateListener { a -> if (gen == generation) v.alpha = a.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (gen == generation) removeView()
                }
            })
            start()
        }
    }

    private fun ensureView() {
        if (view != null) return
        val v = CursorView(ctx)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        try {
            ctx.getSystemService(WindowManager::class.java).addView(v, params)
            view = v
        } catch (e: Exception) {
            view = null
        }
    }

    private fun removeView() {
        val v = view ?: return
        view = null
        visible = false
        posX = -1f; posY = -1f
        try {
            ctx.getSystemService(WindowManager::class.java).removeView(v)
        } catch (e: Exception) {
            // Already detached.
        }
    }

    private fun dp(value: Int): Float = value * ctx.resources.displayMetrics.density

    companion object {
        private const val LINGER_MS = 1_500L
        private const val FADE_MS = 300L
    }
}

/** Full-screen transparent canvas drawing the arrow cursor, tap ripples and swipe trail. */
private class CursorView(ctx: Context) : View(ctx) {
    private val density = ctx.resources.displayMetrics.density
    private var cx = -100f
    private var cy = -100f
    private val trail = ArrayList<Pair<Float, Float>>()
    private val ripples = ArrayList<Ripple>()

    private class Ripple(val x: Float, val y: Float, val startAt: Long, val longPress: Boolean)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
        style = Paint.Style.FILL
        setShadowLayer(4f * density, 0f, 1.5f * density, Color.argb(0x66, 0, 0, 0))
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0xCC, 0x1C, 0x1C, 0x1E)
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        strokeJoin = Paint.Join.ROUND
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        // Keep the cursor out of the accessibility tree so snapshots stay clean.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun setCursor(x: Float, y: Float, trail: Boolean = false) {
        cx = x; cy = y
        if (trail) {
            this.trail.add(x to y)
            if (this.trail.size > 90) this.trail.removeAt(0)
        }
        invalidate()
    }

    fun clearTrail() {
        trail.clear()
        invalidate()
    }

    fun ripple(x: Float, y: Float, longPress: Boolean) {
        ripples.add(Ripple(x, y, System.currentTimeMillis(), longPress))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = System.currentTimeMillis()
        // Trail: fading polyline behind the cursor.
        if (trail.size > 1) {
            for (i in 1 until trail.size) {
                val frac = i.toFloat() / trail.size
                trailPaint.color = Color.argb((frac * 0x99).toInt(), 0xFF, 0x3B, 0x30)
                canvas.drawLine(trail[i - 1].first, trail[i - 1].second, trail[i].first, trail[i].second, trailPaint)
            }
        }
        // Ripples: expanding rings, red for tap, longer-lived for long press.
        val iter = ripples.iterator()
        var animating = false
        while (iter.hasNext()) {
            val r = iter.next()
            val life = if (r.longPress) 900L else 550L
            val t = (now - r.startAt).toFloat() / life
            if (t >= 1f) { iter.remove(); continue }
            animating = true
            val radius = (5 + t * 21) * density
            ripplePaint.color = Color.argb(((1f - t) * 0xCC).toInt(), 0xFF, 0x3B, 0x30)
            canvas.drawCircle(r.x, r.y, radius, ripplePaint)
            canvas.drawCircle(r.x, r.y, 3.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(((1f - t) * 0xFF).toInt(), 0xFF, 0x3B, 0x30)
            })
        }
        // Arrow cursor, tip at (cx, cy).
        val s = density
        val arrow = Path().apply {
            moveTo(cx, cy)
            lineTo(cx, cy + 22f * s)
            lineTo(cx + 6f * s, cy + 16.5f * s)
            lineTo(cx + 9.5f * s, cy + 24f * s)
            lineTo(cx + 12.5f * s, cy + 22.5f * s)
            lineTo(cx + 9f * s, cy + 15f * s)
            lineTo(cx + 16f * s, cy + 15f * s)
            close()
        }
        canvas.drawPath(arrow, fillPaint)
        canvas.drawPath(arrow, strokePaint)
        if (animating) postInvalidateOnAnimation()
    }
}
