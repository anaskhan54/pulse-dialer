package com.anas.pulsedialer.call

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.PhoneAccountHandle
import android.telecom.PhoneAccountSuggestion
import android.telecom.TelecomManager
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.anas.pulsedialer.PulseApp
import com.anas.pulsedialer.R
import com.anas.pulsedialer.agent.CallAgent
import com.anas.pulsedialer.rec.RecordingManager
import com.anas.pulsedialer.ui.AvatarView
import com.anas.pulsedialer.ui.color
import com.anas.pulsedialer.ui.dp
import com.anas.pulsedialer.ui.formatClock
import com.anas.pulsedialer.ui.instructionDialog
import com.anas.pulsedialer.ui.ovalDrawable
import com.anas.pulsedialer.ui.ovalRipple

class InCallActivity : Activity() {

    private data class Control(
        val root: LinearLayout,
        val circle: FrameLayout,
        val icon: ImageView,
        val label: TextView,
    )

    private lateinit var app: PulseApp
    private lateinit var avatar: AvatarView
    private lateinit var callerName: TextView
    private lateinit var callerNumber: TextView
    private lateinit var callState: TextView
    private lateinit var callDirection: TextView
    private lateinit var topModeLabel: TextView
    private lateinit var otherCallBanner: LinearLayout
    private lateinit var otherCallText: TextView
    private lateinit var otherCallAction: TextView
    private lateinit var recPill: LinearLayout
    private lateinit var recText: TextView
    private lateinit var dtmfContainer: LinearLayout
    private lateinit var callControls: LinearLayout
    private lateinit var incomingControls: LinearLayout
    private lateinit var endCallBtn: FrameLayout
    private lateinit var dtmfPad: GridLayout

    private lateinit var aiCard: LinearLayout
    private lateinit var aiWho: TextView
    private lateinit var aiCaption: TextView
    private lateinit var aiBtn: LinearLayout
    private lateinit var aiIcon: ImageView
    private lateinit var aiText: TextView
    private var aiAnswer: View? = null
    private var noteDialog: AlertDialog? = null

    private var muteCtrl: Control? = null
    private var speakerCtrl: Control? = null
    private var holdCtrl: Control? = null
    private var recordCtrl: Control? = null
    private var keypadCtrl: Control? = null

    private val handler = Handler(Looper.getMainLooper())
    private var finishing = false
    private var dtmfVisible = false
    private var avatarKey: String? = null
    private var stopDtmfRunnable: Runnable? = null
    private var simDialog: AlertDialog? = null
    private var postDialDialog: AlertDialog? = null
    private var audioDialog: AlertDialog? = null
    private var audioDialogKey = ""

    private val callListener = CallManager.Listener { updateUi() }
    private val recordListener: () -> Unit = { updateUi() }
    private val ticker = object : Runnable {
        override fun run() {
            updateUi()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as PulseApp
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_incall)
        bindViews()
        applyInsets()
        buildControls()
        buildIncomingControls()
        buildDtmfPad()
        setupListeners()
        if (intent?.getBooleanExtra(EXTRA_SHOW_DIALPAD, false) == true) {
            dtmfVisible = true
            dtmfContainer.visibility = View.VISIBLE
        }
        if (CallManager.primaryCall() == null) {
            finishing = true
            finish()
            return
        }
        updateUi()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_SHOW_DIALPAD, false) == true) {
            dtmfVisible = true
            dtmfContainer.visibility = View.VISIBLE
        }
    }

    override fun onStart() {
        super.onStart()
        CallManager.addListener(callListener)
        RecordingManager.addListener(recordListener)
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        NotificationController.setInCallVisible(true)
        updateUi()
    }

    override fun onPause() {
        super.onPause()
        stopDtmfRunnable?.let { handler.removeCallbacks(it) }
        stopDtmfRunnable = null
        CallManager.stopDtmf()
        NotificationController.setInCallVisible(false)
    }

    override fun onStop() {
        super.onStop()
        CallManager.removeListener(callListener)
        RecordingManager.removeListener(recordListener)
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        simDialog?.dismiss()
        postDialDialog?.dismiss()
        audioDialog?.dismiss()
        noteDialog?.dismiss()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (dtmfVisible) {
            dtmfVisible = false
            dtmfContainer.visibility = View.GONE
            return
        }
        // Do not let Back dismiss an active call screen.
    }

    private fun bindViews() {
        avatar = findViewById(R.id.callAvatar)
        callerName = findViewById(R.id.callerName)
        callerNumber = findViewById(R.id.callerNumber)
        callState = findViewById(R.id.callState)
        callDirection = findViewById(R.id.callDirectionLabel)
        topModeLabel = findViewById(R.id.topModeLabel)
        otherCallBanner = findViewById(R.id.otherCallBanner)
        otherCallText = findViewById(R.id.otherCallText)
        otherCallAction = findViewById(R.id.otherCallAction)
        recPill = findViewById(R.id.recPill)
        recText = findViewById(R.id.recText)
        dtmfContainer = findViewById(R.id.dtmfContainer)
        callControls = findViewById(R.id.callControls)
        incomingControls = findViewById(R.id.incomingControls)
        endCallBtn = findViewById(R.id.endCallBtn)
        dtmfPad = findViewById(R.id.dtmfPad)
        aiCard = findViewById(R.id.aiCard)
        aiWho = findViewById(R.id.aiWho)
        aiCaption = findViewById(R.id.aiCaption)
        aiBtn = findViewById(R.id.aiBtn)
        aiIcon = findViewById(R.id.aiIcon)
        aiText = findViewById(R.id.aiText)
    }

    private fun applyInsets() {
        findViewById<View>(R.id.incallRoot).setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
    }

    private fun buildControls() {
        muteCtrl = makeControl("Mute", R.drawable.ic_mic_off) { onMuteClick() }
        speakerCtrl = makeControl("Speaker", R.drawable.ic_speaker) { onAudioClick() }
        holdCtrl = makeControl("Hold", R.drawable.ic_pause) { CallManager.toggleHold() }
        recordCtrl = makeControl("Record", R.drawable.ic_record) { onRecordClick() }
        keypadCtrl = makeControl("Keypad", R.drawable.ic_dialpad) { toggleDtmf() }
        listOf(muteCtrl, speakerCtrl, holdCtrl, recordCtrl, keypadCtrl).forEach {
            if (it != null) callControls.addView(it.root)
        }
    }

    private fun makeControl(labelText: String, iconRes: Int, onClick: () -> Unit): Control {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true
            isFocusable = true
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58))
            background = ovalDrawable(color(R.color.surface_high))
            foreground = ovalRipple()
            isClickable = true
            isFocusable = true
        }
        val icon = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            setImageResource(iconRes)
            setColorFilter(color(R.color.text_primary))
        }
        circle.addView(icon)
        val label = TextView(this).apply {
            text = labelText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(color(R.color.text_secondary))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        root.addView(circle)
        root.addView(label)
        circle.setOnClickListener { onClick() }
        root.setOnClickListener { onClick() }
        return Control(root, circle, icon, label)
    }

    private fun makeBigButton(labelText: String, iconRes: Int, bgRes: Int, tintRes: Int, onClick: () -> Unit): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(66), dp(66))
            background = ovalDrawable(color(bgRes))
            foreground = ovalRipple()
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val icon = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
            setImageResource(iconRes)
            setColorFilter(color(tintRes))
        }
        circle.addView(icon)
        val label = TextView(this).apply {
            text = labelText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        root.addView(circle)
        root.addView(label)
        return root
    }

    private fun buildIncomingControls() {
        val answer = makeBigButton("Answer", R.drawable.ic_call, R.color.accent, R.color.accent_ink) { CallManager.answer() }
        val decline = makeBigButton("Decline", R.drawable.ic_call_end, R.color.red, R.color.white) { CallManager.reject() }
        val ai = makeBigButton("AI answer", R.drawable.ic_ai, R.color.surface_high, R.color.accent) { CallAgent.answerWithAi() }
        aiAnswer = ai
        incomingControls.addView(answer)
        incomingControls.addView(ai)
        incomingControls.addView(decline)
    }

    private fun buildDtmfPad() {
        val digits = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
        val letters = arrayOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", "")
        for (i in digits.indices) {
            val row = i / 3
            val col = i % 3
            val key = FrameLayout(this).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = dp(48)
                    columnSpec = GridLayout.spec(col, 1f)
                    rowSpec = GridLayout.spec(row)
                }
                background = ovalRipple()
                foreground = null
                isClickable = true
                isFocusable = true
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val d = TextView(this).apply {
                text = digits[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                setTextColor(color(R.color.text_primary))
                typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
                gravity = Gravity.CENTER
            }
            val l = TextView(this).apply {
                text = letters[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
                letterSpacing = 0.12f
                setTextColor(color(R.color.text_secondary))
                gravity = Gravity.CENTER
                if (letters[i].isEmpty()) visibility = View.INVISIBLE
            }
            box.addView(d)
            box.addView(l)
            key.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            key.setOnClickListener {
                val ch = digits[i][0]
                CallManager.playDtmf(ch)
                stopDtmfRunnable?.let { handler.removeCallbacks(it) }
                val stop = Runnable { CallManager.stopDtmf() }
                stopDtmfRunnable = stop
                handler.postDelayed(stop, 120)
            }
            dtmfPad.addView(key)
        }
    }

    private fun setupListeners() {
        endCallBtn.setOnClickListener { CallManager.hangup() }
        aiBtn.setOnClickListener {
            if (CallAgent.state == CallAgent.State.OFF && !CallAgent.isWaiting()) showHandOverDialog() else CallAgent.takeOver()
        }
        otherCallBanner.setOnClickListener {
            val current = CallManager.primaryCall()
            if (current != null && current.state != Call.STATE_RINGING) {
                CallManager.swapCalls()
            }
        }
    }

    private fun onMuteClick() {
        if (CallAgent.holdsMic()) {
            Toast.makeText(this, "Tap Take over to speak", Toast.LENGTH_SHORT).show()
        } else {
            CallManager.toggleMute()
        }
    }

    /** Asks what the AI should do before it takes over. The call goes on meanwhile. */
    private fun showHandOverDialog() {
        val quick = arrayOf(
            "Continue the conversation" to "बातचीत जहाँ है, वहीं से आगे बढ़ाएँ।",
            "Say I'm busy, take a message" to "बताएँ कि अनस अभी busy हैं, और उनके लिए message ले लें।",
            "Say I'll call back, end the call" to "बताएँ कि अनस बाद में कॉल करेंगे, फिर bye बोलकर कॉल ख़त्म करें।",
            "Type an instruction…" to "",
        )
        noteDialog = AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("What should the AI do?")
            .setItems(quick.map { it.first }.toTypedArray()) { _, i ->
                if (i < quick.lastIndex) CallAgent.handOver(quick[i].second) else showInstructionDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showInstructionDialog() {
        noteDialog = instructionDialog(this, "Give to AI") { CallAgent.handOver(it) }
    }

    private fun updateAgent(ringing: Boolean, active: Boolean) {
        val available = CallAgent.isAvailable()
        val agent = CallAgent.state
        aiAnswer?.visibility = if (available) View.VISIBLE else View.GONE
        aiBtn.visibility = if (!ringing && available && (active || agent != CallAgent.State.OFF || CallAgent.isWaiting())) View.VISIBLE else View.GONE
        val waiting = agent == CallAgent.State.OFF && CallAgent.isWaiting()
        val on = agent != CallAgent.State.OFF || waiting
        aiText.text = when (agent) {
            CallAgent.State.OFF -> if (waiting) "I'll talk instead" else "Give to AI"
            CallAgent.State.CONNECTING -> "Cancel AI"
            CallAgent.State.ON, CallAgent.State.LOST -> "Take over"
        }
        val ink = color(if (on) R.color.accent_ink else R.color.accent)
        aiText.setTextColor(ink)
        aiIcon.setColorFilter(ink)
        aiBtn.background = getDrawable(R.drawable.bg_pill)?.mutate()?.apply {
            setTint(color(if (on) R.color.accent else R.color.surface_high))
        }
        aiCard.visibility = if (on && !ringing) View.VISIBLE else View.GONE
        val lost = agent == CallAgent.State.LOST
        val (who, text) = when {
            lost -> "AI dropped out" to "Your mic is still off. Tap Take over to speak."
            waiting -> "AI is ready" to "It will talk when the call connects."
            agent == CallAgent.State.CONNECTING ->
                if (CallAgent.isCatchingUp) "AI is catching up" to "Reading the conversation so far. Keep talking."
                else "AI is joining" to "One moment…"
            CallAgent.caption.isEmpty() -> "AI is on the call" to "Listening…"
            CallAgent.captionFromAgent -> "AI" to CallAgent.caption
            else -> callerName.text.toString() to CallAgent.caption
        }
        aiWho.text = who
        aiWho.setTextColor(
            color(
                when {
                    lost -> R.color.amber
                    agent == CallAgent.State.ON && CallAgent.caption.isNotEmpty() && !CallAgent.captionFromAgent -> R.color.text_secondary
                    else -> R.color.accent
                }
            )
        )
        aiCaption.text = text
        if (CallAgent.holdsMic()) {
            topModeLabel.text = if (agent == CallAgent.State.ON) "AI is talking for you" else topModeLabel.text
            muteCtrl?.label?.text = "Mic off"
        } else {
            muteCtrl?.label?.text = "Mute"
        }
    }

    private fun updateDialogs() {
        val selecting = CallManager.selectingCall()
        if (selecting == null) {
            simDialog?.dismiss()
            simDialog = null
        } else if (simDialog == null) {
            showSimPicker(selecting)
        }

        val wait = CallManager.postDialWait
        if (wait == null) {
            postDialDialog?.dismiss()
            postDialDialog = null
        } else if (postDialDialog == null) {
            postDialDialog = AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("Send tones?")
                .setMessage(wait.second)
                .setPositiveButton("Send") { _, _ -> answerPostDial(true) }
                .setNegativeButton("Cancel") { _, _ -> answerPostDial(false) }
                .setOnCancelListener { answerPostDial(false) }
                .show()
        }
    }

    /** With a Bluetooth device connected there are three or more outputs, so ask which one. */
    private fun needsAudioPicker(options: List<AudioRoutes.Option>) =
        options.size > 2 || options.any { it.kind == AudioRoutes.Kind.BLUETOOTH }

    private fun audioKey(options: List<AudioRoutes.Option>) =
        options.joinToString("|") { "${it.kind}:${it.label}:${it.selected}" }

    private fun onAudioClick() {
        val options = CallManager.audioOptions()
        if (needsAudioPicker(options)) showAudioPicker(options) else CallManager.toggleSpeaker()
    }

    private fun showAudioPicker(options: List<AudioRoutes.Option>) {
        audioDialog?.dismiss()
        audioDialogKey = audioKey(options)
        audioDialog = AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("Audio output")
            .setSingleChoiceItems(
                options.map { it.label }.toTypedArray(),
                options.indexOfFirst { it.selected },
            ) { dialog, which ->
                if (!options[which].selected) CallManager.selectAudio(options[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateAudio(ringing: Boolean) {
        val options = CallManager.audioOptions()
        val picker = needsAudioPicker(options)
        if (audioDialog?.isShowing == true) {
            // A device connected or disconnected, or the output changed, while choosing.
            if (!picker || ringing) audioDialog?.dismiss()
            else if (audioKey(options) != audioDialogKey) showAudioPicker(options)
        }

        val kind = if (picker) options.firstOrNull { it.selected }?.kind else null
        val (text, icon) = when (kind) {
            AudioRoutes.Kind.BLUETOOTH -> "Bluetooth" to R.drawable.ic_bluetooth
            AudioRoutes.Kind.EARPIECE -> "Earpiece" to R.drawable.ic_call
            AudioRoutes.Kind.WIRED -> "Headset" to R.drawable.ic_call
            AudioRoutes.Kind.SPEAKER -> "Speaker" to R.drawable.ic_speaker
            null -> (if (picker) "Audio" else "Speaker") to R.drawable.ic_speaker
        }
        speakerCtrl?.label?.text = text
        speakerCtrl?.icon?.setImageResource(icon)
        val active = if (kind == null) CallManager.speakerOn
        else kind == AudioRoutes.Kind.SPEAKER || kind == AudioRoutes.Kind.BLUETOOTH
        setControlStyle(speakerCtrl, active)
    }

    private fun answerPostDial(send: Boolean) {
        // Cleared first: the number may contain another wait.
        postDialDialog = null
        CallManager.continuePostDial(send)
    }

    private fun showSimPicker(call: Call) {
        val tm = getSystemService(TelecomManager::class.java)
        val sims = simsFor(call, tm)
        val names = sims.mapIndexed { i, handle ->
            val label = try {
                tm.getPhoneAccount(handle)?.label?.toString()
            } catch (_: Exception) {
                null
            }
            if (label.isNullOrBlank()) "SIM ${i + 1}" else label
        }
        val builder = AlertDialog.Builder(this, R.style.DialogTheme)
            .setNegativeButton("Cancel") { _, _ -> call.disconnect() }
            .setOnCancelListener { call.disconnect() }
        if (sims.isEmpty()) {
            builder.setTitle("No SIM available for this call")
        } else {
            builder.setTitle("Call with")
                .setItems(names.toTypedArray()) { _, which -> call.phoneAccountSelected(sims[which], false) }
        }
        simDialog = builder.show()
    }

    @Suppress("DEPRECATION")
    private fun simsFor(call: Call, tm: TelecomManager): List<PhoneAccountHandle> {
        for (extras in listOf(call.details?.intentExtras, call.details?.extras)) {
            if (extras == null) continue
            extras.getParcelableArrayList<PhoneAccountSuggestion>(Call.EXTRA_SUGGESTED_PHONE_ACCOUNTS)
                ?.takeIf { it.isNotEmpty() }?.let { list -> return list.map { it.phoneAccountHandle } }
            extras.getParcelableArrayList<PhoneAccountHandle>(Call.AVAILABLE_PHONE_ACCOUNTS)
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return try {
            tm.callCapablePhoneAccounts
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    private fun toggleDtmf() {
        dtmfVisible = !dtmfVisible
        dtmfContainer.visibility = if (dtmfVisible) View.VISIBLE else View.GONE
    }

    private fun onRecordClick() {
        val call = CallManager.primaryCall() ?: return
        when (RecordingManager.state) {
            RecordingManager.State.RECORDING, RecordingManager.State.STARTING -> CallRecorder.stopByUser()
            RecordingManager.State.STOPPING -> {
            }
            RecordingManager.State.IDLE -> {
                if (call.state == Call.STATE_RINGING) {
                    Toast.makeText(this, "Answer the call before recording", Toast.LENGTH_SHORT).show()
                } else {
                    CallRecorder.startByUser(this, call)
                }
            }
        }
    }

    private fun numberFor(call: Call?): String {
        return try {
            call?.details?.handle?.schemeSpecificPart?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun setControlStyle(ctrl: Control?, active: Boolean, activeBgRes: Int = R.color.accent) {
        if (ctrl == null) return
        if (active) {
            ctrl.circle.background = ovalDrawable(color(activeBgRes))
            ctrl.icon.setColorFilter(if (activeBgRes == R.color.accent) color(R.color.accent_ink) else Color.WHITE)
            ctrl.label.setTextColor(color(if (activeBgRes == R.color.accent) R.color.accent else R.color.text_primary))
        } else {
            ctrl.circle.background = ovalDrawable(color(R.color.surface_high))
            ctrl.icon.setColorFilter(color(R.color.text_primary))
            ctrl.label.setTextColor(color(R.color.text_secondary))
        }
    }

    private fun updateUi() {
        if (finishing) return
        val call = CallManager.primaryCall()
        if (call == null) {
            RecordingManager.stopIfActive()
            finishing = true
            finish()
            return
        }

        updateDialogs()

        val state = call.state
        val number = numberFor(call)
        val contact = app.contacts.lookup(number)
        val details = call.details
        val displayName = contact?.name?.takeIf { it.isNotBlank() }
            ?: details?.callerDisplayName?.takeIf { it.isNotBlank() }
            ?: number.ifBlank { "Unknown" }

        val key = "${contact?.contactId ?: -1}|$displayName"
        if (key != avatarKey) {
            avatarKey = key
            avatar.bind(contact?.contactId ?: -1L, displayName)
        }
        callerName.text = displayName
        callerNumber.text = if (number.isNotBlank() && number != displayName) number else ""
        callerNumber.visibility = if (callerNumber.text.isNullOrBlank()) View.GONE else View.VISIBLE

        val incoming = details?.callDirection == Call.Details.DIRECTION_INCOMING
        callDirection.text = if (incoming) "Incoming" else "Outgoing"

        val ringing = state == Call.STATE_RINGING
        val other = CallManager.otherLiveCall(call)
        topModeLabel.text = when {
            ringing && other != null -> "Call waiting"
            ringing -> "Incoming call"
            else -> "In call"
        }

        if (other != null) {
            val otherNumber = numberFor(other)
            val otherContact = app.contacts.lookup(otherNumber)
            val otherRawName = try {
                other.details?.callerDisplayName?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
            val otherName = otherContact?.name?.takeIf { it.isNotBlank() }
                ?: otherRawName
                ?: otherNumber.ifBlank { "Unknown" }
            val otherLabel = if (otherNumber.isBlank() || otherName == otherNumber) {
                otherName
            } else {
                "$otherName · $otherNumber"
            }
            val otherHeld = other.state == Call.STATE_HOLDING
            otherCallBanner.visibility = View.VISIBLE
            otherCallText.text = when {
                ringing -> "On call · $otherLabel"
                otherHeld -> "On hold · $otherLabel"
                else -> "Active · $otherLabel"
            }
            val canSwap = !ringing && otherHeld
            otherCallAction.visibility = if (canSwap) View.VISIBLE else View.GONE
            otherCallBanner.isClickable = canSwap
            otherCallBanner.isFocusable = canSwap
        } else {
            otherCallBanner.visibility = View.GONE
            otherCallBanner.isClickable = false
            otherCallBanner.isFocusable = false
            otherCallAction.visibility = View.GONE
        }

        incomingControls.visibility = if (ringing) View.VISIBLE else View.GONE
        callControls.visibility = if (ringing) View.GONE else View.VISIBLE
        endCallBtn.visibility = if (ringing) View.GONE else View.VISIBLE
        if (ringing && dtmfVisible) {
            dtmfVisible = false
            dtmfContainer.visibility = View.GONE
        }

        CallManager.ensureTimer()
        val duration = CallManager.activeSinceFor(call).takeIf { it > 0L }?.let { SystemClock.elapsedRealtime() - it } ?: 0L
        callState.text = when (state) {
            Call.STATE_RINGING -> if (other != null) "Call waiting" else "Incoming call"
            Call.STATE_CONNECTING, Call.STATE_DIALING -> "Calling…"
            Call.STATE_ACTIVE -> "Connected · ${formatClock(duration)}"
            Call.STATE_HOLDING -> "On hold · ${formatClock(duration)}"
            Call.STATE_DISCONNECTING -> "Ending call…"
            Call.STATE_DISCONNECTED -> "Call ended"
            Call.STATE_SELECT_PHONE_ACCOUNT -> "Selecting SIM…"
            else -> ""
        }

        if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) {
            RecordingManager.stopIfActive()
        }

        updateAgent(ringing, state == Call.STATE_ACTIVE)
        setControlStyle(muteCtrl, CallManager.isMuted())
        updateAudio(ringing)
        setControlStyle(holdCtrl, state == Call.STATE_HOLDING)

        val recState = RecordingManager.state
        when (recState) {
            RecordingManager.State.RECORDING -> {
                setControlStyle(recordCtrl, true, R.color.red)
                recordCtrl?.icon?.setImageResource(R.drawable.ic_stop)
                recordCtrl?.label?.text = "Stop"
                recPill.visibility = View.VISIBLE
                recText.text = "RECORDING  ${formatClock(RecordingManager.elapsedMs())}"
            }
            RecordingManager.State.STARTING -> {
                setControlStyle(recordCtrl, true, R.color.amber)
                recordCtrl?.icon?.setImageResource(R.drawable.ic_record)
                recordCtrl?.label?.text = "Starting…"
                recPill.visibility = View.GONE
            }
            RecordingManager.State.STOPPING -> {
                setControlStyle(recordCtrl, true, R.color.amber)
                recordCtrl?.icon?.setImageResource(R.drawable.ic_stop)
                recordCtrl?.label?.text = "Saving…"
                recPill.visibility = View.GONE
            }
            RecordingManager.State.IDLE -> {
                setControlStyle(recordCtrl, false)
                recordCtrl?.icon?.setImageResource(R.drawable.ic_record)
                recordCtrl?.label?.text = "Record"
                recPill.visibility = View.GONE
            }
        }

        RecordingManager.errorMessage?.let { msg ->
            RecordingManager.clearError()
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_SHOW_DIALPAD = "com.anas.pulsedialer.extra.SHOW_DIALPAD"
    }
}
