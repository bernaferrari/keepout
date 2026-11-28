package com.bernaferrari.bravedns.platform

internal actual class PlatformLock actual constructor() {
    actual fun <T> withLock(block: () -> T): T = block()
}
