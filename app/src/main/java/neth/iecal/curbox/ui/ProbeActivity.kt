package neth.iecal.curbox.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView

/** Throwaway probe for ASCII glow rendering. Never merged. */
class ProbeActivity : Activity() {

    private fun art(label: String, size: Float, viewAlpha: Float, radius: Float, glow: Int, textColor: Int): Pair<TextView, TextView> {
        val lab = TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.GRAY)
        }
        val dots = "......###......\n....#######....\n...#########...\n....#######....\n......###......"
        val t = TextView(this).apply {
            text = dots
            textSize = size
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 0.85f)
            alpha = viewAlpha
            setTextColor(textColor)
            setShadowLayer(radius, 0f, 0f, glow)
        }
        return lab to t
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val day = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 20)
            setBackgroundColor(0xFFF5F5F5.toInt())
        }
        val night = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 20)
            setBackgroundColor(Color.BLACK)
        }
        val dayGlow = 0xB34D6BFF.toInt()
        val nightGlow = 0x99A6DFFF.toInt()
        val dayText = 0xFF171717.toInt()
        val nightText = 0xFFF5F5F5.toInt()

        // Control: old shipped values (radius 5, glow #66A6DFFF, alpha 0.5)
        day.addView(art("OLD r5 a0.5", 11f, 0.5f, 5f, 0x66A6DFFF, dayText).let { (l, t) -> day.addView(l); t })
        // Candidates, day
        day.addView(art("empathy r8 a0.5 s11", 11f, 0.5f, 8f, dayGlow, dayText).let { (l, t) -> day.addView(l); t })
        day.addView(art("allapps r5 a0.3 s7", 7f, 0.3f, 5f, dayGlow, dayText).let { (l, t) -> day.addView(l); t })
        day.addView(art("welcome r4 a0.9 s5", 5f, 0.9f, 4f, dayGlow, dayText).let { (l, t) -> day.addView(l); t })
        day.addView(art("widget r4 a0.45 s3", 3f, 0.45f, 4f, dayGlow, dayText).let { (l, t) -> day.addView(l); t })

        night.addView(art("OLD night r5 a0.5", 11f, 0.5f, 5f, 0x66A6DFFF, nightText).let { (l, t) -> night.addView(l); t })
        night.addView(art("empathy r8 a0.5 s11", 11f, 0.5f, 8f, nightGlow, nightText).let { (l, t) -> night.addView(l); t })
        night.addView(art("allapps r5 a0.3 s7", 7f, 0.3f, 5f, nightGlow, nightText).let { (l, t) -> night.addView(l); t })
        night.addView(art("welcome r4 a0.9 s5", 5f, 0.9f, 4f, nightGlow, nightText).let { (l, t) -> night.addView(l); t })
        night.addView(art("widget r4 a0.45 s3", 3f, 0.45f, 4f, nightGlow, nightText).let { (l, t) -> night.addView(l); t })

        root.addView(day)
        root.addView(night)
        setContentView(root)
    }
}
