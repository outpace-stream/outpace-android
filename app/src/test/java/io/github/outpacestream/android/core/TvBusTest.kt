package io.github.outpacestream.android.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvBusTest {
    private val id = "12R813tVL89596Gs7ZZzu69PJGfA1ayFy9S9nbRBXKtr5iJpZGo"
    private val link = "tvbus://$id"
    private val ref = StreamRef(StreamRef.Kind.TvBus, id)
    private val cid = "0123456789abcdef0123456789abcdef01234567"

    @Test fun preservesCaseFromIntentTextSharedTextAndInternalKeys() {
        for (text in listOf(link, "TvBuS://$id", "Watch ($link). Enjoy!", "Watch '$link'.")) {
            assertEquals(ContentId.Result.Id(ref), ContentId.extract(text))
        }
        assertEquals(link, ref.link)
        assertEquals(ref, StreamRef.parse(ref.key))
        assertEquals(id, ref.selector)
    }

    @Test fun aTvBusLinkInsideAGetstreamLinkIsNotTheStream() {
        val getstream = "http://localhost/ace/getstream"
        assertEquals(ContentId.Result.Id(cid), ContentId.extract("Watch $getstream?id=$cid&note=$link now"))
        assertEquals(ContentId.Result.Infohash, ContentId.extract("$getstream?infohash=$cid&note=$link"))
        // The rest of the text still counts.
        val infohash = "$getstream?infohash=${"a".repeat(40)}&note=$link"
        assertEquals(ContentId.Result.Id(cid), ContentId.extract("$infohash acestream://$cid"))
        assertEquals(ContentId.Result.Id(ref), ContentId.extract("$infohash $link"))
    }

    @Test(timeout = 5_000) fun manyTvBusLinksInOneGetstreamLinkAreReadOnce() {
        val long = "http://localhost/ace/getstream?id=$cid&note=" + "tvbus://".repeat(50_000)
        assertEquals(ContentId.Result.Id(cid), ContentId.extract(long))
    }

    @Test fun rejectsMalformedLinksWithoutFallingBackToAce() {
        for (suffix in listOf("", "0", "O", "I", "l", "$id/", "${id}_", "${id}?id=$cid", cid, "a".repeat(505))) {
            assertEquals(ContentId.Result.None, ContentId.extract("tvbus://$suffix"))
        }
        assertTrue(ContentId.extract("tvbus://" + "a".repeat(504)) is ContentId.Result.Id)
        assertEquals(ContentId.Result.None, ContentId.extract(id))
    }

    @Test fun nativeRoutesAndCastKeepTheBareSelector() {
        val endpoint = Endpoint.loopback(6878)
        val live = "http://127.0.0.1:6878/streams/tvbus/$id"
        assertEquals(live, StreamUrls.live(endpoint, ref))
        assertEquals("$live.m3u8", StreamUrls.hls(endpoint, ref))
        assertEquals("$live/status", StreamUrls.status(endpoint, ref.network, ref.selector))
        val cast = JSONObject(CastJson.playBody(ref))
        assertEquals("tvbus", cast.getString("network"))
        assertEquals(id, cast.getString("id"))
        assertEquals(CastPlayResult.Refused, CastPlay.resultOf(CastFailure.UnknownNetwork))
    }

    @Test fun activeStreamsRequireTheRightNetwork() {
        val stream = StreamsJson.parse("""{"streams":[{"network":"tvbus","id":"$id"}]}""").single()
        assertEquals(ref, stream.ref)
        assertNull(stream.contentId)
        assertNull(stream.copy(network = "ace", id = link).ref)
        assertNull(stream.copy(network = "other").ref)
        assertNull(stream.copy(id = "cid:$cid").ref)
    }

    @Test fun oldAndNewRecentsCoexist() {
        val old = RecentList.decode("""[{"id":"cid:$cid"},{"id":"ih:$cid"}]""")
        assertEquals(RecentList.decodeLegacy(cid).single(), old.first())
        assertEquals(StreamRef.infohash(cid), old.last().ref)
        val entries = listOf(RecentEntry(ref)) + old
        assertEquals(entries, RecentList.decode(RecentList.encode(entries)))
    }

    @Test fun optInOnlyOnSupportedLocalEngines() {
        assertFalse(EngineSettings.tvBusSupported("1.7.0"))
        assertTrue(EngineSettings.tvBusSupported("1.8.0"))
        assertTrue(EngineSettings.tvBusSupported("2.0.0"))
        val key = "OUTPACE_ENABLE_TVBUS"
        assertNull(EngineSettings().env("d", "c", tvBusSupported = true)[key])
        val enabled = EngineSettings(tvBus = true)
        assertNull(enabled.env("d", "c", tvBusSupported = false)[key])
        assertEquals("1", enabled.env("d", "c", tvBusSupported = true)[key])
    }

    @Test fun remoteAvailabilityRequiresAnExplicitAnswer() {
        assertEquals(true, TvBus.available("""{"networks":["ace","tvbus"]}"""))
        assertEquals(false, TvBus.available("""{"networks":["ace"]}"""))
        for (json in listOf("", "{}", """{"networks":[null]}""", """{"networks":"tvbus"}""")) {
            assertNull(TvBus.available(json))
        }
    }
}
