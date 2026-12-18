package com.bydassistantng.vehicle

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Battery, range and consumption, read from the car's trip statistics (BYDAutoStatisticDevice, the source of the
 * instrument cluster's energy page). Each getter is read on its own: one the car refuses or lacks is left out, the rest
 * still answer. Values are passed on as the car gives them (consumption in kWh/100 km, distances in km).
 */
object EnergyReading {
    const val DEVICE_CLASS = "android.hardware.bydauto.statistic.BYDAutoStatisticDevice"

    /** The car's state (BYDAutoFeatureIds field) -> name in the answer. Whole-number states only: the service reads ints. */
    private val STATES = linkedMapOf(
        "STATISTIC_SOC_BATTERY_PERCENTAGE" to "battery_percent",
        "STATISTIC_ELEC_DRIVING_RANGE" to "electric_range_km",
        "STATISTIC_MILEAGE_EV" to "ev_km_driven",
        "STATISTIC_TOTAL_MILEAGE" to "odometer_km",
    )

    /** "name=value;...", each state read with [get] (device type, feature id); one that cannot be read is left out. */
    fun read(get: (Int, Int) -> Int?): String {
        val type = Class.forName(DEVICE_CLASS).getDeclaredField("mDeviceType").apply { isAccessible = true }.getInt(null)
        val ids = Class.forName("android.hardware.bydauto.BYDAutoFeatureIds")
        return STATES.mapNotNull { (field, name) ->
            val id = runCatching { ids.getField(field).getInt(null) }.getOrNull() ?: return@mapNotNull null
            get(type, id)?.let { "$name=$it" }
        }.joinToString(";")
    }

    fun report(note: String): JsonObject? {
        val values = note.split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 } }
            // The car reports a value it does not have as a negative number or a code such as 65535.
            .filter { (_, v) -> v.toDoubleOrNull()?.let { it >= 0 && it < 60_000 } ?: false }
        if (values.isEmpty()) return null
        return buildJsonObject {
            put("status", "ok")
            values.forEach { (k, v) -> put(k, v) }
        }
    }
}
