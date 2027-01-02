package dev.nova.tv.mobile

import android.app.PictureInPictureParams
import android.os.Build
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The phone and tablet entry point. Same view model, finders and player as
 * the TV build; only the shell is touch-first.
 *
 * Picture-in-picture: leaving the app while a film plays shrinks it into a
 * floating window instead of stopping it.
 */
class MobileActivity : ComponentActivity() {

    private var inPip by mutableStateOf(false)
    private val pipListener: (Boolean) -> Unit = { onPlaybackChanged(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        MobilePlayback.listener = pipListener
        requestStorageAndNotificationPermissions()
        setContent {
            CompositionLocalProvider(LocalPip provides PipState(inPip, ::enterPip)) {
                // Same warm-up window as the TV shell: sources exist before the
                // first title is opened, and the animation is the cover for it.
                dev.nova.tv.ui.components.NovaLaunchGate {
                    MobileApp()
                }
            }
        }
    }

    override fun onPause() {
        dev.nova.tv.data.repo.DiagTrace.log("LIFECYCLE", "MobileActivity onPause inPip=$inPip active=${MobilePlayback.active}")
        super.onPause()
    }

    override fun onStop() {
        dev.nova.tv.data.repo.DiagTrace.log("LIFECYCLE", "MobileActivity onStop inPip=$inPip active=${MobilePlayback.active}")
        super.onStop()
    }

    override fun onDestroy() {
        dev.nova.tv.data.repo.DiagTrace.log("LIFECYCLE", "MobileActivity onDestroy")
        if (MobilePlayback.listener === pipListener) MobilePlayback.listener = null
        super.onDestroy()
    }

    private fun requestStorageAndNotificationPermissions() {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(android.Manifest.permission.READ_MEDIA_VIDEO)
                add(android.Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                if (Build.VERSION.SDK_INT <= 28) {
                    add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }.filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (perms.isNotEmpty()) {
            runCatching { requestPermissions(perms.toTypedArray(), 9021) }
        }
    }

    private var pipRatio: Rational = Rational(16, 9)

    private fun pipParams(autoEnter: Boolean): PictureInPictureParams =
        PictureInPictureParams.Builder().setAspectRatio(pipRatio).apply {
            // Never auto-hijack app exit into background playback; only enter PiP on explicit user action.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(false).setSeamlessResizeEnabled(true)
        }.build()

    fun updatePipAspectRatio(width: Int, height: Int, pixelWidthHeightRatio: Float = 1f) {
        val next = dev.nova.tv.player.AspectRatioRules.safePipRational(width, height, pixelWidthHeightRatio)
        if (next == pipRatio) return
        pipRatio = next
        runCatching { setPictureInPictureParams(pipParams(false)) }
    }

    private fun onPlaybackChanged(active: Boolean) {
        runCatching { setPictureInPictureParams(pipParams(false)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        dev.nova.tv.data.repo.DiagTrace.log("LIFECYCLE", "MobileActivity onUserLeaveHint active=${MobilePlayback.active}")
    }

    /** Float the player over other apps. Returns false when the device refuses. */
    fun enterPip(): Boolean = runCatching {
        enterPictureInPictureMode(pipParams(MobilePlayback.active))
    }.getOrDefault(false)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }
}

/** Set by the player while a film is on screen; read when the user leaves the app. */
object MobilePlayback {
    /** The activity listens so Android 12+ can auto-enter PiP only while playing. */
    var listener: ((Boolean) -> Unit)? = null

    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            listener?.invoke(value)
        }
}

data class PipState(val active: Boolean = false, val enter: () -> Boolean = { false })

val LocalPip = staticCompositionLocalOf { PipState() }
