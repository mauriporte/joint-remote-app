package com.mau.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Upkeep over adb only: the receiver requires android.permission.DUMP, which the adb shell holds and apps don't.
 *   adb shell am broadcast -a com.mau.remote.FORGET -n com.mau.remote/.Admin --es name "<device name>"   (or --es id <id>)
 * Forgets a paired device for good, the same as Forget in the app (a retired phone, say). Logs what it did.
 */
class Admin : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != "com.mau.remote.FORGET") return
        val id = i.getStringExtra("id"); val name = i.getStringExtra("name")
        val gone = Me.peers(c).filter { (id != null && it.id == id) || (name != null && it.name == name) }
        gone.forEach { Me.forget(c, it.id); Control.forget(it.id) }
        if (gone.isNotEmpty()) RemoteWidget.redrawAll(c)
        Log.i("JointRemote", "admin: forgot ${gone.joinToString { "${it.name} (${it.id})" }.ifEmpty { "nothing: no paired device matches" }}")
        resultData = gone.size.toString()
    }
}
