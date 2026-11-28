package com.bernaferrari.bravedns.backup

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.io.File
import com.bernaferrari.bravedns.backup.BackupHelper.Companion.INTENT_RESTART_APP

object RestoreRestart {
    const val MARKER = "restore-restart-required"
    fun required(context: Context): Boolean = File(context.filesDir, MARKER).exists()

    suspend fun refreshBlocklists(
        context: Context,
        state: com.bernaferrari.bravedns.service.PersistentState,
    ) {
        if (state.remoteBlocklistTimestamp > com.bernaferrari.bravedns.util.Constants.PACKAGED_REMOTE_FILETAG_TIMESTAMP) {
            val loaded = com.bernaferrari.bravedns.service.RethinkBlocklistManager.readJson(
                context, com.bernaferrari.bravedns.service.RethinkBlocklistManager.DownloadType.REMOTE,
                state.remoteBlocklistTimestamp,
            )
            if (loaded) return
        }
        com.bernaferrari.bravedns.util.RemoteFileTagUtil.moveFileToLocalDir(context.applicationContext, state)
    }

    internal fun restartIntent(context: Context): Intent =
        Intent.makeRestartActivityTask(
            ComponentName(context, com.bernaferrari.bravedns.ui.HomeScreenActivity::class.java),
        ).putExtra(INTENT_RESTART_APP, true)

    fun restart(context: Context) {
        context.startActivity(restartIntent(context))
        File(context.filesDir, MARKER).delete()
        Runtime.getRuntime().exit(0)
    }

}
