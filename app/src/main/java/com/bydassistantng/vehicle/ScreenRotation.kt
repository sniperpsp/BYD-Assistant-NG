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
        if (isVertical() == wantVertical) return VehicleDispatchResult.Success("The screen is already ${name(wantVertical)}.")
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
    }
}
