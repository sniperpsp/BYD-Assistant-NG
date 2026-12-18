package com.bydassistantng.apps

import android.content.Context
import com.bydassistantng.gemini.GeminiFunctionCall
import com.bydassistantng.gemini.GeminiFunctionDeclaration
import com.bydassistantng.gemini.GeminiSchema
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.bydassistantng.service.WheelKeyService
import com.bydassistantng.media.ScreenNode
import com.bydassistantng.util.AdbHelper
import com.bydassistantng.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.text.Normalizer

private const val TAG = "ScreenTool"
private const val CONNECT_TIMEOUT_MS = 8_000L

/**
 * Sees and uses whatever app is on the screen, the way the driver would with a finger: read lists the things that can
 * be pressed, numbered top to bottom; click presses one; type writes into the text field; scroll and back move around.
 * Over the loopback ADB shell (uiautomator dump, input tap/text), so it works in any app without per-app rules.
 */
object ScreenTool {
    const val FUNCTION_NAME = "screen_control"

    val declaration = GeminiFunctionDeclaration(
        name = FUNCTION_NAME,
        description = "Use the app on the car's screen like a finger would. action=read lists what is on screen " +
            "(numbered items, top to bottom, with their text; field=true marks a text box). ALWAYS read first, then act " +
            "on what you saw: \"clica no segundo\" -> read, then click the item that is the second result/option (not the " +
            "second button of the toolbar). action=click presses item n (from your last read) or the item whose text " +
            "matches text. action=type writes text into a text box (pass n to press that box first) and enter=true " +
            "submits it, e.g. to search inside an app: read, click its search icon/box, type the query with enter. " +
            "action=scroll with direction down/up shows more; action=back goes back. Say briefly what you did.",
        parameters = GeminiSchema(
            type = "OBJECT",
            properties = mapOf(
                "action" to GeminiSchema(type = "STRING", enum = listOf("read", "click", "type", "scroll", "back")),
                "n" to GeminiSchema(type = "INTEGER", description = "Item number from the last read."),
                "text" to GeminiSchema(type = "STRING", description = "click: text of the item; type: what to write."),
                "enter" to GeminiSchema(type = "BOOLEAN", description = "type: press enter after writing."),
                "direction" to GeminiSchema(type = "STRING", enum = listOf("down", "up")),
            ),
            required = listOf("action"),
        ),
    )

    /** One thing that can be pressed, with the text a person would read on it. */
    data class Item(val node: ScreenNode, val label: String, val field: Boolean)

    /** The pressable elements of the app on screen (not the status bar), numbered by position. */
    fun items(nodes: List<ScreenNode>): List<Item> {
        val app = nodes.filter { it.packageName != "com.android.systemui" && it.packageName.isNotEmpty() }
            .groupingBy { it.packageName }.eachCount().maxByOrNull { it.value }?.key ?: return emptyList()
        val pressable = nodes.filter { n ->
            n.packageName == app && (n.clickable || n.className.endsWith("EditText")) && n.right - n.left > 8 && n.bottom - n.top > 8
        }
        // A panel that holds other buttons is not one thing to press: its buttons are listed instead.
        return pressable.filter { n -> pressable.none { it !== n && n.contains(it) } }.map { n ->
            val own = listOf(n.text, n.description).filter { it.isNotBlank() }
            val inside = if (own.isNotEmpty()) own else nodes.filter { it !== n && n.contains(it) }
                .flatMap { listOf(it.text, it.description) }.filter { it.isNotBlank() }.distinct()
            Item(n, inside.joinToString(" · ").take(90), n.className.endsWith("EditText"))
        }.filter { it.label.isNotBlank() || it.field }
            .sortedWith(compareBy({ it.node.top / 20 }, { it.node.left }))
            .take(40)
    }

    /** The elements of the window in front, as the accessibility service sees them (empty when it is not running). */
    private fun windowNodes(): List<ScreenNode> {
        val service = WheelKeyService.instance ?: return emptyList<ScreenNode>().also { AppLogger.log(TAG, "No accessibility service") }
        // The app windows on screen (both halves in split screen); the active window alone when the list is not given.
        val roots = service.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root }.ifEmpty { listOfNotNull(service.rootInActiveWindow) }
        val out = mutableListOf<ScreenNode>()
        val rect = Rect()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || out.size > 600) return
            node.getBoundsInScreen(rect)
            if (node.isVisibleToUser) out += ScreenNode(
                packageName = node.packageName?.toString().orEmpty(),
                resourceId = node.viewIdResourceName.orEmpty(),
                text = node.text?.toString().orEmpty(),
                description = node.contentDescription?.toString().orEmpty(),
                clickable = node.isClickable,
                left = rect.left, top = rect.top, right = rect.right, bottom = rect.bottom,
                className = node.className?.toString().orEmpty(),
            )
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        roots.forEach { walk(it, 0) }
        AppLogger.log(TAG, "Read ${roots.size} windows, ${out.size} elements")
        return out
    }

    /** Text `input text` can type: accents dropped, spaces as %s, nothing the shell would read. */
    fun typeable(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^A-Za-z0-9 .,:/@_-]"), "").trim().replace(" ", "%s")

    suspend fun handle(context: Context, call: GeminiFunctionCall): JsonObject = withContext(Dispatchers.IO) {
        fun arg(name: String) = (call.args[name] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
        val adb = AdbHelper.connect(context, CONNECT_TIMEOUT_MS)
            ?: return@withContext buildJsonObject { put("status", "error"); put("error", "The car's ADB debugging could not be reached.") }
        try {
            fun sh(cmd: String) = adb.shell(cmd).output
            // Read through this app's own accessibility service: `uiautomator dump` would switch that service off while
            // it looks, and the service is what holds the conversation.
            fun read() = items(windowNodes())
            fun tap(item: Item) = sh("input tap ${item.node.centerX} ${item.node.centerY}")
            fun pick(list: List<Item>): Item? = arg("n")?.toDoubleOrNull()?.toInt()?.let { list.getOrNull(it - 1) }
                ?: arg("text")?.let { t -> list.firstOrNull { it.label.contains(t, ignoreCase = true) } }
            val action = arg("action")
            AppLogger.log(TAG, "$action ${call.args}")
            when (action) {
                "read" -> {
                    val list = read()
                    buildJsonObject {
                        put("status", "ok")
                        putJsonArray("items") {
                            list.forEachIndexed { i, it ->
                                add(buildJsonObject { put("n", i + 1); put("text", it.label); if (it.field) put("field", true) })
                            }
                        }
                    }
                }
                "click" -> {
                    val item = pick(read()) ?: return@withContext buildJsonObject {
                        put("status", "error"); put("error", "No such item on the screen now. Read again.")
                    }
                    tap(item)
                    buildJsonObject { put("status", "ok"); put("pressed", item.label) }
                }
                "type" -> {
                    val text = arg("text")?.let { typeable(it) }?.takeIf { it.isNotEmpty() }
                        ?: return@withContext buildJsonObject { put("status", "error"); put("error", "Nothing to type.") }
                    val list = read()
                    // The box named, or the first text box on screen when it is not focused yet.
                    (pick(list) ?: list.firstOrNull { it.field })?.let { tap(it); delay(600) }
                    sh("input text '$text'")
                    if (arg("enter") == "true") { delay(300); sh("input keyevent 66") }
                    buildJsonObject { put("status", "ok"); put("typed", text.replace("%s", " ")) }
                }
                "scroll" -> {
                    val size = Regex("""cur=(\d+)x(\d+)""").find(sh("dumpsys window displays"))?.destructured
                    val w = size?.component1()?.toInt() ?: 1280
                    val h = size?.component2()?.toInt() ?: 720
                    val (from, to) = if (arg("direction") == "up") h / 4 to h * 3 / 4 else h * 3 / 4 to h / 4
                    sh("input swipe ${w / 2} $from ${w / 2} $to 350")
                    buildJsonObject { put("status", "ok") }
                }
                "back" -> { sh("input keyevent 4"); buildJsonObject { put("status", "ok") } }
                else -> buildJsonObject { put("status", "error"); put("error", "Unknown action.") }
            }
        } finally {
            runCatching { adb.close() }
        }
    }
}
