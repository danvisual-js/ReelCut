package com.reelcut.app.ai

import com.reelcut.app.model.Plan
import com.reelcut.app.model.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional smarter suggestions. Only the transcript text and timings are sent
 * to Anthropic, never the video or audio.
 */
object Claude {
    private const val MODEL = "claude-sonnet-5-5"

    suspend fun advise(apiKey: String, plan: Plan, platform: Platform): ClaudeAdvice = withContext(Dispatchers.IO) {
        if (plan.captions.isEmpty()) throw IOException("Claude needs captions to work from. Turn on captions first.")
        val lines = plan.captions.take(400).mapIndexed { i, c -> "$i [${c.startMs / 1000.0}s] ${c.text}" }.joinToString("\n")
        val target = if (platform.targetSec > 0) "${platform.targetSec} seconds" else "its full length"
        val prompt = """
            You are editing a short social video for ${platform.name}. Below is its transcript, one numbered line per caption with its start time.
            Pick:
            - "title": a punchy on-screen intro title, at most 6 words, in the speaker's language, no emoji or hashtags.
            - "hook": the number of the single line that would make the strongest opening.
            - "keep": the numbers of the lines that together tell the story best in about $target, in their original order.
            Reply with only JSON like {"title":"...","hook":3,"keep":[0,1,3]}.

            $lines
        """.trimIndent()
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", 800)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("content-type", "application/json")
        conn.setRequestProperty("x-api-key", apiKey)
        conn.setRequestProperty("anthropic-version", "2023-06-01")
        conn.connectTimeout = 20_000
        conn.readTimeout = 90_000
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            if (code == 401) throw IOException("Claude didn't accept that API key. Check it in Settings.")
            if (code != 200) throw IOException("Claude is unavailable right now (HTTP $code).")
            val text = JSONObject(conn.inputStream.bufferedReader().readText())
                .getJSONArray("content").getJSONObject(0).getString("text")
            val json = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            val keep = json.optJSONArray("keep")
            ClaudeAdvice(
                title = json.optString("title").takeIf { it.isNotBlank() },
                hookKey = plan.captions.getOrNull(json.optInt("hook", -1))?.key,
                keepKeys = (0 until (keep?.length() ?: 0)).mapNotNull { plan.captions.getOrNull(keep!!.optInt(it))?.key }.toSet(),
            )
        } finally {
            conn.disconnect()
        }
    }
}
