package de.oabos.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OabosCompatibilityTest {
    @Test
    fun youtubeLinksResolveToOneLocalVideo() {
        val id = "abcdefghijk"
        val links = listOf(
            " https://www.youtube.com/watch?v=$id&list=PL123 ",
            "https://youtu.be/$id?si=abc",
            "https://youtube.com/shorts/$id",
            "https://m.youtube.com/live/$id",
            "www.youtube.com/embed/$id",
        )
        val expected = requireNotNull(videoFromYouTubeLink(links.first()))
        assertTrue(expected.localOnly)
        assertEquals(id, expected.id)
        assertEquals(expected, Video.read(expected.json()))
        links.forEach { assertEquals(expected, videoFromYouTubeLink(it)) }
        assertNull(videoFromYouTubeLink("https://www.youtube.com/playlist?list=PL123"))
        assertNull(videoFromYouTubeLink("https://www.youtube.com.evil.example/watch?v=$id"))
        assertNull(videoFromYouTubeLink("https://www.youtube.com/watch?v=short"))
    }

    @Test
    fun linkMetadataKeepsDownloadsSeparateFromServerVideos() {
        val imported = requireNotNull(videoFromYouTubeLink("https://youtu.be/abcdefghijk"))
        val video = imported.withDownloadMetadata(JSONObject("""{"title":"Video title","uploader":"Channel","duration":90,"view_count":4}"""))
        assertEquals("Video title", video.title)
        assertEquals("Channel", video.channel)
        assertEquals(90L, video.durationSeconds)
        assertEquals(4L, video.views)
        assertEquals("local:abcdefghijk", video.storageId)
        assertEquals("abcdefghijk", video.copy(localOnly = false).storageId)
    }

    @Test
    fun parsesModernFeedAndOfflineSnapshot() {
        val card = """
            <li class="feed-item" data-date="123" data-channel-id="c1" data-duration="450" data-views="1234">
              <article class="video-card" data-video-id="abcdefghijk">
                <h2 class="video-title">From the feed</h2>
                <span class="channel-name">My channel</span>
                <img class="video-thumbnail" src="/img/thumb.jpg">
              </article>
            </li>
        """.trimIndent()
        val html = """
            <ul id="feedGrid">$card</ul>
            <ul id="starredGrid">$card</ul>
            <ul id="watchLaterGrid">$card</ul>
            <input id="publicSubscriptionsToggle" type="checkbox" checked>
            <script>
              window.serverUserId="user";
              window.subscriptions = [{"id":"c1","name":"My channel","youtube_id":"UC1"}];
              window.feedPage = {"cursor":{"date":123,"id":"abcdefghijk"}};
              window.channelGroups = [{"id":"g1","name":"Group","channels":["c1"]}];
              window.serverWatchProgress = {"abcdefghijk":{"time":90,"duration":450,"timestamp":100}};
              window.staleChannelIds = ["c1"];
            </script>
        """.trimIndent()
        val feed = HtmlFeed.feed(html, "https://example.org/oabos/")
        assertEquals("user", feed.userId)
        assertEquals("https://example.org/img/thumb.jpg", feed.videos.single().thumbnail)
        assertEquals(450L, feed.videos.single().durationSeconds)
        assertEquals(1234L, feed.videos.single().views)
        assertEquals("UC1", feed.channels.single().youtubeId)
        assertEquals(Cursor(123, "abcdefghijk"), feed.cursor)
        assertEquals(listOf("c1"), feed.staleChannels)
        assertTrue(feed.publicSubscriptions)
        val offline = Feed.read(feed.json())
        assertEquals(feed.copy(progress = offline.progress), offline)
        assertEquals(90.0, Position.read(offline.progress.getJSONObject("abcdefghijk"))?.resume)
    }

    @Test
    fun opensPublicGroupsWithoutPrivateGroupIds() {
        val profile = JSONObject("""
            {"channels":[{"id":"local-1","youtube_id":"UC1","name":"First channel"},
                         {"id":"local-2","youtube_id":"UC2","name":"Second channel"},
                         {"id":"local-3","youtube_id":"UC3","name":"Third channel"}],
             "groups":[{"name":"Shared","channels":["UC1","local-2"]}]}
        """.trimIndent())
        assertEquals(listOf("Shared" to listOf("UC1", "UC2"), "Ungrouped" to listOf("UC3")),
            publicChannelGroups(profile).map { (name, channels) -> name to channels.map(Channel::youtubeId) })
    }

    @Test
    fun incompleteMetadataUpdatesKeepTheCachedDescriptionAndViewCount() {
        val cached = VideoDetails("Cached description", 4800)
        val freshCount = VideoDetails.read(JSONObject("""{"view_count":5100}"""))
        val merged = freshCount.withFallback(cached)
        assertEquals(VideoDetails("Cached description", 5100), VideoDetails.read(merged.json()))
        assertEquals(VideoDetails("Updated description", 5100), VideoDetails("Updated description", null).withFallback(merged))
    }

    @Test
    fun durationResponseIsLimitedToRequestedVideosWithKnownLengths() {
        val response = JSONObject("""{"durations":{"abcdefghijk":65,"abcdefghijl":0,"abcdefghijm":null,"abcdefghijn":3723}}""")
        val requested = listOf("abcdefghijk", "abcdefghijl", "abcdefghijm", "abcdefghijo")
        assertEquals(mapOf("abcdefghijk" to 65L), response.videoDurations(requested))
        assertEquals("1:05", formatVideoDuration(65))
        assertEquals("1:02:03", formatVideoDuration(3723))
        assertEquals("", formatVideoDuration(0))
    }

    @Test
    fun sponsorBlockFiltersAHashBucketAndKeepsTheSegmentsInTheCache() {
        val response = JSONArray("""
            [{"videoID":"other-video","segments":[{"category":"sponsor","actionType":"skip","segment":[1,7]}]},
             {"videoID":"abcdefghijk","segments":[
                {"category":"sponsor","actionType":"skip","segment":[8,18],"videoDuration":100},
                {"category":"intro","actionType":"skip","segment":[1,7]},
                {"category":"sponsor","actionType":"mute","segment":[20,30]},
                {"category":"sponsor","actionType":"skip","segment":[30,20]}]}]
        """.trimIndent())
        val segments = response.sponsorSegments("abcdefghijk")
        assertEquals(listOf(SponsorSegment(8.0, 18.0, 100.0)), segments)
        val cached = SponsorSegments(123L, segments)
        assertEquals(cached, SponsorSegments.read(cached.json()))
    }

    @Test
    fun sponsorBlockSeeksPastOverlappingSegmentsOnlyForTheMatchingTimeline() {
        val segments = listOf(SponsorSegment(3.0, 10.0, 100.0), SponsorSegment(9.0, 15.0, 100.0))
        assertNull(sponsorSkipTarget(segments, 2.9, 100.0))
        assertEquals(15.0, sponsorSkipTarget(segments, 3.0, 100.0))
        assertNull(sponsorSkipTarget(segments, 15.0, 100.0))
        assertNull(sponsorSkipTarget(segments, 5.0, 80.0))
    }

    @Test
    fun sponsorBlockCachesYouTubeVideosWithNoReportedSegmentsForOneDay() {
        val cached = SponsorSegments(1_000L, emptyList())
        assertTrue(cached.isFresh(1_000L))
        assertTrue(cached.isFresh(86_400_999L))
        assertFalse(cached.isFresh(86_401_000L))
        assertFalse(cached.isFresh(999L))
    }

    @Test
    fun refreshHighlightsOnlyUnseenVideosAndCountsThemOnce() {
        fun video(id: String) = Video(id, id, "", "", "", 0, "")
        val session = FeedSession()
        val cached = video("cached")
        val olderPage = video("older-page")
        val new = video("new")
        assertTrue(session.observe(listOf(cached), highlight = false).isEmpty())
        assertTrue(session.observe(listOf(olderPage), highlight = false).isEmpty())
        assertEquals(setOf(new.id), session.observe(listOf(new, new, cached, olderPage), highlight = true))
        assertTrue(session.observe(listOf(new), highlight = true).isEmpty())
    }

    @Test
    fun refreshCountsSuccessfulAndFailedChannelsSeparately() {
        val progress = FeedRefresh(listOf(ChannelRefresh(Channel("first", "First")), ChannelRefresh(Channel("second", "Second"))))
            .update("first", ChannelRefreshState.UPDATING)
            .update("second", ChannelRefreshState.FAILED)
            .update("first", ChannelRefreshState.UPDATED, added = 3)
        assertEquals(1, progress.updated)
        assertEquals(1, progress.failed)
        assertEquals(3, progress.newVideos)
    }

    @Test
    fun parsesLegacyCardsAndEmptyProgress() {
        val feed = HtmlFeed.feed("""
            <ul class="sub-list"><li class="sub-item" onclick="removeFromFeed('c1')">
              <span class="sub-name">Channel</span></li></ul>
            <li class="item video-card" yt-id="abcdefghijk">
              <h2 class="video-title">From the old feed</h2>
              <img class="video-thumbnail" src="/placeholder.png" link="/real.jpg">
            </li>
            <script>window.serverUserId = "user"; window.serverWatchProgress = [];</script>
        """.trimIndent(), "https://example.org/")
        assertFalse(feed.modern)
        assertNull(feed.cursor)
        assertEquals("c1", feed.channels.single().id)
        assertEquals("https://example.org/real.jpg", feed.videos.single().thumbnail)
        assertEquals(0, feed.progress.length())
    }

    @Test(expected = SessionExpired::class)
    fun signInPageIsNotAnEmptyFeed() {
        HtmlFeed.feed("<form class='login-form'></form>", "https://example.org/")
    }

    @Test
    fun offlineProgressKeepsPendingEditWhenServerIsUnchanged() {
        val known = Position(5.0, 120.0, 100)
        val local = Position(90.0, 120.0, 120)
        val pending = WatchEntry(null, local, known, known, true, 1)
        val result = acceptRemote(pending, known)
        assertEquals(local, result.local)
        assertTrue(result.pending)
    }

    @Test
    fun offlineProgressDoesNotOverwriteAnotherDevice() {
        val known = Position(5.0, 120.0, 100)
        val local = Position(90.0, 120.0, 120)
        val newerServerVersion = Position(18.0, 120.0, 110)
        val result = acceptRemote(WatchEntry(null, local, known, known, true, 1), newerServerVersion)
        assertEquals(newerServerVersion, result.local)
        assertFalse(result.pending)
    }

    @Test
    fun acknowledgingAnInterruptedUploadPreservesNewerLocalPlayback() {
        val known = Position(5.0, 120.0, 100)
        val uploading = Position(45.0, 120.0, 110)
        val newerLocal = Position(80.0, 120.0, 120)
        val received = uploading.copy(timestamp = 115)
        val result = acceptRemote(WatchEntry(null, newerLocal, known, known, true, 2, uploading), received)
        assertEquals(received, result.baseline)
        assertEquals(newerLocal, result.local)
        assertTrue(result.pending)
    }
}
