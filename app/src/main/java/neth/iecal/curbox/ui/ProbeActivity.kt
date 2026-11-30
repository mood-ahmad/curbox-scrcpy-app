package neth.iecal.curbox.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

/** Throwaway probe for ASCII glow rendering. Never merged. */
class ProbeActivity : Activity() {
    private fun tv(text: String, size: Float, block: TextView.() -> Unit = {}): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.DKGRAY)
            setShadowLayer(16f, 0f, 0f, 0xCC4D6BFF.toInt())
            block()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dots = "......###......\n....#######....\n...#########...\n....#######....\n......###......"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 120, 60, 60)
            setBackgroundColor(Color.WHITE)
        }
        root.addView(tv("A1 ALPHA0.5", 28f) { alpha = 0.5f })
        root.addView(tv(dots, 11f) { typeface = Typeface.MONOSPACE })
        root.addView(tv(dots, 11f) { typeface = Typeface.MONOSPACE; setLineSpacing(0f, 0.85f) })
        root.addView(tv("....####....####....", 11f) { typeface = Typeface.MONOSPACE })
        root.addView(tv(dots, 11f) { typeface = Typeface.MONOSPACE; alpha = 0.5f })
        setContentView(root)
    }
}
