package com.mau.remote

import android.util.Log
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONArray
import org.json.JSONObject

/**
 * The watch's way in. The watch never pairs with or talks to the TV or tablet: it messages this phone over the Wear
 * Data Layer (Google's watch link, already private to the paired watch), and the phone presses keys with its own
 * pairings. Messages:
 *   /jr/list  → answered with /jr/devices: [{id, name, kind}], this phone first as [Control.SELF]
 *   /jr/cmd   {target, type: key|text, key | text}; a failure is answered with /jr/error "message"
 */
class WatchRelay : WearableListenerService() {
    override fun onMessageReceived(m: MessageEvent) { // already on a background thread
        Log.i("JointRemote", "from the watch: ${m.path}")
        val reply = when (m.path) {
            LIST -> DEVICES to JSONArray().apply {
                put(JSONObject().put("id", Control.SELF).put("name", Me.name(this@WatchRelay)).put("kind", "phone"))
                Me.peers(this@WatchRelay).forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind)) }
            }.toString()
            CMD -> runCatching { Control.run(this, JSONObject(String(m.data))) }.exceptionOrNull()?.let { ERROR to (it.message ?: "failed") }
            else -> null
        } ?: return
        Wearable.getMessageClient(this).sendMessage(m.sourceNodeId, reply.first, reply.second.toByteArray())
        if (m.path == LIST) Wearable.getMessageClient(this).sendMessage(m.sourceNodeId, ACCENT, accent(this)) // older watches ignore it
    }

    companion object {
        const val LIST = "/jr/list"
        const val DEVICES = "/jr/devices"
        const val CMD = "/jr/cmd"
        const val ERROR = "/jr/error"
        const val ACCENT = "/jr/accent"

        private fun accent(c: android.content.Context) = String.format("#%06X", Accent.color(c) and 0xFFFFFF).toByteArray()

        /** Tells every connected watch the new accent (it repaints when it next shows its remote). */
        fun sendAccent(c: android.content.Context) {
            Wearable.getNodeClient(c).connectedNodes.addOnSuccessListener { nodes -> nodes.forEach { Wearable.getMessageClient(c).sendMessage(it.id, ACCENT, accent(c)) } }
        }
    }
}
