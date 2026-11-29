/* Copyright 2026 RethinkDNS and its authors */
package com.bernaferrari.bravedns.ui.compose.dns

import androidx.work.WorkInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.UUID

/** Emits transitions for newly observed local work, ignoring terminal history present at subscription. */
internal fun Flow<List<WorkInfo>>.localBlocklistWorkStates(): Flow<WorkInfo.State> = flow {
    var previous: Map<UUID, WorkInfo.State>? = null
    var shown: Pair<UUID, WorkInfo.State>? = null
    collect { infos ->
        val old = previous
        val candidate = infos.firstOrNull { !it.state.isFinished && it.state != WorkInfo.State.BLOCKED }
            ?: infos.firstOrNull { !it.state.isFinished }
            ?: infos.firstOrNull { old != null && old[it.id]?.isFinished != true }
        previous = infos.associate { it.id to it.state }
        val key = candidate?.let { it.id to it.state }
        if (key != null && key != shown) emit(key.second)
        shown = key
    }
}
