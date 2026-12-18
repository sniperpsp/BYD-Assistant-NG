package com.bydassistantng.apps

import android.content.Context
import com.bydassistantng.gemini.GeminiFunctionCall
import com.bydassistantng.gemini.GeminiFunctionDeclaration
import com.bydassistantng.gemini.GeminiSchema
import com.bydassistantng.util.AdbHelper
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val TAG = "SplitScreenTool"
private const val CONNECT_TIMEOUT_MS = 8_000L

/**
 * Splits the head unit's screen between two apps, the way its split-screen button does (Android's own split screen).
 * Over the loopback ADB shell (the shell may manage activity stacks, an app may not): the left app is opened, its task
 * is made the primary half (IActivityTaskManager.setTaskWindowingModeSplitScreenPrimary), and the right app is opened in
 * the other half. "off" is dismissSplitScreenMode. `am start --windowingMode` alone was not reliable: a task that already
 * existed was only brought to the front.
 *
 * ponytail: the transaction codes are this unit's Android 10 framework (read from its framework.jar); another Android
 * version numbers them differently, and the call then fails without harm (the answer says the screen did not split).
 */
object SplitScreenTool {
    const val FUNCTION_NAME = "split_screen"

    val declaration = GeminiFunctionDeclaration(
        name = FUNCTION_NAME,
        description = "Split the car's screen in two, one app on each half, or end the split. \"Divide a tela com o Maps " +
            "e o YouTube Music\" -> left \"Maps\", right \"YouTube Music\". With only one app named (\"coloca o YouTube Music " +
            "na direita\") give just that side: the app on the screen now takes the other half. To go back to one app on " +
            "the whole screen, pass action \"off\". After splitting, to play something in one of the apps call play_media.",
        parameters = GeminiSchema(
            type = "OBJECT",
            properties = mapOf(
                "action" to GeminiSchema(type = "STRING", enum = listOf("split", "off")),
                "left" to GeminiSchema(type = "STRING", description = "App for the left half, by name."),
                "right" to GeminiSchema(type = "STRING", description = "App for the right half, by name."),
            ),
            required = listOf("action"),
        ),
    )

    suspend fun handle(context: Context, call: GeminiFunctionCall): JsonObject = withContext(Dispatchers.IO) {
        fun arg(name: String) = (call.args[name] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
        val off = arg("action") == "off"
        val installed = AppLauncherTool.installedApps(context)
        // Each named app must be one app; an ambiguous or unknown name is answered as open_app does.
        fun pick(name: String?): Pair<InstalledApp?, JsonObject?> {
            if (name == null) return null to null
            return when (val match = AppMatcher.find(name, installed)) {
                is AppMatch.One -> match.app to null
                is AppMatch.Several -> null to buildJsonObject {
                    put("status", "ambiguous")
                    put("note", "More than one app fits \"$name\" — ask the user which they mean.")
                    put("candidates", JsonArray(match.apps.map { JsonPrimitive(it.label) }))
                }
                AppMatch.None -> null to error("No installed app matches \"$name\".")
            }
        }
        val (left, leftProblem) = pick(arg("left"))
        val (right, rightProblem) = pick(arg("right"))
        if (!off) {
            (leftProblem ?: rightProblem)?.let { return@withContext it }
            if (left == null && right == null) return@withContext error("Say which app goes on the screen.")
        }

        val adb = AdbHelper.connect(context, CONNECT_TIMEOUT_MS)
            ?: return@withContext error("Splitting the screen needs the car's ADB debugging, which could not be reached.")
        try {
            if (off) return@withContext endSplit { adb.shell(it).output }
            fun component(pkg: String) = adb.shell("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg")
                .output.lines().map { it.trim() }.lastOrNull { it.contains('/') }
            // The side that was not named gets the most recent other app (the one on the screen, unless it is the named one).
            val named = (left ?: right)!!.packageName
            val recent = Regex("""taskId=\d+: ([\w.]+)/""").findAll(adb.shell("am stack list").output).map { it.groupValues[1] }
                .firstOrNull { it != named && it != context.packageName && !it.startsWith("com.android.") && !it.startsWith("com.byd.") }
            val other = recent?.let { component(it) }
            val leftComponent = left?.let { component(it.packageName) } ?: other
            val rightComponent = right?.let { component(it.packageName) } ?: other
            if (leftComponent == null || rightComponent == null || leftComponent.substringBefore('/') == rightComponent.substringBefore('/')) {
                return@withContext error("Two different apps are needed to split the screen.")
            }
            adb.shell("am start -n $leftComponent")
            delay(1_500)
            val leftPackage = leftComponent.substringBefore('/')
            val task = Regex("""taskId=(\d+): ${Regex.escape(leftPackage)}/""").find(adb.shell("am stack list").output)?.groupValues?.get(1)
                ?: return@withContext error("The screen could not be split.")
            // taskId, create mode 0 (top or left), to top, no animation, no bounds, no recents.
            adb.shell("service call activity_task $SPLIT_PRIMARY i32 $task i32 0 i32 1 i32 0 i32 0 i32 0")
            delay(1_000)
            adb.shell("am start -n $rightComponent --windowingMode 4")
            delay(1_000)
            if (!adb.shell("dumpsys activity activities | grep 'Stack #'").output.contains("split-screen-primary")) {
                return@withContext error("The screen could not be split.")
            }
            AppLogger.log(TAG, "Split the screen: $leftComponent | $rightComponent")
            buildJsonObject {
                put("status", "ok")
                put("note", "The screen is split: ${left?.label ?: "the app that was open"} on the left, ${right?.label ?: "the app that was open"} on the right.")
            }
        } catch (e: Throwable) {
            AppLogger.logError(TAG, "Could not split the screen", e)
            error("The screen could not be split.")
        } finally {
            runCatching { adb.close() }
        }
    }

    /** Ends the split; the left app stays on the whole screen. */
    internal suspend fun endSplit(shell: suspend (String) -> String): JsonObject {
        if (!shell("dumpsys activity activities | grep 'Stack #'").contains("split-screen")) return buildJsonObject {
            put("status", "ok")
            put("note", "The screen was not split.")
        }
        shell("service call activity_task $DISMISS_SPLIT i32 1")
        AppLogger.log(TAG, "Ended the split")
        return buildJsonObject {
            put("status", "ok")
            put("note", "The screen shows one app again.")
        }
    }

    private const val SPLIT_PRIMARY = 92
    private const val DISMISS_SPLIT = 112

    private fun error(message: String) = buildJsonObject {
        put("status", "error")
        put("error", message)
    }
}
