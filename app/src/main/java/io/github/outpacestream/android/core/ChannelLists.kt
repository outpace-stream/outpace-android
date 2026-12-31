package io.github.outpacestream.android.core

import org.json.JSONArray
import org.json.JSONObject

data class Subscription(val id: String, val name: String, val size: Int, val remote: Boolean, val failed: Boolean)
data class Channel(val name: String, val group: String, val ref: StreamRef)

object ChannelLists {
    private val idPattern = Regex("[0-9a-f]{16}")

    /** A null source renames a list. A document always supplies inline content. */
    fun payload(name: String, source: String?, file: Boolean = false): String {
        require(name.isNotBlank())
        val data = JSONObject().put("name", name)
        if (source != null) {
            val url = !file && !source.contains('\n') && !source.contains('\r') &&
                (source.startsWith("https://", ignoreCase = true) || source.startsWith("http://", ignoreCase = true)) &&
                !source.contains("/ace/getstream?") && !source.contains("/ace/manifest.m3u8?")
            data.put(if (url) "url" else "content", source)
        }
        return data.toString().also { require(it.toByteArray().size <= 2 * 1024 * 1024) }
    }

    fun readFile(input: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && out.size() + count <= 2 * 1024 * 1024)
            out.write(buffer, 0, count)
        }
        return out.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }

    fun subscriptions(body: String): List<Subscription> {
        val array = JSONArray(body)
        return List(array.length()) { i ->
            val item = array.getJSONObject(i)
            val id = item.getString("id")
            require(idPattern.matches(id))
            Subscription(id, item.getString("name"), item.getInt("channels"), item.getBoolean("remote"), item.getBoolean("failed"))
        }
    }

    fun channels(body: String): List<Channel> {
        val array = JSONArray(body)
        return (0 until array.length()).mapNotNull { i ->
            val item = array.getJSONObject(i)
            val id = item.getString("id")
            val network = item.getString("network")
            val ref = StreamRef.fromEngine(network, if (network == "ace") "cid:$id" else id) ?: return@mapNotNull null
            Channel(item.getString("name"), item.optString("group"), ref)
        }
    }
}
