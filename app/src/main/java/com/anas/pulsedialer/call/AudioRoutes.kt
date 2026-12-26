package com.anas.pulsedialer.call

import android.annotation.TargetApi
import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.util.Log

/** The places call audio can play: earpiece, speaker, wired headset and each Bluetooth device. */
object AudioRoutes {
    enum class Kind { EARPIECE, SPEAKER, WIRED, BLUETOOTH }

    class Option(val kind: Kind, val label: String, val selected: Boolean, val select: () -> Unit)

    // Android 14+ only. Endpoints carry the Bluetooth device name without needing a permission.
    private var endpoints: List<CallEndpoint> = emptyList()
    private var current: CallEndpoint? = null

    fun reset() {
        endpoints = emptyList()
        current = null
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun onEndpoints(available: List<CallEndpoint>) {
        endpoints = available
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun onCurrentEndpoint(endpoint: CallEndpoint) {
        current = endpoint
    }

    fun options(service: PulseInCallService?): List<Option> {
        if (service == null) return emptyList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && endpoints.isNotEmpty()) {
            return endpointOptions(service)
        }
        return legacyOptions(service)
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun endpointOptions(service: PulseInCallService): List<Option> = endpoints.mapNotNull { e ->
        val kind = when (e.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> Kind.EARPIECE
            CallEndpoint.TYPE_SPEAKER -> Kind.SPEAKER
            CallEndpoint.TYPE_WIRED_HEADSET -> Kind.WIRED
            CallEndpoint.TYPE_BLUETOOTH -> Kind.BLUETOOTH
            else -> return@mapNotNull null
        }
        val label = if (kind == Kind.BLUETOOTH) {
            e.endpointName.toString().ifBlank { "Bluetooth" }
        } else {
            nameOf(kind)
        }
        Option(kind, label, e.identifier == current?.identifier) {
            service.requestCallEndpointChange(e, service.mainExecutor,
                object : OutcomeReceiver<Void, CallEndpointException> {
                    override fun onResult(result: Void?) = Unit
                    override fun onError(error: CallEndpointException) {
                        Log.w("PulseAudio", "audio switch failed", error)
                        CallManager.onAudioSwitchFailed()
                    }
                })
        }
    }.sortedBy { it.kind }

    @Suppress("DEPRECATION")
    private fun legacyOptions(service: PulseInCallService): List<Option> {
        val state = CallManager.audioState ?: return emptyList()
        val out = ArrayList<Option>()
        fun add(kind: Kind, route: Int) {
            if (state.supportedRouteMask and route != 0) {
                out += Option(kind, nameOf(kind), state.route == route) { service.setAudioRoute(route) }
            }
        }
        add(Kind.EARPIECE, CallAudioState.ROUTE_EARPIECE)
        add(Kind.SPEAKER, CallAudioState.ROUTE_SPEAKER)
        add(Kind.WIRED, CallAudioState.ROUTE_WIRED_HEADSET)
        val devices = state.supportedBluetoothDevices
        if (devices.isEmpty()) {
            add(Kind.BLUETOOTH, CallAudioState.ROUTE_BLUETOOTH)
        } else {
            val onBluetooth = state.route == CallAudioState.ROUTE_BLUETOOTH
            devices.forEach { d ->
                val name = try {
                    d.name
                } catch (_: SecurityException) {
                    null
                }
                val selected = onBluetooth && (d == state.activeBluetoothDevice || devices.size == 1)
                out += Option(Kind.BLUETOOTH, name?.ifBlank { null } ?: "Bluetooth", selected) {
                    service.requestBluetoothAudio(d)
                }
            }
        }
        return out
    }

    private fun nameOf(kind: Kind) = when (kind) {
        Kind.EARPIECE -> "Earpiece"
        Kind.SPEAKER -> "Speaker"
        Kind.WIRED -> "Wired headset"
        Kind.BLUETOOTH -> "Bluetooth"
    }
}
