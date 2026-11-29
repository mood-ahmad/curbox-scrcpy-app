package neth.iecal.curbox.ui.activity

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.fragments.installation.AccessibilityGuide
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingFragment
import neth.iecal.curbox.ui.fragments.main.DirectAccessFragment
import neth.iecal.curbox.ui.fragments.main.focus.FocusFragment
import neth.iecal.curbox.ui.fragments.main.reducers.ReducersFragment
import neth.iecal.curbox.ui.fragments.main.reducers.advanced.AntiUninstallFragment
import neth.iecal.curbox.ui.fragments.main.reducers.advanced.ServiceProtectionFragment
import neth.iecal.curbox.ui.fragments.main.reducers.advanced.SettingsChangeDelayFragment
import neth.iecal.curbox.ui.fragments.main.reducers.analytics.IntentsLogFragment
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.CreateGrayscaleGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.GrayscaleFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerGroupsFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.CreateAppGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd.AutoDndFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd.CreateAutoDndGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.keywordBlocker.CreateKeywordGroupFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.keywordBlocker.KeywordBlockerFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.reelBlocker.ReelBlockerFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderEditorFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderFragment
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import neth.iecal.curbox.utils.BlurFadeAnimator

class FragmentActivity : AppCompatActivity() {

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {
        val sharedPreferences =
            getSharedPreferences(
                "AppPreferences",
                Context.MODE_PRIVATE
            )

        val isFirstLaunchComplete =
            sharedPreferences.getBoolean(
                "isFirstLaunchComplete",
                false
            )

        val selectedFragment =
            intent.getStringExtra(
                "fragment"
            ) ?: if (!isFirstLaunchComplete) {
                OnboardingFragment.FRAGMENT_ID
            } else {
                AllAppsUsageFragment.FRAGMENT_ID
            }

        if (
            selectedFragment ==
            OnboardingFragment.FRAGMENT_ID
        ) {
            setTheme(
                R.style.Theme_Curbox_Onboarding
            )
        }

        super.onCreate(
            savedInstanceState
        )

        // Screens for features this flavor does not ship stay unreachable even
        // through shortcuts or external intents.
        val strippedFromFlavor =
            (
                !neth.iecal.curbox.BuildConfig.SUPPORTS_UI_HIDER &&
                    (
                        selectedFragment ==
                            UiHiderFragment.FRAGMENT_ID ||
                            selectedFragment ==
                            UiHiderEditorFragment.FRAGMENT_ID
                        )
                ) ||
                (
                    !neth.iecal.curbox.BuildConfig.SUPPORTS_ANTI_UNINSTALL &&
                        selectedFragment ==
                        AntiUninstallFragment.FRAGMENT_ID
                    )

        if (strippedFromFlavor) {
            finish()
            return
        }

        enableEdgeToEdge()

        setContentView(
            R.layout.activity_fragment
        )

        maybeShowTermsConsent()
        maybeShowWhatsNew()

        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    v: android.view.View,
                    savedInstanceState: Bundle?
                ) {
                    v.post {
                        applyNavClearance(v)
                        neth.iecal.curbox.ui.views.TopFade.applyTopInset(v, lastSystemTop)
                    }
                }
            },
            true
        )

        val bottomNav =
            findViewById<
                com.google.android.material.bottomnavigation.BottomNavigationView
                >(
                R.id.bottom_nav
            )

        setupNavGlass()

        // Soft fade under the status bar (content scrolls under it).
        val topFade = neth.iecal.curbox.ui.views.TopFade.FadeView(this)
        findViewById<android.view.ViewGroup>(R.id.main).addView(
            topFade,
            android.widget.RelativeLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                0
            ).apply { addRule(android.widget.RelativeLayout.ALIGN_PARENT_TOP) }
        )

        // Thin soft fade in the gap around the nav pill (under the pill).
        val bottomFade = neth.iecal.curbox.ui.views.BottomFadeView(this)
        run {
            val main = findViewById<android.view.ViewGroup>(R.id.main)
            val nav = findViewById<android.view.View>(R.id.bottom_nav)
            main.addView(
                bottomFade,
                main.indexOfChild(nav),
                android.widget.RelativeLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    bottomFade.heightFor((12 * resources.displayMetrics.density).toInt())
                ).apply { addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM) }
            )
            nav.viewTreeObserver.addOnPreDrawListener {
                bottomFade.visibility = nav.visibility
                true
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(
            findViewById(
                R.id.main
            )
        ) { v, insets ->

            val systemBars =
                insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                )

            val ime =
                insets.getInsets(
                    WindowInsetsCompat.Type.ime()
                )

            val bottomPadding =
                if (bottomNav.isVisible) {
                    ime.bottom
                } else {
                    maxOf(
                        systemBars.bottom,
                        ime.bottom
                    )
                }

            // The status bar inset goes to the screen content (and the fade
            // view) instead of this root, so lists can scroll under it.
            v.setPadding(
                systemBars.left,
                0,
                systemBars.right,
                bottomPadding
            )
            lastSystemTop = systemBars.top
            topFade.layoutParams = (topFade.layoutParams as android.widget.RelativeLayout.LayoutParams).apply {
                height = topFade.heightFor(systemBars.top)
            }
            topFade.setInset(systemBars.top)

            // Floating bottom bar: lift it above the system bar and keep
            // page content clear of it.
            val density =
                resources.displayMetrics.density

            (bottomNav.layoutParams as? android.view.ViewGroup.MarginLayoutParams)
                ?.let { lp ->
                    lp.bottomMargin =
                        (12 * density).toInt() +
                        systemBars.bottom
                    bottomNav.layoutParams = lp
                }

            bottomFade.setGap(
                (12 * density).toInt() + systemBars.bottom
            )

            // Content runs full height, under the floating bar: the bar's own
            // rounded shape is its only edge. Scrollers get bottom padding
            // (clipToPadding=false) so the last item scrolls fully clear.
            lastSystemBottom = systemBars.bottom

            findViewById<android.view.View>(
                R.id.fragment_holder
            )?.let { holder ->
                (holder.layoutParams as? android.view.ViewGroup.MarginLayoutParams)
                    ?.let { lp ->
                        lp.bottomMargin = 0
                        holder.layoutParams = lp
                    }
            }

            supportFragmentManager.fragments.forEach { f ->
                f.view?.let {
                    applyNavClearance(it)
                    neth.iecal.curbox.ui.views.TopFade.applyTopInset(it, lastSystemTop)
                }
            }

            insets
        }

        when (selectedFragment) {
            OnboardingFragment.FRAGMENT_ID,
            AccessibilityGuide.FRAGMENT_ID,
            DirectAccessFragment.FRAGMENT_ID,
            AppBlockerGroupsFragment.FRAGMENT_ID,
            CreateAppGroupFragment.FRAGMENT_ID,
            ReelBlockerFragment.FRAGMENT_ID,
            AutoDndFragment.FRAGMENT_ID,
            CreateAutoDndGroupFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment.FRAGMENT_ID,
            GrayscaleFragment.FRAGMENT_ID,
            CreateGrayscaleGroupFragment.FRAGMENT_ID,
            UiHiderFragment.FRAGMENT_ID,
            UiHiderEditorFragment.FRAGMENT_ID,
            IntentsLogFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment.FRAGMENT_ID,
            KeywordBlockerFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment.FRAGMENT_ID,
            neth.iecal.curbox.ui.fragments.main.reducers.sync.SyncFragment.FRAGMENT_ID,
            AntiUninstallFragment.FRAGMENT_ID,
            ServiceProtectionFragment.FRAGMENT_ID,
            SettingsChangeDelayFragment.FRAGMENT_ID,
            CreateKeywordGroupFragment.FRAGMENT_ID -> {

                // Hide bottom nav for these standalone fragments.
                bottomNav.visibility =
                    android.view.View.GONE

                val fragment =
                    when (selectedFragment) {
                        OnboardingFragment.FRAGMENT_ID ->
                            OnboardingFragment()

                        DirectAccessFragment.FRAGMENT_ID ->
                            DirectAccessFragment()

                        AppBlockerGroupsFragment.FRAGMENT_ID ->
                            AppBlockerGroupsFragment()

                        CreateAppGroupFragment.FRAGMENT_ID ->
                            CreateAppGroupFragment()

                        ReelBlockerFragment.FRAGMENT_ID ->
                            ReelBlockerFragment()

                        KeywordBlockerFragment.FRAGMENT_ID ->
                            KeywordBlockerFragment()

                        CreateKeywordGroupFragment.FRAGMENT_ID ->
                            CreateKeywordGroupFragment()

                        UiHiderFragment.FRAGMENT_ID ->
                            UiHiderFragment()

                        UiHiderEditorFragment.FRAGMENT_ID ->
                            UiHiderEditorFragment()

                        AutoDndFragment.FRAGMENT_ID ->
                            AutoDndFragment()

                        CreateAutoDndGroupFragment.FRAGMENT_ID ->
                            CreateAutoDndGroupFragment()

                        neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment.FRAGMENT_ID ->
                            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment()

                        GrayscaleFragment.FRAGMENT_ID ->
                            GrayscaleFragment()

                        CreateGrayscaleGroupFragment.FRAGMENT_ID ->
                            CreateGrayscaleGroupFragment()

                        neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment.FRAGMENT_ID ->
                            neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment()

                        IntentsLogFragment.FRAGMENT_ID ->
                            IntentsLogFragment()

                        neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment.FRAGMENT_ID ->
                            neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment()

                        neth.iecal.curbox.ui.fragments.main.reducers.sync.SyncFragment.FRAGMENT_ID ->
                            neth.iecal.curbox.ui.fragments.main.reducers.sync.SyncFragment()

                        AntiUninstallFragment.FRAGMENT_ID ->
                            AntiUninstallFragment()

                        ServiceProtectionFragment.FRAGMENT_ID ->
                            ServiceProtectionFragment()

                        SettingsChangeDelayFragment.FRAGMENT_ID ->
                            SettingsChangeDelayFragment()

                        else ->
                            AccessibilityGuide()
                    }

                fragment.arguments =
                    intent.extras

                supportFragmentManager
                    .beginTransaction()
                    .replace(
                        R.id.fragment_holder,
                        fragment
                    )
                    .commit()
            }

            else -> {
                // Show bottom nav for main fragments.
                bottomNav.visibility =
                    android.view.View.VISIBLE

                if (
                    !neth.iecal.curbox.BuildConfig
                        .FDROID_VARIANT
                ) {
                    bottomNav
                        .menu
                        .findItem(
                            R.id.nav_info
                        )
                        ?.apply {
                            title =
                                getString(
                                    R.string.settings
                                )

                            setIcon(
                                R.drawable.ic_nav_settings
                            )
                        }
                }

                neth.iecal.curbox.utils
                    .DonationPrompt
                    .maybeShow(
                        this
                    )

                if (
                    savedInstanceState ==
                    null
                ) {
                    bottomNav.selectedItemId =
                        R.id.nav_usage

                    showTab(
                        R.id.nav_usage,
                        commitNow = true
                    )
                }

                bottomNav.setOnItemSelectedListener {
                        item ->

                    if (
                        item.itemId ==
                        bottomNav.selectedItemId
                    ) {
                        return@setOnItemSelectedListener false
                    }

                    switchTab(
                        item.itemId
                    )

                    // Small pop on the selected tab, like a tap response.
                    bottomNav
                        .findViewById<android.view.View>(
                            item.itemId
                        )
                        ?.let { tab ->
                            tab.animate()
                                .scaleX(1.15f)
                                .scaleY(1.15f)
                                .setDuration(110L)
                                .withEndAction {
                                    tab.animate()
                                        .scaleX(1f)
                                        .scaleY(1f)
                                        .setDuration(160L)
                                        .start()
                                }
                                .start()
                        }

                    true
                }
            }
        }
    }

    private fun maybeShowTermsConsent() {
        val prefs =
            getSharedPreferences(
                "AppPreferences",
                Context.MODE_PRIVATE
            )

        if (
            prefs.getBoolean(
                "hasAcceptedTerms",
                false
            )
        ) {
            return
        }

        val view =
            layoutInflater.inflate(
                R.layout.dialog_terms_consent,
                null
            )

        view.findViewById<TextView>(
            R.id.terms_link
        ).setOnClickListener {
            openUrl(
                getString(
                    R.string.terms_url
                )
            )
        }

        view.findViewById<TextView>(
            R.id.privacy_link
        ).setOnClickListener {
            openUrl(
                getString(
                    R.string.privacy_url
                )
            )
        }

        MaterialAlertDialogBuilder(
            this
        )
            .setView(
                view
            )
            .setCancelable(
                false
            )
            .setPositiveButton(
                R.string.terms_consent_agree
            ) { _, _ ->
                prefs
                    .edit()
                    .putBoolean(
                        "hasAcceptedTerms",
                        true
                    )
                    .apply()
            }
            .setNegativeButton(
                R.string.terms_consent_exit
            ) { _, _ ->
                finishAffinity()
            }
            .show()
    }

    private fun maybeShowWhatsNew() {
        val prefs =
            getSharedPreferences(
                "AppPreferences",
                Context.MODE_PRIVATE
            )

        if (
            !prefs.getBoolean(
                "hasAcceptedTerms",
                false
            )
        ) {
            return
        }

        val currentVersion =
            neth.iecal.curbox.BuildConfig
                .VERSION_CODE

        if (
            prefs.getInt(
                "lastSeenVersionCode",
                0
            ) ==
            currentVersion
        ) {
            return
        }

        prefs
            .edit()
            .putInt(
                "lastSeenVersionCode",
                currentVersion
            )
            .apply()

        if (
            !prefs.getBoolean(
                "isFirstLaunchComplete",
                false
            )
        ) {
            return
        }

        val changelog =
            try {
                assets.open(
                    "changelogs/$currentVersion.txt"
                )
                    .bufferedReader()
                    .use {
                        it.readText()
                    }
                    .trim()
            } catch (e: Exception) {
                return
            }

        if (changelog.isEmpty()) {
            return
        }

        MaterialAlertDialogBuilder(
            this
        )
            .setTitle(
                R.string.whats_new_title
            )
            .setMessage(
                changelog
            )
            .setPositiveButton(
                R.string.whats_new_dismiss,
                null
            )
            .show()
    }

    private fun openUrl(
        url: String
    ) {
        try {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        url
                    )
                )
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private val tabTags =
        mapOf(
            R.id.nav_usage to
                "tab_usage",
            R.id.nav_focus to
                "tab_focus",
            R.id.nav_reducers to
                "tab_reducers",
            R.id.nav_info to
                "tab_info"
        )

    private fun createTabFragment(
        itemId: Int
    ): Fragment =
        when (itemId) {
            R.id.nav_usage ->
                AllAppsUsageFragment()

            R.id.nav_focus ->
                FocusFragment()

            R.id.nav_reducers ->
                ReducersFragment()

            R.id.nav_info ->
                neth.iecal.curbox.ui.fragments.main.InfoFragment()

            else ->
                AllAppsUsageFragment()
        }

    private fun showTab(
        itemId: Int,
        commitNow: Boolean = false
    ) {
        val tag =
            tabTags[itemId]
                ?: return

        val fm =
            supportFragmentManager

        fm.popBackStackImmediate(
            null,
            FragmentManager
                .POP_BACK_STACK_INCLUSIVE
        )

        val transaction =
            fm.beginTransaction()

        for (
            (id, otherTag) in
            tabTags
        ) {
            if (
                id !=
                itemId
            ) {
                fm.findFragmentByTag(
                    otherTag
                )
                    ?.let {
                        transaction.hide(
                            it
                        )
                    }
            }
        }

        val target =
            fm.findFragmentByTag(
                tag
            )

        if (target == null) {
            transaction.add(
                R.id.fragment_holder,
                createTabFragment(
                    itemId
                ),
                tag
            )
        } else {
            transaction.show(
                target
            )
        }

        if (commitNow) {
            transaction.commitNow()
        } else {
            transaction.commit()
        }
    }

    private fun switchTab(
        itemId: Int
    ) {
        val container =
            findViewById<
                android.view.View
                >(
                R.id.fragment_holder
            )

        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.S
        ) {
            BlurFadeAnimator.fadeOut(
                container
            ) {
                showTab(
                    itemId,
                    commitNow = true
                )

                BlurFadeAnimator.fadeIn(
                    container
                )
            }
        } else {
            showTab(
                itemId
            )
        }
    }

    private var lastSystemBottom = 0
    private var lastSystemTop = 0

    /**
     * Real backdrop blur behind the floating nav pill on Android 12+ (API 31).
     * Older devices, or any failure, keep the translucent glass fill, which is
     * more opaque there so it stays readable without blur.
     */
    private fun setupNavGlass() {
        // Readability first: the pill is an opaque fill (no live blur layer,
        // which painted an opaque blob over the items on some screens).
        //
        // Children are clipped to the pill's rounded shape. The selected tab
        // highlight has its own, smaller corner radius, so without this it
        // paints past the pill's rounded ends and shows as a coloured block
        // at the edge of the bar.
        val nav =
            findViewById<android.view.View>(R.id.bottom_nav)
                ?: return

        val radius =
            34 * resources.displayMetrics.density

        nav.outlineProvider =
            object : android.view.ViewOutlineProvider() {
                override fun getOutline(
                    view: android.view.View,
                    outline: android.graphics.Outline
                ) {
                    outline.setRoundRect(
                        0,
                        0,
                        view.width,
                        view.height,
                        radius
                    )
                }
            }

        nav.clipToOutline = true
    }

    private val navClearancePx: Int
        get() {
            val nav = findViewById<android.view.View>(R.id.bottom_nav)
            return if (nav != null && nav.visibility == android.view.View.VISIBLE) {
                (92 * resources.displayMetrics.density).toInt() + lastSystemBottom
            } else {
                0
            }
        }

    /**
     * Gives each top-level vertical scroller bottom padding equal to the
     * floating bar clearance, without clipping to it.
     */
    private fun applyNavClearance(root: android.view.View) {
        // A screen whose own layout already ends in a pinned row (buttons
        // under a scrolling output) asks for the padding on its root, so the
        // row clears the bar instead of sitting under it.
        if (root.tag == "navClearanceRoot" && root is android.view.ViewGroup) {
            val applied = root.getTag(R.id.main) as? Int ?: 0
            val base = root.paddingBottom - applied
            root.clipToPadding = false
            root.setPadding(
                root.paddingLeft,
                root.paddingTop,
                root.paddingRight,
                base + navClearancePx
            )
            root.setTag(R.id.main, navClearancePx)
            return
        }
        var handled = false
        fun visit(v: android.view.View, insideScroller: Boolean) {
            val isScroller =
                (v is androidx.core.widget.NestedScrollView) ||
                    (v is android.widget.ScrollView) ||
                    (v is androidx.recyclerview.widget.RecyclerView) ||
                    (v is android.widget.ListView)
            if (v.tag == "noNavClearance") {
                handled = true
                return
            }
            if (isScroller && !insideScroller) {
                handled = true
                val tag = v.getTag(R.id.main) as? Int ?: 0
                val base = v.paddingBottom - tag
                (v as? android.view.ViewGroup)?.clipToPadding = false
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, base + navClearancePx)
                v.setTag(R.id.main, navClearancePx)
                return
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) visit(v.getChildAt(i), insideScroller || isScroller)
            }
        }
        visit(root, false)
        // Screens without any scroller (plain stacked views): pad the root itself.
        if (!handled && root is android.view.ViewGroup) {
            val tag = root.getTag(R.id.main) as? Int ?: 0
            val base = root.paddingBottom - tag
            root.clipToPadding = false
            root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, base + navClearancePx)
            root.setTag(R.id.main, navClearancePx)
        }
    }
}
