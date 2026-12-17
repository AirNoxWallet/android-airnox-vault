package app.airnox.vault.ui.onboarding

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.airnox.vault.R
import app.airnox.vault.databinding.ScreenOnboardingBinding
import app.airnox.vault.ui.components.SecureWindow
import kotlinx.coroutines.launch

/** Onboarding and adding a wallet over [OnboardingController]: shows the one screen its state names. A screen that
 * shows or takes a secret holds FLAG_SECURE from before its view is attached until after it is removed. */
abstract class OnboardingFragment(private val seams: OnboardingSeams) : Fragment(R.layout.screen_onboarding) {

    private var shown: Shown? = null
    private var presenter: OnboardingController? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val place = ScreenOnboardingBinding.bind(view).root
        val res = view.resources
        val controller = OnboardingController(
            seams,
            viewLifecycleOwner.lifecycleScope,
            defaultName = { res.getString(R.string.onboarding_default_wallet_name, it) },
        )
        presenter = controller
        val back = requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, false) { controller.back() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { state ->
                    back.isEnabled = state.handlesBack
                    val screen: Any = if (state.commit == CommitPhase.Idle) state.step else state.commit
                    if (shown?.screen != screen) open(screen, state, place, controller)
                    shown?.frame?.render(state)
                }
            }
        }
    }

    override fun onDestroyView() {
        close()
        presenter?.close()
        presenter = null
        super.onDestroyView()
    }

    // The new screen's hold comes before the old one goes, so the flag never drops between two secret screens; the old
    // view goes before the new one is added, so the focus and the keyboard of one step do not move into the next.
    private fun open(screen: Any, state: OnboardingState, place: ViewGroup, controller: OnboardingController) {
        val frame = onboardingFrame(state, layoutInflater, place, controller, seams)
        val holds = requireActivity().window.takeIf { state.showsSecret }
        holds?.let { SecureWindow.acquire(it) }
        // While the old screen's field still has the keyboard, which a removed view cannot close.
        if ((frame.root as ViewGroup).descendants.none { it is EditText }) {
            WindowCompat.getInsetsController(requireActivity().window, place).hide(WindowInsetsCompat.Type.ime())
        }
        close()
        // No view of a step writes into the saved state, whatever its own setting is.
        frame.root.isSaveFromParentEnabled = false
        place.addView(frame.root)
        ViewCompat.requestApplyInsets(frame.root)
        shown = Shown(screen, frame, holds)
    }

    private fun close() {
        val gone = shown ?: return
        shown = null
        (gone.frame.root.parent as? ViewGroup)?.removeView(gone.frame.root)
        gone.frame.gone()
        gone.holds?.let { SecureWindow.release(it) }
    }

    /** The screen up now: its step or the commit's phase, its views, and the window it holds secure, if any. */
    private class Shown(val screen: Any, val frame: OnboardingFrame, val holds: Window?)
}

/** A first run, from the welcome to the wallet that is ready. */
class FirstRunFragment(seams: OnboardingSeams) : OnboardingFragment(seams)

/** Another wallet, from the choice between a new phrase and an import to its name. */
class AddWalletFragment(seams: OnboardingSeams) : OnboardingFragment(seams)
