package io.github.outpacestream.android.core

import org.junit.Assert.*
import org.junit.Test

class ChannelListsTest {
    @Test fun importPayload() {
        val url = "https://example.org/a"
        fun body(text: String?, file: Boolean = false) = org.json.JSONObject(ChannelLists.payload("A", text, file))
        assertEquals(url, body(url).getString("url"))
        assertEquals("HTTPS://example.org/a", body("HTTPS://example.org/a").getString("url"))
        assertEquals(url, body(url, file = true).getString("content"))
        for (text in listOf("$url\n$url", "$url/ace/getstream?id=x", "$url/ace/manifest.m3u8?id=x")) {
            assertEquals(text, body(text).getString("content"))
        }
        assertEquals(1, body(null).length())
    }

    @Test fun typedChannels() {
        val id = "0123456789abcdef0123456789abcdef01234567"
        val rows = ChannelLists.channels("""[{"network":"ace","name":"A","id":"$id"},{"network":"tvbus","name":"B","id":"ABcd"},{"network":"ace","name":"C","id":"../x"}]""")
        assertEquals(listOf("cid:$id", "tvbus://ABcd"), rows.map { it.ref.key })
    }

    @Test fun settingsAndInputLimits() {
        assertFalse(EngineSettings().env("a", "b").containsKey("OUTPACE_ENABLE_LISTS"))
        assertEquals("1", EngineSettings(lists = true).env("a", "b")["OUTPACE_ENABLE_LISTS"])
        assertThrows(IllegalArgumentException::class.java) { ChannelLists.readFile(ByteArray(2097153).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) {
            ChannelLists.subscriptions("""[{"id":"../x","name":"A","channels":1,"remote":false,"failed":false}]""")
        }
    }
}
