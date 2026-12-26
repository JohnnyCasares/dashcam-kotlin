package dev.dashcam.poc.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PatientCallerTest {
    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val hangsUntil = CountDownLatch(1)

    private fun caller(patience: Duration) = PatientCaller(calls, patience)

    private suspend fun returnAtLast() {
        hangsUntil.countDown()
        calls.coroutineContext.job.children.forEach { it.join() }
    }

    @Test
    fun aCallThatHangsIsWaitedForOnlyOnce() = runBlocking {
        val caller = caller(patience = 100.milliseconds)
        assertEquals(1, caller.ask { 1 })
        var askedCount = 0
        withTimeout(5.seconds) {
            assertNull(caller.ask { hangsUntil.await() })
            repeat(3) { assertNull(caller.ask { askedCount++ }) }
        }
        returnAtLast()
        assertEquals(0, askedCount, "Whatever is asked meanwhile would hang as well")
        assertEquals(2, caller.ask { 2 })
    }

    @Test
    fun whoeverAsksCanGiveUpBefore() = runBlocking {
        val caller = caller(patience = 1.minutes)
        val hasBegun = CountDownLatch(1)
        val asking = launch {
            caller.ask {
                hasBegun.countDown()
                hangsUntil.await()
            }
        }
        withTimeout(5.seconds) {
            withContext(Dispatchers.IO) { hasBegun.await() }
            asking.cancel()
            asking.join()
            assertNull(caller.ask { 1 })
        }
        returnAtLast()
        assertEquals(2, caller.ask { 2 })
    }

    @Test
    fun aFailureIsPassedOn() = runBlocking {
        val caller = caller(patience = 1.minutes)
        assertFailsWith<NoSuchMethodError> { caller.ask<Int> { throw NoSuchMethodError("missing") } }
        assertEquals(1, caller.ask { 1 })
    }
}
