package app.airnox.vault.ui.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.airnox.vault.R
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.ui.components.PrimaryButton
import app.airnox.vault.ui.theme.Dimens

/** Renders [content] once the camera permission is held, and asks for it otherwise. ASKED AT THE POINT OF USE,
 * never at startup: the only sensor this offline signer requests, and asking on first launch would look like
 * wanting it for something else. */
@Composable
fun CameraPermissionGate(
    modifier: Modifier = Modifier,
    rationale: String = stringResource(R.string.camera_rationale),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(context.hasCameraPermission()) }
    var refused by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        granted = result
        refused = !result
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = context.hasCameraPermission()
                if (granted) refused = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (granted) {
        content()
        return
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.contentGap)) {
        if (refused) {
            HintCard(
                text = stringResource(R.string.camera_refused),
                tone = NoticeTone.Warning,
            )
        } else {
            HintCard(text = rationale)
            PrimaryButton(
                text = stringResource(R.string.camera_allow),
                onClick = { launcher.launch(Manifest.permission.CAMERA) },
            )
        }
    }
}

internal fun Context.hasCameraPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
