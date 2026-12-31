package io.github.outpacestream.android.core

import org.json.JSONException
import org.json.JSONObject

/** A missing or malformed network list tells us nothing about the remote engine. */
object TvBus {
    fun available(json: String): Boolean? {
        val networks = try {
            JSONObject(json).optJSONArray("networks") ?: return null
        } catch (_: JSONException) {
            return null
        }
        var found = false
        for (i in 0 until networks.length()) {
            val name = networks.opt(i) as? String ?: return null
            if (name == "tvbus") found = true
        }
        return found
    }
}
