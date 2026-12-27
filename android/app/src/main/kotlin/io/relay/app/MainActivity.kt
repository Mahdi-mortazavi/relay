package io.relay.app

import android.Manifest
import android.content.Context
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
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import android.widget.Toast
import io.relay.app.ui.OnboardingScreen
import io.relay.app.ui.OnboardingStep
import io.relay.app.ui.StepAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import io.relay.app.service.ConnectionRepository
import io.relay.app.service.HelperSetupService
import io.relay.app.core.ConnectionState
import io.relay.app.service.HomeScreenExtras
import io.relay.app.service.Settings as RelaySettings
import io.relay.app.net.VpnLockdown
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.VpnStatus
import io.relay.app.service.DiagnosticReport
import io.relay.app.service.AppLanguage
import io.relay.app.service.ApprovalNotice
import io.relay.app.service.UpdateNotice
import io.relay.app.service.LocalLog
import io.relay.app.service.SharingNotification
import io.relay.app.service.SharingWidgetProvider
import io.relay.app.net.UsbLink
import io.relay.app.ui.ApprovalDialog
import io.relay.app.ui.Edge
import io.relay.app.ui.HelperDialog
import io.relay.app.ui.HomeCard
import io.relay.app.ui.HomeScreen
import io.relay.app.ui.MainViewModel
import io.relay.app.ui.OnboardingSteps
import io.relay.app.ui.Page
import io.relay.app.ui.PageActions
import io.relay.app.ui.PageHost
import io.relay.app.ui.SettingsPage
import io.relay.app.ui.rememberPages
import io.relay.app.ui.theme.RelayGround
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
    private val vpnHelpRequested = MutableStateFlow(false)

    /**
     * API 37 is the first Android that gates local-network traffic. Below it the
     * permission does not exist, so asking would only show a dialog for nothing.
     */
    private fun needsLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

    /** What the permission prompts on screen are leading to. */
    private enum class Start { SHARING, CABLE, WIFI_DIRECT, HELPER }

    private fun begin(how: Start) {
        when (how) {
            Start.SHARING -> viewModel.startSharing()
            Start.CABLE -> viewModel.startAdbBridge()
            Start.WIFI_DIRECT -> viewModel.startWifiDirect()
            // Refused what it needs, the screen says what is missing.
            Start.HELPER -> if (HelperSetupService.mayNotify(this)) HelperSetupService.start(this)
        }
    }

    /** The rest of the way there once local-network access has been dealt with. */
    private fun requestStart(how: Start, askNotifications: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= 33) askNotifications(Manifest.permission.POST_NOTIFICATIONS) else begin(how)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Not when Android draws this screen again: the tap that opened it was acted on then.
        // Nor from Recents, which hands over that tap again.
        val again = savedInstanceState != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!again) readRequest(intent)
        AppLanguage.handOver(this)
        // Already drawn or named, possibly in another language.
        SharingWidgetProvider.refresh(this)
        SharingNotification(this).createChannel()
        ApprovalNotice.createChannel(this)
        UpdateNotice.createChannel(this)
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
                RelayGround {
                    val state by viewModel.state.collectAsState()
                    val telemetry by viewModel.telemetry.collectAsState()
                    val preFlight by viewModel.preFlight.collectAsState()
                    val batteryExempt by viewModel.batteryExempt.collectAsState()
                    val warnings by viewModel.warnings.collectAsState()
                    val logs by viewModel.logs.collectAsState()
                    val updateAvailable by viewModel.updateAvailable.collectAsState()
                    val updating by viewModel.updating.collectAsState()
                    val cable by viewModel.cable.collectAsState()
                    val closedCards by viewModel.closedCards.collectAsState()

                    // Kept while Android draws this screen again under a prompt.
                    var startHow by rememberSaveable { mutableStateOf(Start.SHARING) }
                    val notificationPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { begin(startHow) } // start regardless; the notification just may not show

                    // Android 17 blocks local-network traffic for an app that targets
                    // API 37 until the person allows it, and does so silently: the
                    // beacon never leaves the phone and the pairing port never
                    // completes a handshake, while sharing reports nothing wrong.
                    // Asked before the notification prompt, and sharing starts either
                    // way -- a refusal should leave the app usable, not stuck.
                    val localNetworkPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { requestStart(startHow) { notificationPermission.launch(it) } }
                    val start = { how: Start ->
                        startHow = how
                        if (needsLocalNetworkPermission()) {
                            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        } else {
                            requestStart(how) { notificationPermission.launch(it) }
                        }
                    }
                    val startSharing = { start(Start.SHARING) }

                    val wifiDirectPermission = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            start(Start.WIFI_DIRECT)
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
                            start(Start.WIFI_DIRECT)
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
                            launch { viewModel.watchVpn() }
                            viewModel.watchCable()
                        }
                    }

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
                    // from Settings afterwards, so it never has to be shown twice.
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
                        Questions()
                        return@RelayGround
                    }

                    val pages = rememberPages()
                    val wantsVpnHelp by vpnHelpRequested.collectAsState()
                    LaunchedEffect(wantsVpnHelp) {
                        if (!wantsVpnHelp) return@LaunchedEffect
                        vpnHelpRequested.value = false
                        pages.home()
                        pages.open(Page.VPN)
                    }
                    // The code is on the home screen, so that is where starting leads.
                    val actions = PageActions(
                        allowBattery = ::requestBatteryExemption,
                        shareReport = { shareReport(state, logs) },
                        startHelperHere = { start(Start.HELPER) },
                        startCableOnly = {
                            pages.home()
                            start(Start.CABLE)
                        },
                        startWifiDirect = {
                            pages.home()
                            startWifiDirectWithPerm()
                        },
                        setLanguage = ::setLanguage,
                    )
                    val card = HomeCard.choose(
                        sharing = state.sharing,
                        connected = state is ConnectionState.Connected,
                        path = telemetry.path,
                        vpn = preFlight,
                        warnings = warnings,
                        cableOffered = cable == UsbLink.Cable.Offered,
                        batteryExempt = batteryExempt,
                        update = updateAvailable != null,
                        closed = closedCards,
                    )
                    PageHost(pages) { page ->
                        if (page != null) {
                            SettingsPage(page, pages, viewModel, actions) {
                                OnboardingSteps(onboardingSteps(batteryExempt), Modifier.padding(horizontal = Edge))
                            }
                        } else {
                            HomeScreen(
                                state = state,
                                card = card,
                                onCard = {
                                    when (it) {
                                        HomeCard.USB -> viewModel.openTetheringSettings()
                                        HomeCard.BATTERY -> requestBatteryExemption()
                                        HomeCard.UPDATE -> viewModel.getUpdate()
                                        else -> pages.open(Page.VPN)
                                    }
                                },
                                onCloseCard = viewModel::closeCard,
                                update = updateAvailable,
                                updating = updating,
                                fullModeAvailable = viewModel.fullModeAvailable,
                                logs = logs,
                                cable = cable,
                                telemetry = telemetry,
                                pages = pages,
                                onStart = startSharing,
                                onStop = viewModel::stopSharing,
                                onRetry = viewModel::retry,
                                onDismissError = viewModel::dismissError,
                                onOpenNetworkSettings = ::openNetworkSettings,
                            )
                        }
                    }
                    Questions()
                }
            }
        }
    }

    /** A PC that waits for an answer is asked about on every page. */
    @Composable
    private fun Questions() {
        val waiting by ConnectionRepository.clientGate.pending.collectAsState()
        val helper by OwnHelper.question.collectAsState()
        // Copies, so a tap answers the question that was drawn.
        val client = waiting
        val asked = helper
        if (client != null) {
            val gate = ConnectionRepository.clientGate
            ApprovalDialog(
                address = client.address,
                name = client.name,
                canTrust = client.provenKey != null,
                onAnswer = { allowed -> gate.resolve(client.address, allowed, id = client.id) },
                onAlways = { gate.resolve(client.address, allowed = true, remember = true, id = client.id) },
            )
        } else if (asked != null) {
            HelperDialog(asked.pc) { OwnHelper.answer(asked, it) }
        }
    }

    private fun shareReport(state: ConnectionState, logs: List<LocalLog.Entry>) {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "unknown"
        val report = DiagnosticReport.build(
            state, logs,
            appVersion = version,
            vpnLockdown = VpnLockdown.describe(VpnLockdown.read(this)),
            internet = VpnStatus.describeInternet(this),
        )
        startActivity(DiagnosticReport.shareIntent(this, report))
    }

    private fun setLanguage(language: String) {
        AppLanguage.set(this, language)
        if (Build.VERSION.SDK_INT < 33) recreate()
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onRestart() {
        super.onRestart()
        viewModel.cameBack()
    }

    /**
     * singleTop means a shortcut tap on an already-open Relay arrives here
     * rather than through onCreate, so both have to read it.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readRequest(intent)
    }

    private fun readRequest(intent: Intent?) {
        when (intent?.action) {
            ACTION_START_SHARING -> startRequested.value = true
            ACTION_VPN_HELP -> vpnHelpRequested.value = true
        }
    }

    companion object {
        /** Declared in the manifest and in res/xml/shortcuts.xml; keep the three in step. */
        const val ACTION_START_SHARING = "io.relay.app.action.START_SHARING"

        /** The sharing notification, while it says that the VPN blocks the PC. */
        const val ACTION_VPN_HELP = "io.relay.app.action.VPN_HELP"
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
    @Composable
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
