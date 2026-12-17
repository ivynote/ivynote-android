package app.ivynote.core.render

import app.ivynote.core.L10n
import app.ivynote.core.Strings
import app.ivynote.core.Tasks
import java.time.LocalDate

/**
 * Renders a [RenderDoc] AST to clean, self-contained HTML for rich-text
 * clipboard copy without needing a WebView.
 */
object MarkdownHTMLRenderer {
    data class Options(
        val strings: Strings = L10n.s,
        val today: LocalDate = LocalDate.now(),
        val resourceKind: ((String) -> String?)? = null,
    )

    fun render(markdown: String, options: Options = Options()): String =
        render(MarkdownParser.parse(markdown), options)

    fun render(doc: RenderDoc, options: Options = Options()): String {
        if (doc.locked) {
            return "<p>🔒 ${escape(options.strings.lockedNoteNotice)}</p>"
        }
        val sb = StringBuilder()
        if (!doc.properties.isNullOrEmpty()) {
            sb.append("<dl>")
            for (p in doc.properties) {
                sb.append("<div><dt>").append(escape(p.key)).append("</dt><dd>").append(escape(p.value)).append("</dd></div>")
            }
            sb.append("</dl>\n")
        }
        renderBlocks(doc.children, options, isTaskDone = false, out = sb)
        return sb.toString()
    }

    private fun renderBlocks(blocks: List<RenderBlock>, options: Options, isTaskDone: Boolean, out: StringBuilder) {
        for (block in blocks) {
            when (block) {
                is RenderBlock.Heading -> {
                    out.append("<h").append(block.level).append(" id=\"").append(escape(block.slug)).append("\">")
                    renderInlines(block.children, options, isTaskDone = false, out = out)
                    out.append("</h").append(block.level).append(">\n")
                }

                is RenderBlock.Paragraph -> {
                    out.append("<p>")
                    renderInlines(block.children, options, isTaskDone = isTaskDone, out = out)
                    out.append("</p>\n")
                }

                is RenderBlock.Blockquote -> {
                    out.append("<blockquote>\n")
                    renderBlocks(block.children, options, isTaskDone = false, out = out)
                    out.append("</blockquote>\n")
                }

                is RenderBlock.ListBlock -> {
                    val tag = if (block.ordered) "ol" else "ul"
                    val startAttr = if (block.ordered && (block.start ?: 1) != 1) " start=\"${block.start}\"" else ""
                    out.append("<").append(tag).append(startAttr).append(">\n")
                    for (item in block.children) {
                        out.append("<li>")
                        val task = item.task
                        if (task != null) {
                            out.append("<input type=\"checkbox\"")
                            if (task.checked) out.append(" checked")
                            out.append(" disabled> ")
                        }
                        val first = item.children.firstOrNull()
                        if (block.tight && item.children.size == 1 && first is RenderBlock.Paragraph) {
                            val inner = StringBuilder()
                            renderInlines(first.children, options, isTaskDone = task?.checked == true, out = inner)
                            if (task?.checked == true) {
                                out.append("<del>").append(inner).append("</del>")
                            } else {
                                out.append(inner)
                            }
                        } else {
                            for (child in item.children) {
                                val childIsList = child is RenderBlock.ListBlock
                                renderBlocks(
                                    listOf(child),
                                    options,
                                    isTaskDone = if (childIsList) false else (task?.checked == true),
                                    out = out,
                                )
                            }
                        }
                        out.append("</li>\n")
                    }
                    out.append("</").append(tag).append(">\n")
                }

                is RenderBlock.Code -> {
                    if (block.lang.equals("ivy-query", ignoreCase = true)) {
                        out.append("<p>").append(escape(options.strings.queryNoteNotice)).append("</p>\n")
                    } else {
                        val cls = if (block.lang.isEmpty()) "" else " class=\"language-${escape(block.lang)}\""
                        out.append("<pre><code").append(cls).append(">").append(escape(block.text)).append("</code></pre>\n")
                    }
                }

                is RenderBlock.Table -> {
                    out.append("<table><thead><tr>")
                    block.head.forEachIndexed { i, cell ->
                        val attr = block.align.getOrNull(i)?.let { " align=\"${it.wire}\"" }.orEmpty()
                        out.append("<th").append(attr).append(">")
                        renderInlines(cell, options, isTaskDone = false, out = out)
                        out.append("</th>")
                    }
                    out.append("</tr></thead><tbody>")
                    for (row in block.rows) {
                        out.append("<tr>")
                        row.forEachIndexed { i, cell ->
                            val attr = block.align.getOrNull(i)?.let { " align=\"${it.wire}\"" }.orEmpty()
                            out.append("<td").append(attr).append(">")
                            renderInlines(cell, options, isTaskDone = false, out = out)
                            out.append("</td>")
                        }
                        out.append("</tr>")
                    }
                    out.append("</tbody></table>\n")
                }

                RenderBlock.Rule -> out.append("<hr>\n")

                is RenderBlock.Html -> out.append("<p>").append(escape(block.text)).append("</p>\n")
            }
        }
    }

    private fun renderInlines(inlines: List<RenderInline>, options: Options, isTaskDone: Boolean, out: StringBuilder) {
        for (node in inlines) {
            when (node) {
                is RenderInline.Text -> out.append(escape(node.text.replace('\n', ' ')))
                is RenderInline.Strong -> {
                    out.append("<strong>")
                    renderInlines(node.children, options, isTaskDone, out)
                    out.append("</strong>")
                }
                is RenderInline.Em -> {
                    out.append("<em>")
                    renderInlines(node.children, options, isTaskDone, out)
                    out.append("</em>")
                }
                is RenderInline.Del -> {
                    out.append("<del>")
                    renderInlines(node.children, options, isTaskDone, out)
                    out.append("</del>")
                }
                is RenderInline.Mark -> out.append("<mark>").append(escape(node.text)).append("</mark>")
                is RenderInline.Code -> out.append("<code>").append(escape(node.text)).append("</code>")
                RenderInline.Break -> out.append("<br>")
                is RenderInline.Html -> {
                    if (RenderAST.isLineBreakHtml(node.text)) out.append("<br>") else out.append(escape(node.text))
                }
                is RenderInline.Link -> {
                    val inner = StringBuilder()
                    renderInlines(node.children, options, isTaskDone, inner)
                    val titleAttr = node.title?.let { " title=\"${escape(it)}\"" }.orEmpty()
                    when (node.kind) {
                        RenderLinkKind.UNSAFE -> out.append(inner)
                        RenderLinkKind.RES -> out.append("<a href=\"").append(escape(node.href)).append("\"").append(titleAttr).append(">📎 ").append(inner).append("</a>")
                        RenderLinkKind.URL, RenderLinkKind.NOTE, RenderLinkKind.OTHER ->
                            out.append("<a href=\"").append(escape(node.href)).append("\"").append(titleAttr).append(">").append(inner).append("</a>")
                    }
                }
                is RenderInline.Wiki -> {
                    val label = node.alias?.ifEmpty { null } ?: node.target
                    out.append(escape(label))
                }
                is RenderInline.Image -> {
                    val kind = node.res?.let { options.resourceKind?.invoke(it) }
                    if (node.res != null && (kind == "file" || kind == "video" || kind == "audio")) {
                        val name = node.alt.ifEmpty { options.strings.attachmentFallbackName }
                        out.append("<span>📎 ").append(escape(name)).append("</span>")
                    } else {
                        val titleAttr = node.title?.let { " title=\"${escape(it)}\"" }.orEmpty()
                        out.append("<img src=\"").append(escape(node.src)).append("\" alt=\"").append(escape(node.alt)).append("\"").append(titleAttr).append(">")
                    }
                }
                is RenderInline.Due -> {
                    when (node.kind) {
                        RenderDueKind.DATE -> {
                            val label = node.date?.let { Tasks.parseDue(it, node.time) }
                                ?.let { options.strings.describeDue(it, options.today) }
                                ?: node.date.orEmpty()
                            out.append("<span>📅 ").append(escape(label)).append("</span>")
                        }
                        RenderDueKind.REPEAT -> {
                            val label = node.rule?.let { Tasks.parseRepeat(it) }
                                ?.let { options.strings.describeRepeat(it) }
                                ?: node.rule.orEmpty()
                            out.append("<span>🔁 ").append(escape(label)).append("</span>")
                        }
                        RenderDueKind.DONE -> {
                            val label = node.date?.let { Tasks.parseDue(it, null) }
                                ?.let { options.strings.describeDue(it, options.today) }
                                ?: node.date.orEmpty()
                            out.append("<span>✅ ").append(escape(label)).append("</span>")
                        }
                    }
                }
            }
        }
    }

    private fun escape(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
