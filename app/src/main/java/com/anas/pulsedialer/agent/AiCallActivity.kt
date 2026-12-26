package com.anas.pulsedialer.agent

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.anas.pulsedialer.BuildConfig
import com.anas.pulsedialer.PulseApp
import com.anas.pulsedialer.R
import com.anas.pulsedialer.rec.RecordingManager
import com.anas.pulsedialer.ui.AvatarView
import com.anas.pulsedialer.ui.color
import com.anas.pulsedialer.ui.dp
import com.anas.pulsedialer.ui.formatCallTime
import com.anas.pulsedialer.ui.formatDurationShort
import com.anas.pulsedialer.ui.roundedDrawable
import java.io.File

/** One AI call: summary, recording and the whole conversation. */
class AiCallActivity : Activity() {
    private lateinit var summaryView: TextView
    private lateinit var playText: TextView
    private lateinit var playIcon: ImageView
    private var player: MediaPlayer? = null
    private var id = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ai_call)
        findViewById<View>(R.id.aiCallRoot).setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        id = intent.getLongExtra(EXTRA_ID, 0)
        val call = AiCallStore.get(this, id) ?: return finish()
        val contact = PulseApp.get(this).contacts.lookup(call.number)
        val name = contact?.name ?: call.number.ifBlank { "Unknown" }

        findViewById<AvatarView>(R.id.avatar).bind(contact?.contactId ?: -1L, name)
        findViewById<TextView>(R.id.name).text = name
        findViewById<TextView>(R.id.meta).text = listOf(
            label(call.mode), formatCallTime(call.start), formatDurationShort((call.end - call.start) / 1000)
        ).joinToString(" · ")
        findViewById<View>(R.id.closeBtn).setOnClickListener { finish() }
        findViewById<View>(R.id.deleteBtn).setOnClickListener { confirmDelete(name) }
        findViewById<View>(R.id.callBackBtn).apply {
            visibility = if (call.number.isBlank()) View.GONE else View.VISIBLE
            setOnClickListener { startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", call.number, null)).setPackage(packageName)) }
        }

        summaryView = findViewById(R.id.summary)
        if (call.summary != null) summaryView.text = call.summary else writeSummary()

        val instruction = findViewById<TextView>(R.id.instruction)
        instruction.visibility = if (call.instruction.isBlank()) View.GONE else View.VISIBLE
        instruction.text = "You asked: ${call.instruction}"

        playText = findViewById(R.id.playText)
        playIcon = findViewById(R.id.playIcon)
        val recording = RecordingManager.findRecording(this, call.number, call.start, call.end)
        findViewById<View>(R.id.playBtn).apply {
            visibility = if (recording == null) View.GONE else View.VISIBLE
            setOnClickListener { if (recording != null) togglePlay(recording) }
        }

        val chat = findViewById<LinearLayout>(R.id.chat)
        call.turns().forEach { chat.addView(bubble(it, name)) }
    }

    private fun bubble(turn: AiCall.Turn, name: String): View {
        val theirs = turn.speaker == AiCall.Speaker.THEM
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(9), dp(14), dp(11))
            background = roundedDrawable(color(if (theirs) R.color.surface_high else R.color.bubble_ours), dp(16).toFloat())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (theirs) Gravity.START else Gravity.END
                topMargin = dp(8)
                if (theirs) marginEnd = dp(48) else marginStart = dp(48)
            }
        }
        box.addView(TextView(this).apply {
            text = when (turn.speaker) {
                AiCall.Speaker.AI -> "AI"
                AiCall.Speaker.ME -> "You"
                AiCall.Speaker.THEM -> name
            }
            textSize = 12f
            setTextColor(color(if (turn.speaker == AiCall.Speaker.AI) R.color.accent else R.color.text_secondary))
        })
        box.addView(TextView(this).apply {
            text = turn.text
            textSize = 15f
            setTextColor(color(R.color.text_primary))
            setTextIsSelectable(true)
        })
        return box
    }

    private fun writeSummary() {
        summaryView.text = "Writing the summary…"
        summaryView.setOnClickListener(null)
        Thread {
            val done = AiCallStore.summarise(applicationContext, BuildConfig.GEMINI_KEY, id)?.summary
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                summaryView.text = done ?: "Couldn't write the summary. Tap to try again."
                if (done == null) summaryView.setOnClickListener { writeSummary() }
            }
        }.start()
    }

    private fun togglePlay(file: File) {
        val p = player
        if (p != null) {
            if (p.isPlaying) p.pause() else p.start()
            return showPlaying(p.isPlaying)
        }
        val fresh = MediaPlayer()
        try {
            fresh.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            fresh.setDataSource(file.path)
            fresh.setOnCompletionListener { showPlaying(false) }
            fresh.prepare()
            fresh.start()
            player = fresh
            showPlaying(true)
        } catch (_: Exception) {
            fresh.release()
            Toast.makeText(this, "Cannot play recording", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPlaying(playing: Boolean) {
        playText.text = if (playing) "Pause" else "Recording"
        playIcon.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun confirmDelete(name: String) {
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("Delete this AI call?")
            .setMessage("The summary and conversation with $name will be deleted. The recording is kept.")
            .setPositiveButton("Delete") { _, _ ->
                AiCallStore.delete(this, id)
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onPause() {
        super.onPause()
        player?.let { if (it.isPlaying) it.pause() }
        showPlaying(false)
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ID = "id"

        fun intent(context: Context, id: Long): Intent = Intent(context, AiCallActivity::class.java)
            .setData(Uri.parse("pulse:ai-call/$id")).putExtra(EXTRA_ID, id)

        fun label(mode: AgentPrompt.Mode): String = when (mode) {
            AgentPrompt.Mode.ANSWER -> "AI answered"
            AgentPrompt.Mode.HANDOVER -> "Given to AI"
            AgentPrompt.Mode.TASK -> "AI called"
        }
    }
}
