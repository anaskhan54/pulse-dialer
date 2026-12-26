package com.anas.incomingtest

import android.app.Activity
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log
import android.widget.Toast

class TriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val number = intent?.getStringExtra("number")?.takeIf { it.isNotBlank() } ?: "198"
        val name = intent?.getStringExtra("name")
        val ok = try {
            val tm = getSystemService(TelecomManager::class.java)
            val handle = PhoneAccountHandle(
                ComponentName(this, TestConnectionService::class.java),
                "pulse_incoming_test",
            )
            val account = PhoneAccount.builder(handle, "Incoming test call")
                .addSupportedUriScheme("tel")
                .setShortDescription("Pulse dialer incoming test")
                .build()
            tm.registerPhoneAccount(account)
            val callExtras = Bundle().apply {
                if (!name.isNullOrBlank()) putString("test_caller_name", name)
            }
            val extras = Bundle().apply {
                putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, Uri.fromParts("tel", number, null))
                putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, callExtras)
            }
            tm.addNewIncomingCall(handle, extras)
            val abortAfter = intent?.getLongExtra("abort_after_ms", 0L) ?: 0L
            if (abortAfter > 0L) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    TestConnections.abortAll()
                }, abortAfter)
            }
            true
        } catch (e: Exception) {
            Log.e("IncomingTest", "trigger failed", e)
            false
        }
        Toast.makeText(
            this,
            if (ok) "Incoming test call from $number" else "Failed: see logcat",
            Toast.LENGTH_SHORT,
        ).show()
        finish()
    }
}
