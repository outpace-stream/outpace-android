package io.github.outpacestream.android.core

import org.json.JSONArray

data class Subscription(val id: String, val name: String, val size: Int, val remote: Boolean, val failed: Boolean)
data class Channel(val name: String, val group: String, val ref: StreamRef)

object ChannelLists {
    private val idPattern = Regex("[0-9a-f]{16}")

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
