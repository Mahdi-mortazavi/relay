package io.relay.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import android.widget.Toast
import io.relay.app.ui.OnboardingScreen
import io.relay.app.ui.OnboardingStep
import io.relay.app.ui.StepAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.HelperSetupService
import io.relay.app.core.ConnectionState
import io.relay.app.service.HomeScreenExtras
import io.relay.app.service.Settings as RelaySettings
import io.relay.app.net.VpnLockdown
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.VpnStatus
import io.relay.app.service.DiagnosticReport
import io.relay.app.ui.HomeScreen
import io.relay.app.ui.MainViewModel
import io.relay.app.ui.theme.RelayBackground
import io.relay.app.ui.theme.RelayTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    /**
     * Set when the launcher shortcut brought us here, cleared once acted on.
     *
     * A flag rather than a direct call into the view model, because starting
     * has to go through the same path the button does — the notification
     * permission prompt lives in a Compose launcher, and a second way in would
     * be a second place for that to be forgotten.
     */
    private val startRequested = MutableStateFlow(false)

    /**
     * API 37 is the first Android that gates local-network traffic. Below it the
     * permission does not exist, so asking would only show a dialog for nothing.
     */
    private fun needsLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

    /** Which way of sharing the permission prompts on screen are leading to. */
    private var startHow: () -> Unit = { viewModel.startSharing() }

    /** The rest of the way to sharing once local-network access has been dealt with. */
    private fun requestStart(askNotifications: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            askNotifications(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startHow()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readStartRequest(intent)
        // Nothing called this, so the update banner below has never appeared for
        // anyone: updateAvailable stayed null for every build that shipped it.
        viewModel.checkForUpdate(
            runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrNull() ?: "unknown",
        )
        enableEdgeToEdge()
        setContent {
            val themeMode by viewModel.themeMode.collectAsState()
            RelayTheme(themeMode = themeMode) {
                RelayBackground {
                    val state by viewModel.state.collectAsState()
                    val telemetry by viewModel.telemetry.collectAsState()
                    val preFlight by viewModel.preFlight.collectAsState()
                    val upstreamProxy by viewModel.upstreamProxy.collectAsState()
                    val proxyScan by viewModel.proxyScan.collectAsState()
                    val automaticRoute by viewModel.automaticRoute.collectAsState()
                    val currentRoute by viewModel.currentRoute.collectAsState()
                    val customDns by viewModel.customDns.collectAsState()
                    val dohUrl by viewModel.dohUrl.collectAsState()
                    val tetherTtl65 by viewModel.tetherTtl65.collectAsState()
                    val icmpRelay by viewModel.icmpRelay.collectAsState()
                    val uploadLimitKbps by viewModel.uploadLimitKbps.collectAsState()
                    val downloadLimitKbps by viewModel.downloadLimitKbps.collectAsState()
                    val quotaMb by viewModel.quotaMb.collectAsState()
                    val inboundForwardsSpec by viewModel.inboundForwardsSpec.collectAsState()
                    val adbBridgeEnabled by viewModel.adbBridgeEnabled.collectAsState()
                    val lanHelper by viewModel.lanHelper.collectAsState()
                    val shizuku by viewModel.shizuku.collectAsState()
                    val ownHelper by viewModel.ownHelper.collectAsState()
                    val helperQuestion by OwnHelper.question.collectAsState()
                    val batteryExempt by viewModel.batteryExempt.collectAsState()
                    val warnings by viewModel.warnings.collectAsState()
                    val logs by viewModel.logs.collectAsState()

                    val notificationPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { startHow() } // start regardless; the notification just may not show

                    // Android 17 blocks local-network traffic for an app that targets
                    // API 37 until the person allows it, and does so silently: the
                    // beacon never leaves the phone and the pairing port never
                    // completes a handshake, while sharing reports nothing wrong.
                    // Asked before the notification prompt, and sharing starts either
                    // way -- a refusal should leave the app usable, not stuck.
                    val localNetworkPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { requestStart { notificationPermission.launch(it) } }
                    val start = { how: () -> Unit ->
                        startHow = how
                        if (needsLocalNetworkPermission()) {
                            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        } else {
                            requestStart { notificationPermission.launch(it) }
                        }
                    }
                    val startSharing = { start { viewModel.startSharing() } }

                    val wifiDirectPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            start { viewModel.startWifiDirect() }
                        } else {
                            Toast.makeText(this@MainActivity, R.string.wifi_direct_denied, Toast.LENGTH_LONG).show()
                        }
                    }
                    val startWifiDirectWithPerm = {
                        val perm = if (Build.VERSION.SDK_INT >= 33) {
                            Manifest.permission.NEARBY_WIFI_DEVICES
                        } else {
                            Manifest.permission.ACCESS_FINE_LOCATION
                        }
                        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) {
                            start { viewModel.startWifiDirect() }
                        } else {
                            wifiDirectPermission.launch(perm)
                        }
                    }

                    // Re-check the exemption whenever the user returns from Settings,
                    // and watch the cable for as long as the screen is in front of
                    // someone. watchCable suspends forever, so it is cancelled on
                    // the way out of RESUMED and restarted on the way back in --
                    // which is also what makes returning from the tethering screen
                    // update the card immediately rather than up to two seconds later.
                    val lifecycleOwner = LocalLifecycleOwner.current
                    LaunchedEffect(lifecycleOwner) {
                        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            viewModel.refreshBatteryExempt()
                            viewModel.refreshPreFlight()
                            viewModel.watchCable()
                        }
                    }

                    val pendingNow by ConnectionRepository.clientGate.pending.collectAsState()
                    // A copy, so a tap answers the prompt that was drawn.
                    val pendingClient = pendingNow
                    val trustedDevices by viewModel.trustedDevices.collectAsState()
                    val updateAvailable by viewModel.updateAvailable.collectAsState()
                    val cable by viewModel.cable.collectAsState()

                    // The launcher shortcut. Honoured only from Idle: arriving
                    // here while already sharing means the person tapped it out
                    // of habit, and restarting would rotate the keys and drop
                    // the PC that is currently connected.
                    val wantsStart by startRequested.collectAsState()
                    LaunchedEffect(wantsStart, state) {
                        if (!wantsStart) return@LaunchedEffect
                        startRequested.value = false
                        if (state !is ConnectionState.Idle) return@LaunchedEffect
                        startSharing()
                    }

                    // First launch only. Everything it offers is reachable
                    // from Advanced afterwards, so it never has to be shown twice.
                    val settings = remember { RelaySettings(this@MainActivity) }
                    var onboarding by remember { mutableStateOf(!settings.onboarded) }
                    if (onboarding) {
                        OnboardingScreen(
                            steps = onboardingSteps(batteryExempt),
                            onDone = {
                                settings.onboarded = true
                                onboarding = false
                            },
                        )
                        return@RelayBackground
                    }

                    HomeScreen(
                        state = state,
                        batteryExempt = batteryExempt,
                        warnings = warnings,
                        themeMode = themeMode,
                        fullModeAvailable = viewModel.fullModeAvailable,
                        logs = logs,
                        onStart = startSharing,
                        onStop = viewModel::stopSharing,
                        onRetry = viewModel::retry,
                        onDismissError = viewModel::dismissError,
                        onAllowBattery = ::requestBatteryExemption,
                        onDismissWarning = viewModel::dismissWarning,
                        onSetTheme = viewModel::setThemeMode,
                        upstreamProxy = upstreamProxy,
                        onSetUpstreamProxy = viewModel::setUpstreamProxy,
                        proxyScan = proxyScan,
                        onScanForProxy = viewModel::scanForProxy,
                        onUseFoundProxy = viewModel::useFoundProxy,
                        automaticRoute = automaticRoute,
                        onSetAutomaticRoute = viewModel::setAutomaticRoute,
                        currentRoute = currentRoute,
                        onClearLogs = viewModel::clearLogs,
                        // The banner used to offer an update it had no way to
                        // deliver: HomeScreen took this lambda, nothing passed
                        // one, and the default was empty.
                        onGetUpdate = viewModel::getUpdate,
                        onShareLogs = {
                            // Built here rather than in the view model because the
                            // report needs the installed version, and the share
                            // sheet needs an Activity to launch from.
                            val version = runCatching {
                                packageManager.getPackageInfo(packageName, 0).versionName
                            }.getOrNull() ?: "unknown"
                            val report = DiagnosticReport.build(
                                state, logs,
                                appVersion = version,
                                vpnLockdown = VpnLockdown.describe(
                                    VpnLockdown.read(this@MainActivity)
                                ),
                                internet = VpnStatus.describeInternet(this@MainActivity),
                            )
                            startActivity(DiagnosticReport.shareIntent(this@MainActivity, report))
                        },
                        updateAvailable = updateAvailable,
                        pendingClient = pendingClient?.address,
                        pendingClientName = pendingClient?.name,
                        pendingClientCanTrust = pendingClient?.provenKey != null,
                        onApproveClientAlways = {
                            pendingClient?.let {
                                ConnectionRepository.clientGate.resolve(it.address, allowed = true, remember = true, id = it.id)
                            }
                        },
                        trustedDevices = trustedDevices,
                        onRemoveTrusted = viewModel::removeTrusted,
                        onClearTrusted = viewModel::clearTrusted,
                        onOpenNetworkSettings = ::openNetworkSettings,
                        onApproveClient = { allowed ->
                            pendingClient?.let {
                                ConnectionRepository.clientGate.resolve(it.address, allowed, id = it.id)
                            }
                        },
                        cable = cable,
                        onTurnOnUsb = viewModel::openTetheringSettings,
                        onDismissUsbOffer = viewModel::dismissUsbOffer,
                        onOpenVpnSettings = viewModel::openVpnSettings,
                        telemetry = telemetry,
                        preFlight = preFlight,
                        customDns = customDns,
                        onSetCustomDns = viewModel::setCustomDns,
                        dohUrl = dohUrl,
                        onSetDohUrl = viewModel::setDohUrl,
                        tetherTtl65 = tetherTtl65,
                        onSetTetherTtl65 = viewModel::setTetherTtl65,
                        icmpRelay = icmpRelay,
                        onSetIcmpRelay = viewModel::setIcmpRelay,
                        uploadLimitKbps = uploadLimitKbps,
                        onSetUploadLimitKbps = viewModel::setUploadLimitKbps,
                        downloadLimitKbps = downloadLimitKbps,
                        onSetDownloadLimitKbps = viewModel::setDownloadLimitKbps,
                        quotaMb = quotaMb,
                        onSetQuotaMb = viewModel::setQuotaMb,
                        inboundForwardsSpec = inboundForwardsSpec,
                        onAddInboundForward = viewModel::addInboundForwardRule,
                        onRemoveInboundForward = viewModel::removeInboundForwardRule,
                        adbBridgeEnabled = adbBridgeEnabled,
                        helperQuestion = helperQuestion,
                        ownHelper = ownHelper,
                        onSetOwnHelper = viewModel::setOwnHelper,
                        lanHelper = lanHelper,
                        onSetLanHelper = viewModel::setLanHelper,
                        onStartHelperHere = {
                            // Asks for what it needs first. Refused, the screen says what is missing.
                            start { if (HelperSetupService.mayNotify(this@MainActivity)) HelperSetupService.start(this@MainActivity) }
                        },
                        shizuku = shizuku,
                        onSetAdbBridgeEnabled = viewModel::setAdbBridgeEnabled,
                        onStartAdbBridge = { start { viewModel.startAdbBridge() } },
                        onStartWifiDirect = startWifiDirectWithPerm,
                    )
                }
            }
        }
    }

    /**
     * singleTop means a shortcut tap on an already-open Relay arrives here
     * rather than through onCreate, so both have to read it.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readStartRequest(intent)
    }

    private fun readStartRequest(intent: Intent?) {
        if (intent?.action == ACTION_START_SHARING) startRequested.value = true
    }

    companion object {
        /** Declared in the manifest and in res/xml/shortcuts.xml; keep the three in step. */
        const val ACTION_START_SHARING = "io.relay.app.action.START_SHARING"
    }


    /**
     * The first-run checklist.
     *
     * Each step is a button when Android will let an app ask for the thing, and
     * a line of instructions when it will not — which is version-dependent, so
     * [HomeScreenExtras] decides and this only renders the answer. The
     * alternative is a button that does nothing on the phones where the
     * platform declines, which is worse than no button.
     */
    @androidx.compose.runtime.Composable
    private fun onboardingSteps(batteryExempt: Boolean): List<OnboardingStep> {
        val ctx = this
        // State, not a read: the step has to tick the moment Android answers.
        // It used to be read once during composition, and nothing recomposed
        // when the permission dialog closed, so "Allow notifications" stayed on
        // screen after it had been allowed (docs/ux-audit.md P-37).
        var notifGranted by remember {
            mutableStateOf(
                Build.VERSION.SDK_INT < 33 ||
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED,
            )
        }
        val notifLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted -> notifGranted = granted }

        val canTile = HomeScreenExtras.canOfferTile()
        val canWidget = HomeScreenExtras.canOfferWidget(ctx)
        val widgetOn = HomeScreenExtras.widgetPlaced(ctx)
        val tileManual = stringResource(R.string.onboarding_tile_manual)
        val widgetManual = stringResource(R.string.onboarding_widget_manual)

        return listOf(
            OnboardingStep(
                title = stringResource(R.string.onboarding_notif_title),
                body = stringResource(R.string.onboarding_notif_body),
                action = if (notifGranted) StepAction.Done else StepAction.Offer,
                actionLabel = stringResource(R.string.onboarding_notif_action),
                onAction = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                essential = true,
            ),
            OnboardingStep(
                title = stringResource(R.string.onboarding_battery_title),
                body = stringResource(R.string.onboarding_battery_body),
                action = if (batteryExempt) StepAction.Done else StepAction.Offer,
                actionLabel = stringResource(R.string.onboarding_battery_action),
                onAction = ::requestBatteryExemption,
                essential = true,
            ),
            OnboardingStep(
                title = stringResource(R.string.onboarding_tile_title),
                body = stringResource(R.string.onboarding_tile_body),
                action = if (canTile) StepAction.Offer else StepAction.Instruct,
                actionLabel = if (canTile) {
                    stringResource(R.string.onboarding_tile_action)
                } else {
                    tileManual
                },
                onAction = {
                    if (canTile) {
                        HomeScreenExtras.offerTile(ctx)
                    } else {
                        Toast.makeText(ctx, tileManual, Toast.LENGTH_LONG).show()
                    }
                },
            ),
            OnboardingStep(
                title = stringResource(R.string.onboarding_widget_title),
                body = stringResource(R.string.onboarding_widget_body),
                action = when {
                    widgetOn -> StepAction.Done
                    canWidget -> StepAction.Offer
                    else -> StepAction.Instruct
                },
                actionLabel = if (canWidget) {
                    stringResource(R.string.onboarding_widget_action)
                } else {
                    widgetManual
                },
                onAction = {
                    if (canWidget) {
                        HomeScreenExtras.offerWidget(ctx)
                    } else {
                        Toast.makeText(ctx, widgetManual, Toast.LENGTH_LONG).show()
                    }
                },
            ),
            OnboardingStep(
                title = stringResource(R.string.onboarding_shortcut_title),
                body = stringResource(R.string.onboarding_shortcut_body),
                action = StepAction.Done,
                actionLabel = "",
                onAction = {},
            ),
        )
    }

    /**
     * The screen where Wi-Fi, the hotspot and USB tethering live, for the three
     * errors that only a setting can fix. "Wireless & networks" is that screen
     * on most builds; a build without it gets Settings itself, which is still
     * one tap closer than nothing.
     */
    private fun openNetworkSettings() {
        for (action in listOf(Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS)) {
            try {
                startActivity(Intent(action))
                return
            } catch (_: Exception) {
                // Not on this build; try the next.
            }
        }
    }

    /** Deep link to the exemption dialog for this app (ADR-0003). */
    private fun requestBatteryExemption() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        try {
            startActivity(direct)
        } catch (_: Exception) {
            // Some OEM builds block the direct dialog — fall back to the list screen.
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }
}
