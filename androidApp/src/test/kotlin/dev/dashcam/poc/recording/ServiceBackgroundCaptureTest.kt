package dev.dashcam.poc.recording

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ServiceBackgroundCaptureTest {
    private class FakeLauncher : ServiceBackgroundCapture.ServiceLauncher {
        var accepts = true
        val started = mutableListOf<Pair<Int, Boolean>>()
        var stopCount = 0

        override fun start(token: Int, withAudio: Boolean): Boolean {
            started += token to withAudio
            return accepts
        }

        override fun stop() {
            stopCount++
        }
    }

    private val launcher = FakeLauncher()
    private val capture = ServiceBackgroundCapture(launcher)

    @Test
    fun grantedOnceTheServiceIsInTheForeground() = runTest {
        val permit = async { capture.acquire(withAudio = false) }
        runCurrent()
        val (token, withAudio) = launcher.started.single()
        assertFalse(withAudio)
        assertFalse(permit.isCompleted)
        assertTrue(capture.isAwaited(token))
        capture.onServiceStarted(token, isForeground = true)
        assertTrue(permit.await())
        assertEquals(0, launcher.stopCount)
        assertFalse(capture.isAwaited(token))
        capture.release()
        assertEquals(1, launcher.stopCount)
    }

    @Test
    fun deniedAtOnceWhenAndroidRefusesTheStart() = runTest {
        launcher.accepts = false
        assertFalse(capture.acquire(withAudio = true))
        assertEquals(0, currentTime)
        assertEquals(1, launcher.stopCount)
    }

    @Test
    fun deniedWhenTheServiceCannotEnterTheForeground() = runTest {
        val permit = async { capture.acquire(withAudio = true) }
        runCurrent()
        capture.onServiceStarted(launcher.started.single().first, isForeground = false)
        assertFalse(permit.await())
        assertEquals(0, currentTime)
        assertEquals(1, launcher.stopCount)
    }

    @Test
    fun deniedWhenTheServiceDoesNotReportInTime() = runTest {
        assertFalse(capture.acquire(withAudio = true))
        assertEquals(2_000, currentTime)
        assertEquals(1, launcher.stopCount)
        assertFalse(capture.isAwaited(launcher.started.single().first))
    }

    @Test
    fun lateStartDoesNotCountForTheNextRequest() = runTest {
        assertFalse(capture.acquire(withAudio = true))
        val late = launcher.started.last().first
        val permit = async { capture.acquire(withAudio = true) }
        runCurrent()
        val current = launcher.started.last().first
        assertFalse(capture.isAwaited(late))
        capture.onServiceStarted(late, isForeground = true)
        runCurrent()
        assertFalse(permit.isCompleted)
        capture.onServiceStarted(current, isForeground = true)
        assertTrue(permit.await())
    }
}
