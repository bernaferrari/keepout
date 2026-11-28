/*
 * Copyright 2024 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.util

import Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

object Daemons {

    fun make(tag: String) = Executors.newSingleThreadExecutor(Factory(tag)).asCoroutineDispatcher()

    fun make(tag: String, owner: CoroutineScope): ExecutorCoroutineDispatcher {
        val job = owner.coroutineContext.job
        return make(tag).also { dispatcher -> job.invokeOnCompletion { dispatcher.close() } }
    }

    fun makeThread(tag: String): ExecutorService = Executors.newSingleThreadExecutor(Factory(tag))
    fun <T> ioDispatcher(tag: String, default: T, s: CoroutineScope) = CoFactory(tag, default, s, make(tag, s))
}

class CoFactory<T>(
    private val tag: String,
    private val default: T,
    private val scope: CoroutineScope,
    private val d: CoroutineDispatcher = Dispatchers.IO
) {
    private data class Msg<T>(val m: suspend () -> T, val reply: CompletableDeferred<Deferred<T>>)

    private val taskChannel = Channel<Msg<T>>(Channel.UNLIMITED)

    init {
        tasks().invokeOnCompletion { taskChannel.cancel() }
    }

    private fun <T> ioAsync(f: suspend () -> T): Deferred<T> {
        return scope.async(CoroutineName(tag) + d) { f() }
    }

    private fun io(f: suspend () -> Unit) =
        scope.launch(CoroutineName(tag) + d) { f() }

    private suspend fun dispatch(f: suspend () -> T): Deferred<T> {
        val ownerJob = scope.coroutineContext.job
        if (!ownerJob.isActive) throw CancellationException("CoFactory owner is cancelled")
        val reply = CompletableDeferred<Deferred<T>>(ownerJob)
        try {
            taskChannel.send(Msg(f, reply))
            return reply.await()
        } finally {
            reply.cancel()
        }
    }

    suspend fun tryDispatch(f: suspend() -> T): T {
        return try {
            dispatch(f).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(Logger.LOG_TAG_VPN, "err in tryDispatch: ${e.message}", e)
            default
        }
    }

    private fun tasks() = io {
        for (task in taskChannel) {
            if (task.reply.isActive) task.reply.complete(ioAsync(task.m))
        }
    }

}

// adopted from: java.util.concurrent.Executors.DefaultThreadFactory
class Factory(tag: String = "d"): ThreadFactory {
    private val group: ThreadGroup?
    private val threadNumber = AtomicInteger(1)
    private val namePrefix: String

    init {
        val s = System.getSecurityManager()
        group = if ((s != null)) s.threadGroup else Thread.currentThread().threadGroup
        namePrefix = tag + poolNumber.getAndIncrement() + "t"
    }

    override fun newThread(r: Runnable): Thread {
        val t = Thread(
            group, r,
            namePrefix + threadNumber.getAndIncrement(),
            0
        )
        // this was false before, now setting it to true as we are creating only Daemon threads
        // through this call
        t.isDaemon = true
        if (t.priority != Thread.NORM_PRIORITY) t.priority = Thread.NORM_PRIORITY
        return t
    }

    companion object {
        private val poolNumber = AtomicInteger(1)
    }
}
