package com.mau.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Runs right after an update installs, so receiving works again without opening the app (see [Receiver.restore]). */
class Restorer : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val done = goAsync() // keeps the process alive until both steps of the restart are through
        Thread { runCatching { Receiver.restore(c.applicationContext) }; done.finish() }.start()
    }
}
