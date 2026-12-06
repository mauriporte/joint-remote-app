package com.mau.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Runs right after an update installs and after every boot, so receiving works again without opening the app
 * (see [Receiver.restore]). HyperOS also kills the process now and then and lists the service as "crashed" without
 * binding it again: [Player] calls [later] on every process start for that.
 */
class Restorer : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED && i.action != Intent.ACTION_BOOT_COMPLETED) return
        val done = goAsync() // keeps the process alive until both steps of the restart are through
        Thread { runCatching { Thread.sleep(if (i.action == Intent.ACTION_BOOT_COMPLETED) WAIT else 0); Receiver.restore(c.applicationContext) }; done.finish() }.start()
    }

    companion object {
        /** Long enough for the system to bind the service itself when it's going to. */
        const val WAIT = 10_000L

        /** On a process start: if the service still isn't running after [WAIT], switch it off and on again. */
        fun later(c: Context) { val app = c.applicationContext; Thread { runCatching { Thread.sleep(WAIT); Receiver.restore(app) } }.start() }
    }
}
