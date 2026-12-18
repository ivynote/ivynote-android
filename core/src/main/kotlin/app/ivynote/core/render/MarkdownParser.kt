package app.ivynote.core.render

import app.ivynote.core.Links
import app.ivynote.core.NoteLock
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import java.util.Locale

/**
 * Parses Ivynote Markdown into AST v1 ([RenderDoc]), applying every
 * normalization rule in `spec/render/README.md` §2.4.
 * Pure, stateless, and thread-safe for background parsing of large notes.
 */
object MarkdownParser {
    private val parser: Parser = Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
            ),
        )
        .build()

    // The same parser with block source positions, for [taskLines].
    private val spanParser: Parser = Parser.builder()
        .extensions(
            listOf(
                TablesExtension.create(),
                StrikethroughExtension.create(),
                TaskListItemsExtension.create(),
            ),
        )
        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
        .build()

    private val WIKI_RE = Regex("""\[\[([^\[\]\n]+?)\]\]""")
    private val HIGHLIGHT_STRICT_RE = Regex("""==([^=\n]+)==""")
    private val BARE_URL_RE = Regex("""https?://[^\s<>()]+""")
    private val DUE_RE = Regex(
        """📅\uFE0F?\s*(\d{4}-\d{2}-\d{2})(?:[ T](\d{1,2}:\d{2}))?|🔁\uFE0F?\s*(every(?:\s+\d{1,3})?\s+(?:weekday|day|week|month|year)s?)|✅\uFE0F?\s*(\d{4}-\d{2}-\d{2})""",
        RegexOption.IGNORE_CASE,
    )
    private val WHITESPACE_RE = Regex("""\s+""")
    private val TRAILING_URL_PUNCT = setOf('?', '!', '.', ',', ':', '*', '_', '~')
    private val URL_BOUNDARY_CHARS = setOf('(', '[', '{', '"', '\'', '*', '_', '<')

    private class Context {
        var taskIndex: Int = 0
    }

    /** Parses a note body into [RenderDoc]. */
    fun parse(src: String): RenderDoc {
        if (NoteLock.isEncrypted(src)) {
            return RenderDoc(version = RenderAST.VERSION, locked = true, properties = null, children = emptyList())
        }

        val fm = Frontmatter.parse(src)
        val rawBody = if (fm != null) src.substring(fm.bodyStart) else src
        val normalized = rawBody.replace("\r\n", "\n").replace("\r", "\n")

        val docNode = parser.parse(normalized)
        val ctx = Context()
        val blocks = convertBlocks(docNode, ctx)
        val properties = fm?.properties?.takeIf { it.isNotEmpty() }
        return RenderDoc(
            version = RenderAST.VERSION,
            locked = false,
            properties = properties,
            children = blocks,
        )
    }

    /**
     * The 0-based source line of each task, in `index` order (spec §2.4.7).
     * Lines count from the top of the whole note, front matter included, so a
     * toggle by index edits the line the AST numbered and not the n-th line
     * that merely looks like a task (in an HTML block, a nested fence or a
     * paragraph).
     */
    fun taskLines(src: String): List<Int> {
        if (NoteLock.isEncrypted(src)) return emptyList()
        val text = src.replace("\r\n", "\n").replace("\r", "\n")
        val fm = Frontmatter.parse(text)
        val offset = if (fm != null) text.substring(0, fm.bodyStart).count { it == '\n' } else 0
        val body = if (fm != null) text.substring(fm.bodyStart) else text
        val out = ArrayList<Int>()
        // Pre-order, as convertListItems numbers a task before its subtasks.
        fun walk(node: Node) {
            for (child in childrenOf(node)) {
                if (child is ListItem && findTaskMarker(child) != null) {
                    out.add(offset + (child.sourceSpans.firstOrNull()?.lineIndex ?: continue))
                }
                walk(child)
            }
        }
        walk(spanParser.parse(body))
        return out
    }

    private fun childrenOf(parent: Node): List<Node> {
        val out = ArrayList<Node>()
        var cur = parent.firstChild
        while (cur != null) {
            out.add(cur)
            cur = cur.next
        }
        return out
    }

    // --- Block conversion ---

    private fun convertBlocks(parent: Node, ctx: Context): List<RenderBlock> {
        val out = ArrayList<RenderBlock>()
        for (child in childrenOf(parent)) {
            when (child) {
                is Heading -> {
                    val inlines = convertInlines(child, insideLink = false)
                    val slug = RenderAST.slug(RenderAST.plainText(inlines))
                    out.add(RenderBlock.Heading(level = child.level.coerceIn(1, 6), slug = slug, children = inlines))
                }

                is Paragraph -> {
                    out.add(RenderBlock.Paragraph(children = convertInlines(child, insideLink = false)))
                }

                is BlockQuote -> {
                    out.add(RenderBlock.Blockquote(children = convertBlocks(child, ctx)))
                }

                is BulletList -> {
                    val items = convertListItems(child, ctx)
                    out.add(RenderBlock.ListBlock(ordered = false, start = null, tight = child.isTight, children = items))
                }

                is OrderedList -> {
                    val items = convertListItems(child, ctx)
                    val start = child.markerStartNumber ?: 1
                    out.add(RenderBlock.ListBlock(ordered = true, start = start, tight = child.isTight, children = items))
                }

                is FencedCodeBlock -> {
                    val info = (child.info ?: "").trim()
                    val lang = if (info.isEmpty()) "" else info.split(WHITESPACE_RE, limit = 2)[0]
                    val text = (child.literal ?: "").trimEnd('\n')
                    out.add(RenderBlock.Code(lang = lang, text = text))
                }

                is IndentedCodeBlock -> {
                    val text = (child.literal ?: "").trimEnd('\n')
                    out.add(RenderBlock.Code(lang = "", text = text))
                }

                is TableBlock -> {
                    out.add(convertTable(child))
                }

                is ThematicBreak -> {
                    out.add(RenderBlock.Rule)
                }

                is HtmlBlock -> {
                    val text = (child.literal ?: "").trimEnd('\n')
                    out.add(RenderBlock.Html(text = text))
                }
            }
        }
        return out
    }

    private fun convertListItems(listNode: Node, ctx: Context): List<RenderListItem> {
        val out = ArrayList<RenderListItem>()
        for (node in childrenOf(listNode)) {
            val item = node as? ListItem ?: continue
            val taskMarker = findTaskMarker(item)
            val taskInfo = if (taskMarker != null) {
                RenderTaskInfo(checked = taskMarker.isChecked, index = ctx.taskIndex++)
            } else {
                null
            }
            var blocks = convertBlocks(item, ctx)
            if (taskInfo != null) {
                blocks = blocks.map { b ->
                    if (b is RenderBlock.Paragraph) {
                        RenderBlock.Paragraph(extractDues(b.children))
                    } else {
                        b
                    }
                }
            }
            out.add(RenderListItem(task = taskInfo, children = blocks))
        }
        return out
    }

    private fun findTaskMarker(item: ListItem): TaskListItemMarker? {
        val first = item.firstChild ?: return null
        if (first is TaskListItemMarker) return first
        if (first is Paragraph) {
            val pFirst = first.firstChild
            if (pFirst is TaskListItemMarker) return pFirst
        }
        return null
    }

    private fun convertTable(table: TableBlock): RenderBlock.Table {
        val align = ArrayList<RenderTableAlign?>()
        val head = ArrayList<List<RenderInline>>()
        val rows = ArrayList<List<List<RenderInline>>>()

        for (section in childrenOf(table)) {
            when (section) {
                is TableHead -> {
                    val headerRow = childrenOf(section).firstOrNull { it is TableRow } as? TableRow
                    if (headerRow != null) {
                        for (cellNode in childrenOf(headerRow)) {
                            val cell = cellNode as? TableCell ?: continue
                            align.add(
                                when (cell.alignment) {
                                    TableCell.Alignment.LEFT -> RenderTableAlign.LEFT
                                    TableCell.Alignment.CENTER -> RenderTableAlign.CENTER
                                    TableCell.Alignment.RIGHT -> RenderTableAlign.RIGHT
                                    null -> null
                                },
                            )
                            head.add(convertInlines(cell, insideLink = false))
                        }
                    }
                }

                is TableBody -> {
                    for (rowNode in childrenOf(section)) {
                        val row = rowNode as? TableRow ?: continue
                        val rowCells = ArrayList<List<RenderInline>>()
                        for (cellNode in childrenOf(row)) {
                            val cell = cellNode as? TableCell ?: continue
                            rowCells.add(convertInlines(cell, insideLink = false))
                        }
                        rows.add(rowCells)
                    }
                }
            }
        }
        return RenderBlock.Table(align = align, head = head, rows = rows)
    }

    // --- Inline conversion ---

    private fun convertInlines(parent: Node, insideLink: Boolean): List<RenderInline> {
        val out = ArrayList<RenderInline>()
        var skipLeadingSpaceAfterCheckbox = false
        for (child in childrenOf(parent)) {
            when (child) {
                is TaskListItemMarker -> {
                    // TaskListItemsExtension puts TaskListItemMarker at the start of the
                    // paragraph; consume the single space separating `[ ] ` from the text.
                    skipLeadingSpaceAfterCheckbox = true
                }

                is Text -> {
                    var literal = child.literal ?: ""
                    if (skipLeadingSpaceAfterCheckbox) {
                        skipLeadingSpaceAfterCheckbox = false
                        if (literal.startsWith(' ')) literal = literal.substring(1)
                    }
                    out.addAll(expandCustomInlines(literal, expandBareUrls = !insideLink))
                }

                is SoftLineBreak -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Text("\n"))
                }

                is HardLineBreak -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Break)
                }

                is StrongEmphasis -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Strong(convertInlines(child, insideLink)))
                }

                is Emphasis -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Em(convertInlines(child, insideLink)))
                }

                is Strikethrough -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Del(convertInlines(child, insideLink)))
                }

                is Code -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Code(child.literal ?: ""))
                }

                is HtmlInline -> {
                    skipLeadingSpaceAfterCheckbox = false
                    out.add(RenderInline.Html(child.literal ?: ""))
                }

                is Link -> {
                    skipLeadingSpaceAfterCheckbox = false
                    val href = child.destination ?: ""
                    val kindInfo = RenderAST.linkKind(href)
                    val title = child.title?.takeIf { it.isNotEmpty() }
                    val kids = convertInlines(child, insideLink = true)
                    out.add(
                        RenderInline.Link(
                            kind = kindInfo.kind,
                            href = href,
                            id = kindInfo.id,
                            title = title,
                            children = kids,
                        ),
                    )
                }

                is Image -> {
                    skipLeadingSpaceAfterCheckbox = false
                    val src = child.destination ?: ""
                    val kindInfo = RenderAST.linkKind(src)
                    val alt = RenderAST.plainText(convertInlines(child, insideLink = true))
                    val title = child.title?.takeIf { it.isNotEmpty() }
                    val res = if (kindInfo.kind == RenderLinkKind.RES) kindInfo.id else null
                    out.add(RenderInline.Image(src = src, alt = alt, title = title, res = res))
                }
            }
        }
        return mergeAdjacentText(out)
    }

    /**
     * Splits `[[wiki]]`, `==mark==`, and GFM extended bare URL autolinks out of
     * plain text nodes, preserving order and leaving code spans untouched.
     */
    private fun expandCustomInlines(text: String, expandBareUrls: Boolean): List<RenderInline> {
        if (text.isEmpty()) return emptyList()
        val hasWiki = text.contains("[[")
        val hasMark = text.contains("==")
        val hasUrl = expandBareUrls && (text.contains("http://") || text.contains("https://"))
        if (!hasWiki && !hasMark && !hasUrl) {
            return listOf(RenderInline.Text(text))
        }

        val out = ArrayList<RenderInline>()
        var cursor = 0

        while (cursor < text.length) {
            var bestStart = Int.MAX_VALUE
            var bestEnd = -1
            var bestKind = 0 // 1 = wiki, 2 = mark, 3 = bare url
            var bestCapture = ""

            if (hasWiki) {
                val m = WIKI_RE.find(text, cursor)
                if (m != null && m.range.first < bestStart) {
                    bestStart = m.range.first
                    bestEnd = m.range.last + 1
                    bestKind = 1
                    bestCapture = m.groupValues[1]
                }
            }

            if (hasMark) {
                val m = HIGHLIGHT_STRICT_RE.find(text, cursor)
                if (m != null && m.range.first < bestStart) {
                    bestStart = m.range.first
                    bestEnd = m.range.last + 1
                    bestKind = 2
                    bestCapture = m.groupValues[1]
                }
            }

            if (hasUrl) {
                var searchFrom = cursor
                while (searchFrom < text.length) {
                    val m = BARE_URL_RE.find(text, searchFrom) ?: break
                    if (m.range.first >= bestStart) break
                    val validBoundary = if (m.range.first == 0) {
                        true
                    } else {
                        val prev = text[m.range.first - 1]
                        prev.isWhitespace() || prev in URL_BOUNDARY_CHARS
                    }
                    if (validBoundary) {
                        val trimmed = trimTrailingUrlPunctuation(text, m.range.first, m.range.last + 1)
                        if (trimmed > m.range.first) {
                            bestStart = m.range.first
                            bestEnd = trimmed
                            bestKind = 3
                            bestCapture = text.substring(m.range.first, trimmed)
                            break
                        }
                    }
                    searchFrom = m.range.last + 1
                }
            }

            if (bestKind == 0) {
                out.add(RenderInline.Text(text.substring(cursor)))
                break
            }

            if (bestStart > cursor) {
                out.add(RenderInline.Text(text.substring(cursor, bestStart)))
            }

            when (bestKind) {
                1 -> {
                    val w = Links.parseWiki(bestCapture)
                    out.add(
                        RenderInline.Wiki(
                            target = w.target,
                            heading = w.heading?.takeIf { it.isNotEmpty() },
                            alias = w.alias?.takeIf { it.isNotEmpty() },
                        ),
                    )
                }

                2 -> {
                    out.add(RenderInline.Mark(bestCapture))
                }

                3 -> {
                    val k = RenderAST.linkKind(bestCapture)
                    out.add(
                        RenderInline.Link(
                            kind = k.kind,
                            href = bestCapture,
                            id = k.id,
                            title = null,
                            children = listOf(RenderInline.Text(bestCapture)),
                        ),
                    )
                }
            }

            cursor = bestEnd
        }

        return out
    }

    /** GFM §6.9 extended autolink trailing punctuation trimming (`?!.,:*_~`). */
    private fun trimTrailingUrlPunctuation(s: String, start: Int, endExclusive: Int): Int {
        var end = endExclusive
        while (end > start && s[end - 1] in TRAILING_URL_PUNCT) {
            end--
        }
        return end
    }

    private fun mergeAdjacentText(nodes: List<RenderInline>): List<RenderInline> {
        val out = ArrayList<RenderInline>(nodes.size)
        for (node in nodes) {
            if (node is RenderInline.Text) {
                if (node.text.isEmpty()) continue
                val prev = out.lastOrNull()
                if (prev is RenderInline.Text) {
                    out[out.lastIndex] = RenderInline.Text(prev.text + node.text)
                } else {
                    out.add(node)
                }
            } else {
                out.add(node)
            }
        }
        return out
    }

    /** Extracts task due/repeat/done markers from direct paragraph text of task items (spec §2.4 rule 8). */
    private fun extractDues(nodes: List<RenderInline>): List<RenderInline> {
        val out = ArrayList<RenderInline>(nodes.size)
        for (node in nodes) {
            if (node !is RenderInline.Text) {
                out.add(node)
                continue
            }
            val text = node.text
            if (!text.contains("📅") && !text.contains("🔁") && !text.contains("✅")) {
                out.add(node)
                continue
            }
            var cursor = 0
            for (m in DUE_RE.findAll(text)) {
                if (m.range.first > cursor) {
                    out.add(RenderInline.Text(text.substring(cursor, m.range.first)))
                }
                val date = m.groupValues[1]
                val time = m.groupValues[2]
                val repeat = m.groupValues[3]
                val doneDate = m.groupValues[4]
                when {
                    date.isNotEmpty() -> out.add(
                        RenderInline.Due(
                            kind = RenderDueKind.DATE,
                            date = date,
                            time = time.ifEmpty { null },
                        ),
                    )

                    repeat.isNotEmpty() -> out.add(
                        RenderInline.Due(
                            kind = RenderDueKind.REPEAT,
                            rule = repeat.lowercase(Locale.ROOT).replace(WHITESPACE_RE, " "),
                        ),
                    )

                    else -> out.add(
                        RenderInline.Due(
                            kind = RenderDueKind.DONE,
                            date = doneDate,
                        ),
                    )
                }
                cursor = m.range.last + 1
            }
            if (cursor < text.length) {
                out.add(RenderInline.Text(text.substring(cursor)))
            }
        }
        return mergeAdjacentText(out)
    }
}
