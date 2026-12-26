package com.anas.pulsedialer.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.telecom.Call
import android.telecom.TelecomManager
import android.util.Log
import com.anas.pulsedialer.MainActivity
import com.anas.pulsedialer.PulseApp
import com.anas.pulsedialer.R
import com.anas.pulsedialer.rec.RecordingManager
import com.anas.pulsedialer.ui.AvatarLoader

/**
 * Owns call-related notifications:
 *  - Incoming / call-waiting heads-up notification (CallStyle) with Answer + Decline.
 *  - Ongoing-call notification shown when the user leaves the in-call screen.
 *  - Missed-call notification when a ringing call ends unanswered.
 *
 * When Pulse's own UI is not in the foreground, incoming calls are presented as a
 * high-importance CallStyle notification carrying a full-screen intent: the system
 * shows a heads-up banner while the phone is unlocked, and opens InCallActivity
 * directly when the screen is off / keyguard is showing.
 */
object NotificationController {
    private const val TAG = "PulseNotify"
    private const val CH_INCOMING = "pulse_incoming_calls"
    private const val CH_ONGOING = "pulse_ongoing_calls"
    private const val CH_MISSED = "pulse_missed_calls"

    private const val ID_INCOMING = 1001
    const val ID_ONGOING = 1002
    private const val ID_MISSED = 1003
    private const val EXTRA_MISSED_COUNT = "com.anas.pulsedialer.extra.MISSED_COUNT"

    private const val REQ_ANSWER = 11
    private const val REQ_DECLINE = 12
    private const val REQ_OPEN_CALL = 13
    private const val REQ_HANGUP = 14
    private const val REQ_MISSED_OPEN = 15
    private const val REQ_MISSED_CALLBACK = 16
    private const val REQ_MUTE = 17
    private const val REQ_SPEAKER = 18

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var nm: NotificationManager? = null

    @Volatile
    private var mainVisible = false

    @Volatile
    private var inCallVisible = false

    @Volatile
    private var launchingUiUntil = 0L

    @Volatile
    private var ongoingServiceRunning = false

    /** A startForegroundService() call was issued and startForeground() has not run yet. */
    @Volatile
    private var pendingStart = false

    /** Whether the ongoing-call FGS/notification should currently exist. */
    @Volatile
    private var wantOngoing = false

    private val main = Handler(Looper.getMainLooper())

    /** Outgoing call whose in-call screen was already opened once. */
    private var launchedFor = 0

    private var refreshing = false
    private var incomingShownFor: String? = null
    private var ongoingShownFor: String? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        nm = context.getSystemService(NotificationManager::class.java)
        createChannels()
        // Contacts may finish loading while a call is already ringing.
        PulseApp.get(context).contacts.addListener { refresh() }
    }

    private fun createChannels() {
        val manager = nm ?: return
        val incoming = NotificationChannel(
            CH_INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming call and call waiting alerts"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }
        val ongoing = NotificationChannel(
            CH_ONGOING, "Ongoing calls", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Ongoing call status while you are in another app"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val missed = NotificationChannel(
            CH_MISSED, "Missed calls", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Missed call notifications"
            setShowBadge(true)
        }
        manager.createNotificationChannels(listOf(incoming, ongoing, missed))
    }

    fun setMainVisible(visible: Boolean) {
        if (mainVisible == visible) return
        mainVisible = visible
        refresh()
    }

    fun setInCallVisible(visible: Boolean) {
        if (inCallVisible == visible) return
        inCallVisible = visible
        if (visible) launchingUiUntil = 0L
        refresh()
    }

    fun onCallStateChanged() = refresh()

    private fun pendingFlags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun inCallIntent(ctx: Context): Intent =
        Intent(ctx, InCallActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        )

    private fun launchInCall(ctx: Context): Boolean {
        return try {
            ctx.startActivity(inCallIntent(ctx))
            launchingUiUntil = SystemClock.elapsedRealtime() + 1500L
            // A blocked launch fails silently; fall back to a notification then.
            main.postDelayed({ refresh() }, 1600L)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Unable to launch InCallActivity", e)
            false
        }
    }

    private fun cancelIncoming() {
        try {
            nm?.cancel(ID_INCOMING)
        } catch (_: Exception) {
        }
        incomingShownFor = null
    }

    private fun cancelOngoing() {
        wantOngoing = false
        ongoingShownFor = null
        val ctx = appContext
        if (ongoingServiceRunning) {
            ctx?.let {
                try {
                    it.stopService(Intent(it, CallNotificationService::class.java))
                } catch (_: Exception) {
                }
            }
            try {
                nm?.cancel(ID_ONGOING)
            } catch (_: Exception) {
            }
            ongoingServiceRunning = false
            pendingStart = false
        } else if (!pendingStart) {
            // Clear a plain fallback notification if one was posted.
            try {
                nm?.cancel(ID_ONGOING)
            } catch (_: Exception) {
            }
        }
        // If pendingStart is true, never stopService() here: the service is about to
        // call startForeground() and will immediately stop itself if wantOngoing is false.
    }

    fun onOngoingServiceStarted() {
        pendingStart = false
        ongoingServiceRunning = true
    }

    /** Called by CallNotificationService after startForeground(). */
    fun shouldKeepOngoingService(): Boolean =
        wantOngoing && !inCallVisible && CallManager.ongoingCall() != null

    fun onOngoingServiceDestroyed() {
        ongoingServiceRunning = false
        pendingStart = false
        ongoingShownFor = null
        // Clear a fallback/plain notification if the FGS stopped itself.
        if (!wantOngoing || inCallVisible) {
            try {
                nm?.cancel(ID_ONGOING)
            } catch (_: Exception) {
            }
        }
    }

    private fun startOngoingService(ctx: Context): Boolean {
        return try {
            ctx.startForegroundService(Intent(ctx, CallNotificationService::class.java))
            true
        } catch (e: Exception) {
            Log.e(TAG, "FGS start failed", e)
            false
        }
    }

    private fun fallbackNotify(ctx: Context) {
        try {
            nm?.notify(ID_ONGOING, buildOngoingNotification(ctx, useCallStyle = false) ?: return)
        } catch (t: Throwable) {
            Log.e(TAG, "ongoing notify failed", t)
        }
    }

    /**
     * Called from CallActionActivity when the user answers via the heads-up
     * notification action: start the ongoing-call foreground service right away
     * (while the trampoline activity is in the foreground) so the notification
     * with timer + Mute/Speaker/Hang up appears without launching the call UI.
     */
    fun onAnswerFromNotification(ctx: Context) {
        cancelIncoming()
        if (CallManager.liveCalls().isEmpty()) {
            return
        }
        wantOngoing = true
        if (!ongoingServiceRunning && !pendingStart) {
            pendingStart = true
            if (!startOngoingService(ctx)) {
                pendingStart = false
                fallbackNotify(ctx)
            }
        }
    }

    @Synchronized
    fun refresh() {
        val ctx = appContext ?: return
        if (nm == null) return
        if (refreshing) return
        refreshing = true
        try {
            val now = SystemClock.elapsedRealtime()
            val ringing = CallManager.ringingCall()
            val live = CallManager.liveCalls()

            if (ringing != null) {
                if (inCallVisible) {
                    // The in-call activity shows the incoming / call-waiting UI itself.
                    cancelIncoming()
                    cancelOngoing()
                    return
                }
                if (mainVisible) {
                    // User is inside Pulse: show the full incoming UI directly.
                    if (now >= launchingUiUntil && launchInCall(ctx)) {
                        cancelIncoming()
                        cancelOngoing()
                    } else {
                        showIncoming(ctx, ringing)
                    }
                    return
                }
                // Background: heads-up notification (full screen when locked / screen off).
                if (now < launchingUiUntil) {
                    cancelIncoming()
                } else {
                    showIncoming(ctx, ringing)
                }
                // Call waiting: keep an ongoing notification for the call that is already up.
                val other = live.firstOrNull {
                    it !== ringing && (it.state == Call.STATE_ACTIVE || it.state == Call.STATE_HOLDING ||
                        it.state == Call.STATE_DIALING || it.state == Call.STATE_CONNECTING ||
                        it.state == Call.STATE_SELECT_PHONE_ACCOUNT)
                }
                if (other != null) showOngoing(ctx, other) else cancelOngoing()
                return
            }

            cancelIncoming()
            if (live.isEmpty()) {
                cancelOngoing()
                return
            }
            val primary = CallManager.ongoingCall() ?: CallManager.primaryCall()
            if (primary == null) {
                cancelOngoing()
                return
            }
            if (inCallVisible) {
                cancelOngoing()
                return
            }
            if (now < launchingUiUntil) {
                cancelOngoing()
                return
            }
            val state = primary.state
            val outgoing = state == Call.STATE_CONNECTING || state == Call.STATE_DIALING ||
                state == Call.STATE_SELECT_PHONE_ACCOUNT
            val callKey = System.identityHashCode(primary)
            if (outgoing && launchedFor != callKey && launchInCall(ctx)) {
                // Outgoing call placed from the dialer or any other app: bring up the call
                // screen once. If the user leaves it, the ongoing notification takes over.
                launchedFor = callKey
                cancelOngoing()
            } else {
                // Active/holding calls, answered-from-notification calls, or a call the
                // user left while it was dialing: show the ongoing notification.
                showOngoing(ctx, primary)
            }
        } catch (e: Exception) {
            Log.e(TAG, "refresh failed", e)
        } finally {
            refreshing = false
        }
    }

    // ------------------------------------------------------------------ info

    private fun numberFor(call: Call): String {
        return try {
            call.details?.handle?.schemeSpecificPart?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun displayInfo(call: Call): Pair<String, String> {
        val ctx = appContext
        val number = numberFor(call)
        val contact = ctx?.let { PulseApp.get(it).contacts.lookup(number) }
        val cname = try {
            call.details?.callerDisplayName?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
        val name = contact?.name?.takeIf { it.isNotBlank() } ?: cname ?: number.ifBlank { "Unknown" }
        return name to number
    }

    private fun labelFor(name: String, number: String): String {
        return if (number.isBlank() || name == number) name else "$name · $number"
    }

    private fun personFor(ctx: Context, call: Call, name: String, label: String): Person {
        val builder = Person.Builder().setName(label).setImportant(true)
        try {
            val number = numberFor(call)
            val contact = PulseApp.get(ctx).contacts.lookup(number)
            val contactId = contact?.contactId ?: -1L
            if (contactId > 0) {
                val bmp = AvatarLoader.get(contactId)
                if (bmp != null) builder.setIcon(Icon.createWithBitmap(bmp))
            }
        } catch (_: Exception) {
        }
        return builder.build()
    }

    // ------------------------------------------------------------------ incoming

    private fun showIncoming(ctx: Context, call: Call) {
        val manager = nm ?: return
        val (name, number) = displayInfo(call)
        val key = "in:${System.identityHashCode(call)}:$name:$number"
        if (incomingShownFor == key) return

        val label = labelFor(name, number)
        val person = personFor(ctx, call, name, label)

        val fullPi = PendingIntent.getActivity(ctx, REQ_OPEN_CALL, inCallIntent(ctx), pendingFlags())
        val answerIntent = Intent(ctx, CallActionActivity::class.java)
            .setAction(CallActionActivity.ACTION_ANSWER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val answerPi = PendingIntent.getActivity(ctx, REQ_ANSWER, answerIntent, pendingFlags())
        val declineIntent = Intent(ctx, CallActionReceiver::class.java)
            .setAction(CallActionReceiver.ACTION_DECLINE)
        val declinePi = PendingIntent.getBroadcast(ctx, REQ_DECLINE, declineIntent, pendingFlags())

        val builder: Notification.Builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Notification.Builder(ctx, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_call)
                .setColor(ctx.getColor(R.color.accent))
                .setStyle(Notification.CallStyle.forIncomingCall(person, declinePi, answerPi))
                .setContentIntent(fullPi)
                .setFullScreenIntent(fullPi, true)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
        } else {
            Notification.Builder(ctx, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_call)
                .setColor(ctx.getColor(R.color.accent))
                .setContentTitle(label)
                .setContentText("Incoming call")
                .setContentIntent(fullPi)
                .setFullScreenIntent(fullPi, true)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(ctx, R.drawable.ic_call_end), "Decline", declinePi
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(ctx, R.drawable.ic_call), "Answer", answerPi
                    ).build()
                )
        }

        try {
            manager.notify(ID_INCOMING, builder.build())
            incomingShownFor = key
            if (Build.VERSION.SDK_INT >= 34 && !manager.canUseFullScreenIntent()) {
                Log.w(TAG, "Full-screen intent permission not granted; locked-screen launch unavailable")
            }
        } catch (e: Exception) {
            Log.e(TAG, "incoming notify failed", e)
        }
    }

    // ------------------------------------------------------------------ ongoing

    private fun ongoingKey(call: Call): String =
        "on:${System.identityHashCode(call)}:${call.state}:${CallManager.isMuted()}:${CallManager.speakerOn}:" +
            "${isRecording(call)}:${displayInfo(call)}"

    private fun isRecording(call: Call): Boolean =
        RecordingManager.state == RecordingManager.State.RECORDING &&
            RecordingManager.recordingCallKey == System.identityHashCode(call)

    private fun showOngoing(ctx: Context, call: Call) {
        val key = ongoingKey(call)
        if (ongoingShownFor == key) return
        if (inCallVisible) return
        wantOngoing = true
        if (ongoingServiceRunning) {
            try {
                val n = buildOngoingNotification(ctx) ?: return
                nm?.notify(ID_ONGOING, n)
                ongoingShownFor = key
            } catch (e: Exception) {
                Log.e(TAG, "ongoing update failed", e)
            }
            return
        }
        if (pendingStart) {
            // startForegroundService() is already in flight; the service will read the
            // latest call state when onStartCommand() runs.
            ongoingShownFor = key
            return
        }
        // Ongoing CallStyle notifications must be attached to a foreground service
        // (Android 14+). If the platform refuses the FGS start, fall back to a plain
        // ongoing notification with the same controls.
        pendingStart = true
        if (startOngoingService(ctx)) {
            ongoingShownFor = key
        } else {
            pendingStart = false
            try {
                val n = buildOngoingNotification(ctx, useCallStyle = false) ?: return
                nm?.notify(ID_ONGOING, n)
                ongoingShownFor = key
            } catch (t: Throwable) {
                Log.e(TAG, "ongoing notify failed", t)
            }
        }
    }

    /** Plain notification used only so a just-started FGS can call startForeground() safely. */
    fun buildStoppedForegroundNotification(ctx: Context): Notification {
        val b = Notification.Builder(ctx, CH_ONGOING)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle("Pulse Dialer")
            .setContentText("Call in progress")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_CALL)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }

    /**
     * Builds the ongoing-call notification for the current primary call.
     * Called from CallNotificationService.startForeground(...).
     */
    fun buildOngoingNotification(
        ctx: Context,
        useCallStyle: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    ): Notification? {
        val call = CallManager.ongoingCall() ?: return null
        val (name, number) = displayInfo(call)
        val label = labelFor(name, number)
        val state = call.state
        val person = personFor(ctx, call, name, label)
        val openPi = PendingIntent.getActivity(ctx, REQ_OPEN_CALL, inCallIntent(ctx), pendingFlags())
        val hangupIntent = Intent(ctx, CallActionReceiver::class.java)
            .setAction(CallActionReceiver.ACTION_HANGUP)
        val hangupPi = PendingIntent.getBroadcast(ctx, REQ_HANGUP, hangupIntent, pendingFlags())
        val mutePi = PendingIntent.getBroadcast(
            ctx, REQ_MUTE,
            Intent(ctx, CallActionReceiver::class.java).setAction(CallActionReceiver.ACTION_TOGGLE_MUTE),
            pendingFlags()
        )
        val speakerPi = PendingIntent.getBroadcast(
            ctx, REQ_SPEAKER,
            Intent(ctx, CallActionReceiver::class.java).setAction(CallActionReceiver.ACTION_TOGGLE_SPEAKER),
            pendingFlags()
        )
        val muted = CallManager.isMuted()
        val speaker = CallManager.speakerOn
        val muteAction = Notification.Action.Builder(
            Icon.createWithResource(ctx, R.drawable.ic_mic_off),
            if (muted) "Unmute" else "Mute",
            mutePi
        ).build()
        val speakerAction = Notification.Action.Builder(
            Icon.createWithResource(ctx, R.drawable.ic_speaker),
            if (speaker) "Speaker on" else "Speaker",
            speakerPi
        ).build()
        val hangupAction = Notification.Action.Builder(
            Icon.createWithResource(ctx, R.drawable.ic_call_end),
            "Hang up",
            hangupPi
        ).build()
        val contentText = when (state) {
            Call.STATE_HOLDING -> "On hold · tap to open"
            Call.STATE_SELECT_PHONE_ACCOUNT -> "Tap to choose a SIM"
            Call.STATE_CONNECTING, Call.STATE_DIALING -> "Calling… · tap to open"
            else -> if (isRecording(call)) "Recording · tap to open" else "Ongoing call · tap to open"
        }
        val since = CallManager.activeSinceFor(call)
        val whenWall = if (since > 0L) {
            System.currentTimeMillis() - (SystemClock.elapsedRealtime() - since)
        } else {
            0L
        }

        val builder: Notification.Builder = if (useCallStyle) {
            Notification.Builder(ctx, CH_ONGOING)
                .setSmallIcon(R.drawable.ic_call)
                .setColor(ctx.getColor(R.color.accent))
                .setStyle(Notification.CallStyle.forOngoingCall(person, hangupPi))
                .setContentText(contentText)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                // CallStyle allows up to two custom actions in addition to the
                // built-in Hang up action: Mute and Speaker.
                .addAction(muteAction)
                .addAction(speakerAction)
                .apply {
                    if (since > 0L) {
                        setUsesChronometer(true)
                        setWhen(whenWall)
                    }
                    if (Build.VERSION.SDK_INT >= 31) {
                        setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    }
                }
        } else {
            Notification.Builder(ctx, CH_ONGOING)
                .setSmallIcon(R.drawable.ic_call)
                .setColor(ctx.getColor(R.color.accent))
                .setContentTitle(label)
                .setContentText(contentText)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .apply {
                    if (since > 0L) {
                        setUsesChronometer(true)
                        setWhen(whenWall)
                    }
                    if (Build.VERSION.SDK_INT >= 31) {
                        setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    }
                }
                .addAction(muteAction)
                .addAction(speakerAction)
                .addAction(hangupAction)
        }
        return builder.build()
    }

    // ------------------------------------------------------------------ missed

    fun cancelMissed() {
        cancelMissedNotifications()
        try {
            // Marks missed calls as seen in the call log, so they are not announced again.
            appContext?.getSystemService(TelecomManager::class.java)?.cancelMissedCallsNotification()
        } catch (_: Exception) {
        }
    }

    private fun missedNotifications() = try {
        nm?.activeNotifications?.filter { it.id == ID_MISSED }.orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    private fun cancelMissedNotifications() {
        missedNotifications().forEach { nm?.cancel(it.tag, it.id) }
    }

    /** Missed calls reported by Telecom; see [MissedCallReceiver]. */
    fun onSystemMissedCalls(count: Int, number: String?) {
        if (count <= 0) {
            cancelMissedNotifications()
        } else if (!mainVisible && missedNotifications().isEmpty()) {
            val n = number.orEmpty()
            val name = appContext?.let { PulseApp.get(it).contacts.lookupName(n) } ?: n.ifBlank { "Unknown" }
            postMissed(name, n, if (count > 1) "$count missed calls" else "Missed call")
        }
    }

    fun onMissedCall(call: Call) {
        val (name, number) = displayInfo(call)
        postMissed(name, number, null)
    }

    /** One notification per caller; repeated calls from the same number are counted. */
    private fun postMissed(name: String, number: String, fixedTitle: String?) {
        val ctx = appContext ?: return
        val manager = nm ?: return
        val label = labelFor(name, number)
        val tag = "missed:$number"
        val count = 1 + (missedNotifications().firstOrNull { it.tag == tag }
            ?.notification?.extras?.getInt(EXTRA_MISSED_COUNT) ?: 0)
        val title = fixedTitle ?: if (count > 1) "$count missed calls" else "Missed call"

        val openPi = PendingIntent.getActivity(
            ctx, REQ_MISSED_OPEN,
            Intent(ctx, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            pendingFlags()
        )

        val builder = Notification.Builder(ctx, CH_MISSED)
            .setSmallIcon(R.drawable.ic_call_missed)
            .setColor(ctx.getColor(R.color.red))
            .setContentTitle(title)
            .setContentText(label)
            .addExtras(Bundle().apply { putInt(EXTRA_MISSED_COUNT, count) })
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MISSED_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)

        val dialNumber = number.filter { it.isDigit() || it == '+' }
        if (dialNumber.isNotEmpty()) {
            val callbackIntent = Intent(ctx, MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL)
                .setData(Uri.fromParts("tel", dialNumber, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val callbackPi = PendingIntent.getActivity(ctx, REQ_MISSED_CALLBACK, callbackIntent, pendingFlags())
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_call), "Call back", callbackPi
                ).build()
            )
        }

        try {
            manager.notify(tag, ID_MISSED, builder.build())
        } catch (e: Exception) {
            Log.e(TAG, "missed notify failed", e)
        }
        // The ringing notification must not linger once the call is gone.
        try {
            manager.cancel(ID_INCOMING)
        } catch (_: Exception) {
        }
        incomingShownFor = null
    }
}
