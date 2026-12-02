package neth.iecal.curbox.ui.fragments.main

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import neth.iecal.curbox.databinding.FragmentDirectAccessBinding
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.privileged.PersistentPrivilegesManager
import neth.iecal.curbox.utils.privileged.adb.DirectAccessLifecycleManager
import neth.iecal.curbox.utils.privileged.adb.DirectAccessOrchestrator

class DirectAccessFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID =
            "direct_access_fragment"

        private const val PAIRING_CODE_LENGTH =
            6
    }

    private var _binding:
        FragmentDirectAccessBinding? = null

    private val binding
        get() = _binding!!

    private var orchestrator:
        DirectAccessOrchestrator? = null

    private var operationInProgress =
        false

    /**
     * Android accepted Horus's persistent ADB identity, but the normal
     * Direct ADB connection failed afterwards.
     *
     * While true, the automatic-pairing button retries connection only.
     */
    private var retryConnectionVisible =
        false

    /**
     * True while the running operation is only a reconnect, not a pairing.
     * Pairing buttons stay usable then, and starting pairing replaces the
     * reconnect, the same as on first run.
     */
    private var reconnectOnly =
        false

    /**
     * True after automatic pairing encountered disabled Accessibility and
     * opened Android Accessibility Settings.
     *
     * When Horus resumes and Accessibility is enabled, automatic pairing
     * continues without requiring another button press.
     */
    private var waitingForAccessibilityReturn =
        false

    /**
     * Developer Options is opened only after Accessibility acknowledges that
     * capture and navigation are armed for the current session.
     */
    private var openSettingsWhenAccessibilityReady =
        false

    /**
     * Prevents repeated state callbacks from launching Settings more than once
     * during one automatic-pairing attempt.
     */
    private var settingsOpenedForCurrentAttempt =
        false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding =
            FragmentDirectAccessBinding.inflate(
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

        neth.iecal.curbox.ui.utils.LargeHeader.install(
            view,
            getString(neth.iecal.curbox.R.string.direct_access_tab),
            view.findViewById(neth.iecal.curbox.R.id.title)
        )

        orchestrator =
            DirectAccessOrchestrator(
                requireContext()
                    .applicationContext
            )

        binding
            .autoPairButton
            .setOnClickListener {
                if (retryConnectionVisible) {
                    retryPairedConnection()
                } else {
                    startAutomaticPairing(
                        openSettingsAfterReady =
                            true
                    )
                }
            }

        binding
            .openWirelessDebuggingButton
            .setOnClickListener {
                startAutomaticPairing(
                    openSettingsAfterReady =
                        true
                )
            }

        binding
            .reconnectButton
            .setOnClickListener {
                reconnect()
            }

        binding
            .showManualPairing
            .setOnClickListener {
                showManualPairing()
            }

        binding
            .manualPairButton
            .setOnClickListener {
                startManualPairing()
            }

        binding
            .disconnectButton
            .setOnClickListener {
                disconnect()
            }

        renderStatus()
    }

    private fun refreshGuidance() {
        val b = _binding ?: return
        neth.iecal.curbox.ui.views.GuidanceCards.render(
            b.guidanceContainer,
            emptySet()
        ) { refreshGuidance() }
    }

    override fun onResume() {
        super.onResume()

        if (_binding == null) {
            return
        }

        renderStatus()
        refreshGuidance()

        if (
            !operationInProgress &&
            neth.iecal.curbox.utils.privileged.adb.WirelessEnableRequest
                .consumeEnabled(requireContext())
        ) {
            startAutomaticPairing(
                openSettingsAfterReady =
                    true
            )
            return
        }

        if (
            waitingForAccessibilityReturn &&
            isCurBoxAccessibilityEnabled() &&
            !operationInProgress
        ) {
            waitingForAccessibilityReturn =
                false

            startAutomaticPairing(
                openSettingsAfterReady =
                    true
            )
        }
    }

    override fun onDestroyView() {
        neth.iecal.curbox.utils.privileged.adb.NavLog.log(context, "fragment onDestroyView (cancels orchestrator)")
        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        retryConnectionVisible =
            false

        orchestrator?.cancel()

        orchestrator =
            null

        _binding =
            null

        super.onDestroyView()
    }

    private fun startAutomaticPairing(
        openSettingsAfterReady: Boolean
    ) {
        neth.iecal.curbox.utils.privileged.adb.NavLog.log(
            context,
            "fragment startAutomaticPairing openSettings=$openSettingsAfterReady inProgress=$operationInProgress"
        )
        if (operationInProgress && !reconnectOnly) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        reconnectOnly =
            false

        hideManualPairing()

        retryConnectionVisible =
            false

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            openSettingsAfterReady

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            true
        )

        binding
            .autoPairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_018)

        binding
            .operationStatus
            .text =
            getString(neth.iecal.curbox.R.string.dax_019)

        currentOrchestrator.startAutoPairing(
            createListener(
                onConnected =
                    ::applyPersistentPrivilegesAndFinish,

                onFailure = { error ->
                    handleAutomaticPairingFailure(
                        error
                    )
                },

                onWirelessRequired = {
                    neth.iecal.curbox.utils.privileged.adb.NavLog.log(
                        context,
                        "fragment: Wireless debugging required, accessibility=${isCurBoxAccessibilityEnabled()}"
                    )
                    openSettingsWhenAccessibilityReady =
                        false

                    settingsOpenedForCurrentAttempt =
                        false

                    retryConnectionVisible =
                        false

                    setOperationInProgress(
                        false
                    )

                    binding
                        .autoPairButton
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_008)

                    renderStatus()

                    if (isCurBoxAccessibilityEnabled()) {
                        // Switch it on for the user, then come back and resume.
                        binding
                            .operationStatus
                            .text =
                            getString(neth.iecal.curbox.R.string.dax_020)
                        neth.iecal.curbox.utils.privileged.adb.WirelessEnableRequest
                            .request(requireContext())
                        openDeveloperOptions()
                    } else {
                        binding
                            .operationStatus
                            .text =
                            getString(neth.iecal.curbox.R.string.dax_021)
                        if (openSettingsAfterReady) {
                            openDeveloperOptions()
                        }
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
     * Retries the normal TLS connection without requesting another pairing
     * code. Android has already accepted Horus's persistent ADB identity.
     */
    private fun retryPairedConnection() {
        if (operationInProgress) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        retryConnectionVisible =
            false

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        hideManualPairing()

        reconnectOnly =
            true

        setOperationInProgress(
            true
        )

        binding
            .autoPairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_017)

        binding
            .operationStatus
            .text =
            getString(neth.iecal.curbox.R.string.dax_023)

        currentOrchestrator.ensureConnected(
            createListener(
                onConnected =
                    ::applyPersistentPrivilegesAndFinish,

                onPairingRequired = {
                    retryConnectionVisible =
                        false

                    setOperationInProgress(
                        false
                    )

                    binding
                        .autoPairButton
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_008)

                    binding
                        .operationStatus
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_024)

                    renderStatus()
                },

                onFailure = { error ->
                    showPairedConnectionFailure(
                        error
                    )
                }
            )
        )
    }

    private fun reconnect() {
        if (operationInProgress) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        retryConnectionVisible =
            false

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        reconnectOnly =
            true

        setOperationInProgress(
            true
        )

        binding
            .operationStatus
            .text =
            getString(neth.iecal.curbox.R.string.dax_027)

        currentOrchestrator.ensureConnected(
            createListener(
                onConnected =
                    ::applyPersistentPrivilegesAndFinish,

                onPairingRequired = {
                    setOperationInProgress(
                        false
                    )

                    binding
                        .autoPairButton
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_008)

                    binding
                        .operationStatus
                        .text =
                        getString(neth.iecal.curbox.R.string.dax_026)

                    renderStatus()
                }
            )
        )
    }

    private fun startManualPairing() {
        if (operationInProgress && !reconnectOnly) {
            return
        }

        val currentOrchestrator =
            orchestrator
                ?: return

        retryConnectionVisible =
            false

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        val pairingCode =
            binding
                .manualPairingCodeInput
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
                .manualPairingCodeLayout
                .error =
                getString(neth.iecal.curbox.R.string.dax_028)

            return
        }

        binding
            .manualPairingCodeLayout
            .error =
            null

        reconnectOnly =
            false

        setOperationInProgress(
            true
        )

        binding
            .operationStatus
            .text =
            getString(neth.iecal.curbox.R.string.dax_029)

        currentOrchestrator.pairAndConnect(
            pairingCode =
                pairingCode,

            listener =
                createListener(
                    onConnected =
                        ::applyPersistentPrivilegesAndFinish,

                    onFailure = { error ->
                        setOperationInProgress(
                            false
                        )

                        binding
                            .operationStatus
                            .text =
                            buildString {
                                append(
                                    getString(neth.iecal.curbox.R.string.dax_030)
                                )

                                error
                                    ?.message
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

                        renderStatus()
                    }
                )
        )
    }

    private fun applyPersistentPrivilegesAndFinish() {
        val appContext =
            context
                ?.applicationContext
                ?: return

        retryConnectionVisible =
            false

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        binding
            .operationStatus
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
                                hideManualPairing()

                                settingsOpenedForCurrentAttempt =
                                    false

                                binding
                                    .autoPairButton
                                    .text =
                                    getString(neth.iecal.curbox.R.string.dax_008)

                                binding
                                    .operationStatus
                                    .text =
                                    getString(neth.iecal.curbox.R.string.dax_032)
                            } else {
                                binding
                                    .operationStatus
                                    .text =
                                    buildString {
                                        append(
                                            getString(neth.iecal.curbox.R.string.dax_033)
                                        )

                                        result.error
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

                            renderStatus()
                        }
                    }
                }
        )
    }

    private fun disconnect() {
        if (operationInProgress) {
            return
        }

        retryConnectionVisible =
            false

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        orchestrator
            ?.disconnect()

        binding
            .autoPairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_008)

        binding
            .operationStatus
            .text =
            getString(neth.iecal.curbox.R.string.dax_034)

        renderStatus()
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

                    renderStatus()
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

                    if (onWirelessRequired != null) {
                        onWirelessRequired()
                    } else {
                        openSettingsWhenAccessibilityReady =
                            false

                        onFailure
                            ?.invoke(
                                cause
                            )
                            ?: showAutomaticPairingFailure(
                                cause
                            )
                    }

                    renderStatus()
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

                    if (onPairingRequired != null) {
                        onPairingRequired()
                    } else {
                        onFailure
                            ?.invoke(
                                cause
                            )
                            ?: showAutomaticPairingFailure(
                                cause
                            )
                    }

                    renderStatus()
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

                    onPairedConnectionFailed
                        ?.invoke(
                            cause
                        )
                        ?: showPairedConnectionFailure(
                            cause
                        )

                    renderStatus()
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

                    onFailure
                        ?.invoke(
                            error
                        )
                        ?: showAutomaticPairingFailure(
                            error
                        )

                    renderStatus()
                }
            }
        }
    }

    private fun showPairedConnectionFailure(
        cause: Throwable?
    ) {
        retryConnectionVisible =
            true

        waitingForAccessibilityReturn =
            false

        openSettingsWhenAccessibilityReady =
            false

        settingsOpenedForCurrentAttempt =
            false

        setOperationInProgress(
            false
        )

        hideManualPairing()

        binding
            .autoPairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_017)

        binding
            .operationStatus
            .text =
            buildString {
                append(
                    getString(neth.iecal.curbox.R.string.dax_035)
                )

                cause
                    ?.message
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

        renderStatus()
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

        if (
            isAccessibilityUnavailableError(
                error
            )
        ) {
            hideManualPairing()

            waitingForAccessibilityReturn =
                true

            binding
                .autoPairButton
                .text =
                getString(neth.iecal.curbox.R.string.dax_008)

            binding
                .operationStatus
                .text =
                getString(neth.iecal.curbox.R.string.dax_036)

            openAccessibilitySettings()

            return
        }

        waitingForAccessibilityReturn =
            false

        showAutomaticPairingFailure(
            error
        )
    }

    private fun isAccessibilityUnavailableError(
        error: Throwable?
    ): Boolean {
        val message =
            error
                ?.message
                ?.lowercase()
                .orEmpty()

        return message.contains(
            "accessibility service must be enabled"
        ) ||
            message.contains(
                "accessibility service did not become ready"
            )
    }

    private fun isCurBoxAccessibilityEnabled(): Boolean {
        val currentContext =
            context
                ?: return false

        return PermissionUtils
            .isAccessibilityServiceEnabled(
                currentContext,
                AppBlockerService::class.java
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
            .operationStatus
            .text =
            when (state) {
                DirectAccessOrchestrator.State.IDLE ->
                    getString(neth.iecal.curbox.R.string.dax_010)

                DirectAccessOrchestrator.State.INITIALIZING ->
                    getString(neth.iecal.curbox.R.string.dax_039)

                DirectAccessOrchestrator.State.ENABLING_WIRELESS_DEBUGGING ->
                    getString(neth.iecal.curbox.R.string.dax_040)

                DirectAccessOrchestrator.State.WIRELESS_DEBUGGING_REQUIRED ->
                    getString(neth.iecal.curbox.R.string.dax_041)

                DirectAccessOrchestrator.State.DISCOVERING ->
                    getString(neth.iecal.curbox.R.string.dax_042)

                DirectAccessOrchestrator.State.PAIRING_REQUIRED ->
                    getString(neth.iecal.curbox.R.string.dax_043)

                DirectAccessOrchestrator.State.WAITING_FOR_ACCESSIBILITY ->
                    getString(neth.iecal.curbox.R.string.dax_044)

                DirectAccessOrchestrator.State.WAITING_FOR_PAIRING_DIALOG ->
                    getString(neth.iecal.curbox.R.string.dax_045)

                DirectAccessOrchestrator.State.DISCOVERING_PAIRING ->
                    getString(neth.iecal.curbox.R.string.dax_046)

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

    private fun showAutomaticPairingFailure(
        cause: Throwable?
    ) {
        retryConnectionVisible =
            false

        openSettingsWhenAccessibilityReady =
            false

        binding
            .autoPairButton
            .text =
            getString(neth.iecal.curbox.R.string.dax_008)

        showManualPairing()

        binding
            .operationStatus
            .text =
            buildString {
                append(
                    getString(neth.iecal.curbox.R.string.dax_054)
                )

                cause
                    ?.message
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

    private fun showManualPairing() {
        binding
            .manualPairingCodeLayout
            .visibility =
            View.VISIBLE

        binding
            .manualPairButton
            .visibility =
            View.VISIBLE

        binding
            .showManualPairing
            .visibility =
            View.GONE
    }

    private fun hideManualPairing() {
        binding
            .manualPairingCodeLayout
            .visibility =
            View.GONE

        binding
            .manualPairingCodeLayout
            .error =
            null

        binding
            .manualPairButton
            .visibility =
            View.GONE

        binding
            .showManualPairing
            .visibility =
            View.VISIBLE
    }

    private fun renderStatus() {
        val currentOrchestrator =
            orchestrator
                ?: return

        val appContext =
            context
                ?.applicationContext
                ?: return

        val connected =
            currentOrchestrator.isConnected()

        val wirelessEnabled =
            currentOrchestrator
                .isWirelessDebuggingEnabled()

        val recoveryEnabled =
            DirectAccessLifecycleManager
                .isRecoveryEnabled(
                    appContext
                )

        // Re-pairing is only needed while not connected.
        binding.autoSetupCard.visibility =
            if (connected) android.view.View.GONE else android.view.View.VISIBLE

        binding
            .directAccessStatus
            .text =
            when {
                connected ->
                    getString(neth.iecal.curbox.R.string.dax_056)

                retryConnectionVisible ->
                    getString(neth.iecal.curbox.R.string.dax_057)

                recoveryEnabled ->
                    getString(neth.iecal.curbox.R.string.dax_058)

                else ->
                    getString(neth.iecal.curbox.R.string.dax_059)
            }

        binding
            .wirelessDebuggingStatus
            .text =
            if (wirelessEnabled) {
                getString(neth.iecal.curbox.R.string.dax_060)
            } else {
                getString(neth.iecal.curbox.R.string.dax_061)
            }

        binding
            .recoveryStatus
            .text =
            if (recoveryEnabled) {
                getString(neth.iecal.curbox.R.string.dax_062)
            } else {
                getString(neth.iecal.curbox.R.string.dax_063)
            }

        binding
            .reconnectButton
            .isEnabled =
            recoveryEnabled &&
                !connected &&
                !operationInProgress

        binding
            .disconnectButton
            .isEnabled =
            connected &&
                !operationInProgress

        binding
            .autoPairButton
            .isEnabled =
            !operationInProgress || reconnectOnly

        binding
            .openWirelessDebuggingButton
            .isEnabled =
            !operationInProgress || reconnectOnly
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

        if (!inProgress) {
            reconnectOnly =
                false
        }

        binding
            .autoPairButton
            .isEnabled =
            !inProgress || reconnectOnly

        binding
            .openWirelessDebuggingButton
            .isEnabled =
            !inProgress || reconnectOnly

        binding
            .manualPairingCodeInput
            .isEnabled =
            !inProgress

        binding
            .manualPairButton
            .isEnabled =
            !inProgress || reconnectOnly

        binding
            .showManualPairing
            .isEnabled =
            !inProgress

        renderStatus()
    }

    private fun openAccessibilitySettings() {
        // Ask the service to bring Horus back once it is granted (step 2).
        neth.iecal.curbox.utils.privileged.adb.AccessibilityReturnRequest.request(requireContext())
        try {
            PermissionUtils.openAccessibilityServiceScreen(
                requireContext(),
                AppBlockerService::class.java
            )
            return
        } catch (_: Throwable) {
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS
                )
            )
        } catch (
            _: ActivityNotFoundException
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
