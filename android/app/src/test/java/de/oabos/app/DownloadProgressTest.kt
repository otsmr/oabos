package de.oabos.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadProgressTest {
    @Test fun parsesVideoAndAudioProgressSeparately() {
        val video = TransferProgress.parse("OABOS_TRANSFER|500|2000|104.9|15|avc1.640032|none")
        assertEquals(TransferProgress(TransferStage.VIDEO, 500, 2000, 104, 15), video)
        assertEquals(25, video?.percent)
        val audio = TransferProgress.parse("OABOS_TRANSFER|43|NA|NA|NA|none|mp4a.40.2")
        assertEquals(TransferProgress(TransferStage.AUDIO, 43), audio)
        assertNull(audio?.percent)
        assertEquals(TransferStage.FINISHING, TransferProgress.parse("OABOS_FINALIZING|started")?.stage)
        assertNull(TransferProgress.parse("[download] unrelated output"))
    }

    @Test fun aLowerLimitLetsActiveDownloadsFinishBeforeStartingMore() {
        runBlocking {
            withTimeout(5_000) {
                val slots = DownloadSlots(1)
                val finishFirst = CompletableDeferred<Unit>()
                val finishSecond = CompletableDeferred<Unit>()
                val first = async(start = CoroutineStart.UNDISPATCHED) { slots.use { finishFirst.await() } }
                val secondStarted = CompletableDeferred<Unit>()
                val second = async(start = CoroutineStart.UNDISPATCHED) {
                    slots.use { secondStarted.complete(Unit); finishSecond.await() }
                }

                assertFalse(secondStarted.isCompleted)
                slots.setLimit(2)
                secondStarted.await()
                slots.setLimit(1)

                val third = async(start = CoroutineStart.UNDISPATCHED) { slots.use { "started" } }
                finishFirst.complete(Unit)
                first.await()
                assertFalse(third.isCompleted)
                finishSecond.complete(Unit)
                second.await()
                assertEquals("started", third.await())
            }
        }
    }

    @Test fun placesVideosAfterTheCurrentVideoFirst() {
        fun row(id: String) = Video(id, id, "", "", "", 0, "")
        val videos = listOf(row("a"), row("b"), row("c"), row("b"))
        assertEquals(listOf("c", "a"), videosAfter("b", videos).map(Video::id))
    }

    @Test fun autoplayShowsTheQueueBeforeTheRemainingPlaylistAndDeduplicatesVideos() {
        fun row(id: String) = Video(id, id, "", "", "", 0, "")
        val playlist = listOf("earlier", "current", "later", "queued").map(::row)
        val queue = listOf("current", "queued").map(::row)
        assertEquals(listOf("queued", "later"), upcomingVideos("current", queue, playlist).map(Video::id))
        assertEquals(listOf("later", "queued"), upcomingVideos("current", emptyList(), playlist).map(Video::id))
        assertEquals(emptyList<String>(), upcomingVideos("queued", emptyList(), playlist).map(Video::id))
    }
}
