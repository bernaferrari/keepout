package com.bernaferrari.bravedns.service

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes proxy-mapping writes while lock-free readers use the last complete snapshot. */
internal class ProxyMappingCache<T> {
    private val mutex = Mutex()

    @Volatile
    var snapshot: Set<T> = emptySet()
        private set

    suspend fun update(f: suspend (Set<T>) -> Set<T>): Int = mutex.withLock {
        withContext(NonCancellable) {
            snapshot = f(snapshot)
            snapshot.size
        }
    }
}
