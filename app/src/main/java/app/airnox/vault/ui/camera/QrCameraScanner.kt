package app.airnox.vault.ui.camera

import android.content.Context
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.airnox.vault.R
import app.airnox.vault.transport.QrFrameSink
import app.airnox.vault.ui.components.HintCard
import app.airnox.vault.ui.components.NoticeTone
import app.airnox.vault.transport.QrImageAnalyzer
import app.airnox.vault.transport.QrScanStats
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** A live camera view that decodes SAP frames out of what it sees. */
@Composable
fun QrCameraScanner(
    onFrame: QrFrameSink,
    modifier: Modifier = Modifier,
    onStats: (QrScanStats) -> Unit = {},
    // A decoded symbol that is not a frame, such as a host card. Untrusted camera text: the parser decides whether it
    // is valid. Arrives off the main thread.
    onText: (String) -> Unit = {},
    // Whether decoded bytes are a frame this screen takes; one that is not arrives through [onText] as the text its
    // symbol spelled ([QrImageAnalyzer]). Read once, when the analyzer is made; called off the main thread.
    isFrame: (ByteArray) -> Boolean = { true },
) {
    var failure by remember { mutableStateOf<String?>(null) }
    // Read here, not at the failure site: both are assigned from a coroutine and from a catch block,
    // neither of which is a composition.
    val couldNotStart = stringResource(R.string.camera_could_not_start)
    val noBackCamera = stringResource(R.string.camera_no_back_camera)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentSink by rememberUpdatedState(onFrame)
    val currentStats by rememberUpdatedState(onStats)
    val currentText by rememberUpdatedState(onText)

    val executor: ExecutorService = remember { Executors.newSingleThreadExecutor() }
    val analyzer = remember {
        QrImageAnalyzer(
            sink = { frame -> currentSink.onFrame(frame) },
            onStats = { stats -> currentStats(stats) },
            // ⚠ NOT A LOG LINE. An analyzer failure is terminal — it stops decoding — so a scanner that
            // swallowed it would show a live preview that can never read anything, which is
            // indistinguishable from bad optics and would be debugged as such.
            onError = { t -> failure = t.message ?: t::class.java.simpleName },
            onText = { text -> currentText(text) },
            isFrame = isFrame,
        )
    }
    val previewView = remember {
        // Created in code and not from a layout: its host is a Compose screen.
        PreviewView(context).apply {
            // COMPATIBLE, not PERFORMANCE: the performance mode uses a SurfaceView, which cannot be drawn
            // under the rounded/elevated surfaces this UI is built from without punching a hole through them.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val bound = remember { mutableListOf<UseCase>() }

    LaunchedEffect(Unit) {
        // Acquiring the camera is an ordinary failure: the device may have none, or another app may hold it.
        // Uncaught, it would end the app.
        val provider = try {
            context.cameraProvider()
        } catch (t: Throwable) {
            failure = couldNotStart.format(t.message ?: t::class.java.simpleName)
            return@LaunchedEffect
        }
        analyzer.resetForNewTurn()

        val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
        val analysis = ImageAnalysis.Builder()
            // A scanner must read what the lens sees NOW. The default queues frames, so a moment of slow
            // decoding turns into a growing backlog and the user aims at a symbol the app is still catching
            // up to.
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            // The resolution sets the module size in camera pixels: 1280x720 is the lowest that leaves headroom for a
            // dense symbol, and a higher one is taken over a lower one.
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(1280, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        )
                    )
                    .build()
            )
            .build()
            .also { it.setAnalyzer(executor, analyzer) }

        try {
            provider.bindToLifecycle(
                lifecycleOwner,
                // The BACK camera: it is the one that can be pointed at another screen while this screen
                // stays visible to the person holding the phone.
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                analysis,
            )
            bound += listOf(preview, analysis)
            failure = null
        } catch (t: Throwable) {
            failure = noBackCamera.format(t.message ?: t::class.java.simpleName)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            // Ordering matters: stop the camera feeding the executor BEFORE shutting the executor down, or in-flight
            // frames are posted to a dead one and their ImageProxies are never closed — which does not leak, it
            // STALLS, exhausting CameraX's buffer pool for the whole process.
            val future = ProcessCameraProvider.getInstance(context)
            if (future.isDone && bound.isNotEmpty()) {
                future.get().unbind(*bound.toTypedArray())
            }
            bound.clear()
            executor.shutdown()
        }
    }

    failure?.let { message ->
        // The caller's modifier carries the SHAPE of this slot — a square, since the preview became one —
        // so the failure card has to take it too. Rendered bare, it collapses to a line of text and the
        // layout around it jumps by the height of a camera.
        HintCard(text = message, modifier = modifier, tone = NoticeTone.Warning)
        return
    }

    AndroidView(factory = { previewView }, modifier = modifier)
}

/** The process-wide camera provider, awaited off the composition's thread. */
private suspend fun Context.cameraProvider(): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener(
            {
                try {
                    continuation.resume(future.get())
                } catch (t: Throwable) {
                    continuation.resumeWithException(t)
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }
