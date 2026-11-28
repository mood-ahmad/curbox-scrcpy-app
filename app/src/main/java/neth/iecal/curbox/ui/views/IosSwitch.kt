package neth.iecal.curbox.ui.views

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * iOS-style switch. Same API as the Material switch it replaces (checked
 * state, listeners, toggle, accessibility), different drawing and motion.
 */
class IosSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.materialSwitchStyle
) : MaterialSwitch(context, attrs, defStyleAttr) {

    private val painter by lazy(LazyThreadSafetyMode.NONE) { IosSwitchPainter(this) }
    private var ready = false

    init {
        background = null
        foreground = null
        painter.setCheckedImmediately(isChecked)
        ready = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(painter.measuredWidth, widthMeasureSpec),
            resolveSize(painter.measuredHeight, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        painter.draw(canvas)
    }

    override fun setChecked(checked: Boolean) {
        val changed = checked != isChecked
        super.setChecked(checked)
        if (changed && ready) {
            painter.animateTo(checked)
        }
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        painter.setPressed(isPressed)
    }
}
