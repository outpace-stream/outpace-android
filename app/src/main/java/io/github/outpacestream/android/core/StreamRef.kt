package io.github.outpacestream.android.core

/** A typed stream. Only AceStream uses prefixed selectors on the wire. */
data class StreamRef(val kind: Kind, val id: String) {
    enum class Kind(val network: String, val prefix: String) {
        ContentId("ace", "cid:"),
        Infohash("ace", "ih:"),
        TvBus("tvbus", "tvbus://"),
    }

    init {
        require(valid(kind, id))
    }

    val network: String get() = kind.network

    /** Self-contained for recents and internal intents, including older cid: and ih: entries. */
    val key: String get() = kind.prefix + id
    val selector: String get() = if (kind == Kind.TvBus) id else key

    val link: String? get() = when (kind) {
        Kind.ContentId -> "acestream://$id"
        Kind.Infohash -> null
        Kind.TvBus -> key
    }

    val short: String get() = "${id.take(6)}…${id.takeLast(4)}"

    companion object {
        private val base58 = Regex("[1-9A-HJ-NP-Za-km-z]+")
        private fun valid(kind: Kind, id: String) = when (kind) {
            Kind.TvBus -> id.length <= 512 - kind.prefix.length && base58.matches(id)
            else -> ContentId.isValid(id)
        }

        fun contentId(hex: String) = StreamRef(Kind.ContentId, hex.lowercase())
        fun infohash(hex: String) = StreamRef(Kind.Infohash, hex.lowercase())

        fun parse(key: String): StreamRef? {
            val kind = Kind.entries.firstOrNull { key.startsWith(it.prefix, ignoreCase = it == Kind.TvBus) } ?: return null
            val id = key.substring(kind.prefix.length)
            return if (valid(kind, id)) StreamRef(kind, id) else null
        }

        fun fromEngine(network: String, selector: String): StreamRef? = when (network) {
            "ace" -> parse(selector)?.takeIf { it.network == network }
            "tvbus" -> if (valid(Kind.TvBus, selector)) StreamRef(Kind.TvBus, selector) else null
            else -> null
        }
    }
}
