package io.github.outpacestream.android.core

/** Pulls an AceStream content id or TVBus address out of a link, a shared message or a pasted string. */
object ContentId {
    sealed interface Result {
        data class Id(val ref: StreamRef) : Result {
            constructor(hex: String) : this(StreamRef.contentId(hex))
        }

        /** The text names an infohash, which the app does not hand off. */
        data object Infohash : Result

        data object None : Result
    }

    private const val HEX = "[0-9a-fA-F]"
    private val queryId = Regex("(?i)[?&](?:content_id|id)=($HEX{40})(?!$HEX)")
    private val schemeId = Regex("(?i)acestream://(?:cid:)?($HEX{40})(?!$HEX)")
    private val explicitInfohash =
        Regex("(?i)([?&]infohash=|magnet:\\?\\S*btih:|acestream://ih:|(?<![0-9a-z])ih:$HEX{40})")
    private val whitespace = Regex("\\s+")
    private val percentEscape = Regex("%($HEX{2})")
    private val bareId = Regex("(?<!$HEX)($HEX{40})(?!$HEX)")

    private val tvBusScheme = Regex("""(?i)(?<![\w+.-])tvbus://""")

    fun extract(text: String): Result {
        // Keep the raw authority intact. Never reinterpret a malformed TVBus link as bare hex.
        for (scheme in tvBusScheme.findAll(text)) {
            val start = text.substring(0, scheme.range.first).indexOfLast { it.isWhitespace() } + 1
            val end = whitespace.find(text, scheme.range.last + 1)?.range?.first ?: text.length
            // Inside a getstream link it is only a parameter value.
            if (GetStreamLink.parse(text.substring(start, end)) != null) continue
            val link = text.substring(scheme.range.first, end).trimEnd('.', ',', ';', '!', ')', ']', '>', '"', '\'')
            return StreamRef.parse(link)?.let { Result.Id(it) } ?: Result.None
        }
        // A getstream link reads as it does when opened; any id in the text still wins over an infohash.
        var getstreamInfohash = false
        for (token in text.split(whitespace)) {
            when (val r = GetStreamLink.parse(token)) {
                is Result.Id -> return r
                Result.Infohash -> getstreamInfohash = true
                else -> Unit
            }
        }
        val decoded = percentDecode(text)
        queryId.find(decoded)?.let { return Result.Id(it.groupValues[1].lowercase()) }
        schemeId.find(decoded)?.let { return Result.Id(it.groupValues[1].lowercase()) }
        if (getstreamInfohash || explicitInfohash.containsMatchIn(decoded)) return Result.Infohash
        bareId.find(text)?.let { return Result.Id(it.groupValues[1].lowercase()) }
        return Result.None
    }

    /** Decodes `%XX` escapes of name characters so encoded parameter names classify like plain ones. */
    private fun percentDecode(text: String): String {
        if ('%' !in text) return text
        // Only name characters are decoded, so an escaped `&`, `=` or `?` inside a value never forms a parameter.
        return percentEscape.replace(text) { m ->
            val c = m.groupValues[1].toInt(16).toChar()
            if (c.isLetterOrDigit() || c == '_') c.toString() else m.value
        }
    }

    fun isValid(hex: String): Boolean = hex.length == 40 && hex.all { it in '0'..'9' || it in 'a'..'f' }
}
