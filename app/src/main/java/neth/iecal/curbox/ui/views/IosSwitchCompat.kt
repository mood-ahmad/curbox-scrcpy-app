package neth.iecal.curbox.ui.views

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import com.google.android.material.switchmaterial.SwitchMaterial

/**
 * iOS-style switch for the screens that still use SwitchMaterial, which is a
 * SwitchCompat and therefore a different base class from MaterialSwitch.
 * Drawing and motion are shared with [IosSwitch].
 */
class IosSwitchCompat @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.switchStyle
) : SwitchMaterial(context, attrs, defStyleAttr) {

    // The base class constructor already calls drawableStateChanged() and
    // setChecked() before this class's fields exist, so every use below is
    // null-safe and the painter is only created at the end of init.
    private var painter: IosSwitchPainter? = null
    private var ready = false

    init {
        background = null
        foreground = null
        val created = IosSwitchPainter(this)
        // The host switch keeps doing layout, the label, touch and
        // accessibility. Its own thumb and track become invisible
        // placeholders of the right size; the painter draws the real ones.
        setThumbDrawable(placeholder(created.hostThumbPx, created.hostTrackHeightPx))
        setTrackDrawable(placeholder(created.hostTrackWidthPx, created.hostTrackHeightPx))
        setThumbTintList(null)
        setTrackTintList(null)
        created.setCheckedImmediately(isChecked)
        painter = created
        ready = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = painter ?: return
        val slot = p.slotFor(this, trackDrawable?.bounds)
        if (slot.isEmpty) return
        p.draw(canvas, slot)
    }

    override fun setChecked(checked: Boolean) {
        val changed = checked != isChecked
        super.setChecked(checked)
        if (changed && ready) {
            painter?.animateTo(checked)
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        painter?.setPressed(isPressed)
    }

    // The host re-applies its theme tints on state changes, so the
    // placeholders draw nothing at all and ignore every tint.
    private fun placeholder(width: Int, height: Int): android.graphics.drawable.Drawable =
        IosSwitchPainter.EmptyDrawable(width, height)

    override fun setThumbTintList(tint: android.content.res.ColorStateList?) {
        super.setThumbTintList(null)
    }

    override fun setTrackTintList(tint: android.content.res.ColorStateList?) {
        super.setTrackTintList(null)
    }
}
