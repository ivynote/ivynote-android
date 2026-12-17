package app.ivynote.android.render

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ivynote.core.Strings
import app.ivynote.core.Tasks
import app.ivynote.core.render.RenderAST
import app.ivynote.core.render.RenderDueKind
import app.ivynote.core.render.RenderFontFamily
import app.ivynote.core.render.RenderInline
import app.ivynote.core.render.RenderLinkKind
import app.ivynote.core.render.RenderPalette
import app.ivynote.core.render.RenderProseTokens
import app.ivynote.core.render.RenderUnderlineStyle
import java.time.LocalDate
import kotlin.math.ceil

internal data class InlineStyleContext(
    val fontFamily: RenderFontFamily,
    val fontSizeSp: Double,
    val fontWeight: Int,
    val italic: Boolean,
    val strike: Boolean,
    val color: Color,
    val lineHeightMultiplier: Double,
    val isTaskDone: Boolean,
)

internal data class InlineBoxSpan(
    val start: Int,
    val end: Int,
    val fontSizeSp: Double,
    val background: Color,
    val radiusDp: Float,
    val expandXDp: Float,
    val padYDp: Float,
)

internal data class LinkUnderlineSpan(
    val start: Int,
    val end: Int,
    val color: Color,
    val thicknessDp: Float,
    val offsetDp: Float,
    val dashed: Boolean,
)

internal data class BuiltInlineText(
    val text: AnnotatedString,
    val inlineContent: Map<String, InlineTextContent>,
    val boxes: List<InlineBoxSpan>,
    val underlines: List<LinkUnderlineSpan>,
)

/**
 * Renders a list of [RenderInline] nodes as a single Compose [Text] with:
 * - [AnnotatedString] spans & [LinkAnnotation.Clickable] for accessible, selectable links
 * - Custom [drawBehind] rounded pills for inline code and `==mark==`
 * - Custom [drawWithContent] solid (`ivy/0.3`) and dashed (`muted`) underlines at exact offset
 * - Measured [InlineTextContent] pills for `due` chips and `res` file cards
 */
@Composable
internal fun StyledInlineText(
    inlines: List<RenderInline>,
    styleContext: InlineStyleContext,
    prose: RenderProseTokens,
    palette: RenderPalette,
    strings: Strings,
    today: LocalDate,
    callbacks: RenderCallbacks,
    onFragmentClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()

    val built = remember(inlines, styleContext, prose, palette, strings, today, callbacks, density.density, density.fontScale) {
        buildInlineText(
            inlines = inlines,
            baseStyle = styleContext,
            prose = prose,
            palette = palette,
            strings = strings,
            today = today,
            callbacks = callbacks,
            onFragmentClick = onFragmentClick,
            density = density,
            measurer = measurer,
        )
    }

    var layoutResult by remember(built.text) { mutableStateOf<TextLayoutResult?>(null) }
    val textStyle = TextStyle(
        fontFamily = RenderFonts.resolve(styleContext.fontFamily),
        fontSize = styleContext.fontSizeSp.sp,
        fontWeight = FontWeight(styleContext.fontWeight),
        fontStyle = if (styleContext.italic) FontStyle.Italic else FontStyle.Normal,
        color = styleContext.color,
        lineHeight = (styleContext.fontSizeSp * styleContext.lineHeightMultiplier).sp,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None,
        ),
        textAlign = textAlign,
    )

    Text(
        text = built.text,
        inlineContent = built.inlineContent,
        style = textStyle,
        onTextLayout = { layoutResult = it },
        modifier = modifier
            .drawBehind {
                val layout = layoutResult ?: return@drawBehind
                for (box in built.boxes) {
                    drawInlineBox(layout, box)
                }
            }
            .drawWithContent {
                drawContent()
                val layout = layoutResult ?: return@drawWithContent
                for (u in built.underlines) {
                    drawLinkUnderline(layout, u)
                }
            },
    )
}

private fun buildInlineText(
    inlines: List<RenderInline>,
    baseStyle: InlineStyleContext,
    prose: RenderProseTokens,
    palette: RenderPalette,
    strings: Strings,
    today: LocalDate,
    callbacks: RenderCallbacks,
    onFragmentClick: (String) -> Unit,
    density: Density,
    measurer: androidx.compose.ui.text.TextMeasurer,
): BuiltInlineText {
    val boxes = ArrayList<InlineBoxSpan>()
    val underlines = ArrayList<LinkUnderlineSpan>()
    val inlineMap = LinkedHashMap<String, InlineTextContent>()
    var inlineSeq = 0

    fun addPill(
        idPrefix: String,
        label: String,
        fontSizeSp: Double,
        textColor: Color,
        bgColor: Color,
        radiusDp: Float,
        padXDp: Float,
        padYDp: Float,
        marginLeftDp: Float,
        targetHeightSp: Double?,
        onClick: (() -> Unit)?,
    ): String {
        val id = "$idPrefix-${inlineSeq++}"
        val pillStyle = TextStyle(
            fontFamily = RenderFonts.resolve(prose.base.font),
            fontSize = fontSizeSp.sp,
            fontWeight = FontWeight.Normal,
            color = textColor,
        )
        val measured = measurer.measure(AnnotatedString(label), style = pillStyle, maxLines = 1)
        val textWidthDp = with(density) { measured.size.width.toDp().value }
        val textHeightDp = with(density) { measured.size.height.toDp().value }
        val targetH = targetHeightSp?.toFloat() ?: (textHeightDp + padYDp * 2f)
        val pillHeightDp = maxOf(targetH, textHeightDp + padYDp * 2f)
        val totalWidthDp = ceil(marginLeftDp + textWidthDp + padXDp * 2f + 1f)
        val totalHeightDp = ceil(pillHeightDp)

        val widthSp = with(density) { totalWidthDp.dp.toSp() }
        val heightSp = with(density) { totalHeightDp.dp.toSp() }
        val cornerDp = minOf(radiusDp, totalHeightDp / 2f)

        inlineMap[id] = InlineTextContent(
            placeholder = Placeholder(
                width = widthSp,
                height = heightSp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = marginLeftDp.dp)
                    .clip(RoundedCornerShape(cornerDp.dp))
                    .background(bgColor)
                    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = pillStyle,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        return id
    }

    val annotated = buildAnnotatedString {
        fun spanStyleOf(s: InlineStyleContext): SpanStyle = SpanStyle(
            fontFamily = RenderFonts.resolve(s.fontFamily),
            fontSize = s.fontSizeSp.sp,
            fontWeight = FontWeight(s.fontWeight),
            fontStyle = if (s.italic) FontStyle.Italic else FontStyle.Normal,
            color = s.color,
            textDecoration = if (s.strike) TextDecoration.LineThrough else TextDecoration.None,
        )

        fun appendNodes(nodes: List<RenderInline>, style: InlineStyleContext) {
            nodes.forEachIndexed { idx, node ->
                when (node) {
                    is RenderInline.Text -> {
                        val display = node.text.replace('\n', ' ')
                        val nextIsDue = nodes.getOrNull(idx + 1) is RenderInline.Due
                        if (style.strike && nextIsDue) {
                            val core = display.trimEnd(' ')
                            val trailing = display.substring(core.length)
                            if (core.isNotEmpty()) {
                                pushStyle(spanStyleOf(style))
                                append(core)
                                pop()
                            }
                            if (trailing.isNotEmpty()) {
                                pushStyle(spanStyleOf(style.copy(strike = false)))
                                append(trailing)
                                pop()
                            }
                        } else {
                            pushStyle(spanStyleOf(style))
                            append(display)
                            pop()
                        }
                    }

                    is RenderInline.Strong -> {
                        appendNodes(node.children, style.copy(fontWeight = prose.strong.weight))
                    }

                    is RenderInline.Em -> {
                        appendNodes(node.children, style.copy(italic = true))
                    }

                    is RenderInline.Del -> {
                        appendNodes(node.children, style.copy(strike = true))
                    }

                    is RenderInline.Mark -> {
                        val start = length
                        pushStyle(spanStyleOf(style))
                        append(node.text)
                        pop()
                        val end = length
                        if (end > start) {
                            boxes.add(
                                InlineBoxSpan(
                                    start = start,
                                    end = end,
                                    fontSizeSp = style.fontSizeSp,
                                    background = prose.mark.background.resolveColor(palette),
                                    radiusDp = prose.mark.radius.toFloat(),
                                    expandXDp = prose.mark.padX.toFloat(),
                                    padYDp = 1.5f,
                                ),
                            )
                        }
                    }

                    is RenderInline.Code -> {
                        val ic = prose.inlineCode
                        val codeSize = ic.size.resolve(style.fontSizeSp)
                        val codeBg = ic.background.resolveColor(palette)
                        if (node.text.length <= 36 && '\n' !in node.text) {
                            val codeStyle = TextStyle(
                                fontFamily = RenderFonts.resolve(ic.font),
                                fontSize = codeSize.sp,
                                fontWeight = FontWeight(style.fontWeight),
                                color = style.color,
                                textDecoration = if (style.strike) TextDecoration.LineThrough else TextDecoration.None,
                            )
                            val measured = measurer.measure(AnnotatedString(node.text), style = codeStyle, maxLines = 1)
                            val textW = with(density) { measured.size.width.toDp().value }
                            val textH = with(density) { measured.size.height.toDp().value }
                            val padX = ic.padX.toFloat()
                            val padY = ic.padY.toFloat()
                            val pillW = ceil(textW + padX * 2f + 1f)
                            val pillH = ceil(textH + padY * 2f)
                            val id = "code-${inlineSeq++}"
                            inlineMap[id] = InlineTextContent(
                                placeholder = Placeholder(
                                    width = with(density) { pillW.dp.toSp() },
                                    height = with(density) { pillH.dp.toSp() },
                                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                                ),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(ic.radius.dp))
                                        .background(codeBg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = node.text,
                                        style = codeStyle,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            appendInlineContent(id, node.text)
                        } else {
                            val start = length
                            pushStyle(
                                SpanStyle(
                                    fontFamily = RenderFonts.resolve(ic.font),
                                    fontSize = codeSize.sp,
                                    fontWeight = FontWeight(style.fontWeight),
                                    color = style.color,
                                    textDecoration = if (style.strike) TextDecoration.LineThrough else TextDecoration.None,
                                ),
                            )
                            append(node.text)
                            pop()
                            val end = length
                            if (end > start) {
                                boxes.add(
                                    InlineBoxSpan(
                                        start = start,
                                        end = end,
                                        fontSizeSp = codeSize,
                                        background = codeBg,
                                        radiusDp = ic.radius.toFloat(),
                                        expandXDp = ic.padX.toFloat(),
                                        padYDp = ic.padY.toFloat(),
                                    ),
                                )
                            }
                        }
                    }

                    RenderInline.Break -> append('\n')

                    is RenderInline.Html -> {
                        if (RenderAST.isLineBreakHtml(node.text)) {
                            append('\n')
                        } else {
                            pushStyle(spanStyleOf(style.copy(color = palette.muted.toComposeColor())))
                            append(node.text)
                            pop()
                        }
                    }

                    is RenderInline.Link -> {
                        when (node.kind) {
                            RenderLinkKind.UNSAFE -> {
                                // Spec §2.3: unsafe protocol renders as plain text, not tappable
                                appendNodes(node.children, style)
                            }

                            RenderLinkKind.RES -> {
                                // Spec §5.8: link.kind == res draws as a file card pill
                                val fc = prose.fileCard
                                val name = RenderAST.plainText(node.children).ifEmpty { strings.attachmentFallbackName }
                                val label = "📎 $name"
                                val id = addPill(
                                    idPrefix = "res",
                                    label = label,
                                    fontSizeSp = fc.size,
                                    textColor = fc.color.resolveColor(palette),
                                    bgColor = fc.background.resolveColor(palette),
                                    radiusDp = fc.radius.toFloat(),
                                    padXDp = fc.padX.toFloat(),
                                    padYDp = fc.padY.toFloat(),
                                    marginLeftDp = 0f,
                                    targetHeightSp = null,
                                    onClick = node.id?.let { resId -> { callbacks.onOpenResource?.invoke(resId, name) } },
                                )
                                appendInlineContent(id, label)
                            }

                            RenderLinkKind.URL, RenderLinkKind.NOTE, RenderLinkKind.OTHER -> {
                                val lk = prose.link
                                val linkColor = lk.color.resolveColor(palette)
                                val linkStyle = style.copy(color = linkColor)
                                val start = length
                                val clickable = LinkAnnotation.Clickable(tag = node.href) {
                                    when (node.kind) {
                                        RenderLinkKind.URL -> callbacks.onOpenUrl?.invoke(node.href)
                                        RenderLinkKind.NOTE -> node.id?.let { callbacks.onOpenNote?.invoke(it, null) }
                                        RenderLinkKind.OTHER -> {
                                            if (node.href.startsWith('#')) {
                                                onFragmentClick(node.href.substring(1))
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                                pushLink(clickable)
                                appendNodes(node.children, linkStyle)
                                pop()
                                val end = length
                                if (end > start) {
                                    underlines.add(
                                        LinkUnderlineSpan(
                                            start = start,
                                            end = end,
                                            color = lk.underline.resolveColor(palette),
                                            thicknessDp = lk.thickness.toFloat(),
                                            offsetDp = lk.offset.toFloat(),
                                            dashed = false,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    is RenderInline.Wiki -> {
                        val label = node.alias?.ifEmpty { null } ?: node.target
                        val resolvedId = callbacks.resolveWikiTitle?.invoke(node.target)?.takeIf { it.isNotEmpty() }
                        val exists = resolvedId != null
                        val lk = prose.link
                        val wm = prose.wikiMissing
                        val linkColor = if (exists) lk.color.resolveColor(palette) else wm.color.resolveColor(palette)
                        val underlineColor = if (exists) lk.underline.resolveColor(palette) else wm.color.resolveColor(palette)
                        val dashed = !exists && wm.style == RenderUnderlineStyle.DASHED

                        val start = length
                        pushLink(
                            LinkAnnotation.Clickable(tag = "wiki:${node.target}") {
                                callbacks.onOpenWiki?.invoke(node.target, resolvedId, node.heading)
                            },
                        )
                        pushStyle(spanStyleOf(style.copy(color = linkColor)))
                        append(label)
                        pop()
                        pop()
                        val end = length
                        if (end > start) {
                            underlines.add(
                                LinkUnderlineSpan(
                                    start = start,
                                    end = end,
                                    color = underlineColor,
                                    thicknessDp = lk.thickness.toFloat(),
                                    offsetDp = lk.offset.toFloat(),
                                    dashed = dashed,
                                ),
                            )
                        }
                    }

                    is RenderInline.Image -> {
                        // Inline fallback when an image wasn't lifted to block
                        pushStyle(spanStyleOf(style))
                        append(node.alt.ifEmpty { node.src })
                        pop()
                    }

                    is RenderInline.Due -> {
                        val d = prose.due
                        val chipSize = d.size.resolve(style.fontSizeSp)
                        val targetH = chipSize * d.lineHeight
                        val (label, stateTokens) = when (node.kind) {
                            RenderDueKind.DATE -> {
                                val parsed = node.date?.let { Tasks.parseDue(it, node.time) }
                                val desc = parsed?.let { strings.describeDue(it, today) } ?: node.date.orEmpty()
                                val st = when {
                                    style.isTaskDone -> d.done
                                    parsed != null && parsed.date.isBefore(today) -> d.over
                                    parsed != null && parsed.date == today -> d.today
                                    else -> d.normal
                                }
                                "📅 $desc" to st
                            }

                            RenderDueKind.REPEAT -> {
                                val parsed = node.rule?.let { Tasks.parseRepeat(it) }
                                val desc = parsed?.let { strings.describeRepeat(it) } ?: node.rule.orEmpty()
                                "🔁 $desc" to d.repeat
                            }

                            RenderDueKind.DONE -> {
                                val parsed = node.date?.let { Tasks.parseDue(it, null) }
                                val desc = parsed?.let { strings.describeDue(it, today) } ?: node.date.orEmpty()
                                "✅ $desc" to d.done
                            }
                        }

                        val id = addPill(
                            idPrefix = "due",
                            label = label,
                            fontSizeSp = chipSize,
                            textColor = stateTokens.color.resolveColor(palette),
                            bgColor = stateTokens.background.resolveColor(palette),
                            radiusDp = d.radius.toFloat(),
                            padXDp = d.padX.toFloat(),
                            padYDp = 0f,
                            marginLeftDp = d.marginLeft.toFloat(),
                            targetHeightSp = targetH,
                            onClick = null,
                        )
                        appendInlineContent(id, label)
                    }
                }
            }
        }

        appendNodes(inlines, baseStyle)
    }

    return BuiltInlineText(annotated, inlineMap, boxes, underlines)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawInlineBox(
    layout: TextLayoutResult,
    box: InlineBoxSpan,
) {
    val len = layout.layoutInput.text.length
    if (len == 0 || box.start >= len) return
    val endExclusive = minOf(box.end, len)
    if (endExclusive <= box.start) return

    val expandX = box.expandXDp.dp.toPx()
    val padY = box.padYDp.dp.toPx()
    val radius = box.radiusDp.dp.toPx()
    val fontSizePx = box.fontSizeSp.sp.toPx()

    val firstLine = layout.getLineForOffset(box.start)
    val lastLine = layout.getLineForOffset(endExclusive - 1)
    for (line in firstLine..lastLine) {
        val lineStart = maxOf(box.start, layout.getLineStart(line))
        val lineEnd = minOf(endExclusive, layout.getLineEnd(line, visibleEnd = true))
        if (lineEnd <= lineStart) continue
        val startRect = layout.getBoundingBox(lineStart)
        val endRect = layout.getBoundingBox(lineEnd - 1)
        val left = (minOf(startRect.left, endRect.left) - expandX).coerceAtLeast(0f)
        val right = maxOf(startRect.right, endRect.right) + expandX
        // Hug glyph ascent/descent around baseline rather than the full 1.85x line-height box.
        val baseline = layout.getLineBaseline(line)
        val top = (baseline - fontSizePx * 0.92f - padY).coerceAtLeast(layout.getLineTop(line))
        val bottom = (baseline + fontSizePx * 0.26f + padY).coerceAtMost(layout.getLineBottom(line))
        val w = (right - left).coerceAtLeast(0f)
        val h = (bottom - top).coerceAtLeast(0f)
        val r = minOf(radius, h / 2f, w / 2f)
        drawRoundRect(
            color = box.background,
            topLeft = Offset(left, top),
            size = Size(w, h),
            cornerRadius = CornerRadius(r, r),
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLinkUnderline(
    layout: TextLayoutResult,
    u: LinkUnderlineSpan,
) {
    val len = layout.layoutInput.text.length
    if (len == 0 || u.start >= len) return
    val endExclusive = minOf(u.end, len)
    if (endExclusive <= u.start) return

    val stroke = u.thicknessDp.dp.toPx().coerceAtLeast(1f)
    val offset = u.offsetDp.dp.toPx()
    val effect = if (u.dashed) {
        PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.5.dp.toPx()), 0f)
    } else {
        null
    }

    val firstLine = layout.getLineForOffset(u.start)
    val lastLine = layout.getLineForOffset(endExclusive - 1)
    for (line in firstLine..lastLine) {
        val lineStart = maxOf(u.start, layout.getLineStart(line))
        val lineEnd = minOf(endExclusive, layout.getLineEnd(line, visibleEnd = true))
        if (lineEnd <= lineStart) continue
        val startRect = layout.getBoundingBox(lineStart)
        val endRect = layout.getBoundingBox(lineEnd - 1)
        val left = minOf(startRect.left, endRect.left)
        val right = maxOf(startRect.right, endRect.right)
        val y = (layout.getLineBaseline(line) + offset).coerceAtMost(layout.getLineBottom(line) - stroke / 2f)
        drawLine(
            color = u.color,
            start = Offset(left, y),
            end = Offset(right, y),
            strokeWidth = stroke,
            pathEffect = effect,
        )
    }
}
