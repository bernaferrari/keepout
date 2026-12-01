package com.bernaferrari.bravedns.viewmodel

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration.Companion.minutes

/** On subscription and each minute thereafter, read wall time so resume and clock changes catch up. */
internal fun SummaryStatisticsViewModel.TimeCategory.rollingCutoffs(nowMillis: () -> Long) = flow {
    while (true) {
        emit(nowMillis() - durationMillis)
        delay(1.minutes)
    }
}
