package com.aleks.netfeed.network

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        OutboxWorker.schedulePeriodic(context.applicationContext)
        OutboxWorker.enqueueImmediate(context.applicationContext)
    }
}
