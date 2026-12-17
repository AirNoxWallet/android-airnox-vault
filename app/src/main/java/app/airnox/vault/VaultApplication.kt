package app.airnox.vault

import android.app.Application
import android.util.Log
import androidx.camera.camera2.Camera2Config
import androidx.camera.core.CameraXConfig

/** The process. */
class VaultApplication : Application(), CameraXConfig.Provider {
    override fun getCameraXConfig(): CameraXConfig {
        val defaults = Camera2Config.defaultConfig()
        if (BuildConfig.DEBUG) return defaults
        return CameraXConfig.Builder.fromConfig(defaults).setMinimumLoggingLevel(Log.WARN).build()
    }
}
