package com.anas.incomingtest

import android.net.Uri
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log

/** Keeps track of simulated connections so answering one holds the others. */
object TestConnections {
    private val list = java.util.Collections.synchronizedList(ArrayList<TestConnection>())

    fun add(c: TestConnection) {
        list.add(c)
    }

    fun remove(c: TestConnection) {
        list.remove(c)
    }

    fun holdOthers(active: TestConnection) {
        val snapshot = synchronized(list) { list.toList() }
        for (c in snapshot) {
            if (c !== active) c.holdFromOther()
        }
    }

    /** Simulates the remote caller hanging up (aborts all ringing connections). */
    fun abortAll() {
        val snapshot = synchronized(list) { list.toList() }
        for (c in snapshot) {
            c.abortFromRemote()
        }
    }
}

class TestConnectionService : ConnectionService() {
    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?,
    ): Connection {
        Log.i("IncomingTest", "onCreateIncomingConnection addr=${request?.address} extras=${request?.extras}")
        val conn = TestConnection()
        val addr = request?.address ?: Uri.fromParts("tel", "198", null)
        conn.setAddress(addr, TelecomManager.PRESENTATION_ALLOWED)
        val callerName = request?.extras?.getString("test_caller_name")?.takeIf { it.isNotBlank() } ?: "Test Caller"
        conn.setCallerDisplayName(callerName, TelecomManager.PRESENTATION_ALLOWED)
        conn.setAudioModeIsVoip(false)
        conn.setConnectionCapabilities(
            Connection.CAPABILITY_SUPPORT_HOLD or Connection.CAPABILITY_HOLD or Connection.CAPABILITY_MUTE
        )
        conn.setRinging()
        TestConnections.add(conn)
        return conn
    }

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?,
    ): Connection {
        return TestConnection().apply {
            setDisconnected(DisconnectCause(DisconnectCause.UNKNOWN))
            destroy()
        }
    }
}

class TestConnection : Connection() {
    @Volatile
    private var activeLike = false

    fun holdFromOther() {
        if (activeLike) {
            activeLike = false
            try {
                setOnHold()
            } catch (_: Exception) {
            }
        }
    }

    override fun onAnswer() {
        Log.i("IncomingTest", "onAnswer")
        TestConnections.holdOthers(this)
        activeLike = true
        setActive()
    }

    fun abortFromRemote() {
        Log.i("IncomingTest", "remote abort")
        activeLike = false
        TestConnections.remove(this)
        try {
            setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
            destroy()
        } catch (_: Exception) {
        }
    }

    override fun onReject() {
        Log.i("IncomingTest", "onReject")
        activeLike = false
        TestConnections.remove(this)
        setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
        destroy()
    }

    override fun onDisconnect() {
        Log.i("IncomingTest", "onDisconnect")
        activeLike = false
        TestConnections.remove(this)
        setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        destroy()
    }

    override fun onAbort() {
        Log.i("IncomingTest", "onAbort")
        activeLike = false
        TestConnections.remove(this)
        setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
        destroy()
    }

    override fun onHold() {
        Log.i("IncomingTest", "onHold")
        activeLike = false
        setOnHold()
    }

    override fun onUnhold() {
        Log.i("IncomingTest", "onUnhold")
        TestConnections.holdOthers(this)
        activeLike = true
        setActive()
    }

    override fun onPlayDtmfTone(c: Char) {}
    override fun onStopDtmfTone() {}
    override fun onSeparate() {}
}
