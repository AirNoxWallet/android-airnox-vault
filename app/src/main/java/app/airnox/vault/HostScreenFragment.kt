package app.airnox.vault

import android.os.Bundle
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.Fragment
import app.airnox.vault.databinding.ScreenHostComposeBinding
import app.airnox.vault.device.NfcResponderHolder
import app.airnox.vault.text.UiMessage
import app.airnox.vault.transport.SapSession
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.components.ScreenScaffold
import app.airnox.vault.ui.pairing.PairingFlow
import app.airnox.vault.ui.scan.ScanDesktopFlow
import app.airnox.vault.ui.session.BleSessionResponderFlow
import app.airnox.vault.ui.session.DeviceConfirmFaultScreen
import app.airnox.vault.ui.session.DeviceConfirmScreen
import app.airnox.vault.ui.session.DeviceDecisionNotice
import app.airnox.vault.ui.session.DeviceVerifyFaultScreen
import app.airnox.vault.ui.session.DeviceVerifyNotice
import app.airnox.vault.ui.session.DeviceVerifyScreen
import app.airnox.vault.ui.session.SessionResponderFlow
import app.airnox.vault.ui.shell.LocalWorkspaceChrome
import app.airnox.vault.ui.shell.WorkspaceChrome
import app.airnox.vault.ui.theme.AirNoxVaultTheme
import app.airnox.vault.ui.theme.ThemeModeHolder

/** One of the host's screens that is still Compose ([HostScreen], named by the tag it is added under): a root
 * screen, or what an NFC session holds; a screen moved to XML, every gate among them, has its own fragment
 * ([fragmentClassOf]). */
class HostScreenFragment : Fragment(R.layout.screen_host_compose) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val screen = hostScreenOfTag(requireArguments().getString(ARG_SCREEN))
            ?: error("a host screen fragment without its screen")
        val main = requireActivity() as MainActivity
        ScreenHostComposeBinding.bind(view).compose.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val mode by ThemeModeHolder.app.mode.collectAsState()
                AirNoxVaultTheme(themeMode = mode) {
                    when (screen) {
                        // XML screens of their own (FirstRunFragment, LockFragment, DeviceLockRequiredFragment), never
                        // shown here.
                        is HostScreen.Gate -> Unit

                        // A SIGNATURE OR AN ADDRESS AN NFC SESSION HOLDS takes the workspace while the person decides
                        // on the phone lying on the reader. The root stays, so the card keeps serving, and the answer
                        // leaves on the reader's next GET; its outcome then stays until Done.
                        is HostScreen.NfcSign -> {
                            val held = NfcResponderHolder.held
                            val request = held.confirm?.request?.takeIf { it.token == screen.token }
                            if (request != null) {
                                key(request.token) {
                                    DeviceConfirmScreen(
                                        request = request,
                                        onApprove = { held.approve(request.token) },
                                        onReject = { held.reject(request.token) },
                                        onTimeout = { held.expire(request.token) },
                                        hint = UiMessage.of(R.string.session_nfc_keep_on_reader),
                                    )
                                }
                            }
                        }

                        HostScreen.NfcSignFault -> {
                            val held = NfcResponderHolder.held
                            held.confirm?.fault?.let { DeviceConfirmFaultScreen(it, onGiveUp = { held.giveUp() }) }
                        }

                        is HostScreen.NfcVerify -> {
                            val held = NfcResponderHolder.held
                            val request = held.verify?.request?.takeIf { it.token == screen.token }
                            if (request != null) {
                                key(request.token) {
                                    DeviceVerifyScreen(
                                        request = request,
                                        onAcknowledge = { held.acknowledgeVerify(request.token) },
                                        onAbandon = { exit -> held.giveUpVerify(exit.reason) },
                                        hint = UiMessage.of(R.string.session_nfc_keep_on_reader),
                                    )
                                }
                            }
                        }

                        // A seam this device cannot read showed no address, so nobody declined one: busy.
                        HostScreen.NfcVerifyFault -> {
                            val held = NfcResponderHolder.held
                            held.verify?.fault?.let {
                                DeviceVerifyFaultScreen(it, onGiveUp = { held.giveUpVerify(SapSession.FailReason.BUSY) })
                            }
                        }

                        HostScreen.NfcNotice -> {
                            val held = NfcResponderHolder.held
                            BackHandler { held.dismissNotices() }
                            ScreenScaffold(
                                title = stringResource(R.string.session_qr_title),
                                footer = {
                                    PrimaryButton(stringResource(R.string.session_done), { held.dismissNotices() })
                                },
                            ) {
                                held.confirm?.let { c -> c.decision?.let { DeviceDecisionNotice(it, c.sent, c.refusal, about = c.decided) } }
                                held.verify?.outcome?.let { DeviceVerifyNotice(it) }
                            }
                        }

                        is HostScreen.Root -> {
                            val host = main.host
                            val state by host.state.collectAsState()
                            val route = state.route
                            // The chrome is a stable value between navigations; its callbacks read the host when called.
                            // The burger opens the host's drawer, and the focus comes back to the burger.
                            val chrome = remember(state.selectedTab, route.stallNotice) {
                                WorkspaceChrome(
                                    selectedTab = state.selectedTab,
                                    onSelectTab = host::selectTab,
                                    onOpenMenu = main::openDrawer,
                                    stallNotice = route.stallNotice?.message,
                                )
                            }
                            CompositionLocalProvider(LocalWorkspaceChrome provides chrome) {
                                when (screen.root) {
                                    RootScreen.ScanDesktop ->
                                        ScanDesktopFlow(
                                            onLinkOpen = host::scanLinkOpen,
                                            onSyncWith = host::syncWith,
                                            onPairNew = host::pairNew,
                                            onSyncWithBle = host::syncWithBle,
                                            onPairNewBle = host::pairNewBle,
                                            onPairNewNfc = host::pairNewNfc,
                                            onContact = host::openScannedContact,
                                            hold = host.scanAnswer,
                                        )

                                    RootScreen.Pairing ->
                                        PairingFlow(
                                            popToRootSignal = route.popToRootSignal,
                                            autoStartQr = route.pairingAutoQr,
                                            autoStartBle = route.pairingAutoBle,
                                            bleServiceUuidText = route.blePairUuid,
                                            autoStartNfc = route.pairingAutoNfc,
                                            card = cardOfSaved(route.pairingCard),
                                            onAutoStartConsumed = host::autoStartConsumed,
                                            onLinkOpen = host::pairingLinkOpen,
                                            onNfcCardWaits = host::nfcCardWaits,
                                            onWalletChoice = host::walletChoice,
                                            onSyncNow = host::syncNow,
                                        )

                                    RootScreen.Session ->
                                        SessionResponderFlow(
                                            onExit = host::sessionExit,
                                            namedDesktopHex = route.syncTarget,
                                            afterPairing = route.sessionAfterPairing,
                                            onPairAgain = host::sessionPairAgain,
                                            onStalled = { signed ->
                                                host.operationStalled(StallNotice.overQr(signed))
                                            },
                                            onLive = host::qrSessionLive,
                                        )

                                    RootScreen.BleSession ->
                                        BleSessionResponderFlow(
                                            onExit = host::bleSessionExit,
                                            onFindableAgain = host::findableAgain,
                                            namedDesktopHex = route.syncTarget,
                                            serviceUuidText = route.bleSessionUuid,
                                            // Offered only when the scan route left a pair-me shape.
                                            onPairAgain = route.bleSessionPairUuid?.let { pairUuid ->
                                                { host.bleSessionPairAgain(pairUuid) }
                                            },
                                            onStalled = { phase, signed ->
                                                host.operationStalled(StallNotice.overBluetooth(phase, signed))
                                            },
                                            onEnded = host::responderEnded,
                                            onOpened = host::responderOpened,
                                        )

                                    // NOT a screen of its own: the card-free responder is hosted by the activity,
                                    // over this container, so it runs while the user is anywhere in the app, and this
                                    // destination only means "show it".
                                    RootScreen.BleScheduled -> Unit

                                    // XML screens of their own (SettingsFragment, WalletsFragment, JournalFragment,
                                    // AddressFragment, AboutFragment, AddWalletFragment, ContactsFragment), never
                                    // shown by this fragment.
                                    RootScreen.Settings, RootScreen.Wallets, RootScreen.Journal, RootScreen.Addresses,
                                    RootScreen.About, RootScreen.AddWallet, RootScreen.Contacts,
                                    -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    internal companion object {
        /** The argument naming the fragment's [HostScreen] by its tag; the host sets it on every screen's fragment. */
        const val ARG_SCREEN = "host.screen"
    }
}
