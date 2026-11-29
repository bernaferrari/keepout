/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.bernaferrari.bravedns.database

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

private const val EXPORT_PAGE_SIZE = 256

internal suspend fun writeConsoleRows(dao: ConsoleLogDAO, consume: (ConsoleLog) -> Unit): Int {
    val highWater = dao.exportHighWater() ?: return 0
    var after = 0
    var written = 0
    while (true) {
        coroutineContext.ensureActive()
        val page = dao.exportPage(after, highWater, EXPORT_PAGE_SIZE)
        if (page.isEmpty()) return written
        page.forEach { row ->
            coroutineContext.ensureActive()
            consume(row)
            written++
            after = maxOf(after, row.id)
        }
        if (page.size < EXPORT_PAGE_SIZE) return written
    }
}
