package com.anas.pulsedialer.agent

import android.content.Context
import org.json.JSONObject
import java.io.File

/** A finished call that the AI took part in. */
data class AiCall(
    val id: Long,
    val number: String,
    val start: Long,
    val end: Long,
    val mode: AgentPrompt.Mode,
    val instruction: String,
    val transcript: String,
    /** Null until it has been written, which needs the internet. */
    val summary: String?,
) {
    data class Turn(val speaker: Speaker, val text: String)
    enum class Speaker { AI, ME, THEM }

    fun turns(): List<Turn> {
        val out = ArrayList<Turn>()
        for (line in transcript.lines()) {
            val text = line.substringAfter(": ").trim()
            val who = when {
                line.startsWith("AI: ") -> Speaker.AI
                line.startsWith("Anas: ") -> Speaker.ME
                line.startsWith("Other person: ") -> Speaker.THEM
                else -> null
            }
            val last = out.lastOrNull()
            if (who == null || last?.speaker == who) {
                val more = if (who == null) line.trim() else text
                if (last != null && more.isNotEmpty()) out[out.lastIndex] = last.copy(text = "${last.text} $more")
            } else if (text.isNotEmpty()) {
                out.add(Turn(who, text))
            }
        }
        return out
    }
}

/** AI calls, one JSON file each, in Pulse's private storage. */
object AiCallStore {
    private fun dir(context: Context) = File(context.filesDir, "ai_calls").apply { mkdirs() }
    private fun file(context: Context, id: Long) = File(dir(context), "$id.json")

    @Synchronized
    fun save(context: Context, c: AiCall) {
        val json = JSONObject().put("id", c.id).put("number", c.number).put("start", c.start).put("end", c.end)
            .put("mode", c.mode.name).put("instruction", c.instruction).put("transcript", c.transcript)
            .put("summary", c.summary ?: JSONObject.NULL)
        val tmp = File(dir(context), "${c.id}.tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(file(context, c.id))
    }

    fun get(context: Context, id: Long): AiCall? = read(file(context, id))

    fun list(context: Context): List<AiCall> =
        dir(context).listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { read(it) }.sortedByDescending { it.start }

    @Synchronized
    fun delete(context: Context, id: Long) {
        file(context, id).delete()
    }

    /** Writes the summary of a saved call; false if there is no internet. Blocking. */
    fun summarise(context: Context, key: String, id: Long): AiCall? {
        val c = get(context, id) ?: return null
        val summary = AgentSummary.of(key, c.transcript) ?: return null
        // Deleted while the summary was being written.
        if (!file(context, id).exists()) return null
        return c.copy(summary = summary).also { save(context, it) }
    }

    private fun read(f: File): AiCall? = try {
        val j = JSONObject(f.readText())
        AiCall(
            j.getLong("id"), j.getString("number"), j.getLong("start"), j.getLong("end"),
            AgentPrompt.Mode.valueOf(j.getString("mode")), j.getString("instruction"), j.getString("transcript"),
            if (j.isNull("summary")) null else j.getString("summary"),
        )
    } catch (_: Exception) {
        null
    }
}
