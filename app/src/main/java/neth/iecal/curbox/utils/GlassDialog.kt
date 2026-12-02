package neth.iecal.curbox.utils

import android.app.Dialog
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.view.WindowManager
import androidx.core.content.ContextCompat
import neth.iecal.curbox.R

/** Frosted-glass look for dialogs: translucent rounded card, thin border, soft blur behind. */
object GlassDialog {
    fun apply(dialog: Dialog?) {
        val d = dialog ?: return
        val window = d.window ?: return
        val bg = ContextCompat.getDrawable(d.context, R.drawable.bg_glass_dialog) ?: return
        val inset = (12 * d.context.resources.displayMetrics.density).toInt()
        window.setBackgroundDrawable(InsetDrawable(bg, inset))
        window.setDimAmount(0.35f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = 24 }
            window.setBackgroundBlurRadius(60)
        }
    }
}
