package com.bernaferrari.bravedns.platform

internal expect class PlatformLock() {
    fun <T> withLock(block: () -> T): T
}
