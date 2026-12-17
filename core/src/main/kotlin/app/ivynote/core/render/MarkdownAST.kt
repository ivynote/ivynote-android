package app.ivynote.core.render

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Ivynote Markdown AST v1 (`spec/render/README.md` §2).
 * Pure JVM data model with zero Android/UI dependencies.
 */
object RenderAST {
    const val VERSION = 1

    private val RES_RE = Regex("""^ivy://res/([A-Za-z0-9_-]{8,64})$""")
    private val NOTE_RE = Regex("""^ivy://note/([A-Za-z0-9_-]{8,64})$""")
    private val URL_SCHEME_RE = Regex("""^(?:https?:|mailto:|tel:)""", RegexOption.IGNORE_CASE)
    private val ANY_SCHEME_RE = Regex("""^[a-z][a-z0-9+.-]*:""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_RE = Regex("""<[^>]+>""")
    private val SLUG_DROP_RE = Regex("""[^\p{L}\p{N}\s-]""")
    private val WHITESPACE_RUN_RE = Regex("""\s+""")
    private val BR_HTML_RE = Regex("""^<br\s*/?>$""", RegexOption.IGNORE_CASE)

    data class LinkClassification(val kind: RenderLinkKind, val id: String? = null)

    /** Classifies a link href per spec §2.3. */
    fun linkKind(href: String): LinkClassification {
        NOTE_RE.matchEntire(href)?.let { return LinkClassification(RenderLinkKind.NOTE, it.groupValues[1]) }
        RES_RE.matchEntire(href)?.let { return LinkClassification(RenderLinkKind.RES, it.groupValues[1]) }
        if (URL_SCHEME_RE.containsMatchIn(href)) return LinkClassification(RenderLinkKind.URL)
        if (ANY_SCHEME_RE.containsMatchIn(href)) return LinkClassification(RenderLinkKind.UNSAFE)
        return LinkClassification(RenderLinkKind.OTHER)
    }

    /** Plain text of inline nodes: the heading slug source and image alt text. */
    fun plainText(nodes: List<RenderInline>): String {
        val sb = StringBuilder()
        for (node in nodes) {
            when (node) {
                is RenderInline.Text -> sb.append(node.text)
                is RenderInline.Code -> sb.append(node.text)
                is RenderInline.Mark -> sb.append(node.text)
                is RenderInline.Strong -> sb.append(plainText(node.children))
                is RenderInline.Em -> sb.append(plainText(node.children))
                is RenderInline.Del -> sb.append(plainText(node.children))
                is RenderInline.Link -> sb.append(plainText(node.children))
                is RenderInline.Wiki -> sb.append(node.alias?.ifEmpty { null } ?: node.target)
                is RenderInline.Image -> sb.append(node.alt)
                RenderInline.Break -> sb.append('\n')
                is RenderInline.Html, is RenderInline.Due -> Unit
            }
        }
        return sb.toString()
    }

    /** Heading anchor slug per spec §2.4 rule 9. */
    fun slug(text: String): String = text
        .lowercase(Locale.ROOT)
        .trim()
        .replace(HTML_TAG_RE, "")
        .replace(SLUG_DROP_RE, "")
        .replace(WHITESPACE_RUN_RE, "-")

    /** Whether an inline HTML node is a `<br>` line break per spec §5.4. */
    fun isLineBreakHtml(html: String): Boolean = BR_HTML_RE.matches(html.trim())
}

enum class RenderLinkKind(val wire: String) {
    URL("url"),
    NOTE("note"),
    RES("res"),
    OTHER("other"),
    UNSAFE("unsafe"),
}

enum class RenderTableAlign(val wire: String) {
    LEFT("left"),
    CENTER("center"),
    RIGHT("right"),
}

enum class RenderDueKind(val wire: String) {
    DATE("date"),
    REPEAT("repeat"),
    DONE("done"),
}

data class RenderProperty(val key: String, val value: String) {
    fun toJsonElement(): JsonObject = buildJsonObject {
        put("key", key)
        put("value", value)
    }
}

data class RenderTaskInfo(val checked: Boolean, val index: Int) {
    fun toJsonElement(): JsonObject = buildJsonObject {
        put("checked", checked)
        put("index", index)
    }
}

data class RenderListItem(
    val task: RenderTaskInfo? = null,
    val children: List<RenderBlock>,
) {
    fun toJsonElement(): JsonObject = buildJsonObject {
        put("type", "item")
        if (task != null) put("task", task.toJsonElement())
        put("children", JsonArray(children.map { it.toJsonElement() }))
    }
}

sealed interface RenderInline {
    fun toJsonElement(): JsonObject

    data class Text(val text: String) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "text")
            put("text", text)
        }
    }

    data class Strong(val children: List<RenderInline>) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "strong")
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Em(val children: List<RenderInline>) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "em")
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Del(val children: List<RenderInline>) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "del")
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Mark(val text: String) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "mark")
            put("text", text)
        }
    }

    data class Code(val text: String) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "code")
            put("text", text)
        }
    }

    data object Break : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "break")
        }
    }

    data class Html(val text: String) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "html")
            put("text", text)
        }
    }

    data class Link(
        val kind: RenderLinkKind,
        val href: String,
        val id: String? = null,
        val title: String? = null,
        val children: List<RenderInline>,
    ) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "link")
            put("kind", kind.wire)
            put("href", href)
            if (id != null) put("id", id)
            if (title != null) put("title", title)
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Wiki(
        val target: String,
        val heading: String? = null,
        val alias: String? = null,
    ) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "wiki")
            put("target", target)
            if (heading != null) put("heading", heading)
            if (alias != null) put("alias", alias)
        }
    }

    data class Image(
        val src: String,
        val alt: String,
        val title: String? = null,
        val res: String? = null,
    ) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "image")
            put("src", src)
            put("alt", alt)
            if (title != null) put("title", title)
            if (res != null) put("res", res)
        }
    }

    data class Due(
        val kind: RenderDueKind,
        val date: String? = null,
        val time: String? = null,
        val rule: String? = null,
    ) : RenderInline {
        override fun toJsonElement() = buildJsonObject {
            put("type", "due")
            put("kind", kind.wire)
            if (date != null) put("date", date)
            if (time != null) put("time", time)
            if (rule != null) put("rule", rule)
        }
    }
}

sealed interface RenderBlock {
    fun toJsonElement(): JsonObject

    data class Heading(
        val level: Int,
        val slug: String,
        val children: List<RenderInline>,
    ) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "heading")
            put("level", level)
            put("slug", slug)
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Paragraph(val children: List<RenderInline>) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "paragraph")
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Blockquote(val children: List<RenderBlock>) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "blockquote")
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class ListBlock(
        val ordered: Boolean,
        val start: Int? = null,
        val tight: Boolean,
        val children: List<RenderListItem>,
    ) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "list")
            put("ordered", ordered)
            if (ordered) put("start", start ?: 1)
            put("tight", tight)
            put("children", JsonArray(children.map { it.toJsonElement() }))
        }
    }

    data class Code(val lang: String, val text: String) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "code")
            put("lang", lang)
            put("text", text)
        }
    }

    data class Table(
        val align: List<RenderTableAlign?>,
        val head: List<List<RenderInline>>,
        val rows: List<List<List<RenderInline>>>,
    ) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "table")
            put("align", buildJsonArray {
                for (a in align) add(if (a == null) JsonNull else JsonPrimitive(a.wire))
            })
            put("head", buildJsonArray {
                for (cell in head) add(JsonArray(cell.map { it.toJsonElement() }))
            })
            put("rows", buildJsonArray {
                for (row in rows) {
                    add(buildJsonArray {
                        for (cell in row) add(JsonArray(cell.map { it.toJsonElement() }))
                    })
                }
            })
        }
    }

    data object Rule : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "rule")
        }
    }

    data class Html(val text: String) : RenderBlock {
        override fun toJsonElement() = buildJsonObject {
            put("type", "html")
            put("text", text)
        }
    }
}

data class RenderDoc(
    val version: Int = RenderAST.VERSION,
    val locked: Boolean = false,
    val properties: List<RenderProperty>? = null,
    val children: List<RenderBlock>,
) {
    fun toJsonElement(): JsonElement = buildJsonObject {
        put("type", "doc")
        put("version", version)
        if (locked) put("locked", true)
        if (!properties.isNullOrEmpty()) {
            put("properties", JsonArray(properties.map { it.toJsonElement() }))
        }
        put("children", JsonArray(children.map { it.toJsonElement() }))
    }
}
