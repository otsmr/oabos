package de.oabos.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CccTest {
    private fun recording(mime: String, language: String, height: Int = 0, folder: String = "") =
        Recording("https://cdn.media.ccc.de/$folder/$language-$height", mime, language, folder, height)

    private val recordings = listOf(
        recording("audio/mpeg", "deu", folder = "mp3-translated"), recording("audio/opus", "eng"),
        recording("audio/mpeg", "eng"), recording("video/webm", "eng", 1080), recording("video/mp4", "deu", 1080),
        recording("video/mp4", "eng-deu", 1080, "slides-h264-hd"), recording("video/mp4", "eng-deu", 1080),
        recording("video/mp4", "eng", 1080), recording("video/webm;codecs=av01", "eng", 576),
        recording("video/mp4", "eng-deu", 576),
    )

    @Test
    fun recordingsFollowQualityAndOriginalLanguage() {
        assertEquals(recordings[7], recordings.pick(Quality.HIGH, "eng"))
        assertEquals(recordings[4], recordings.pick(Quality.HIGH, "deu"))
        assertEquals(recordings[9], recordings.pick(Quality.STANDARD, "eng"))
        assertEquals(recordings[2], recordings.pick(Quality.AUDIO, "eng"))
    }

    @Test
    fun recordingsFallBackToWhatExists() {
        val onlyHigh = listOf(recording("video/webm", "eng", 1080))
        assertEquals(onlyHigh[0], onlyHigh.pick(Quality.STANDARD, "eng"))
        assertEquals(onlyHigh[0], onlyHigh.pick(Quality.AUDIO, "eng"))
        val onlySound = listOf(recording("audio/ogg", "eng"))
        assertEquals(onlySound[0], onlySound.pick(Quality.HIGH, "eng"))
        assertNull(emptyList<Recording>().pick(Quality.HIGH, "eng"))
    }

    @Test
    fun talksKeepTheirMetadata() {
        val video = JSONObject("""{"guid":"580d3ef0-eb55-5a27-acb8-9670d3317519","title":"Security Nightmares",
            "original_language":"deu","persons":["Ron","Constanze Kurz"],"view_count":7514,"duration":3596,
            "date":"2026-12-30T14:30:00.000+01:00","poster_url":"https://static.media.ccc.de/a.jpg",
            "frontend_link":"https://media.ccc.de/v/nightmares",
            "tags":["KRLG3E","2026","40c3","Science","fork","40c3-deu","Day 4"]}""").talk("40c3", "40C3")
        assertEquals("Ron, Constanze Kurz", video.channel)
        assertEquals(7514L, video.views)
        assertEquals("59:56", video.duration)
        assertEquals(1798637400L, video.date)
        assertEquals(listOf("Science", "fork", "Day 4"), video.talk?.tags)
        assertFalse(video.synced)
        assertEquals("ccc:${video.id}", video.storageId)
        assertEquals(video, Video.read(JSONObject(video.json().toString())))
    }

    @Test
    fun eventsWithoutPlayableRecordingsAreAccepted() {
        val event = JSONObject("""{"description":null,"view_count":3,"recordings":[
            {"recording_url":"https://cdn.media.ccc.de/a.vtt","mime_type":"text/vtt","height":null}]}""").cccEvent()
        assertEquals("", event.details.description)
        assertTrue(event.recordings.isEmpty())
    }

    @Test
    fun congressesAreOrderedByNumber() {
        fun conference(acronym: String, released: Long) = Conference(acronym, acronym, "congress/$acronym", "", released)
        val sorted = sortConferences(listOf(conference("20c3", 900), conference("38c3-meta", 500),
            conference("38c3", 400), conference("39c3", 300)))
        assertEquals(listOf("39c3", "38c3", "38c3-meta", "20c3"), sorted.map(Conference::acronym))
    }
}
