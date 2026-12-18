package com.bydassistantng.vehicle

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.delay

/**
 * Turns the screen the way the steering-wheel rotate button does: the unit's SystemUI listens for
 * [ACTION] (no permission, no extras) and toggles the screen, refusing only while the car is off. The direct call
 * (setPadRotation) is refused to apps on this car, so `screen.rotation` goes here. The broadcast is a toggle, so it is
 * sent only when the screen is not already the way asked.
 */
internal class ScreenRotation(private val context: Context) : VehicleController {
    override suspend fun dispatch(command: VehicleCommand, value: Int): VehicleDispatchResult {
        VehicleSafety.assertDispatchAllowed(command)
        val wantVertical = value == VERTICAL
        if (isVertical() == wantVertical) {
            // The picture and the motor can get out of step (the display says vertical, the screen stands horizontal). A
            // driver who asks again soon after hearing "already" is right: the turn is sent anyway.
            val now = android.os.SystemClock.elapsedRealtime()
            val insisted = lastAlready?.let { (vertical, at) -> vertical == wantVertical && now - at < INSIST_MS } == true
            if (!insisted) {
                lastAlready = wantVertical to now
                return VehicleDispatchResult.Success(
                    "The screen reports it is already ${name(wantVertical)}. If the user says it is not, they can ask once more and it will be turned anyway.",
                )
            }
            lastAlready = null
            context.sendBroadcast(Intent(ACTION))
            AppLogger.log(TAG, "Turning the screen although it reports ${name(wantVertical)}: the driver asked again")
            return VehicleDispatchResult.Success("Sent the turn anyway; the screen is moving.")
        }
        lastAlready = null
        // The motor takes a few seconds; the answer says whether it got there. The unit ignores a press that comes too soon
        // after the last turn, so a second one is sent if the first did nothing.
        repeat(2) { attempt ->
            if (attempt > 0 && isVertical() == wantVertical) return VehicleDispatchResult.Success("The screen is now ${name(wantVertical)}.")
            context.sendBroadcast(Intent(ACTION))
            AppLogger.log(TAG, "Asked the unit to turn the screen ${name(wantVertical)}" + if (attempt > 0) " (again)" else "")
            repeat(16) {
                delay(500)
                if (isVertical() == wantVertical) return VehicleDispatchResult.Success("The screen is now ${name(wantVertical)}.")
            }
        }
        return VehicleDispatchResult.Failure(VehicleDispatchError.UNKNOWN, "The screen did not turn (the car may need to be switched on).")
    }

    @Suppress("DEPRECATION") // defaultDisplay is fine for a single-display head unit
    private fun isVertical(): Boolean {
        val size = android.graphics.Point().also { context.getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(it) }
        return size.y > size.x
    }

    private fun name(vertical: Boolean) = if (vertical) "vertical" else "horizontal"

    companion object {
        const val COMMAND_ID = "screen.rotation"
        const val ACTION = "byd.intent.action.DIRECT_ROTATION"
        private const val VERTICAL = 2
        private const val TAG = "ScreenRotation"
        private const val INSIST_MS = 90_000L
        /** The last "already" answer (orientation asked, when), to tell a driver who insists from a repeat. */
        @Volatile private var lastAlready: Pair<Boolean, Long>? = null
    }
}
