package neth.iecal.curbox.ui.views

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import neth.iecal.curbox.R

/**
 * Paints a switch the way iOS draws one: a 51x31dp pill track, a 27dp white
 * thumb with a soft shadow, a spring slide, and a thumb that stretches while
 * it is held.
 *
 * Material's switch draws its own thumb and track and cannot be told to do
 * any of that, so both switch views here share this painter and skip the
 * Material drawing entirely. Touch handling, checked state, listeners and
 * accessibility stay with the CompoundButton underneath.
 */
internal class IosSwitchPainter(private val view: View) {

    private val density = view.resources.displayMetrics.density

    private val trackWidth = 51f * density
    private val trackHeight = 31f * density
    private val thumbDiameter = 27f * density
    private val thumbInset = 2f * density
    private val shadowSpread = 3.5f * density
    private val shadowOffset = 1.5f * density

    /** Size the host view must reserve for the switch (the track). */
    val trackWidthPx: Int = trackWidth.toInt()
    val trackHeightPx: Int = trackHeight.toInt()

    /**
     * Room the host reserves around the track so the thumb shadow and the
     * pressed stretch are never cut off by the view's own bounds.
     */
    private val edgeMargin = 4f * density
    val hostTrackWidthPx: Int = Math.ceil((trackWidth + 2f * edgeMargin).toDouble()).toInt()
    val hostTrackHeightPx: Int = Math.ceil((trackHeight + 2f * edgeMargin).toDouble()).toInt()

    /**
     * The host switch measures its width as twice the thumb width, so the
     * placeholder thumb is half the reserved track width (rounded up). A
     * smaller thumb made the view narrower than the 51dp track and clipped it.
     */
    val hostThumbPx: Int = (hostTrackWidthPx + 1) / 2

    private val onColor = ContextCompat.getColor(view.context, R.color.ios_track_on)
    private val offColor = ContextCompat.getColor(view.context, R.color.ios_track_off)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowMatrix = Matrix()
    private val shadowShader = RadialGradient(
        0f,
        0f,
        shadowSpread + thumbDiameter / 2f,
        intArrayOf(0x3D000000, 0x1A000000, 0x00000000),
        floatArrayOf(0.70f, 0.88f, 1f),
        Shader.TileMode.CLAMP
    )

    private val trackRect = RectF()
    private val thumbRect = RectF()

    private var progress = 0f
    private var stretch = 1f
    private var slideAnimator: ValueAnimator? = null
    private var stretchAnimator: ValueAnimator? = null

    init {
        shadowPaint.shader = shadowShader
    }

    fun setCheckedImmediately(checked: Boolean) {
        slideAnimator?.cancel()
        progress = if (checked) 1f else 0f
        view.invalidate()
    }

    fun animateTo(checked: Boolean) {
        val target = if (checked) 1f else 0f
        if (progress == target) return
        slideAnimator?.cancel()
        slideAnimator = ValueAnimator.ofFloat(progress, target).apply {
            duration = 300L
            interpolator = SpringInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                view.invalidate()
            }
            start()
        }
    }

    fun setPressed(pressed: Boolean) {
        val target = if (pressed) 1.10f else 1f
        if (stretch == target) return
        stretchAnimator?.cancel()
        stretchAnimator = ValueAnimator.ofFloat(stretch, target).apply {
            duration = if (pressed) 130L else 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                stretch = it.animatedValue as Float
                view.invalidate()
            }
            start()
        }
    }

    /**
     * The rectangle the switch is drawn in. A switch without a label is
     * centred in its own content box, so it never depends on where the host
     * placed its (invisible) drawables. With a label the host slot is kept.
     */
    fun slotFor(v: android.widget.CompoundButton, hostSlot: android.graphics.Rect?): android.graphics.Rect {
        val hasLabel = !v.text.isNullOrEmpty()
        if (hasLabel && hostSlot != null && !hostSlot.isEmpty) return hostSlot
        val availW = v.width - v.paddingLeft - v.paddingRight
        val availH = v.height - v.paddingTop - v.paddingBottom
        if (availW <= 0 || availH <= 0) return android.graphics.Rect()
        val l = v.paddingLeft + (availW - trackWidthPx) / 2
        val t = v.paddingTop + (availH - trackHeightPx) / 2
        return android.graphics.Rect(l, t, l + trackWidthPx, t + trackHeightPx)
    }

    /** Draws nothing and cannot be tinted; only reports its size. */
    class EmptyDrawable(private val w: Int, private val h: Int) : android.graphics.drawable.Drawable() {
        override fun draw(canvas: Canvas) {}
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSPARENT
        override fun getIntrinsicWidth(): Int = w
        override fun getIntrinsicHeight(): Int = h
        override fun setTintList(tint: android.content.res.ColorStateList?) {}
        override fun setTintMode(tintMode: android.graphics.PorterDuff.Mode?) {}
    }

    /** [slot] is where the host switch placed its track, in view coordinates. */
    fun draw(canvas: Canvas, slot: android.graphics.Rect) {
        val left = slot.exactCenterX() - trackWidth / 2f
        val top = slot.exactCenterY() - trackHeight / 2f
        val corner = trackHeight / 2f

        trackRect.set(left, top, left + trackWidth, top + trackHeight)
        trackPaint.color = blend(offColor, onColor, progress)
        trackPaint.alpha = scaledAlpha(trackPaint.color)
        canvas.drawRoundRect(trackRect, corner, corner, trackPaint)

        val travel = trackWidth - thumbDiameter - 2f * thumbInset
        val centerX = left + thumbInset + thumbDiameter / 2f + travel * progress
        val centerY = top + trackHeight / 2f
        val radiusX = thumbDiameter / 2f * stretch
        val radiusY = thumbDiameter / 2f * (1f - (stretch - 1f) * 0.35f)

        shadowMatrix.setTranslate(centerX, centerY + shadowOffset)
        shadowShader.setLocalMatrix(shadowMatrix)
        canvas.drawCircle(
            centerX,
            centerY + shadowOffset,
            shadowSpread + thumbDiameter / 2f,
            shadowPaint
        )

        thumbPaint.alpha = scaledAlpha(Color.WHITE)
        thumbRect.set(centerX - radiusX, centerY - radiusY, centerX + radiusX, centerY + radiusY)
        canvas.drawOval(thumbRect, thumbPaint)
    }

    private fun scaledAlpha(color: Int): Int {
        val base = Color.alpha(color)
        return if (view.isEnabled) base else base * 110 / 255
    }

    private fun blend(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * f).toInt(),
            (Color.red(from) + (Color.red(to) - Color.red(from)) * f).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * f).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).toInt()
        )
    }
}
