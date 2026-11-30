package neth.iecal.curbox.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

/** Throwaway probe for ASCII glow rendering. Never merged. */
class ProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 120, 60, 60)
            setBackgroundColor(Color.WHITE)
        }
        val plain = TextView(this).apply {
            text = "HELLO GLOW PLAIN"
            textSize = 40f
            setTextColor(Color.DKGRAY)
            setShadowLayer(16f, 0f, 0f, 0xCC4D6BFF.toInt())
        }
        val artLike = TextView(this).apply {
            text = "......###......\n....#######....\n...#########...\n....#######....\n......###......"
            textSize = 11f
            setTextColor(Color.DKGRAY)
            alpha = 0.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setLineSpacing(0f, 0.85f)
            setShadowLayer(16f, 0f, 0f, 0xCC4D6BFF.toInt())
        }
        val artSoft = TextView(this).apply {
            text = "......###......\n....#######....\n...#########...\n....#######....\n......###......"
            textSize = 11f
            setTextColor(Color.DKGRAY)
            alpha = 0.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setLineSpacing(0f, 0.85f)
            setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
            setShadowLayer(16f, 0f, 0f, 0xCC4D6BFF.toInt())
        }
        root.addView(plain)
        root.addView(artLike)
        root.addView(artSoft)
        setContentView(root)
    }
}
