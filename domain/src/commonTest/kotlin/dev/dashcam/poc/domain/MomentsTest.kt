package dev.dashcam.poc.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MomentsTest {
    private val store = FakeMomentStore()
    private val problems = mutableListOf<Throwable>()
    private val moments = newProcess()
    private val clip = clipOf(TRIP, startMs = 0)

    private fun newProcess() = Moments(store, problems::add)

    private fun clipOf(tripId: Long, startMs: Long) =
        recording("$tripId-$startMs", createdAtEpochMs = tripId + startMs, durationMs = 60_000).copy(tripId = tripId)

    private suspend fun Moments.of(tripId: Long) = byTrip.first()[tripId].orEmpty()

    @Test
    fun severalTapsWithinTheWindowMakeOneMoment() = runTest {
        moments.add(TRIP, 10_000, MomentCause.Button)
        moments.add(TRIP, 25_000, MomentCause.Button)
        moments.add(TRIP, 55_000, MomentCause.Button)
        assertEquals(listOf(10_000L to 85_000L), moments.of(TRIP).map { it.timeMs to it.untilMs })
        moments.add(TRIP, 85_001, MomentCause.Button)
        assertEquals(listOf(10_000L, 85_001L), moments.of(TRIP).map { it.timeMs })
        assertTrue(moments.write())
        assertEquals(moments.of(TRIP), newProcess().apply { load() }.of(TRIP))
    }

    @Test
    fun whatIsKnownCountsBeforeItIsWritten() = runTest {
        moments.load()
        store.writeGate = CompletableDeferred()
        assertFalse(moments.mayNeed(clip))
        moments.add(TRIP, 10_000, MomentCause.Button)
        assertTrue(moments.mayNeed(clip))
        val claim = async { moments.claim(clip) }
        runCurrent()
        assertEquals(setOf(clip.id), moments.of(TRIP).single().lockedClips)
        store.writeGate?.complete(Unit)
        assertTrue(claim.await())
    }

    @Test
    fun aFailedWriteIsMadeUpForWithTheNextOneInTheRightOrder() = runTest {
        store.writeError = IllegalStateException("full")
        val moment = moments.add(TRIP, 10_000, MomentCause.Button)
        assertFalse(moments.write())
        assertTrue(moments.claim(clip), "Protected all the same")
        assertEquals(2, problems.size)
        store.writeError = null
        assertTrue(moments.write())
        assertEquals(MomentCsv.saved(moment) + MomentCsv.locked(moment, clip.id), store.files[TRIP])
        assertTrue(moments.write())
        assertEquals(3, store.writeCount, "Nothing is written twice")
    }

    @Test
    fun whatIsAddedWhileWritingIsNotForgotten() = runTest {
        store.writeGate = CompletableDeferred()
        moments.add(TRIP, 10_000, MomentCause.Button)
        val writing = async { moments.write() }
        runCurrent()
        moments.add(TRIP, 100_000, MomentCause.Button)
        store.writeGate?.complete(Unit)
        assertTrue(writing.await())
        assertEquals(2, newProcess().apply { load() }.of(TRIP).size)
    }

    @Test
    fun aClipIsClaimedByEveryMomentThatNeedsIt() = runTest {
        moments.add(TRIP, 10_000, MomentCause.Button)
        moments.add(TRIP, 50_000, MomentCause.Button)
        moments.add(TRIP, 200_000, MomentCause.Button)
        assertTrue(moments.claim(clip))
        assertEquals(listOf(setOf(clip.id), setOf(clip.id), emptySet()), moments.of(TRIP).map { it.lockedClips })
        assertFalse(moments.claim(clipOf(TRIP, startMs = 100_000)))
        assertFalse(moments.claim(clipOf(tripId = 2, startMs = 0)))
    }

    @Test
    fun whatTheUserFreesStaysFree() = runTest {
        moments.load()
        moments.add(TRIP, 10_000, MomentCause.Button)
        moments.claim(clip)
        moments.free(clip)
        for (process in listOf(moments, newProcess().apply { load() })) {
            assertFalse(process.claim(clip))
            assertFalse(process.mayNeed(clip))
        }
        moments.add(TRIP, 50_000, MomentCause.Button)
        assertTrue(moments.claim(clip), "A later moment needs it again")
    }

    @Test
    fun whatIsTakenBackIsForgottenForGood() = runTest {
        moments.load()
        val clip = clipOf(tripId = 1, startMs = 0)
        val released = clipOf(tripId = 1, startMs = 60_000)
        moments.add(1, 50_000, MomentCause.Button)
        moments.add(2, 5_000, MomentCause.Button)
        assertTrue(moments.claim(clip) && moments.claim(released))
        moments.free(released)
        assertEquals(setOf(clip.id), moments.takeBack(1), "Only what is still kept, and only because of it")
        assertEquals(emptySet(), moments.takeBack(1))
        assertTrue(moments.write())
        for (process in listOf(moments, newProcess().apply { load() })) {
            assertEquals(0 to 1, process.of(1).size to process.of(2).size)
            assertFalse(process.mayNeed(clip))
        }
        moments.add(1, 50_000, MomentCause.Button)
        assertTrue(moments.write())
        assertEquals(emptySet(), newProcess().apply { load() }.of(1).single().lockedClips, "The same time again is a new one")
    }

    @Test
    fun ofSeveralMomentsNoneIsTakenBack() = runTest {
        moments.load()
        moments.add(TRIP, 10_000, MomentCause.Button)
        moments.add(TRIP, 100_000, MomentCause.Button)
        assertEquals(emptySet(), moments.takeBack(TRIP))
        assertEquals(2, moments.of(TRIP).size)
    }

    @Test
    fun nothingMayBeDeletedWhileTheMarksAreNotKnown() = runTest {
        val other = clipOf(tripId = 2, startMs = 0)
        moments.add(TRIP, 10_000, MomentCause.Button)
        moments.write()
        moments.add(2, 500_000, MomentCause.Button)
        moments.write()
        val next = newProcess()
        assertTrue(next.mayNeed(other), "Not loaded yet")
        store.listError = IllegalStateException("cannot list")
        next.load()
        assertTrue(next.mayNeed(other))
        store.listError = null
        store.unreadable += 2
        next.load()
        assertEquals(listOf(true, true, false), listOf(clip, other, clipOf(3, 0)).map(next::mayNeed))
        assertFalse(next.claim(other), "Not kept for good only because a file could not be read")
        store.unreadable.clear()
        next.load()
        assertFalse(next.mayNeed(other))
        assertEquals(2, problems.size)
    }

    @Test
    fun loadingDoesNotTouchWhatBeganBefore() = runTest {
        moments.add(TRIP, 10_000, MomentCause.Button)
        moments.write()
        moments.add(TRIP, 100_000, MomentCause.Button)
        moments.load()
        assertEquals(2, moments.of(TRIP).size)
    }
}
