package com.anas.pulsedialer

import android.app.Application
import android.content.Context
import com.anas.pulsedialer.agent.CallAgent
import com.anas.pulsedialer.call.CallRecorder
import com.anas.pulsedialer.call.NotificationController
import com.anas.pulsedialer.call.ProximityLock
import com.anas.pulsedialer.rec.RecordingManager
import com.anas.pulsedialer.ui.AvatarLoader

class PulseApp : Application() {
    lateinit var contacts: ContactStore
    lateinit var callLog: CallLogStore
    lateinit var prefs: Prefs

    override fun onCreate() {
        super.onCreate()
        contacts = ContactStore(this)
        callLog = CallLogStore(this)
        prefs = Prefs(this)
        AvatarLoader.init(this)
        RecordingManager.init(this)
        NotificationController.init(this)
        ProximityLock.init(this)
        CallRecorder.init(this)
        CallAgent.init(this)
        // An incoming call can start the process without MainActivity; names are needed then too.
        contacts.load()
    }

    companion object {
        fun get(ctx: Context): PulseApp = ctx.applicationContext as PulseApp
    }
}
