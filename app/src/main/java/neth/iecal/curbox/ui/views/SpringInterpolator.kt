package neth.iecal.curbox.ui.views

import android.view.animation.Interpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Step response of a damped spring, normalised to the animation's own duration.
 *
 * The iOS switch does not stop dead at the end of its travel: the thumb
 * overshoots by a hair and settles. A plain decelerate curve cannot express
 * that, so the travel is driven by this instead.
 */
internal class SpringInterpolator(
    private val damping: Float = 0.72f,
    private val omega: Float = 6.5f
) : Interpolator {

    private val dampedOmega = omega * sqrt(1f - damping * damping)

    override fun getInterpolation(input: Float): Float {
        if (input <= 0f) return 0f
        if (input >= 1f) return 1f
        val decay = exp(-damping * omega * input)
        return 1f - decay *
            (cos(dampedOmega * input) + (damping * omega / dampedOmega) * sin(dampedOmega * input))
    }
}
