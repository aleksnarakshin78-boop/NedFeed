package com.aleks.netfeed.security

import android.content.Context
import android.os.SystemClock
import androidx.work.WorkManager
import com.aleks.netfeed.crypto.EphemeralCryptoManager
import com.aleks.netfeed.db.AppDatabase
import com.aleks.netfeed.network.NetFeedForegroundService
import com.aleks.netfeed.network.NetFeedNetworkService
import com.aleks.netfeed.network.OutboxWorker

data class PanicWipeResult(
    val failures: List<String>
) {
    val isComplete: Boolean get() = failures.isEmpty()
}

object PanicWipe {
    fun execute(context: Context): PanicWipeResult {
        val failures = mutableListOf<String>()
        val appContext = context.applicationContext

        fun verify(label: String, action: () -> Boolean) {
            try {
                if (!action()) failures += label
            } catch (error: Exception) {
                failures += "$label (${error.javaClass.simpleName})"
            }
        }

        verify("NetFeedForegroundService") {
            NetFeedForegroundService.stopService(appContext)
            val stopDeadline = SystemClock.elapsedRealtime() + 3_000
            while (SystemClock.elapsedRealtime() < stopDeadline &&
                NetFeedForegroundService.isRunning(appContext)
            ) {
                Thread.sleep(25)
            }
            !NetFeedForegroundService.isRunning(appContext)
        }

        verify("WorkManager") {
            WorkManager.getInstance(appContext).cancelAllWorkByTag(OutboxWorker.TAG)
            WorkManager.getInstance(appContext).cancelUniqueWork(
                OutboxWorker.IMMEDIATE_WORK_NAME
            )
            WorkManager.getInstance(appContext).cancelUniqueWork(
                OutboxWorker.PERIODIC_WORK_NAME
            )
            true
        }

        verify("RAM/network cache") {
            EphemeralCryptoManager.clearSessionPinKey()
            EphemeralCryptoManager.shredAllRamKeys()
            EphemeralCryptoManager.clearDuressPinState()
            NetFeedNetworkService.clearNetworkCache()
            true
        }

        verify("contacts.dat") {
            EphemeralCryptoManager.deleteContactsFile(appContext)
        }
        verify("netfeed_identity.bin / Android Keystore") {
            EphemeralCryptoManager.deletePersistentIdentity(appContext)
        }
        verify("PIN attempt state") {
            EphemeralCryptoManager.resetPinAttemptState(appContext)
        }
        verify("SharedPreferences") {
            EphemeralCryptoManager.clearPersistentUserPrefs(appContext)
        }
        verify("local database") {
            val cleared = AppDatabase.clearDatabase(appContext)
            val dbFile = appContext.getDatabasePath("netfeed_epoch_db")
            cleared && !dbFile.exists() &&
                !appContext.getDatabasePath("${dbFile.name}-wal").exists() &&
                !appContext.getDatabasePath("${dbFile.name}-shm").exists()
        }

        return PanicWipeResult(failures)
    }
}
