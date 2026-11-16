package com.mau.remote.wear

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable

/** The Wear Data Layer through current Play services (Wear OS). wear-legacy has the 2016 API version of this. */
object Link {
    fun send(c: Context, path: String, data: ByteArray, onNoPhone: () -> Unit) {
        Wearable.getNodeClient(c).connectedNodes
            .addOnSuccessListener { nodes ->
                Log.i("JointRemote", "$path to ${nodes.map { it.displayName }}")
                if (nodes.isEmpty()) onNoPhone()
                nodes.forEach { n ->
                    Wearable.getMessageClient(c).sendMessage(n.id, path, data).addOnFailureListener { Log.w("JointRemote", "$path to ${n.displayName} failed", it) }
                }
            }
            .addOnFailureListener { Log.w("JointRemote", "no nodes", it); onNoPhone() }
    }

    /** Messages from the phone, on the main thread; returns the handle for [unlisten]. */
    fun listen(c: Context, on: (String, ByteArray) -> Unit): Any =
        MessageClient.OnMessageReceivedListener { m -> on(m.path, m.data) }.also { Wearable.getMessageClient(c).addListener(it) }

    fun unlisten(c: Context, handle: Any) { Wearable.getMessageClient(c).removeListener(handle as MessageClient.OnMessageReceivedListener) }
}
