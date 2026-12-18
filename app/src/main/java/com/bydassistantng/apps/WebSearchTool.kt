package com.bydassistantng.apps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.bydassistantng.gemini.GeminiFunctionCall
import com.bydassistantng.gemini.GeminiFunctionDeclaration
import com.bydassistantng.gemini.GeminiSchema
import com.bydassistantng.util.AppLogger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val TAG = "WebSearchTool"
private const val MAX_QUERY_LENGTH = 300

/**
 * "Pesquisa no Google X" / "abre o site Y": opens the car's browser (whichever one answers web links: Brave on this
 * car) on a Google search or on a site. Nothing is read back: the results stay on the screen for the user.
 */
object WebSearchTool {
    const val FUNCTION_NAME = "open_web_search"

    val declaration = GeminiFunctionDeclaration(
        name = FUNCTION_NAME,
        description = "Open the car's web browser on a Google search, or on a website. Use for \"search Google for X\", " +
            "\"pesquisa na internet X\", \"open the browser and look up X\", \"abre o site X\". For a site inside the browser (\"abre o YouTube no navegador\") " +
            "give its address, like \"youtube.com\". Not for playing videos in the YouTube app (use play_media) nor for places to drive to (use navigate_to). The results are shown on the screen; " +
            "say in one short sentence that the search is open.",
        parameters = GeminiSchema(
            type = "OBJECT",
            properties = mapOf(
                "query" to GeminiSchema(type = "STRING", description = "What to search for, or a website address like \"g1.globo.com\"."),
            ),
            required = listOf("query"),
        ),
    )

    private val SITE = Regex("""^(https?://)?([a-z0-9-]+\.)+[a-z]{2,}(/\S*)?$""", RegexOption.IGNORE_CASE)

    /** The page to open: the address itself when [query] is one, otherwise a Google search for it. */
    internal fun urlFor(query: String): String = when {
        SITE.matches(query) && !query.contains(' ') -> if (query.startsWith("http", ignoreCase = true)) query else "https://$query"
        else -> "https://www.google.com/search?q=" + Uri.encode(query)
    }

    private val BROWSERS = listOf("com.brave.browser", "com.android.chrome", "org.mozilla.firefox", "com.microsoft.emmx")

    private fun browser(context: Context): String? = BROWSERS.firstOrNull {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    fun handle(context: Context, call: GeminiFunctionCall): JsonObject {
        val query = (call.args["query"] as? JsonPrimitive)?.content?.trim().orEmpty().take(MAX_QUERY_LENGTH)
        if (query.isEmpty()) return buildJsonObject {
            put("status", "error")
            put("error", "Nothing to search for was given")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(urlFor(query))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // With more than one app taking web links the unit asks which one; the browser is opened directly instead.
        browser(context)?.let { intent.setPackage(it) }
        return try {
            context.startActivity(intent)
            AppLogger.log(TAG, "Opened the browser for \"$query\"")
            buildJsonObject {
                put("status", "ok")
                put("note", "The browser is showing \"$query\".")
            }
        } catch (e: ActivityNotFoundException) {
            AppLogger.logError(TAG, "No browser installed", e)
            buildJsonObject {
                put("status", "error")
                put("error", "There is no web browser on the car.")
            }
        }
    }
}
