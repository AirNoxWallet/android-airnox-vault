package app.airnox.vault.ui.about

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.fragment.app.Fragment
import app.airnox.vault.BuildConfig
import app.airnox.vault.R
import app.airnox.vault.databinding.ScreenAboutBinding
import app.airnox.vault.ui.shell.WorkspaceSeams
import app.airnox.vault.ui.shell.dressFrom

/** What the About screen needs from its host: its way back to the workspace. */
interface AboutSeams {
    fun back()
}

/** The About screen (`screen_about.xml`): the app's logo, its name, the build's version and its one line. */
class AboutFragment(
    private val seams: AboutSeams,
    private val workspace: WorkspaceSeams,
) : Fragment(R.layout.screen_about) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = ScreenAboutBinding.bind(view)
        binding.root.dressFrom(workspace, viewLifecycleOwner)
        binding.aboutVersion.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner) { seams.back() }
    }
}
