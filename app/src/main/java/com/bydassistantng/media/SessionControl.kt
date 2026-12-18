package com.bydassistantng.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.provider.MediaStore
import com.bydassistantng.service.MediaAccessService
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.delay

private const val TAG = "SessionControl"
private const val SESSION_WAIT_MS = 10_000L
private const val PLAY_WAIT_MS = 8_000L
private const val POLL_MS = 400L

/**
 * Talks to a player through its media session instead of the screen or the global media key: "play X" goes to that
 * app's own search (playFromSearch), and play / pause / next reach the app that was asked for, not whatever the system
 * picks (on the car that was the radio). Works with any build of an app that publishes a session, including the
 * patched YouTube Music (ReVanced) the car uses, whose screens and package name differ from Google's. The session list
 * is visible because the app is a notification listener (see [com.bydassistantng.audio.MediaSources]).
 */
object SessionControl {
    /** The car's built-in sources and the phone: never chosen when the user did not name them. */
    private val BUILT_IN_PREFIXES = listOf("com.byd.", "com.android.")

    private fun sessions(context: Context): List<MediaController> = runCatching {
        context.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(context, MediaAccessService::class.java))
    }.getOrElse {
        AppLogger.log(TAG, "Media sessions not visible: $it")
        emptyList()
    }

    private fun MediaController.isPlaying(): Boolean =
        playbackState?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING }

    private fun MediaController.supports(action: Long): Boolean = (playbackState?.actions ?: 0L) and action != 0L

    private fun isBuiltIn(packageName: String) = BUILT_IN_PREFIXES.any { packageName.startsWith(it) }

    /**
     * The session to send play / pause / next to. With [packageName], that app's (null when it has none). Without, the
     * one playing now, else the most recent session of an app the user installed: the radio only when it is the one
     * playing, so "play" never turns the radio on by itself.
     */
    fun target(context: Context, packageName: String? = null): MediaController? {
        val all = sessions(context).filter { it.packageName != context.packageName }
        if (packageName != null) return all.firstOrNull { it.packageName == packageName }
        return all.firstOrNull { it.isPlaying() } ?: all.firstOrNull { !isBuiltIn(it.packageName) }
    }

    /** Opens [packageName] when it has no session yet and waits for one (players publish it a moment after they start). */
    suspend fun awaitSession(context: Context, packageName: String): MediaController? {
        target(context, packageName)?.let { return it }
        val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return null
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { return null }
        var waited = 0L
        while (waited < SESSION_WAIT_MS) {
            delay(POLL_MS)
            waited += POLL_MS
            target(context, packageName)?.let { return it }
        }
        AppLogger.log(TAG, "$packageName published no media session in ${SESSION_WAIT_MS}ms")
        return null
    }

    /**
     * Asks [packageName] to search and play [query] through its session. True once the app reports it is playing;
     * false when it has no session, does not offer search, or nothing starts (the caller then falls back).
     */
    suspend fun playFromSearch(context: Context, packageName: String, query: String, kind: MediaKind): Boolean {
        val controller = awaitSession(context, packageName) ?: return false
        if (!controller.supports(PlaybackState.ACTION_PLAY_FROM_SEARCH)) {
            AppLogger.log(TAG, "$packageName does not offer play-from-search on its session")
            return false
        }
        val extras = Bundle().apply {
            putString(MediaStore.EXTRA_MEDIA_FOCUS, kind.focus)
        }
        controller.transportControls.playFromSearch(query, extras)
        AppLogger.log(TAG, "Asked $packageName's session to play \"$query\" (${kind.word})")
        var waited = 0L
        while (waited < PLAY_WAIT_MS) {
            delay(POLL_MS)
            waited += POLL_MS
            val now = target(context, packageName) ?: continue
            if (now.isPlaying()) {
                AppLogger.log(TAG, "$packageName is playing: ${now.metadata?.description?.title ?: "?"}")
                return true
            }
        }
        AppLogger.log(TAG, "$packageName did not start playing \"$query\" in ${PLAY_WAIT_MS}ms")
        return false
    }

    /** What is playing on [controller] now, for the answer ("Trompetes - VMZ e JKZ"); empty when unknown. */
    fun nowPlaying(controller: MediaController?): String {
        val d = controller?.metadata?.description ?: return ""
        return listOfNotNull(d.title, d.subtitle).joinToString(" - ")
    }

    /**
     * Switches shuffle on. YouTube Music offers it as one of its own session buttons, named by its state ("Modo aleatório
     * desativado" / "Shuffle off"): pressed only when it says off. Otherwise MediaSessionCompat's custom action (the
     * framework's transport controls have no shuffle).
     */
    suspend fun shuffle(controller: MediaController) {
        fun button() = controller.playbackState?.customActions?.firstOrNull {
            val name = it.name.toString().lowercase()
            "aleat" in name || "shuffle" in name
        }
        fun isOff(b: android.media.session.PlaybackState.CustomAction) =
            b.name.toString().lowercase().let { "desativ" in it || it.endsWith(" off") }
        if (button() != null) {
            // Just after play starts the queue is still being built and a press is ignored: wait, press, check, once more.
            repeat(3) {
                kotlinx.coroutines.delay(2_500)
                val b = button() ?: return
                if (!isOff(b)) {
                    AppLogger.log(TAG, "${controller.packageName} shuffles")
                    return
                }
                controller.transportControls.sendCustomAction(b.action, null)
                AppLogger.log(TAG, "Pressed \"${b.name}\" on ${controller.packageName}")
            }
            return
        }
        controller.transportControls.sendCustomAction(
            "android.support.v4.media.session.action.SET_SHUFFLE_MODE",
            android.os.Bundle().apply { putInt("android.support.v4.media.session.action.ARGUMENT_SHUFFLE_MODE", 1) },
        )
        AppLogger.log(TAG, "Asked ${controller.packageName} to shuffle")
    }

    /** Sends [action] (play, pause, next, previous, stop) to [controller]. */
    fun send(controller: MediaController, action: String): Boolean {
        val t = controller.transportControls
        when (action) {
            "play" -> t.play()
            "pause" -> t.pause()
            "next" -> t.skipToNext()
            "previous" -> t.skipToPrevious()
            // The car's own radio (com.byd.mediacenter) has no STOP in its actions and ignores it, while PAUSE works:
            // "turn the radio off" then left it playing. Pause when the session does not offer stop.
            "stop" -> if (controller.supports(PlaybackState.ACTION_STOP)) t.stop() else {
                t.pause()
                AppLogger.log(TAG, "${controller.packageName} has no stop — paused instead")
                return true
            }
            else -> return false
        }
        AppLogger.log(TAG, "Sent \"$action\" to ${controller.packageName}'s session")
        return true
    }
}
