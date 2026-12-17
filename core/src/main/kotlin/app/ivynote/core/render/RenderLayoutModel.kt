package app.ivynote.core.render

/**
 * Platform-independent layout planner for [RenderDoc]:
 * resolves token lengths against the effective base font size, flattens block
 * containers while preserving nesting metadata (blockquote bars, list indents,
 * markers, checkboxes), and computes exact CSS-style collapsed vertical spacing
 * per `spec/render/README.md` §5.1.
 */
object RenderLayoutPlanner {
    data class QuoteFrame(
        val id: Int,
        /** Left x-offset (in dp from the text column start) where this quote's bar is drawn. */
        val barX: Double,
    )

    sealed interface ListMarker {
        data class Bullet(val depth: Int) : ListMarker
        data class Ordered(val number: Int) : ListMarker
        data class Task(val checked: Boolean, val index: Int) : ListMarker
    }

    sealed interface LeafKind {
        data class Properties(val items: List<RenderProperty>) : LeafKind
        data object LockedNotice : LeafKind
        data object QueryNotice : LeafKind
        data class Heading(val level: Int, val slug: String, val children: List<RenderInline>) : LeafKind
        data class Paragraph(val children: List<RenderInline>, val isTaskDone: Boolean) : LeafKind
        data class CodeBlock(val lang: String, val text: String) : LeafKind
        data class Table(
            val align: List<RenderTableAlign?>,
            val head: List<List<RenderInline>>,
            val rows: List<List<List<RenderInline>>>,
        ) : LeafKind
        data object Rule : LeafKind
        data class HtmlBlock(val text: String) : LeafKind
        data class Image(val src: String, val alt: String, val title: String?, val res: String?) : LeafKind
        data class FileCard(val name: String, val resId: String?, val href: String) : LeafKind
    }

    data class LeafBlock(
        val kind: LeafKind,
        /** Exact collapsed vertical spacing above this block in dp (0 for the first block). */
        val spaceBefore: Double,
        /** Left indentation of the text content in dp (sum of enclosing blockquotes & lists). */
        val contentIndent: Double,
        /** Active ancestor blockquotes wrapping this block (outermost first). */
        val quotes: List<QuoteFrame>,
        /** Optional list marker or task checkbox positioned to the left of this block's first line. */
        val marker: ListMarker?,
        /** X-offset from the text column start for the marker/checkbox zone. */
        val markerOriginX: Double,
    ) {
        val inBlockquote: Boolean get() = quotes.isNotEmpty()
    }

    /** Resolves a [RenderDoc] into an ordered list of leaf blocks with exact spacing and geometry. */
    fun plan(
        doc: RenderDoc,
        prose: RenderProseTokens,
        resourceKind: ((String) -> String?)? = null,
    ): List<LeafBlock> {
        val builder = Builder(prose, resourceKind)
        builder.build(doc)
        return builder.leaves
    }

    private class Builder(
        val prose: RenderProseTokens,
        val resourceKind: ((String) -> String?)?,
    ) {
        val leaves = ArrayList<LeafBlock>()
        var pendingAfter: Double? = null
        var nextQuoteId = 1

        val baseSize: Double get() = prose.base.size

        fun px(length: RenderLength, fontSize: Double? = null): Double =
            length.resolve(fontSize = fontSize ?: baseSize)

        fun build(doc: RenderDoc) {
            if (doc.locked) {
                emit(
                    kind = LeafKind.LockedNotice,
                    before = 0.0,
                    after = 0.0,
                    indent = 0.0,
                    quotes = emptyList(),
                    marker = null,
                    markerOriginX = 0.0,
                )
                return
            }

            if (!doc.properties.isNullOrEmpty()) {
                emit(
                    kind = LeafKind.Properties(doc.properties),
                    before = px(prose.properties.before),
                    after = px(prose.properties.after),
                    indent = 0.0,
                    quotes = emptyList(),
                    marker = null,
                    markerOriginX = 0.0,
                )
            }

            visitBlocks(
                blocks = doc.children,
                indent = 0.0,
                quotes = emptyList(),
                listDepth = 0,
                tightList = false,
                isTaskDone = false,
                pendingMarker = null,
                markerOriginX = 0.0,
            )
        }

        private fun enterTransparent(before: Double) {
            pendingAfter?.let { prev -> pendingAfter = maxOf(prev, before) }
        }

        private fun exitTransparent(after: Double) {
            pendingAfter?.let { prev -> pendingAfter = maxOf(prev, after) }
        }

        private fun emit(
            kind: LeafKind,
            before: Double,
            after: Double,
            indent: Double,
            quotes: List<QuoteFrame>,
            marker: ListMarker?,
            markerOriginX: Double,
        ) {
            val spaceBefore = pendingAfter?.let { prev -> maxOf(prev, before) } ?: 0.0
            leaves.add(
                LeafBlock(
                    kind = kind,
                    spaceBefore = spaceBefore,
                    contentIndent = indent,
                    quotes = quotes,
                    marker = marker,
                    markerOriginX = markerOriginX,
                ),
            )
            pendingAfter = after
        }

        private fun visitBlocks(
            blocks: List<RenderBlock>,
            indent: Double,
            quotes: List<QuoteFrame>,
            listDepth: Int,
            tightList: Boolean,
            isTaskDone: Boolean,
            pendingMarker: ListMarker?,
            markerOriginX: Double,
        ) {
            var nextMarker = pendingMarker

            for (block in blocks) {
                when (block) {
                    is RenderBlock.Heading -> {
                        val h = prose.heading(block.level)
                        val hSize = h.size?.resolve(fontSize = baseSize) ?: baseSize
                        val m = nextMarker
                        nextMarker = null
                        emit(
                            kind = LeafKind.Heading(block.level, block.slug, block.children),
                            before = px(h.before, fontSize = hSize),
                            after = px(h.after, fontSize = hSize),
                            indent = indent,
                            quotes = quotes,
                            marker = m,
                            markerOriginX = markerOriginX,
                        )
                    }

                    is RenderBlock.Paragraph -> {
                        val pBefore = if (listDepth > 0) {
                            if (tightList) 0.0 else prose.list.itemGap
                        } else {
                            px(prose.paragraph.before)
                        }
                        val pAfter = if (listDepth > 0) {
                            if (tightList) 0.0 else prose.list.itemGap
                        } else {
                            px(prose.paragraph.after)
                        }

                        val segments = splitParagraphImages(block.children)
                        for (seg in segments) {
                            val m = nextMarker
                            nextMarker = null
                            when (seg) {
                                is ParagraphSegment.Inlines -> {
                                    emit(
                                        kind = LeafKind.Paragraph(seg.runs, isTaskDone),
                                        before = pBefore,
                                        after = pAfter,
                                        indent = indent,
                                        quotes = quotes,
                                        marker = m,
                                        markerOriginX = markerOriginX,
                                    )
                                }

                                is ParagraphSegment.ImageSeg -> {
                                    val kind = seg.res?.let { resourceKind?.invoke(it) }
                                    if (seg.res != null && (kind == "file" || kind == "video" || kind == "audio")) {
                                        emit(
                                            kind = LeafKind.FileCard(seg.alt, seg.res, seg.src),
                                            before = px(prose.fileCard.before),
                                            after = px(prose.fileCard.after),
                                            indent = indent,
                                            quotes = quotes,
                                            marker = m,
                                            markerOriginX = markerOriginX,
                                        )
                                    } else if (isSupportedImageSrc(seg.src, seg.res)) {
                                        emit(
                                            kind = LeafKind.Image(seg.src, seg.alt, seg.title, seg.res),
                                            before = px(prose.image.before),
                                            after = px(prose.image.after),
                                            indent = indent,
                                            quotes = quotes,
                                            marker = m,
                                            markerOriginX = markerOriginX,
                                        )
                                    } else {
                                        // Spec §5.8: non-ivy://res / non-https images display as links
                                        val k = RenderAST.linkKind(seg.src)
                                        val label = seg.alt.ifEmpty { seg.src }
                                        emit(
                                            kind = LeafKind.Paragraph(
                                                children = listOf(
                                                    RenderInline.Link(
                                                        kind = k.kind,
                                                        href = seg.src,
                                                        id = k.id,
                                                        title = seg.title,
                                                        children = listOf(RenderInline.Text(label)),
                                                    ),
                                                ),
                                                isTaskDone = isTaskDone,
                                            ),
                                            before = pBefore,
                                            after = pAfter,
                                            indent = indent,
                                            quotes = quotes,
                                            marker = m,
                                            markerOriginX = markerOriginX,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is RenderBlock.Blockquote -> {
                        if (block.children.isEmpty()) continue
                        val qBefore = px(prose.blockquote.before)
                        val qAfter = px(prose.blockquote.after)
                        val frame = QuoteFrame(id = nextQuoteId++, barX = indent)
                        enterTransparent(before = qBefore)
                        val m = nextMarker
                        nextMarker = null
                        visitBlocks(
                            blocks = block.children,
                            indent = indent + prose.blockquote.padLeft,
                            quotes = quotes + frame,
                            listDepth = 0,
                            tightList = false,
                            isTaskDone = false,
                            pendingMarker = m,
                            markerOriginX = markerOriginX,
                        )
                        exitTransparent(after = qAfter)
                    }

                    is RenderBlock.ListBlock -> {
                        if (block.children.isEmpty()) continue
                        val lBefore = if (listDepth > 0) prose.list.nestedBefore else px(prose.list.before)
                        val lAfter = if (listDepth > 0) prose.list.nestedAfter else px(prose.list.after)
                        enterTransparent(before = lBefore)

                        val taskBox = px(prose.task.box)
                        val taskTextOffset = taskBox + prose.task.gap
                        var number = block.start ?: 1

                        for (item in block.children) {
                            enterTransparent(before = prose.list.itemGap)
                            val marker: ListMarker
                            val itemTextIndent: Double
                            val itemMarkerX = indent
                            val itemIsTaskDone: Boolean

                            if (item.task != null) {
                                marker = ListMarker.Task(checked = item.task.checked, index = item.task.index)
                                itemTextIndent = indent + taskTextOffset
                                itemIsTaskDone = item.task.checked
                            } else if (block.ordered) {
                                marker = ListMarker.Ordered(number = number)
                                itemTextIndent = indent + prose.list.indent
                                itemIsTaskDone = false
                            } else {
                                marker = ListMarker.Bullet(depth = listDepth)
                                itemTextIndent = indent + prose.list.indent
                                itemIsTaskDone = false
                            }
                            if (block.ordered) number++

                            if (item.children.isNotEmpty()) {
                                var firstBlock = true
                                for (child in item.children) {
                                    val childIsList = child is RenderBlock.ListBlock
                                    visitBlocks(
                                        blocks = listOf(child),
                                        indent = itemTextIndent,
                                        quotes = quotes,
                                        listDepth = listDepth + 1,
                                        tightList = block.tight,
                                        isTaskDone = if (childIsList) false else itemIsTaskDone,
                                        pendingMarker = if (firstBlock) marker else null,
                                        markerOriginX = itemMarkerX,
                                    )
                                    firstBlock = false
                                }
                            } else {
                                emit(
                                    kind = LeafKind.Paragraph(emptyList(), isTaskDone = itemIsTaskDone),
                                    before = 0.0,
                                    after = 0.0,
                                    indent = itemTextIndent,
                                    quotes = quotes,
                                    marker = marker,
                                    markerOriginX = itemMarkerX,
                                )
                            }

                            exitTransparent(after = prose.list.itemGap)
                        }

                        exitTransparent(after = lAfter)
                    }

                    is RenderBlock.Code -> {
                        val m = nextMarker
                        nextMarker = null
                        if (block.lang.equals("ivy-query", ignoreCase = true)) {
                            emit(
                                kind = LeafKind.QueryNotice,
                                before = px(prose.paragraph.before),
                                after = px(prose.paragraph.after),
                                indent = indent,
                                quotes = quotes,
                                marker = m,
                                markerOriginX = markerOriginX,
                            )
                        } else {
                            emit(
                                kind = LeafKind.CodeBlock(block.lang, block.text),
                                before = px(prose.codeBlock.before),
                                after = px(prose.codeBlock.after),
                                indent = indent,
                                quotes = quotes,
                                marker = m,
                                markerOriginX = markerOriginX,
                            )
                        }
                    }

                    is RenderBlock.Table -> {
                        val m = nextMarker
                        nextMarker = null
                        emit(
                            kind = LeafKind.Table(block.align, block.head, block.rows),
                            before = px(prose.table.before),
                            after = px(prose.table.after),
                            indent = indent,
                            quotes = quotes,
                            marker = m,
                            markerOriginX = markerOriginX,
                        )
                    }

                    RenderBlock.Rule -> {
                        val m = nextMarker
                        nextMarker = null
                        emit(
                            kind = LeafKind.Rule,
                            before = px(prose.rule.before),
                            after = px(prose.rule.after),
                            indent = indent,
                            quotes = quotes,
                            marker = m,
                            markerOriginX = markerOriginX,
                        )
                    }

                    is RenderBlock.Html -> {
                        val m = nextMarker
                        nextMarker = null
                        emit(
                            kind = LeafKind.HtmlBlock(block.text),
                            before = px(prose.paragraph.before),
                            after = px(prose.paragraph.after),
                            indent = indent,
                            quotes = quotes,
                            marker = m,
                            markerOriginX = markerOriginX,
                        )
                    }
                }
            }
        }

        private sealed interface ParagraphSegment {
            data class Inlines(val runs: List<RenderInline>) : ParagraphSegment
            data class ImageSeg(val src: String, val alt: String, val title: String?, val res: String?) : ParagraphSegment
        }

        private fun splitParagraphImages(inlines: List<RenderInline>): List<ParagraphSegment> {
            if (inlines.none { it is RenderInline.Image }) {
                return listOf(ParagraphSegment.Inlines(inlines))
            }
            val out = ArrayList<ParagraphSegment>()
            val buffer = ArrayList<RenderInline>()

            fun flush() {
                val hasNonBlank = buffer.any { node ->
                    if (node is RenderInline.Text) node.text.isNotBlank() else true
                }
                if (hasNonBlank) {
                    out.add(ParagraphSegment.Inlines(buffer.toList()))
                }
                buffer.clear()
            }

            for (node in inlines) {
                if (node is RenderInline.Image) {
                    flush()
                    out.add(ParagraphSegment.ImageSeg(node.src, node.alt, node.title, node.res))
                } else {
                    buffer.add(node)
                }
            }
            flush()
            return if (out.isEmpty()) listOf(ParagraphSegment.Inlines(emptyList())) else out
        }

        private fun isSupportedImageSrc(src: String, res: String?): Boolean =
            res != null || src.startsWith("https://", ignoreCase = true)
    }
}
