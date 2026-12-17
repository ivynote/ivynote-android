package app.ivynote.core.render

/**
 * Note properties (YAML front matter subset, matching `packages/core/src/markdown/properties.ts`
 * and Apple's `Frontmatter.swift`).
 */
object Frontmatter {
    sealed interface Value {
        val text: String
        data class Str(val value: String) : Value { override val text: String get() = value }
        data class Num(val value: String) : Value { override val text: String get() = value }
        data class Bool(val value: Boolean) : Value { override val text: String get() = if (value) "true" else "false" }
        data class ListVal(val items: List<String>) : Value { override val text: String get() = items.joinToString(", ") }
    }

    data class Parsed(
        val properties: List<RenderProperty>,
        val bodyStart: Int,
        val endLine: Int,
    )

    private val OPEN_FENCE = Regex("""^---[ \t]*\r?\n""")
    private val CLOSE_FENCE = Regex("""^(?:---|\.\.\.)[ \t]*\r?$""")
    private val NUMBER_RE = Regex("""^[-+]?\d+(?:\.\d+)?$""")
    private val LIST_ITEM_RE = Regex("""^\s*-\s+(.*)$""")
    private val KV_RE = Regex("""^([^\s:#][^:]*?)\s*:(?:\s+(.*))?$""")
    private val TRAILING_COMMENT_RE = Regex("""\s+#.*$""")

    private fun scalar(raw: String): Value {
        var v = raw.trim()
        if (v.length >= 2 && ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith('\'') && v.endsWith('\'')))) {
            return Value.Str(v.substring(1, v.length - 1))
        }
        if (v == "true" || v == "false") {
            return Value.Bool(v == "true")
        }
        if (v.length < 16 && NUMBER_RE.matches(v)) {
            val d = v.toDoubleOrNull()
            if (d != null && d.isFinite()) {
                val asLong = d.toLong()
                if (d == asLong.toDouble() && kotlin.math.abs(d) < Long.MAX_VALUE.toDouble()) {
                    return Value.Num(asLong.toString())
                }
                return Value.Num(d.toString())
            }
        }
        v = v.replace(TRAILING_COMMENT_RE, "")
        return Value.Str(v)
    }

    private fun parseInlineList(raw: String): List<String> =
        raw.substring(1, raw.length - 1)
            .split(',')
            .map { scalar(it).text }
            .filter { it.isNotEmpty() }

    /** Reads front matter at the top of [src]; null when absent. */
    fun parse(src: String): Parsed? {
        if (OPEN_FENCE.find(src) == null) return null
        val lines = src.split('\n')
        var end = -1
        val limit = minOf(lines.size, 300)
        for (i in 1 until limit) {
            if (CLOSE_FENCE.matches(lines[i])) {
                end = i
                break
            }
        }
        if (end < 0) return null

        val values = LinkedHashMap<String, Value>()
        val keys = ArrayList<String>()
        var current = ""

        for (i in 1 until end) {
            val line = lines[i].removeSuffix("\r")
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

            val item = if (current.isNotEmpty()) LIST_ITEM_RE.matchEntire(line) else null
            if (item != null) {
                val prev = values[current]
                val arr = when (prev) {
                    is Value.ListVal -> prev.items.toMutableList()
                    is Value.Str -> if (prev.value.isEmpty()) mutableListOf() else mutableListOf(prev.text)
                    null -> mutableListOf()
                    else -> mutableListOf(prev.text)
                }
                arr.add(scalar(item.groupValues[1]).text)
                values[current] = Value.ListVal(arr)
                continue
            }

            val kv = KV_RE.matchEntire(line) ?: continue
            current = kv.groupValues[1].trim()
            val raw = kv.groupValues[2].trim()
            if (current !in values) keys.add(current)
            values[current] = when {
                raw.startsWith('[') && raw.endsWith(']') -> Value.ListVal(parseInlineList(raw))
                raw.isEmpty() -> Value.Str("")
                else -> scalar(raw)
            }
        }

        var bodyStart = 0
        for (i in 0..end) bodyStart += lines[i].length + 1
        val clamped = minOf(bodyStart, src.length)
        val props = keys.map { RenderProperty(it, values[it]?.text.orEmpty()) }
        return Parsed(props, clamped, end)
    }
}
