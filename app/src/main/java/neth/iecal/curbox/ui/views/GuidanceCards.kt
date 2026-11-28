package neth.iecal.curbox.ui.views

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.privileged.adb.DirectAccessGuidance
import neth.iecal.curbox.utils.privileged.adb.DirectAccessGuidance.Card
import neth.iecal.curbox.utils.privileged.adb.NavLog

/**
 * Step by step guidance cards for Direct Access.
 *
 * Cards are built in code so one definition serves every screen size and
 * orientation: a single column that fills the available width (the parent
 * limits the width on tablets and in landscape). Text comes from string
 * resources (English and Arabic), and every action opens a system screen
 * through an Intent, so nothing here depends on text found in Settings.
 */
object GuidanceCards {

    private class Spec(
        @StringRes val title: Int,
        val steps: List<Int>,
        @StringRes val button: Int?,
        val action: ((Context) -> Unit)?
    )

    /**
     * Fills [container] with the cards that apply. Returns the cards shown.
     * [onCheckAgain] runs when the user taps "Check again".
     */
    fun render(
        container: LinearLayout,
        extra: Set<Card>,
        onCheckAgain: () -> Unit
    ): List<Card> {
        val context = container.context
        val expanded = container.getTag(R.id.guidanceContainer) == true
        val cards = DirectAccessGuidance.evaluate(context, extra, deepChecks = expanded)
        container.removeAllViews()
        for (card in cards) {
            container.addView(buildCard(context, card, onCheckAgain))
        }
        // Nothing failed: keep the screen clean, with one small entry that
        // runs the full checks on demand.
        val supported = DirectAccessGuidance.group() !=
            DirectAccessGuidance.Group.LEGACY_NO_WIRELESS_DEBUGGING
        if (cards.isEmpty() && supported && !expanded) {
            container.addView(
                MaterialButton(
                    context,
                    null,
                    com.google.android.material.R.attr.borderlessButtonStyle
                ).apply {
                    setText(R.string.guidance_need_help)
                    isAllCaps = false
                    setOnClickListener {
                        container.setTag(R.id.guidanceContainer, true)
                        onCheckAgain()
                    }
                }
            )
        } else if (cards.isEmpty() && expanded) {
            container.addView(
                TextView(context).apply {
                    setText(R.string.guidance_all_clear)
                    setPadding(0, dp(context, 8), 0, dp(context, 8))
                    setTextColor(
                        MaterialColors.getColor(
                            this,
                            com.google.android.material.R.attr.colorOnSurfaceVariant
                        )
                    )
                }
            )
        }
        container.visibility = if (container.childCount == 0) View.GONE else View.VISIBLE
        if (cards.isNotEmpty()) {
            NavLog.log(
                context,
                "guidance cards shown: " + cards.joinToString(",") +
                    " group=" + DirectAccessGuidance.group() +
                    " sdk=" + Build.VERSION.SDK_INT
            )
        }
        return cards
    }

    private fun spec(card: Card): Spec = when (card) {
        Card.ANDROID_10_OR_OLDER -> Spec(
            R.string.guidance_legacy_title,
            listOf(
                R.string.guidance_legacy_step1,
                R.string.guidance_legacy_step2,
                R.string.guidance_legacy_step3
            ),
            R.string.guidance_legacy_button
        ) { ctx ->
            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("adb", "adb tcpip 5555"))
            Toast.makeText(ctx, R.string.guidance_copied, Toast.LENGTH_SHORT).show()
        }

        Card.DEVELOPER_OPTIONS_OFF -> Spec(
            R.string.guidance_devopts_title,
            listOf(
                R.string.guidance_devopts_step1,
                R.string.guidance_devopts_step2,
                R.string.guidance_devopts_step3
            ),
            R.string.guidance_open_about
        ) { ctx -> launch(ctx, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS)) }

        Card.WIFI_NEEDED -> Spec(
            R.string.guidance_wifi_title,
            listOf(R.string.guidance_wifi_step1, R.string.guidance_wifi_step2),
            R.string.guidance_open_wifi
        ) { ctx -> launch(ctx, Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS)) }

        Card.ACCESSIBILITY_OFF -> Spec(
            R.string.guidance_accessibility_title,
            buildList {
                add(R.string.guidance_accessibility_step1)
                add(R.string.guidance_accessibility_step2)
                if (Build.VERSION.SDK_INT >= 33) add(R.string.guidance_accessibility_restricted)
            },
            R.string.guidance_open_accessibility
        ) { ctx -> launch(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS)) }

        Card.NOTIFICATIONS_BLOCKED -> Spec(
            R.string.guidance_notifications_title,
            listOf(R.string.guidance_notifications_step1, R.string.guidance_notifications_step2),
            R.string.guidance_open_notifications
        ) { ctx ->
            launch(
                ctx,
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName),
                appInfoIntent(ctx)
            )
        }

        Card.MANUAL_PAIRING -> Spec(
            R.string.guidance_manual_title,
            listOf(
                R.string.guidance_manual_step1,
                R.string.guidance_manual_step2,
                R.string.guidance_manual_step3
            ),
            R.string.guidance_open_developer
        ) { ctx ->
            launch(
                ctx,
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                Intent(Settings.ACTION_SETTINGS)
            )
        }

        Card.PAIRED_NOT_CONNECTED -> Spec(
            R.string.guidance_connect_title,
            listOf(
                R.string.guidance_connect_step1,
                R.string.guidance_connect_step2,
                R.string.guidance_connect_step3
            ),
            R.string.guidance_open_developer
        ) { ctx ->
            launch(
                ctx,
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                Intent(Settings.ACTION_SETTINGS)
            )
        }
    }

    private fun appInfoIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))

    private fun launch(ctx: Context, primary: Intent, fallback: Intent) {
        for (intent in listOf(primary, fallback)) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun buildCard(context: Context, card: Card, onCheckAgain: () -> Unit): View {
        val spec = spec(card)
        val onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0xFFFFFFFF.toInt())
        val onSurfaceVariant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFCCCCCC.toInt())
        val primary = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF3D7BFF.toInt())
        val onPrimary = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnPrimary, 0xFF000000.toInt())

        val cardView = MaterialCardView(
            context,
            null,
            com.google.android.material.R.attr.materialCardViewOutlinedStyle
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 16) }
            radius = dp(context, 28).toFloat()
        }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 20), dp(context, 20), dp(context, 20))
        }

        column.addView(TextView(context).apply {
            setText(spec.title)
            textSize = 18f
            setTextColor(onSurface)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        })

        spec.steps.forEachIndexed { index, stepRes ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 12) }
            }
            row.addView(TextView(context).apply {
                text = (index + 1).toString()
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(onPrimary)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(primary)
                }
                layoutParams = LinearLayout.LayoutParams(dp(context, 26), dp(context, 26)).apply {
                    marginEnd = dp(context, 12)
                }
            })
            row.addView(TextView(context).apply {
                setText(stepRes)
                textSize = 15f
                setTextColor(onSurfaceVariant)
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            column.addView(row)
        }

        val action = spec.action
        val buttonRes = spec.button
        if (action != null && buttonRes != null) {
            column.addView(MaterialButton(context).apply {
                setText(buttonRes)
                cornerRadius = dp(context, 16)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(context, 52)
                ).apply { topMargin = dp(context, 16) }
                setOnClickListener { action(context) }
            })
        }

        column.addView(MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            setText(R.string.guidance_check_again)
            cornerRadius = dp(context, 16)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 52)
            ).apply { topMargin = dp(context, 8) }
            setOnClickListener { onCheckAgain() }
        })

        cardView.addView(column)
        return cardView
    }
}
