package com.anas.pulsedialer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.role.RoleManager
import android.content.Intent
import android.content.ClipboardManager
import android.content.ClipData
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.anas.pulsedialer.agent.AiCallActivity
import com.anas.pulsedialer.agent.AiCallStore
import com.anas.pulsedialer.agent.CallAgent
import com.anas.pulsedialer.agent.GeminiLive
import com.anas.pulsedialer.ui.AiCallsAdapter
import com.anas.pulsedialer.voice.VoiceChanger
import com.anas.pulsedialer.voice.VoicePreview
import com.anas.pulsedialer.ui.MenuAction
import com.anas.pulsedialer.ui.instructionDialog
import com.anas.pulsedialer.ui.numberMenu
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.anas.pulsedialer.call.CallManager
import com.anas.pulsedialer.call.NotificationController
import com.anas.pulsedialer.rec.RecordingManager
import com.anas.pulsedialer.t9.T9Engine
import com.anas.pulsedialer.ui.AvatarView
import com.anas.pulsedialer.ui.CallLogAdapter
import com.anas.pulsedialer.ui.ContactAdapter
import com.anas.pulsedialer.ui.RecordingsAdapter
import com.anas.pulsedialer.ui.callTypeLabel
import com.anas.pulsedialer.ui.color
import com.anas.pulsedialer.ui.dp
import com.anas.pulsedialer.ui.formatClock
import com.anas.pulsedialer.ui.formatSize
import com.anas.pulsedialer.ui.networkPart
import com.anas.pulsedialer.ui.ovalDrawable
import com.anas.pulsedialer.ui.ovalRipple
import com.anas.pulsedialer.ui.roundedDrawable
import com.anas.pulsedialer.ui.roundedRipple
import com.anas.pulsedialer.ui.sanitizeDialInput
import java.io.File

class MainActivity : Activity() {

    private lateinit var app: PulseApp

    private lateinit var mainRoot: View
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var bannerBtn: TextView
    private lateinit var digitsView: TextView
    private lateinit var backspaceBtn: ImageView
    private lateinit var keypadHint: TextView
    private lateinit var keypad: GridLayout
    private lateinit var callBtn: FrameLayout
    private lateinit var t9List: RecyclerView
    private lateinit var t9Empty: LinearLayout
    private lateinit var t9EmptyText: TextView
    private lateinit var recentsList: RecyclerView
    private lateinit var recentsEmpty: TextView
    private lateinit var clearLogBtn: TextView
    private lateinit var contactsList: RecyclerView
    private lateinit var contactsEmpty: TextView
    private lateinit var contactSearch: EditText
    private lateinit var aiCallsList: RecyclerView
    private lateinit var aiCallsEmpty: View
    private lateinit var aiCallsAdapter: AiCallsAdapter
    private val loader = java.util.concurrent.Executors.newSingleThreadExecutor()
    private lateinit var recordingsList: RecyclerView
    private lateinit var recordingsEmpty: LinearLayout
    private lateinit var recServiceStatus: TextView
    private lateinit var settingsBtn: ImageView
    private lateinit var navRow: LinearLayout

    private lateinit var pages: List<View>
    private val navItems = ArrayList<LinearLayout>()
    private val navIcons = ArrayList<ImageView>()
    private val navLabels = ArrayList<TextView>()

    private lateinit var t9Adapter: ContactAdapter
    private lateinit var contactsAdapter: ContactAdapter
    private lateinit var callLogAdapter: CallLogAdapter
    private lateinit var recordingsAdapter: RecordingsAdapter

    private var currentTab = 0
    private val input = StringBuilder()
    private var pendingCall: String? = null
    private var allContacts: List<Contact> = emptyList()
    private var contactQuery = ""
    private var bannerMode = 0
    private var destroyed = false
    private var permissionSettingsNeeded = false
    private var settingsDialog: Dialog? = null
    private var numberDialog: Dialog? = null

    private var mediaPlayer: MediaPlayer? = null
    private var playingPath: String? = null
    private val handler = Handler(Looper.getMainLooper())

    private val playTicker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer ?: return
            val path = playingPath ?: return
            try {
                if (mp.isPlaying) {
                    recordingsAdapter.updatePlayback(File(path), true, mp.currentPosition.toLong())
                    handler.postDelayed(this, 250)
                }
            } catch (_: Exception) {
            }
        }
    }

    private val contactsListener: () -> Unit = {
        allContacts = app.contacts.contacts
        applyContactFilter(contactQuery)
        updateDigits()
        // Rows keep the same data but may need a new name or photo.
        callLogAdapter.notifyDataSetChanged()
        contactsAdapter.notifyDataSetChanged()
        t9Adapter.notifyDataSetChanged()
    }

    private val callLogListener: () -> Unit = { reloadRecents() }

    private val recordingListener: () -> Unit = {
        if (RecordingManager.state == RecordingManager.State.IDLE) refreshRecordings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as PulseApp
        setContentView(R.layout.activity_main)
        bindViews()
        applyInsets()
        setupKeypad()
        setupNav()
        setupLists()
        setupListeners()

        app.contacts.addListener(contactsListener)
        RecordingManager.addListener(recordingListener)
        // Already loaded when the activity is recreated in a live process.
        allContacts = app.contacts.contacts
        app.contacts.load()
        requestMissingPermissions()
        handleDialIntent(intent)
        refreshBanner()
        reloadRecents()
        refreshRecordings()
        applyContactFilter("")
        updateDigits()
    }

    override fun onResume() {
        super.onResume()
        NotificationController.setMainVisible(true)
        NotificationController.cancelMissed()
        refreshBanner()
        app.contacts.load()
        reloadRecents()
        refreshRecordings()
        refreshAiCalls()
        maybeRunPendingCall()
    }

    override fun onPause() {
        super.onPause()
        stopPlayback()
        NotificationController.setMainVisible(false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDialIntent(intent)
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        loader.shutdown()
        stopPlayback()
        settingsDialog?.dismiss()
        settingsDialog = null
        numberDialog?.dismiss()
        numberDialog = null
        app.contacts.removeListener(contactsListener)
        app.callLog.stopObserving(callLogListener)
        RecordingManager.removeListener(recordingListener)
        super.onDestroy()
    }

    private fun bindViews() {
        mainRoot = findViewById(R.id.mainRoot)
        banner = findViewById(R.id.banner)
        bannerText = findViewById(R.id.bannerText)
        bannerBtn = findViewById(R.id.bannerBtn)
        digitsView = findViewById(R.id.digitsView)
        backspaceBtn = findViewById(R.id.backspaceBtn)
        keypadHint = findViewById(R.id.keypadHint)
        keypad = findViewById(R.id.keypad)
        callBtn = findViewById(R.id.callBtn)
        t9List = findViewById(R.id.t9List)
        t9Empty = findViewById(R.id.t9Empty)
        t9EmptyText = findViewById(R.id.t9EmptyText)
        recentsList = findViewById(R.id.recentsList)
        recentsEmpty = findViewById(R.id.recentsEmpty)
        clearLogBtn = findViewById(R.id.clearLogBtn)
        contactsList = findViewById(R.id.contactsList)
        contactsEmpty = findViewById(R.id.contactsEmpty)
        contactSearch = findViewById(R.id.contactSearch)
        aiCallsList = findViewById(R.id.aiCallsList)
        aiCallsEmpty = findViewById(R.id.aiCallsEmpty)
        recordingsList = findViewById(R.id.recordingsList)
        recordingsEmpty = findViewById(R.id.recordingsEmpty)
        recServiceStatus = findViewById(R.id.recServiceStatus)
        settingsBtn = findViewById(R.id.settingsBtn)
        navRow = findViewById(R.id.navRow)

        pages = listOf(
            findViewById(R.id.pageKeypad),
            findViewById(R.id.pageRecents),
            findViewById(R.id.pageContacts),
            findViewById(R.id.pageAiCalls),
            findViewById(R.id.pageRecordings),
        )
    }

    private fun applyInsets() {
        mainRoot.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(0, bars.top, 0, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    // ------------------------------------------------------------------ KEYPAD

    private fun setupKeypad() {
        val digits = arrayOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
        val letters = arrayOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", "")
        for (i in digits.indices) {
            val row = i / 3
            val col = i % 3
            val key = FrameLayout(this).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = dp(60)
                    columnSpec = GridLayout.spec(col, 1f)
                    rowSpec = GridLayout.spec(row)
                    setMargins(dp(3), dp(1), dp(3), dp(1))
                }
                background = ovalRipple(0x40FFFFFF)
                isClickable = true
                isFocusable = true
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val d = TextView(this).apply {
                text = digits[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f)
                setTextColor(color(R.color.text_primary))
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                gravity = Gravity.CENTER
            }
            val l = TextView(this).apply {
                text = letters[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                letterSpacing = 0.12f
                setTextColor(color(R.color.text_secondary))
                gravity = Gravity.CENTER
                if (letters[i].isEmpty()) visibility = View.INVISIBLE
            }
            box.addView(d)
            box.addView(l)
            key.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            key.setOnClickListener { onKeyPressed(digits[i]) }
            if (digits[i] == "0") {
                key.setOnLongClickListener {
                    if (input.isEmpty()) {
                        input.append('+')
                        updateDigits()
                    }
                    true
                }
            }
            keypad.addView(key)
        }

        backspaceBtn.setOnClickListener {
            if (input.isNotEmpty()) {
                input.deleteCharAt(input.length - 1)
                updateDigits()
            }
        }
        backspaceBtn.setOnLongClickListener {
            if (input.isNotEmpty()) {
                input.setLength(0)
                updateDigits()
            }
            true
        }
        callBtn.setOnLongClickListener {
            if (input.isEmpty()) fillLastNumber()
            val number = input.toString()
            if (number.isNotEmpty() && CallAgent.isAvailable()) {
                askThenCallWithAi(number, app.contacts.lookupName(number) ?: number)
            }
            true
        }
        callBtn.setOnClickListener {
            val number = input.toString()
            if (number.isEmpty()) {
                fillLastNumber()
            } else {
                callNumber(number)
            }
        }
    }

    /** Empty call button: bring back the most recent number; a second tap dials it. */
    private fun fillLastNumber() {
        if (!hasPermission(Manifest.permission.READ_CALL_LOG)) {
            requestMissingPermissions()
            return
        }
        app.callLog.loadAsync { list ->
            if (destroyed || input.isNotEmpty()) return@loadAsync
            val last = list.firstNotNullOfOrNull { e -> sanitizeDialInput(e.number).takeIf { it.isNotEmpty() } }
            if (last == null) {
                Toast.makeText(this, "No recent calls", Toast.LENGTH_SHORT).show()
            } else {
                input.append(last)
                updateDigits()
            }
        }
    }

    private fun onKeyPressed(ch: String) {
        if (input.length >= MAX_DIGITS) return
        if (ch == "+") {
            if (input.isNotEmpty()) return
            input.append('+')
        } else {
            input.append(ch)
        }
        updateDigits()
    }

    private fun updateDigits() {
        val s = input.toString()
        digitsView.text = s
        keypadHint.visibility = if (s.isEmpty()) View.VISIBLE else View.GONE
        backspaceBtn.visibility = if (s.isEmpty()) View.INVISIBLE else View.VISIBLE

        if (s.isEmpty()) {
            t9Adapter.submitList(emptyList())
            t9List.visibility = View.GONE
            t9Empty.visibility = View.GONE
            return
        }

        val contacts = allContacts
        val idx = T9Engine.search(networkPart(s))
        val results = ArrayList<Contact>(minOf(idx.size, 60))
        for (i in idx) {
            if (i in contacts.indices) results.add(contacts[i])
            if (results.size >= 60) break
        }
        t9Adapter.submitList(results)
        t9List.visibility = if (results.isNotEmpty()) View.VISIBLE else View.GONE
        if (results.isEmpty()) {
            t9Empty.visibility = View.VISIBLE
            t9EmptyText.text = if (contacts.isEmpty()) {
                "Grant contacts access to search names with T9.\nTap the call button to dial $s"
            } else {
                "No contact matches \"$s\"\nTap the call button to dial it"
            }
        } else {
            t9Empty.visibility = View.GONE
        }
    }

    // ------------------------------------------------------------------ LISTS

    private fun setupLists() {
        val lm1 = LinearLayoutManager(this)
        t9List.layoutManager = lm1
        t9Adapter = ContactAdapter(
            onClick = { callNumber(it.number) },
            onLongClick = { showNumberMenu(it.number, it) },
        )
        t9List.adapter = t9Adapter
        t9List.itemAnimator = null

        val lm2 = LinearLayoutManager(this)
        recentsList.layoutManager = lm2
        callLogAdapter = CallLogAdapter(
            lookup = { app.contacts.lookup(it) },
            onClick = { callNumber(it) },
            onLongClick = { showNumberMenu(it, app.contacts.lookup(it)) },
        )
        recentsList.adapter = callLogAdapter

        val lm3 = LinearLayoutManager(this)
        contactsList.layoutManager = lm3
        contactsAdapter = ContactAdapter(
            onClick = { callNumber(it.number) },
            onLongClick = { showNumberMenu(it.number, it) },
        )
        contactsList.adapter = contactsAdapter

        aiCallsList.layoutManager = LinearLayoutManager(this)
        aiCallsAdapter = AiCallsAdapter(
            lookup = { app.contacts.lookup(it) },
            onClick = { startActivity(AiCallActivity.intent(this, it.id)) },
        )
        aiCallsList.adapter = aiCallsAdapter

        val lm4 = LinearLayoutManager(this)
        recordingsList.layoutManager = lm4
        recordingsAdapter = RecordingsAdapter(
            onPlay = { togglePlayback(it) },
            onDelete = { confirmDeleteRecording(it) },
            onShare = { shareRecording(it) },
        )
        recordingsList.adapter = recordingsAdapter
    }

    private fun setupNav() {
        val icons = intArrayOf(R.drawable.ic_keypad, R.drawable.ic_recents, R.drawable.ic_contacts, R.drawable.ic_ai, R.drawable.ic_recordings)
        val labels = arrayOf("Keypad", "Recents", "Contacts", "AI calls", "Recordings")
        for (i in labels.indices) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                isClickable = true
                isFocusable = true
                foreground = roundedRipple(dp(18).toFloat(), 0x22FFFFFF)
                setOnClickListener { switchTab(i) }
            }
            val icon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                setImageResource(icons[i])
            }
            val label = TextView(this).apply {
                text = labels[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(3) }
            }
            item.addView(icon)
            item.addView(label)
            navRow.addView(item)
            navItems.add(item)
            navIcons.add(icon)
            navLabels.add(label)
        }
        updateNavColors()
    }

    private fun updateNavColors() {
        for (i in navItems.indices) {
            val selected = i == currentTab
            val tint = color(if (selected) R.color.accent else R.color.text_tertiary)
            navIcons[i].setColorFilter(tint)
            navLabels[i].setTextColor(if (selected) color(R.color.accent) else color(R.color.text_tertiary))
            navLabels[i].typeface = Typeface.create(if (selected) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        }
    }

    private fun switchTab(index: Int) {
        if (index != 4) stopPlayback()
        currentTab = index
        pages.forEachIndexed { i, v -> v.visibility = if (i == index) View.VISIBLE else View.GONE }
        updateNavColors()
        when (index) {
            0 -> {
                hideKeyboard()
            }
            1 -> {
                hideKeyboard()
                reloadRecents()
            }
            2 -> {
                app.contacts.load()
                applyContactFilter(contactQuery)
            }
            3 -> {
                hideKeyboard()
                refreshAiCalls()
            }
            4 -> {
                hideKeyboard()
                refreshRecordings()
            }
        }
    }

    // ------------------------------------------------------------------ CONTACTS

    private fun applyContactFilter(query: String) {
        contactQuery = query
        val base = allContacts
        if (base.isEmpty()) {
            contactsAdapter.submitList(emptyList())
            contactsEmpty.visibility = View.VISIBLE
            contactsEmpty.text = when {
                hasPermission(Manifest.permission.READ_CONTACTS) -> "No contacts found"
                else -> "Grant contacts access to see your contacts"
            }
            return
        }
        val q = query.trim()
        // "98765 43210" and "987-654" are numbers too.
        val compact = q.filterNot { it.isWhitespace() || it in "-()." }
        val filtered: List<Contact> = when {
            q.isEmpty() -> base
            compact.all { it.isDigit() || it == '+' || it == '*' || it == '#' } && compact.any { it.isDigit() } -> {
                val idx = T9Engine.search(compact)
                val out = ArrayList<Contact>(idx.size)
                for (i in idx) if (i in base.indices) out.add(base[i])
                out
            }
            else -> {
                val lower = q.lowercase()
                base.filter { it.name.lowercase().contains(lower) || it.number.replace(" ", "").contains(q) }
            }
        }
        contactsAdapter.submitList(filtered)
        contactsEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        contactsEmpty.text = "No contacts found"
    }

    private fun setupListeners() {
        contactSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applyContactFilter(s?.toString().orEmpty())
            }
        })
        clearLogBtn.setOnClickListener { confirmClearRecents() }
        settingsBtn.setOnClickListener { showSettings() }
        bannerBtn.setOnClickListener {
            when (bannerMode) {
                1 -> requestMissingPermissions()
                2 -> requestDefaultDialer()
                3 -> openAppSettings()
            }
        }
    }

    // ------------------------------------------------------------------ RECENTS

    private fun reloadRecents() {
        if (!hasPermission(Manifest.permission.READ_CALL_LOG)) {
            callLogAdapter.submitList(emptyList())
            recentsEmpty.visibility = View.VISIBLE
            recentsEmpty.text = "Grant call log access to see your recents"
            return
        }
        app.callLog.observe(callLogListener)
        app.callLog.loadAsync { list ->
            if (destroyed) return@loadAsync
            callLogAdapter.submitList(list)
            recentsEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            recentsEmpty.text = "No recent calls"
        }
    }

    private fun confirmClearRecents() {
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("Clear call history?")
            .setMessage("This removes every entry from the call log.")
            .setPositiveButton("Clear") { _, _ ->
                app.callLog.clearAsync {
                    if (!destroyed) {
                        reloadRecents()
                        Toast.makeText(this, "Call history cleared", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ RECORDINGS

    private fun refreshRecordings() {
        checkRecorderService()
        loader.execute {
            val items = RecordingManager.listRecordings(applicationContext)
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                recordingsAdapter.submitList(items)
                recordingsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                if (playingPath != null && items.none { it.file.absolutePath == playingPath }) stopPlayback()
            }
        }
    }

    private fun refreshAiCalls() {
        loader.execute {
            val items = AiCallStore.list(applicationContext)
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                aiCallsAdapter.submitList(items)
                aiCallsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun checkRecorderService() {
        val ok = RecordingManager.isPrivilegedRecordingAvailable(this)
        recServiceStatus.text = if (ok) "● Recorder ready" else "● Recorder unavailable"
        recServiceStatus.setTextColor(color(if (ok) R.color.accent else R.color.amber))
    }

    private fun togglePlayback(item: RecordingItem) {
        val mp = mediaPlayer
        if (playingPath == item.file.absolutePath && mp != null) {
            try {
                if (mp.isPlaying) {
                    mp.pause()
                    handler.removeCallbacks(playTicker)
                    recordingsAdapter.updatePlayback(item.file, false, mp.currentPosition.toLong())
                } else {
                    mp.start()
                    recordingsAdapter.updatePlayback(item.file, true, mp.currentPosition.toLong())
                    handler.removeCallbacks(playTicker)
                    handler.post(playTicker)
                }
            } catch (_: Exception) {
            }
            return
        }
        stopPlayback()
        var player: MediaPlayer? = null
        try {
            player = MediaPlayer()
            player.setDataSource(item.file.absolutePath)
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setOnCompletionListener { stopPlayback() }
            player.prepare()
            player.start()
            mediaPlayer = player
            playingPath = item.file.absolutePath
            recordingsAdapter.updatePlayback(item.file, true, 0L)
            handler.removeCallbacks(playTicker)
            handler.post(playTicker)
        } catch (e: Exception) {
            try {
                player?.release()
            } catch (_: Exception) {
            }
            Toast.makeText(this, "Cannot play recording", Toast.LENGTH_SHORT).show()
            stopPlayback()
        }
    }

    private fun stopPlayback() {
        handler.removeCallbacks(playTicker)
        val mp = mediaPlayer
        mediaPlayer = null
        playingPath = null
        try {
            mp?.stop()
        } catch (_: Exception) {
        }
        try {
            mp?.release()
        } catch (_: Exception) {
        }
        recordingsAdapter.updatePlayback(null, false, 0L)
    }

    private fun confirmDeleteRecording(item: RecordingItem) {
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("Delete recording?")
            .setMessage(item.title)
            .setPositiveButton("Delete") { _, _ ->
                if (playingPath == item.file.absolutePath) stopPlayback()
                item.file.delete()
                refreshRecordings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shareRecording(item: RecordingItem) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", item.file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = if (item.file.name.endsWith(".m4a")) "audio/mp4" else "audio/x-wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "Share recording"))
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot share recording", Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ CALLING

    /** Long-press on a person in search results, Contacts or Recents. */
    private fun showNumberMenu(raw: String, contact: Contact?) {
        val number = sanitizeDialInput(raw)
        if (number.isEmpty()) return
        val name = contact?.name ?: raw
        hideKeyboard()
        val actions = ArrayList<MenuAction>()
        actions.add(MenuAction(R.drawable.ic_call, "Call") { callNumber(number) })
        if (CallAgent.isAvailable()) {
            actions.add(MenuAction(R.drawable.ic_ai, "Call with AI") { askThenCallWithAi(number, name) })
        }
        actions.add(MenuAction(R.drawable.ic_copy, "Copy number") {
            // Android 13 and later shows its own confirmation.
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Phone number", raw))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Number copied", Toast.LENGTH_SHORT).show()
        })
        numberDialog?.dismiss()
        numberDialog = numberMenu(this, contact?.contactId ?: -1L, name, raw, actions)
    }

    private fun askThenCallWithAi(number: String, who: String) {
        numberDialog?.dismiss()
        numberDialog = instructionDialog(this, "Call with AI", "AI calls $who") { task ->
            CallAgent.prepareTask(number, task)
            callNumber(number)
        }
    }

    private fun callNumber(raw: String) {
        val number = sanitizeDialInput(raw)
        if (number.isEmpty()) return
        val missing = missingPermissions()
        if (Manifest.permission.CALL_PHONE in missing) {
            pendingCall = number
            requestMissingPermissions()
            return
        }
        if (!isDefaultDialer()) {
            pendingCall = number
            requestDefaultDialer()
            return
        }
        placeCallNow(number)
    }

    private fun placeCallNow(number: String) {
        try {
            val tm = getSystemService(TelecomManager::class.java)
            tm.placeCall(Uri.fromParts("tel", number, null), Bundle())
            input.setLength(0)
            updateDigits()
        } catch (e: SecurityException) {
            if (missingPermissions().isEmpty()) {
                Toast.makeText(this, "Could not place call: ${e.message}", Toast.LENGTH_SHORT).show()
            } else {
                pendingCall = number
                requestMissingPermissions()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not place call: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun maybeRunPendingCall() {
        val pending = pendingCall ?: return
        if (hasPermission(Manifest.permission.CALL_PHONE) && isDefaultDialer()) {
            pendingCall = null
            placeCallNow(pending)
        }
    }

    private fun handleDialIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (!data.scheme.equals("tel", ignoreCase = true)) return
        val raw = data.schemeSpecificPart ?: return
        val cleaned = sanitizeDialInput(Uri.decode(raw))
        if (cleaned.isEmpty()) return
        input.setLength(0)
        input.append(cleaned)
        switchTab(0)
        updateDigits()
    }

    // ------------------------------------------------------------------ ROLE / PERMISSIONS

    private val requiredPermissions: Array<String> = buildList {
        add(Manifest.permission.READ_CONTACTS)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.WRITE_CALL_LOG)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.ANSWER_PHONE_CALLS)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    private fun hasPermission(p: String): Boolean = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun missingPermissions(): List<String> = requiredPermissions.filter { !hasPermission(it) }

    private fun requestMissingPermissions() {
        val missing = missingPermissions()
        if (missing.isEmpty()) return
        requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            val missing = missingPermissions()
            permissionSettingsNeeded = missing.isNotEmpty() &&
                missing.none { shouldShowRequestPermissionRationale(it) }
            if (missing.isEmpty()) {
                permissionSettingsNeeded = false
                app.contacts.load(force = true)
                reloadRecents()
            }
            if (!hasPermission(Manifest.permission.CALL_PHONE)) pendingCall = null
            refreshBanner()
            maybeRunPendingCall()
            // Still waiting: the call also needs the default dialer role.
            if (pendingCall != null) requestDefaultDialer()
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
        }
    }

    private fun isDefaultDialer(): Boolean {
        val rm = getSystemService(RoleManager::class.java) ?: return false
        return rm.isRoleHeld(RoleManager.ROLE_DIALER)
    }

    private fun requestDefaultDialer() {
        val rm = getSystemService(RoleManager::class.java)
        if (rm == null) {
            pendingCall = null
            return
        }
        try {
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQ_DIALER_ROLE)
        } catch (e: Exception) {
            pendingCall = null
            Toast.makeText(this, "Unable to open default dialer prompt", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_DIALER_ROLE) {
            refreshBanner()
            maybeRunPendingCall()
            // Declined: never place this call later on its own.
            pendingCall = null
        }
    }

    private fun refreshBanner() {
        val missing = missingPermissions()
        val default = isDefaultDialer()
        if (missing.isEmpty()) permissionSettingsNeeded = false
        bannerMode = when {
            missing.isNotEmpty() -> if (permissionSettingsNeeded) 3 else 1
            !default -> 2
            else -> 0
        }
        if (bannerMode == 0) {
            banner.visibility = View.GONE
            return
        }
        banner.visibility = View.VISIBLE
        when (bannerMode) {
            1 -> {
                bannerText.text = "Allow contacts, call log and phone access to unlock Pulse."
                bannerBtn.text = "Grant"
            }
            2 -> {
                bannerText.text = "Make Pulse your default dialer to place calls and record them."
                bannerBtn.text = "Set default"
            }
            else -> {
                bannerText.text = "Some permissions are blocked. Enable them for Pulse in app settings."
                bannerBtn.text = "Settings"
            }
        }
    }

    // ------------------------------------------------------------------ SETTINGS DIALOG

    private fun showSettings() {
        val dialog = Dialog(this, R.style.DialogTheme)
        settingsDialog = dialog
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(16))
            background = roundedDrawable(color(R.color.surface), dp(24).toFloat())
        }

        content.addView(TextView(this).apply {
            text = "Settings"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(color(R.color.text_primary))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        content.addView(TextView(this).apply {
            text = "Pulse Dialer ${BuildConfig.VERSION_NAME}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2); bottomMargin = dp(10) }
        })

        fun addRow(label: String, value: View) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(11), 0, dp(11))
            }
            row.addView(TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(color(R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(value)
            content.addView(row)
            content.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
                setBackgroundColor(color(R.color.divider))
            })
        }

        // Default dialer row
        val roleHeld = isDefaultDialer()
        val roleValue = TextView(this).apply {
            text = if (roleHeld) "Active" else "Set"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(R.color.accent))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(6), dp(2), dp(6))
            if (!roleHeld) setOnClickListener {
                dialog.dismiss()
                requestDefaultDialer()
            }
        }
        addRow("Default dialer", roleValue)

        // Auto-record switch
        val autoSwitch = Switch(this).apply {
            isChecked = app.prefs.autoRecord
            thumbTintList = android.content.res.ColorStateList.valueOf(color(if (isChecked) R.color.accent_ink else R.color.text_secondary))
            trackTintList = android.content.res.ColorStateList.valueOf(color(if (isChecked) R.color.accent else R.color.surface_high))
            setOnCheckedChangeListener { _, checked ->
                app.prefs.autoRecord = checked
                thumbTintList = android.content.res.ColorStateList.valueOf(color(if (checked) R.color.accent_ink else R.color.text_secondary))
                trackTintList = android.content.res.ColorStateList.valueOf(color(if (checked) R.color.accent else R.color.surface_high))
            }
        }
        addRow("Auto-record calls", autoSwitch)

        // AI voice row, only when there is another voice to choose
        VoiceChanger.installed(this)?.optString("name")?.let { name ->
            addRow("AI voice", TextView(this).apply {
                text = if (app.prefs.changedAiVoice) name else GeminiLive.VOICE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(color(R.color.accent))
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(10), dp(6), dp(2), dp(6))
                setOnClickListener {
                    dialog.dismiss()
                    chooseAiVoice(name)
                }
            })
        }

        // Permissions row
        val missing = missingPermissions()
        val permValue = TextView(this).apply {
            text = if (missing.isEmpty()) "Granted" else "Grant"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(if (missing.isEmpty()) R.color.text_secondary else R.color.accent))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(6), dp(2), dp(6))
            if (missing.isNotEmpty()) setOnClickListener {
                dialog.dismiss()
                requestMissingPermissions()
            }
        }
        addRow("Permissions", permValue)

        // Recorder row (in-process privileged capture)
        val recReady = RecordingManager.isPrivilegedRecordingAvailable(this)
        val recValue = TextView(this).apply {
            text = if (recReady) "Ready" else "Unavailable"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(if (recReady) R.color.accent else R.color.amber))
        }
        addRow("Recorder", recValue)

        // Storage row
        val sizes = RecordingManager.recordingSizes(this)
        addRow("Recordings", TextView(this).apply {
            text = if (sizes.isEmpty()) "None" else "${sizes.size} · ${formatSize(sizes.sum())}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(color(R.color.text_secondary))
        })

        content.addView(TextView(this).apply {
            text = "Recordings stay on this phone. When you use the AI on a call, that call's audio is sent to Google."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_tertiary))
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        })

        content.addView(TextView(this).apply {
            text = "Done"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(color(R.color.accent_ink))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            background = roundedRipple(dp(14).toFloat()).also {
                // Apply accent fill behind the ripple.
                it.setDrawable(0, roundedDrawable(color(R.color.accent), dp(14).toFloat()))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46),
            ).apply { topMargin = dp(18) }
            setOnClickListener { dialog.dismiss() }
        })

        dialog.setContentView(content)
        dialog.setOnShowListener {
            dialog.window?.setLayout(
                resources.displayMetrics.widthPixels - dp(32),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        }
        dialog.show()
    }

    private fun chooseAiVoice(name: String) {
        settingsDialog = AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("AI voice on calls")
            .setSingleChoiceItems(arrayOf(name, GeminiLive.VOICE), if (app.prefs.changedAiVoice) 0 else 1) { _, i ->
                app.prefs.changedAiVoice = i == 0
            }
            .setPositiveButton("Done", null)
            .setNeutralButton("Hear $name", null)
            .show()
            .apply {
                getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { b ->
                    b.isEnabled = false
                    VoicePreview.play(this@MainActivity) { problem ->
                        runOnUiThread {
                            b.isEnabled = true
                            if (problem != null) Toast.makeText(applicationContext, problem, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
    }

    private fun hideKeyboard() {
        try {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(mainRoot.windowToken, 0)
            contactSearch.clearFocus()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val MAX_DIGITS = 64
        private const val REQ_PERMISSIONS = 101
        private const val REQ_DIALER_ROLE = 102
    }
}
