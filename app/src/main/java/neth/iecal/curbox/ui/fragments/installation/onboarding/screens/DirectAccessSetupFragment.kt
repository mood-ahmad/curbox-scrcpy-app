package neth.iecal.curbox.ui.fragments.installation.onboarding.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import neth.iecal.curbox.databinding.FragmentDirectAccessSetupBinding
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.ui.fragments.installation.onboarding.OnboardingFragment
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.privileged.PersistentPrivilegesManager
import neth.iecal.curbox.utils.privileged.adb.DirectAccessLifecycleManager
import neth.iecal.curbox.utils.privileged.adb.DirectAccessOrchestrator

class DirectAccessSetupFragment : Fragment() {

    companion object {
        private const val PAIRING_CODE_LENGTH =
            6

        private const val SHIZUKU_PERMISSION_REQUEST_CODE =
            1001
    }

    private var _binding:
        FragmentDirectAccessSetupBinding? = null

    private val binding
        get() = _binding!!

    private var orchestrator:
        DirectAccessOrchestrator? = null

    private var operationInProgress =
        false

    /**
     * True after either Direct ADB or Shizuku has successfully applied the
     * persistent privileges required by CurBox.
     */
    private var privilegedAccessReady =
        false

    private var manualFallbackVisible =
        false

    /**
     * Android accepted CurBox's persistent ADB identity, but the normal
     * connection after pairing did not complete.
     */
    private var retryConnectionVisible =
        false

    /**
     * Developer Options is opened only after the Accessibility process
     * acknowledges that capture and navigation are armed.
     */
    private var openSettingsWhenAccessibilityReady =
        false

    private var settingsOpenedForCurrentAttempt =
        false

    /**
     * Set when CurBox sends the user to Accessibility Settings.
     *
     * When the user returns and AppBlockerService is enabled, automatic
     * pairing resumes without requiring another button press.
     */
    private var waitingForAccessibilityEnable =
        false

    private val shizukuPermissionListener =
        rikka.shizuku.Shizuku.OnRequestPermissionResultListener {
                requestCode,
                grantResult ->

            if (
                requestCode !=
                SHIZUKU_PERMISSION_REQUEST_CODE
            ) {
                return@OnRequestPermissionResultListener
            }

            postToUi {
                if (
                    grantResult ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    applyPersistentPrivilegesUsingShizuku()
                } else {
                    setOperationInProgress(
                        false
                    )

                    updateShizukuState()

                    binding
                        .statusText
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_067)
                }
            }
        }

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {
        super.onCreate(
            savedInstanceState
        )

        try {
            rikka.shizuku.Shizuku
                .addRequestPermissionResultListener(
                    shizukuPermissionListener
                )
        } catch (_: Throwable) {
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding =
            FragmentDirectAccessSetupBinding.inflate(
                inflater,
                container,
                false
            )

        return binding.root
    }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?
    ) {
        super.onViewCreated(
            view,
            savedInstanceState
        )

        val appContext =
            requireContext()
                .applicationContext

        orchestrator =
            DirectAccessOrchestrator(
                appContext
            )

        binding
            .openWirelessDebuggingButton
            .setOnClickListener {
                waitingForAccessibilityEnable =
                    false

                startAutomaticPairing(
                    openSettingsAfterReady =
                        true
                )
            }

        binding
            .pairButton
            .setOnClickListener {
                waitingForAccessibilityEnable =
                    false

                when {
                    retryConnectionVisible -> {
                        retryPairedConnection()
                    }

                    manualFallbackVisible -> {
                        startManualPairing()
                    }

                    else -> {
                        startAutomaticPairing(
                            openSettingsAfterReady =
                                true
                        )
                    }
                }
            }

        binding
            .shizukuButton
            .setOnClickListener {
                waitingForAccessibilityEnable =
                    false

                startShizukuSetup()
            }

        binding
            .continueButton
            .setOnClickListener {
                if (!privilegedAccessReady) {
                    return@setOnClickListener
                }

                val parent =
                    parentFragment
                        as? OnboardingFragment

                parent?.goToNextPage()
            }

        // Direct access is optional. A failed pairing or connection must
        // never trap someone on this screen.
        binding
            .skipButton
            .setOnClickListener {
                (parentFragment as? OnboardingFragment)?.goToNextPage()
            }

        updateWirelessDebuggingStatus()
        updateShizukuState()
        refreshGuidance()

        when {
            orchestrator
                ?.isConnected() == true -> {
                applyPersistentPrivilegesAfterDirectAdb()
            }

            DirectAccessLifecycleManager
                .isRecoveryEnabled(
                    appContext
                ) -> {
                startExistingConnectionRecovery()
            }

            else -> {
                showAutomaticPairingState()
            }
        }
    }

    override fun onResume() {
        super.onResume()

        if (_binding == null) {
            return
        }

        updateWirelessDebuggingStatus()
        updateShizukuState()
        refreshGuidance()

        resumeAfterAccessibilityEnable()
    }

    override fun onDestroyView() {
        waitingForAccessibilityEnable =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        orchestrator?.cancel()

        orchestrator =
            null

        _binding =
            null

        super.onDestroyView()
    }

    override fun onDestroy() {
        try {
            rikka.shizuku.Shizuku
                .removeRequestPermissionResultListener(
                    shizukuPermissionListener
                )
        } catch (_: Throwable) {
        }

        super.onDestroy()
    }

    /**
     * Resumes Direct ADB setup after the user returns from Accessibility
     * Settings.
     */
    private fun resumeAfterAccessibilityEnable() {
        if (
            !waitingForAccessibilityEnable ||
            operationInProgress ||
            privilegedAccessReady
        ) {
            return
        }

        val currentContext =
            context
                ?: return

        val enabled =
            PermissionUtils
                .isAccessibilityServiceEnabled(
                    currentContext,
                    AppBlockerService::class.java
                )

        if (!enabled) {
            binding
                .statusText
                .text =
                getString(neth.iecal.curbox.R.string.dax_038)

            return
        }

        waitingForAccessibilityEnable =
            false

        /*
         * Post the restart until the resumed view has finished its current
         * lifecycle callback.
         */
        binding.root.post {
            if (
                _binding == null ||
                operationInProgress ||
                privilegedAccessReady
            ) {
                return@post
            }

            startAutomaticPairing(
                openSettingsAfterReady =
                    true
            )
        }
    }

    private fun startExistingConnectionRecovery() {
        if (operationInProgress) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        waitingForAccessibilityEnable =
            false

        manualFallbackVisible =
            false

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            true
        )

        hidePairingCodeInput()

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_027)

        currentOrchestrator.ensureConnected(
            createListener(
                onConnected =
                    ::applyPersistentPrivilegesAfterDirectAdb,

                onPairingRequired = {
                    showAutomaticPairingState()

                    binding
                        .statusText
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_025)
                }
            )
        )
    }

    private fun startAutomaticPairing(
        openSettingsAfterReady: Boolean
    ) {
        if (operationInProgress) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        manualFallbackVisible =
            false

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            openSettingsAfterReady

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            true
        )

        hidePairingCodeInput()

        binding
            .pairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_018)

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_019)

        currentOrchestrator.startAutoPairing(
            createListener(
                onConnected =
                    ::applyPersistentPrivilegesAfterDirectAdb,

                onFailure = { error ->
                    handleAutomaticPairingFailure(
                        error
                    )
                },

                onWirelessRequired = {
                    openSettingsWhenAccessibilityReady =
                        false

                    settingsOpenedForCurrentAttempt =
                        false

                    retryConnectionVisible =
                        false

                    setOperationInProgress(
                        false
                    )

                    hidePairingCodeInput()

                    binding
                        .statusText
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_022)

                    updateWirelessDebuggingStatus()

                    if (openSettingsAfterReady) {
                        openDeveloperOptions()
                    }
                },

                onPairedConnectionFailed = { error ->
                    showPairedConnectionFailure(
                        error
                    )
                }
            )
        )
    }

    /**
     * Retries the normal ADB connection without requesting another pairing
     * code.
     */
    private fun retryPairedConnection() {
        if (operationInProgress) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        waitingForAccessibilityEnable =
            false

        retryConnectionVisible =
            false

        manualFallbackVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        hidePairingCodeInput()

        setOperationInProgress(
            true
        )

        binding
            .pairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_017)

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_023)

        currentOrchestrator.ensureConnected(
            createListener(
                onConnected =
                    ::applyPersistentPrivilegesAfterDirectAdb,

                onPairingRequired = {
                    showAutomaticPairingState()

                    binding
                        .statusText
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_024)
                }
            )
        )
    }

    private fun startManualPairing() {
        if (operationInProgress) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        waitingForAccessibilityEnable =
            false

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        val pairingCode =
            binding
                .pairingCodeInput
                .text
                ?.toString()
                ?.trim()
                .orEmpty()

        if (
            pairingCode.length !=
            PAIRING_CODE_LENGTH ||
            pairingCode.any {
                !it.isDigit()
            }
        ) {
            binding
                .pairingCodeLayout
                .error =
                getString(neth.iecal.curbox.R.string.dax_028)

            return
        }

        binding
            .pairingCodeLayout
            .error =
            null

        setOperationInProgress(
            true
        )

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_029)

        currentOrchestrator.pairAndConnect(
            pairingCode =
                pairingCode,
            listener =
                createListener(
                    onConnected =
                        ::applyPersistentPrivilegesAfterDirectAdb,

                    onFailure = { error ->
                        showManualFallback(
                            error
                        )
                    }
                )
        )
    }

    private fun startShizukuSetup() {
        if (operationInProgress) {
            return
        }

        waitingForAccessibilityEnable =
            false

        if (
            !PermissionUtils
                .isShizukuAvailable()
        ) {
            updateShizukuState()

            binding
                .statusText
                .text =
                getString(neth.iecal.curbox.R.string.dax_068)

            return
        }

        manualFallbackVisible =
            false

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            true
        )

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_069)

        if (
            PermissionUtils
                .hasShizukuPermission()
        ) {
            applyPersistentPrivilegesUsingShizuku()
            return
        }

        try {
            rikka.shizuku.Shizuku
                .requestPermission(
                    SHIZUKU_PERMISSION_REQUEST_CODE
                )
        } catch (error: Throwable) {
            setOperationInProgress(
                false
            )

            updateShizukuState()

            binding
                .statusText
                .text =
                buildErrorMessage(
                    prefix =
                        getString(neth.iecal.curbox.R.string.dax_070),
                    cause =
                        error.message
                )
        }
    }

    private fun applyPersistentPrivilegesUsingShizuku() {
        val appContext =
            context
                ?.applicationContext

        if (appContext == null) {
            setOperationInProgress(
                false
            )

            return
        }

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_031)

        PersistentPrivilegesManager.apply(
            context =
                appContext,
            listener =
                object :
                    PersistentPrivilegesManager.Listener {

                    override fun onComplete(
                        result:
                            PersistentPrivilegesManager.Result
                    ) {
                        postToUi {
                            setOperationInProgress(
                                false
                            )

                            updateShizukuState()

                            if (result.success) {
                                showPrivilegedAccessReady(
                                    message =
                                        getString(neth.iecal.curbox.R.string.dax_071)
                                )
                            } else {
                                privilegedAccessReady =
                                    false

                                binding
                                    .continueButton
                                    .isEnabled =
                                    false

                                binding
                                    .statusText
                                    .text =
                                    buildErrorMessage(
                                        prefix =
                                            getString(neth.iecal.curbox.R.string.dax_072),
                                        cause =
                                            result.error
                                    )
                            }
                        }
                    }
                }
        )
    }

    private fun applyPersistentPrivilegesAfterDirectAdb() {
        val appContext =
            context
                ?.applicationContext
                ?: return

        waitingForAccessibilityEnable =
            false

        openSettingsWhenAccessibilityReady =
            false

        retryConnectionVisible =
            false

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_031)

        PersistentPrivilegesManager.apply(
            context =
                appContext,
            listener =
                object :
                    PersistentPrivilegesManager.Listener {

                    override fun onComplete(
                        result:
                            PersistentPrivilegesManager.Result
                    ) {
                        postToUi {
                            setOperationInProgress(
                                false
                            )

                            if (result.success) {
                                showConnectedState()
                            } else {
                                privilegedAccessReady =
                                    false

                                binding
                                    .continueButton
                                    .isEnabled =
                                    false

                                binding
                                    .statusText
                                    .text =
                                    buildErrorMessage(
                                        prefix =
                                            getString(neth.iecal.curbox.R.string.dax_033),
                                        cause =
                                            result.error
                                    )
                            }
                        }
                    }
                }
        )
    }

    private fun createListener(
        onConnected: () -> Unit,
        onFailure: ((Throwable?) -> Unit)? = null,
        onWirelessRequired: (() -> Unit)? = null,
        onPairingRequired: (() -> Unit)? = null,
        onPairedConnectionFailed: ((Throwable) -> Unit)? = null
    ): DirectAccessOrchestrator.Listener {

        return object :
            DirectAccessOrchestrator.Listener {

            override fun onStateChanged(
                state:
                    DirectAccessOrchestrator.State
            ) {
                postToUi {
                    showState(
                        state
                    )

                    maybeOpenSettingsAfterAccessibilityReady(
                        state
                    )
                }
            }

            override fun onConnected() {
                postToUi {
                    openSettingsWhenAccessibilityReady =
                        false

                    onConnected()
                }
            }

            override fun onWirelessDebuggingRequired(
                cause: Throwable?
            ) {
                postToUi {
                    setOperationInProgress(
                        false
                    )

                    privilegedAccessReady =
                        false

                    binding
                        .continueButton
                        .isEnabled =
                        false

                    if (onWirelessRequired != null) {
                        onWirelessRequired()
                    } else {
                        showManualFallback(
                            cause
                        )
                    }
                }
            }

            override fun onPairingRequired(
                cause: Throwable?
            ) {
                postToUi {
                    openSettingsWhenAccessibilityReady =
                        false

                    setOperationInProgress(
                        false
                    )

                    privilegedAccessReady =
                        false

                    binding
                        .continueButton
                        .isEnabled =
                        false

                    if (onPairingRequired != null) {
                        onPairingRequired()
                    } else {
                        onFailure
                            ?.invoke(
                                cause
                            )
                            ?: showManualFallback(
                                cause
                            )
                    }
                }
            }

            override fun onPairedConnectionFailed(
                cause: Throwable
            ) {
                postToUi {
                    openSettingsWhenAccessibilityReady =
                        false

                    setOperationInProgress(
                        false
                    )

                    privilegedAccessReady =
                        false

                    binding
                        .continueButton
                        .isEnabled =
                        false

                    onPairedConnectionFailed
                        ?.invoke(
                            cause
                        )
                        ?: showPairedConnectionFailure(
                            cause
                        )
                }
            }

            override fun onError(
                error: Throwable
            ) {
                postToUi {
                    openSettingsWhenAccessibilityReady =
                        false

                    setOperationInProgress(
                        false
                    )

                    privilegedAccessReady =
                        false

                    binding
                        .continueButton
                        .isEnabled =
                        false

                    onFailure
                        ?.invoke(
                            error
                        )
                        ?: showManualFallback(
                            error
                        )
                }
            }
        }
    }

    private fun showPairedConnectionFailure(
        cause: Throwable?
    ) {
        waitingForAccessibilityEnable =
            false

        manualFallbackVisible =
            false

        retryConnectionVisible =
            true

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            false
        )

        hidePairingCodeInput()

        binding
            .pairButton
            .visibility =
            View.VISIBLE

        binding
            .pairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_017)

        binding
            .openWirelessDebuggingButton
            .visibility =
            View.GONE

        binding
            .continueButton
            .isEnabled =
            false

        binding
            .statusText
            .text =
            buildErrorMessage(
                prefix =
                    getString(neth.iecal.curbox.R.string.dax_035),
                cause =
                    cause?.message
            )

        refreshGuidance()
    }

    private fun handleAutomaticPairingFailure(
        error: Throwable?
    ) {
        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        retryConnectionVisible =
            false

        setOperationInProgress(
            false
        )

        val message =
            error
                ?.message
                ?.lowercase()
                .orEmpty()

        if (
            message.contains(
                "accessibility service must be enabled"
            )
        ) {
            manualFallbackVisible =
                false

            waitingForAccessibilityEnable =
                true

            hidePairingCodeInput()

            binding
                .pairButton
                .visibility =
                View.VISIBLE

            binding
                .pairButton
                .text =
                getString(neth.iecal.curbox.R.string.dax_008)

            binding
                .openWirelessDebuggingButton
                .visibility =
                View.VISIBLE

            binding
                .continueButton
                .isEnabled =
                false

            binding
                .statusText
                .text =
                getString(neth.iecal.curbox.R.string.dax_037)

            openAccessibilitySettings()

            return
        }

        if (
            message.contains(
                "accessibility service did not become ready"
            )
        ) {
            manualFallbackVisible =
                false

            waitingForAccessibilityEnable =
                false

            showAutomaticPairingState()

            binding
                .statusText
                .text =
                getString(neth.iecal.curbox.R.string.dax_073)

            return
        }

        waitingForAccessibilityEnable =
            false

        showManualFallback(
            error
        )
    }

    private fun maybeOpenSettingsAfterAccessibilityReady(
        state: DirectAccessOrchestrator.State
    ) {
        if (
            state !=
            DirectAccessOrchestrator.State.WAITING_FOR_PAIRING_DIALOG
        ) {
            return
        }

        if (
            !openSettingsWhenAccessibilityReady ||
            settingsOpenedForCurrentAttempt
        ) {
            return
        }

        settingsOpenedForCurrentAttempt =
            true

        openDeveloperOptions()
    }

    private fun showState(
        state: DirectAccessOrchestrator.State
    ) {
        binding
            .statusText
            .text =
            when (state) {
                DirectAccessOrchestrator.State.IDLE ->
                    getString(neth.iecal.curbox.R.string.dax_074)

                DirectAccessOrchestrator.State.INITIALIZING ->
                    getString(neth.iecal.curbox.R.string.dax_039)

                DirectAccessOrchestrator.State.ENABLING_WIRELESS_DEBUGGING ->
                    getString(neth.iecal.curbox.R.string.dax_040)

                DirectAccessOrchestrator.State.WIRELESS_DEBUGGING_REQUIRED ->
                    getString(neth.iecal.curbox.R.string.dax_041)

                DirectAccessOrchestrator.State.DISCOVERING ->
                    getString(neth.iecal.curbox.R.string.dax_042)

                DirectAccessOrchestrator.State.PAIRING_REQUIRED ->
                    getString(neth.iecal.curbox.R.string.dax_075)

                DirectAccessOrchestrator.State.WAITING_FOR_ACCESSIBILITY ->
                    getString(neth.iecal.curbox.R.string.dax_044)

                DirectAccessOrchestrator.State.WAITING_FOR_PAIRING_DIALOG ->
                    getString(neth.iecal.curbox.R.string.dax_045)

                DirectAccessOrchestrator.State.DISCOVERING_PAIRING ->
                    getString(neth.iecal.curbox.R.string.dax_047)

                DirectAccessOrchestrator.State.PAIRING ->
                    getString(neth.iecal.curbox.R.string.dax_048)

                DirectAccessOrchestrator.State.PAIRED ->
                    getString(neth.iecal.curbox.R.string.dax_049)

                DirectAccessOrchestrator.State.DISCOVERING_CONNECTION ->
                    getString(neth.iecal.curbox.R.string.dax_050)

                DirectAccessOrchestrator.State.CONNECTING ->
                    getString(neth.iecal.curbox.R.string.dax_051)

                DirectAccessOrchestrator.State.CONNECTED ->
                    getString(neth.iecal.curbox.R.string.dax_052)

                DirectAccessOrchestrator.State.ERROR ->
                    getString(neth.iecal.curbox.R.string.dax_053)
            }
    }

    private fun showConnectedState() {
        showPrivilegedAccessReady(
            message =
                getString(neth.iecal.curbox.R.string.dax_032)
        )

        binding
            .openWirelessDebuggingButton
            .visibility =
            View.GONE

        binding
            .pairButton
            .visibility =
            View.GONE

        updateWirelessDebuggingStatus()
    }

    private fun showPrivilegedAccessReady(
        message: String
    ) {
        waitingForAccessibilityEnable =
            false

        privilegedAccessReady =
            true

        manualFallbackVisible =
            false

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            false
        )

        hidePairingCodeInput()

        binding
            .statusText
            .text =
            message

        binding
            .continueButton
            .isEnabled =
            true

        updateShizukuState()
    }

    private fun showAutomaticPairingState() {
        privilegedAccessReady =
            false

        manualFallbackVisible =
            false

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            false
        )

        hidePairingCodeInput()

        binding
            .openWirelessDebuggingButton
            .visibility =
            View.VISIBLE

        binding
            .pairButton
            .visibility =
            View.VISIBLE

        binding
            .pairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_008)

        binding
            .continueButton
            .isEnabled =
            false

        binding
            .statusText
            .text =
            getString(neth.iecal.curbox.R.string.dax_076)

        updateWirelessDebuggingStatus()
        updateShizukuState()
    }

    private fun showManualFallback(
        cause: Throwable?
    ) {
        waitingForAccessibilityEnable =
            false

        manualFallbackVisible =
            true

        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        setOperationInProgress(
            false
        )

        binding
            .pairingCodeLayout
            .visibility =
            View.VISIBLE

        binding
            .pairButton
            .visibility =
            View.VISIBLE

        binding
            .pairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_012)

        binding
            .openWirelessDebuggingButton
            .visibility =
            View.VISIBLE

        binding
            .continueButton
            .isEnabled =
            false

        binding
            .statusText
            .text =
            buildErrorMessage(
                prefix =
                    getString(neth.iecal.curbox.R.string.dax_055),
                cause =
                    cause?.message
            )

        refreshGuidance()
    }

    /**
     * Shows the guidance cards that match what the device needs right now.
     * Conditions are probed from system state, never from Settings text.
     */
    private fun refreshGuidance() {
        val currentBinding = _binding ?: return
        val extra = mutableSetOf<neth.iecal.curbox.utils.privileged.adb.DirectAccessGuidance.Card>()
        if (retryConnectionVisible) {
            extra.add(neth.iecal.curbox.utils.privileged.adb.DirectAccessGuidance.Card.PAIRED_NOT_CONNECTED)
        }
        if (manualFallbackVisible) {
            extra.add(neth.iecal.curbox.utils.privileged.adb.DirectAccessGuidance.Card.MANUAL_PAIRING)
        }
        neth.iecal.curbox.ui.views.GuidanceCards.render(
            currentBinding.guidanceContainer,
            extra
        ) { refreshGuidance() }
    }

    private fun buildErrorMessage(
        prefix: String,
        cause: String?
    ): String {
        return buildString {
            append(
                prefix
            )

            cause
                ?.takeIf {
                    it.isNotBlank()
                }
                ?.let {
                    append(
                        "\n"
                    )

                    append(
                        it
                    )
                }
        }
    }

    private fun hidePairingCodeInput() {
        binding
            .pairingCodeLayout
            .visibility =
            View.GONE

        binding
            .pairingCodeLayout
            .error =
            null
    }

    private fun setOperationInProgress(
        inProgress: Boolean
    ) {
        operationInProgress =
            inProgress

        binding
            .progressIndicator
            .visibility =
            if (inProgress) {
                View.VISIBLE
            } else {
                View.GONE
            }

        binding
            .pairButton
            .isEnabled =
            !inProgress

        binding
            .pairingCodeInput
            .isEnabled =
            !inProgress

        binding
            .openWirelessDebuggingButton
            .isEnabled =
            !inProgress

        binding
            .shizukuButton
            .isEnabled =
            !inProgress &&
                PermissionUtils
                    .isShizukuAvailable()
    }

    private fun updateWirelessDebuggingStatus() {
        val enabled =
            orchestrator
                ?.isWirelessDebuggingEnabled() ==
                true

        binding
            .wirelessDebuggingStatus
            .text =
            if (enabled) {
                getString(neth.iecal.curbox.R.string.dax_078)
            } else {
                getString(neth.iecal.curbox.R.string.dax_079)
            }
    }

    private fun updateShizukuState() {
        val currentBinding =
            _binding
                ?: return

        val available =
            false

        currentBinding
            .shizukuCard
            .visibility =
            if (available) {
                View.VISIBLE
            } else {
                View.GONE
            }

        if (!available) {
            return
        }

        val permissionGranted =
            PermissionUtils
                .hasShizukuPermission()

        currentBinding
            .shizukuStatus
            .text =
            if (permissionGranted) {
                getString(neth.iecal.curbox.R.string.dax_080)
            } else {
                getString(neth.iecal.curbox.R.string.dax_081)
            }

        currentBinding
            .shizukuButton
            .text =
            if (permissionGranted) {
                getString(neth.iecal.curbox.R.string.dax_082)
            } else {
                getString(neth.iecal.curbox.R.string.dax_083)
            }

        currentBinding
            .shizukuButton
            .isEnabled =
            !operationInProgress
    }

    private fun openAccessibilitySettings() {
        neth.iecal.curbox.utils.privileged.adb.AccessibilityReturnRequest.request(requireContext())
        try {
            PermissionUtils
                .openAccessibilityServiceScreen(
                    requireContext(),
                    AppBlockerService::class.java
                )
        } catch (
            _: ActivityNotFoundException
        ) {
            startActivity(
                Intent(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS
                )
            )
        } catch (
            _: Throwable
        ) {
            startActivity(
                Intent(
                    Settings.ACTION_SETTINGS
                )
            )
        }
    }

    private fun openDeveloperOptions() {
        neth.iecal.curbox.utils.privileged.adb.SettingsLauncher.openBest(requireContext())
    }

    private fun postToUi(
        action: () -> Unit
    ) {
        val currentActivity =
            activity
                ?: return

        currentActivity.runOnUiThread {
            if (_binding == null) {
                return@runOnUiThread
            }

            action()
        }
    }
}
