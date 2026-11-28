package com.bernaferrari.bravedns.util

import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoFactoryTest {
    @Test fun `cancelled caller does not block the next caller`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val owner = CoroutineScope(SupervisorJob() + dispatcher)
        val caller = CoroutineScope(SupervisorJob() + dispatcher)
        val factory = CoFactory("cofactory-test", "default", owner, dispatcher)

        val first = caller.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            factory.tryDispatch { "first" }
        }
        first.cancel()
        val second = caller.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            factory.tryDispatch { "second" }
        }

        advanceUntilIdle()

        assertEquals("second", second.await())
        owner.cancel()
        caller.cancel()
    }

    @Test fun `owner cancellation finishes a queued external caller as cancelled`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ownerJob = SupervisorJob()
        val owner = CoroutineScope(ownerJob + dispatcher)
        val caller = CoroutineScope(SupervisorJob() + dispatcher)
        val factory = CoFactory("cofactory-cancel-test", "default", owner, dispatcher)

        val queued = caller.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            factory.tryDispatch { "never" }
        }
        ownerJob.cancel()
        advanceUntilIdle()

        assertTrue(queued.isCancelled)
        caller.cancel()
    }

    @Test fun `owner cancellation closes owned executor`() = runTest {
        val ownerJob = SupervisorJob()
        val owner = CoroutineScope(ownerJob + StandardTestDispatcher(testScheduler))
        val dispatcher = Daemons.make("owned-test", owner)

        ownerJob.cancel()
        advanceUntilIdle()

        val executor = dispatcher.executor as ExecutorService
        assertTrue(executor.isShutdown)
        assertThrows(RejectedExecutionException::class.java) {
            executor.execute { }
        }
    }
}
