package com.bernaferrari.bravedns.ui.compose.apps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.service.FirewallManager
import com.bernaferrari.bravedns.ui.compose.theme.RethinkConfirmDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SharedUidChange(val appName: String, val siblings: List<String>, val apply: () -> Unit)

/** Check current package membership before a UID-wide edit from either app screen. */
@Composable
internal fun rememberSharedUidConfirmation(): (Int, String, String, () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<SharedUidChange?>(null) }
    pending?.let { change ->
        RethinkConfirmDialog(
            title = stringResource(R.string.ctbs_block_other_apps, change.appName, change.siblings.size.toString()),
            message = change.siblings.joinToString("\n"),
            confirmText = stringResource(R.string.lbl_proceed),
            dismissText = stringResource(R.string.ctbs_dialog_negative_btn),
            onDismissRequest = { pending = null },
            onConfirm = { pending = null; change.apply() },
        )
    }
    return { uid, packageName, appName, apply ->
        scope.launch {
            val packages = withContext(Dispatchers.IO) {
                FirewallManager.ensureLoaded()
                FirewallManager.getPackageNamesByUid(uid)
            }
            if (packageName in packages) {
                val siblings = packages.filterNot { it == packageName }.distinct().sorted()
                if (siblings.isEmpty()) apply() else pending = SharedUidChange(appName, siblings, apply)
            }
        }
    }
}
