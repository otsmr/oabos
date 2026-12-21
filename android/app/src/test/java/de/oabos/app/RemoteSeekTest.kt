package de.oabos.app

import org.junit.Assert.*
import org.junit.Test

class RemoteSeekTest {
    @Test fun rapidPressesAccumulateAcrossStaleSamplesAndDirectionChanges() {
        val seek = RemoteSeek()
        repeat(3) { seek.move(30.0, 10.0, 120.0) }
        assertEquals(60.0, seek.pending!!.seconds, 0.0)
        assertFalse(seek.accept(31.0, 120.0, 100))
        seek.pending!!.sentAt = 200
        assertFalse(seek.accept(31.5, 120.0, 500))
        assertEquals(50.0, seek.move(31.5, -10.0, 120.0), 0.0)
        assertFalse(seek.accept(60.0, 120.0, 600))
        seek.pending!!.sentAt = 700
        assertFalse(seek.accept(60.0, 120.0, 800))
        assertTrue(seek.accept(50.8, 120.0, 1000))
        assertNull(seek.pending)
        assertEquals(41.0, seek.move(51.0, -10.0, 120.0), 0.0)
    }

    @Test fun clampAtBothEndsAndRecoverFromRejectedSeeks() {
        val seek = RemoteSeek()
        assertEquals(0.0, seek.move(2.0, -10.0, 15.0), 0.0)
        assertEquals(10.0, seek.move(2.0, 10.0, 15.0), 0.0)
        assertEquals(15.0, seek.move(2.0, 10.0, 15.0), 0.0)
        seek.pending!!.sentAt = 100
        assertTrue(seek.accept(3.0, 15.0, 5100))
        assertNull(seek.pending)
    }
}
