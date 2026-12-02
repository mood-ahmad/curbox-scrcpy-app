package neth.iecal.curbox.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnLayout
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R

/**
 * Soft fade at the top of the screen, like the ChatGPT app: scrolling content
 * goes under the status bar and fades out instead of being cut with a hard
 * edge.
 *
 * Two parts:
 *  - [FadeView] paints a gradient in the screen's own surface colour (true
 *    black in the dark theme, off-white in the light theme) over the status
 *    bar and a few dp below it. It takes no touches.
 *  - [applyTopInset] moves the status bar inset from the activity root to the
 *    screen content. A scroller that starts at the top of its screen keeps the
 *    inset as top padding with clipToPadding off, so the list begins below the
 *    status bar but scrolls under it. Any other screen (pinned header, plain
 *    stacked views) keeps the inset as padding on its root, which is exactly
 *    how it looked before.
 *
 * The inset comes from the real window insets, so it follows any status bar
 * height, display cutout and orientation.
 */
object TopFade {

    /** Tag key used to remember the top inset already applied to a view. */
    private val appliedKey = R.id.fragment_holder

    private const val FADE_EXTRA_DP = 10

    class FadeView(context: Context) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var insetPx = 0
        private val extraPx = (FADE_EXTRA_DP * resources.displayMetrics.density).toInt()
        private val surface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurface,
            Color.BLACK
        )

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
        }

        fun setInset(px: Int) {
            if (px == insetPx) return
            insetPx = px
            visibility = if (px > 0) VISIBLE else GONE
            val lp = layoutParams
            if (lp != null) {
                lp.height = px + extraPx
                layoutParams = lp
            }
            rebuild()
        }

        fun heightFor(px: Int): Int = px + extraPx

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            rebuild()
        }

        private fun rebuild() {
            val h = height
            if (h <= 0) return
            // Opaque only behind the status bar icons, then a long smooth
            // ease-out so a card scrolling up dissolves instead of being
            // cut by a visible dark band.
            val solidEnd = (insetPx * 0.55f / h).coerceIn(0f, 0.9f)
            val steps = 10
            val colors = IntArray(steps + 2)
            val stops = FloatArray(steps + 2)
            val rgb = surface and 0x00FFFFFF
            colors[0] = rgb or (0xFF shl 24)
            stops[0] = 0f
            for (k in 0..steps) {
                val t = k / steps.toFloat()
                val eased = 1f - t * t * (3f - 2f * t)
                colors[k + 1] = rgb or ((eased * 255f).toInt().coerceIn(0, 255) shl 24)
                stops[k + 1] = solidEnd + (1f - solidEnd) * t
            }
            stops[0] = 0f
            if (stops[1] <= stops[0]) stops[1] = stops[0] + 0.0001f
            paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), colors, stops, Shader.TileMode.CLAMP)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    /**
     * Applies [inset] (status bar height) to a screen root once its layout is
     * known. Safe to call again when the inset changes: the amount applied
     * before is removed first.
     */
    fun applyTopInset(root: View, inset: Int) {
        if (root !is ViewGroup) return
        root.doOnLayout { applyNow(root, inset) }
    }

    private fun applyNow(root: ViewGroup, inset: Int) {
        val density = root.resources.displayMetrics.density
        val topScroller = findTopScroller(root, density)
        if (topScroller != null) {
            val applied = topScroller.getTag(appliedKey) as? Int ?: 0
            val base = topScroller.paddingTop - applied
            (topScroller as? ViewGroup)?.clipToPadding = false
            topScroller.setPadding(
                topScroller.paddingLeft,
                base + inset,
                topScroller.paddingRight,
                topScroller.paddingBottom
            )
            topScroller.setTag(appliedKey, inset)
            // Native fading edge: the content itself dissolves toward the top
            // (real transparency, so no overlay and no colour band, in any
            // theme). Length covers the status bar plus a soft run below it.
            // No native fading edge: it fades the bottom with the same length,
            // which darkened the content behind the nav pill. The top dissolve
            // is the short FadeView overlay in the activity instead.
            topScroller.isVerticalFadingEdgeEnabled = false
            // The root itself must not add the inset again.
            val rootApplied = root.getTag(appliedKey) as? Int ?: 0
            if (rootApplied != 0 && root !== topScroller) {
                root.setPadding(root.paddingLeft, root.paddingTop - rootApplied, root.paddingRight, root.paddingBottom)
                root.setTag(appliedKey, 0)
            }
            return
        }
        val applied = root.getTag(appliedKey) as? Int ?: 0
        root.setPadding(
            root.paddingLeft,
            root.paddingTop - applied + inset,
            root.paddingRight,
            root.paddingBottom
        )
        root.setTag(appliedKey, inset)
    }

    private fun isScroller(v: View): Boolean =
        v is androidx.core.widget.NestedScrollView ||
            v is android.widget.ScrollView ||
            v is androidx.recyclerview.widget.RecyclerView ||
            v is android.widget.ListView

    /** The outermost scroller whose top edge sits at the top of [root]. */
    private fun findTopScroller(root: ViewGroup, density: Float): View? {
        if (isScroller(root)) return root
        val tolerance = (2 * density).toInt()
        fun topOf(v: View): Int {
            var top = 0
            var current: View = v
            while (current !== root) {
                top += current.top
                current = current.parent as? View ?: return Int.MAX_VALUE
            }
            return top
        }
        var found: View? = null
        fun visit(v: View) {
            if (found != null) return
            if (isScroller(v)) {
                if (v.height > 0 && topOf(v) - root.paddingTop <= tolerance) found = v
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) visit(v.getChildAt(i))
            }
        }
        visit(root)
        return found
    }
}

/**
 * Thin soft fade at the very bottom, in the gap around the floating nav pill.
 * Content scrolling under the pill dissolves into the surface colour instead
 * of showing through. It is short on purpose: opaque only below the pill, then
 * a smooth run of [RAMP_DP] above the pill's bottom edge. It never reaches the
 * cards above the pill.
 */
class BottomFadeView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var gapPx = 0
    private val surface = MaterialColors.getColor(
        context,
        com.google.android.material.R.attr.colorSurface,
        Color.BLACK
    )

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** [gap] = space between the pill's bottom edge and the screen bottom. */
    fun setGap(gap: Int) {
        gapPx = gap
        val h = heightFor(gap)
        val lp = layoutParams
        if (lp != null && lp.height != h) {
            lp.height = h
            layoutParams = lp
        }
        rebuild()
    }

    fun heightFor(gap: Int): Int = gap + (RAMP_DP * density).toInt()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun rebuild() {
        val h = height
        if (h <= 0) return
        val rgb = surface and 0x00FFFFFF
        // Fully transparent at the top, easing in to solid at the pill's
        // bottom edge, solid below it.
        val solidStart = ((h - gapPx).toFloat() / h).coerceIn(0.05f, 1f)
        val steps = 8
        val colors = IntArray(steps + 2)
        val stops = FloatArray(steps + 2)
        for (k in 0..steps) {
            val t = k / steps.toFloat()
            val eased = t * t * (3f - 2f * t)
            colors[k] = rgb or ((eased * 235f).toInt().coerceIn(0, 255) shl 24)
            stops[k] = solidStart * t
        }
        colors[steps + 1] = rgb or (235 shl 24)
        stops[steps + 1] = 1f
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), colors, stops, Shader.TileMode.CLAMP)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    companion object {
        const val RAMP_DP = 22
    }
}
