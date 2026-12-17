package app.ivynote.android.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ivynote.core.Strings
import app.ivynote.core.render.RenderInline
import app.ivynote.core.render.RenderLayoutPlanner.LeafBlock
import app.ivynote.core.render.RenderLayoutPlanner.LeafKind
import app.ivynote.core.render.RenderLayoutPlanner.ListMarker
import app.ivynote.core.render.RenderPalette
import app.ivynote.core.render.RenderProperty
import app.ivynote.core.render.RenderProseTokens
import app.ivynote.core.render.RenderTableAlign
import java.time.LocalDate
import kotlin.math.floor

/**
 * Renders a single [LeafBlock] with its collapsed top spacing, continuous
 * blockquote bars, optional list marker / task checkbox, and content indentation.
 */
@Composable
internal fun LeafBlockRow(
    leaf: LeafBlock,
    prevQuoteIds: Set<Int>,
    prose: RenderProseTokens,
    palette: RenderPalette,
    viewportHeightDp: Double,
    interactiveTasks: Boolean,
    strings: Strings,
    today: LocalDate,
    callbacks: RenderCallbacks,
    onFragmentClick: (String) -> Unit,
) {
    val barColor = prose.blockquote.barColor.resolveColor(palette)
    val barWidthDp = prose.blockquote.bar.dp
    val spaceBeforeDp = leaf.spaceBefore.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val barW = barWidthDp.toPx()
                val spacePx = spaceBeforeDp.toPx()
                for (q in leaf.quotes) {
                    val x = q.barX.dp.toPx() + barW / 2f
                    val yStart = if (q.id in prevQuoteIds) 0f else spacePx
                    drawLine(
                        color = barColor,
                        start = Offset(x, yStart),
                        end = Offset(x, size.height),
                        strokeWidth = barW,
                    )
                }
            }
            .padding(top = spaceBeforeDp),
    ) {
        // Optional list marker or task checkbox drawn in the left gutter.
        val marker = leaf.marker
        if (marker != null) {
            ListMarkerGutter(
                marker = marker,
                originX = leaf.markerOriginX.dp,
                contentIndent = leaf.contentIndent.dp,
                prose = prose,
                palette = palette,
                interactiveTasks = interactiveTasks,
                strings = strings,
                onToggleTask = callbacks.onToggleTask,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = leaf.contentIndent.dp),
        ) {
            when (val kind = leaf.kind) {
                is LeafKind.Properties -> PropertiesCard(
                    items = kind.items,
                    prose = prose,
                    palette = palette,
                )

                LeafKind.LockedNotice -> NoticeText(
                    text = "🔒 ${strings.lockedNoteNotice}",
                    prose = prose,
                    palette = palette,
                )

                LeafKind.QueryNotice -> NoticeText(
                    text = strings.queryNoteNotice,
                    prose = prose,
                    palette = palette,
                )

                is LeafKind.Heading -> HeadingBlock(
                    level = kind.level,
                    children = kind.children,
                    inBlockquote = leaf.inBlockquote,
                    prose = prose,
                    palette = palette,
                    strings = strings,
                    today = today,
                    callbacks = callbacks,
                    onFragmentClick = onFragmentClick,
                )

                is LeafKind.Paragraph -> ParagraphBlock(
                    children = kind.children,
                    isTaskDone = kind.isTaskDone,
                    inBlockquote = leaf.inBlockquote,
                    prose = prose,
                    palette = palette,
                    strings = strings,
                    today = today,
                    callbacks = callbacks,
                    onFragmentClick = onFragmentClick,
                )

                is LeafKind.CodeBlock -> CodeCard(
                    text = kind.text,
                    prose = prose,
                    palette = palette,
                )

                is LeafKind.Table -> TableCard(
                    align = kind.align,
                    head = kind.head,
                    rows = kind.rows,
                    prose = prose,
                    palette = palette,
                    strings = strings,
                    today = today,
                    callbacks = callbacks,
                    onFragmentClick = onFragmentClick,
                )

                LeafKind.Rule -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(prose.rule.height.coerceAtLeast(1.0).dp)
                        .background(prose.rule.color.resolveColor(palette)),
                )

                is LeafKind.HtmlBlock -> Text(
                    text = kind.text,
                    style = TextStyle(
                        fontFamily = RenderFonts.resolve(prose.base.font),
                        fontSize = prose.base.size.sp,
                        lineHeight = (prose.base.size * prose.base.lineHeight).sp,
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.None,
                        ),
                        color = palette.muted.toComposeColor(),
                    ),
                )

                is LeafKind.Image -> ImageBlock(
                    src = kind.src,
                    alt = kind.alt,
                    resId = kind.res,
                    prose = prose,
                    palette = palette,
                    viewportHeightDp = viewportHeightDp,
                    strings = strings,
                    callbacks = callbacks,
                )

                is LeafKind.FileCard -> FileCardBlock(
                    name = kind.name.ifEmpty { strings.attachmentFallbackName },
                    prose = prose,
                    palette = palette,
                    onClick = {
                        val resId = kind.resId
                        if (resId != null) {
                            callbacks.onOpenResource?.invoke(resId, kind.name)
                        } else if (kind.href.isNotEmpty()) {
                            callbacks.onOpenUrl?.invoke(kind.href)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ListMarkerGutter(
    marker: ListMarker,
    originX: Dp,
    contentIndent: Dp,
    prose: RenderProseTokens,
    palette: RenderPalette,
    interactiveTasks: Boolean,
    strings: Strings,
    onToggleTask: ((Int) -> Unit)?,
) {
    val baseSize = prose.base.size
    val lineHeightDp = (baseSize * prose.base.lineHeight).dp
    val markerColor = prose.list.marker.resolveColor(palette)
    val gutterWidth = (contentIndent - originX).coerceAtLeast(16.dp)

    when (marker) {
        is ListMarker.Bullet -> {
            Box(
                modifier = Modifier
                    .offset(x = originX)
                    .width(gutterWidth)
                    .height(lineHeightDp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(6.dp)) {
                    val r = 2.6.dp.toPx()
                    when (marker.depth % 3) {
                        0 -> drawCircle(color = markerColor, radius = r)
                        1 -> drawCircle(color = markerColor, radius = r, style = Stroke(width = 1.2.dp.toPx()))
                        else -> drawRect(
                            color = markerColor,
                            topLeft = Offset(center.x - r * 0.85f, center.y - r * 0.85f),
                            size = Size(r * 1.7f, r * 1.7f),
                        )
                    }
                }
            }
        }

        is ListMarker.Ordered -> {
            Box(
                modifier = Modifier
                    .offset(x = originX)
                    .width(gutterWidth)
                    .height(lineHeightDp)
                    .padding(end = 6.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = "${marker.number}.",
                    style = TextStyle(
                        fontFamily = RenderFonts.resolve(prose.base.font),
                        fontSize = baseSize.sp,
                        color = markerColor,
                        lineHeight = (baseSize * prose.base.lineHeight).sp,
                        lineHeightStyle = LineHeightStyle(
                            alignment = LineHeightStyle.Alignment.Center,
                            trim = LineHeightStyle.Trim.None,
                        ),
                    ),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        is ListMarker.Task -> {
            val tk = prose.task
            val boxSizeDp = tk.box.resolve(baseSize).dp
            val boxTopDp = tk.boxTop.resolve(baseSize).dp
            val radiusDp = tk.radius.resolve(baseSize).dp
            val borderDp = tk.border.dp
            val borderColor = tk.borderColor.resolveColor(palette)
            val checkedColor = tk.checked.resolveColor(palette)
            val checkColor = tk.check.resolveColor(palette)

            // Generous touch target centered visually on the checkbox without shifting layout.
            val hitPad = 8.dp
            Box(
                modifier = Modifier
                    .offset(x = originX - hitPad, y = boxTopDp - hitPad)
                    .size(boxSizeDp + hitPad * 2)
                    .semantics {
                        role = Role.Checkbox
                        toggleableState = if (marker.checked) ToggleableState.On else ToggleableState.Off
                        contentDescription = strings.taskCheckboxLabel
                        stateDescription = if (marker.checked) strings.taskCompletedLabel else strings.taskIncompleteLabel
                    }
                    .then(
                        if (interactiveTasks && onToggleTask != null) {
                            Modifier.clickable { onToggleTask(marker.index) }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(boxSizeDp)) {
                    val r = radiusDp.toPx()
                    if (marker.checked) {
                        drawRoundRect(
                            color = checkedColor,
                            cornerRadius = CornerRadius(r, r),
                        )
                        val strokeW = maxOf(1.6.dp.toPx(), size.width * 0.13f)
                        val path = Path().apply {
                            moveTo(size.width * 0.24f, size.height * 0.52f)
                            lineTo(size.width * 0.43f, size.height * 0.71f)
                            lineTo(size.width * 0.77f, size.height * 0.31f)
                        }
                        drawPath(
                            path = path,
                            color = checkColor,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    } else {
                        val bw = borderDp.toPx()
                        val half = bw / 2f
                        drawRoundRect(
                            color = borderColor,
                            topLeft = Offset(half, half),
                            size = Size(size.width - bw, size.height - bw),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = bw),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PropertiesCard(
    items: List<RenderProperty>,
    prose: RenderProseTokens,
    palette: RenderPalette,
) {
    val pr = prose.properties
    val fontSize = pr.size.resolve(prose.base.size)
    val lineH = fontSize * prose.base.lineHeight
    val keyMinWidthDp = pr.keyMinWidth.resolve(fontSize).dp
    val keyColor = pr.keyColor.resolveColor(palette)
    val valColor = prose.base.color.resolveColor(palette)
    val bgColor = pr.background.resolveColor(palette)
    val baseFont = RenderFonts.resolve(prose.base.font)

    val keyStyle = TextStyle(
        fontFamily = baseFont,
        fontSize = fontSize.sp,
        lineHeight = lineH.sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        color = keyColor,
    )
    val valStyle = keyStyle.copy(color = valColor)

    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val keyColWidth = remember(items, keyStyle, keyMinWidthDp, density.density) {
        var maxW = keyMinWidthDp
        for (p in items) {
            val w = with(density) { measurer.measure(AnnotatedString(p.key), style = keyStyle, maxLines = 1).size.width.toDp() }
            if (w > maxW) maxW = w
        }
        maxW
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(pr.radius.dp))
            .background(bgColor)
            .padding(horizontal = pr.padX.dp, vertical = pr.padY.dp),
        verticalArrangement = Arrangement.spacedBy(pr.rowGap.dp),
    ) {
        for (prop in items) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = prop.key,
                    style = keyStyle,
                    modifier = Modifier.width(keyColWidth),
                )
                Spacer(Modifier.width(pr.keyGap.dp))
                Text(
                    text = prop.value,
                    style = valStyle,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun NoticeText(
    text: String,
    prose: RenderProseTokens,
    palette: RenderPalette,
) {
    val fontSize = prose.notice.size.resolve(prose.base.size)
    Text(
        text = text,
        style = TextStyle(
            fontFamily = RenderFonts.resolve(prose.base.font),
            fontSize = fontSize.sp,
            lineHeight = (fontSize * prose.base.lineHeight).sp,
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
            color = prose.notice.color.resolveColor(palette),
        ),
    )
}

@Composable
private fun HeadingBlock(
    level: Int,
    children: List<RenderInline>,
    inBlockquote: Boolean,
    prose: RenderProseTokens,
    palette: RenderPalette,
    strings: Strings,
    today: LocalDate,
    callbacks: RenderCallbacks,
    onFragmentClick: (String) -> Unit,
) {
    val h = prose.heading(level)
    val family = h.font ?: prose.base.font
    val size = h.size?.resolve(prose.base.size) ?: prose.base.size
    val lineHeightMult = h.lineHeight ?: prose.base.lineHeight
    val color = if (inBlockquote) prose.blockquote.color.resolveColor(palette) else prose.base.color.resolveColor(palette)

    StyledInlineText(
        inlines = children,
        styleContext = InlineStyleContext(
            fontFamily = family,
            fontSizeSp = size,
            fontWeight = h.weight,
            italic = false,
            strike = false,
            color = color,
            lineHeightMultiplier = lineHeightMult,
            isTaskDone = false,
        ),
        prose = prose,
        palette = palette,
        strings = strings,
        today = today,
        callbacks = callbacks,
        onFragmentClick = onFragmentClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { heading() },
    )
}

@Composable
private fun ParagraphBlock(
    children: List<RenderInline>,
    isTaskDone: Boolean,
    inBlockquote: Boolean,
    prose: RenderProseTokens,
    palette: RenderPalette,
    strings: Strings,
    today: LocalDate,
    callbacks: RenderCallbacks,
    onFragmentClick: (String) -> Unit,
) {
    val family = if (inBlockquote) prose.blockquote.font else prose.base.font
    val color = when {
        isTaskDone -> prose.task.doneColor.resolveColor(palette)
        inBlockquote -> prose.blockquote.color.resolveColor(palette)
        else -> prose.base.color.resolveColor(palette)
    }

    StyledInlineText(
        inlines = children,
        styleContext = InlineStyleContext(
            fontFamily = family,
            fontSizeSp = prose.base.size,
            fontWeight = 400,
            italic = false,
            strike = isTaskDone && prose.task.doneStrike,
            color = color,
            lineHeightMultiplier = prose.base.lineHeight,
            isTaskDone = isTaskDone,
        ),
        prose = prose,
        palette = palette,
        strings = strings,
        today = today,
        callbacks = callbacks,
        onFragmentClick = onFragmentClick,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CodeCard(
    text: String,
    prose: RenderProseTokens,
    palette: RenderPalette,
) {
    val cb = prose.codeBlock
    // Spec §5.5: fixed size (does NOT scale with user base font size).
    val style = TextStyle(
        fontFamily = RenderFonts.resolve(cb.font),
        fontSize = cb.size.sp,
        lineHeight = (cb.size * cb.lineHeight).sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        color = prose.base.color.resolveColor(palette),
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cb.radius.dp))
            .background(cb.background.resolveColor(palette))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = cb.padX.dp, vertical = cb.padY.dp),
    ) {
        Text(
            text = text,
            style = style,
            softWrap = false,
        )
    }
}

@Composable
private fun TableCard(
    align: List<RenderTableAlign?>,
    head: List<List<RenderInline>>,
    rows: List<List<List<RenderInline>>>,
    prose: RenderProseTokens,
    palette: RenderPalette,
    strings: Strings,
    today: LocalDate,
    callbacks: RenderCallbacks,
    onFragmentClick: (String) -> Unit,
) {
    val tb = prose.table
    val colCount = maxOf(head.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return

    val fontSize = tb.size.resolve(prose.base.size)
    val borderColor = tb.borderColor.resolveColor(palette)
    val surfaceColor = palette.surface.toComposeColor()
    val headBg = tb.headBackground.resolveColor(palette).opaqueOver(surfaceColor)
    val headColor = tb.headColor.resolveColor(palette)
    val bodyColor = prose.base.color.resolveColor(palette)
    val borderDp = tb.border.dp
    val padXDp = tb.padX.dp
    val padYDp = tb.padY.dp

    val allRows = buildList<Pair<Boolean, List<List<RenderInline>>>> {
        if (head.isNotEmpty()) add(true to head)
        for (r in rows) add(false to r)
    }

    fun textAlignOf(col: Int): TextAlign = when (align.getOrNull(col)) {
        RenderTableAlign.CENTER -> TextAlign.Center
        RenderTableAlign.RIGHT -> TextAlign.End
        RenderTableAlign.LEFT, null -> TextAlign.Start
    }

    fun boxAlignOf(col: Int): Alignment = when (align.getOrNull(col)) {
        RenderTableAlign.CENTER -> Alignment.Center
        RenderTableAlign.RIGHT -> Alignment.CenterEnd
        RenderTableAlign.LEFT, null -> Alignment.CenterStart
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        val rowCount = allRows.size
        Layout(
            content = {
                for ((isHeader, row) in allRows) {
                    for (c in 0 until colCount) {
                        val cellInlines = row.getOrNull(c).orEmpty()
                        Box(
                            modifier = Modifier
                                .background(if (isHeader) headBg else surfaceColor)
                                .padding(horizontal = padXDp, vertical = padYDp),
                            contentAlignment = boxAlignOf(c),
                        ) {
                            if (cellInlines.isNotEmpty()) {
                                StyledInlineText(
                                    inlines = cellInlines,
                                    styleContext = InlineStyleContext(
                                        fontFamily = prose.base.font,
                                        fontSizeSp = fontSize,
                                        fontWeight = if (isHeader) tb.headWeight else 400,
                                        italic = false,
                                        strike = false,
                                        color = if (isHeader) headColor else bodyColor,
                                        lineHeightMultiplier = tb.lineHeight,
                                        isTaskDone = false,
                                    ),
                                    prose = prose,
                                    palette = palette,
                                    strings = strings,
                                    today = today,
                                    callbacks = callbacks,
                                    onFragmentClick = onFragmentClick,
                                    textAlign = textAlignOf(c),
                                )
                            } else {
                                // Keep empty cells at consistent line height.
                                Spacer(Modifier.height((fontSize * tb.lineHeight).dp))
                            }
                        }
                    }
                }
            },
            modifier = Modifier.background(borderColor),
        ) { measurables, _ ->
            val borderPx = borderDp.roundToPx().coerceAtLeast(1)
            val maxColPx = 320.dp.roundToPx()
            val minColPx = 44.dp.roundToPx()

            // Pass 1: measure natural cell widths capped at maxColPx.
            val colWidths = IntArray(colCount) { minColPx }
            for (r in 0 until rowCount) {
                for (c in 0 until colCount) {
                    val m = measurables[r * colCount + c]
                    val w = m.maxIntrinsicWidth(Constraints.Infinity).coerceIn(minColPx, maxColPx)
                    if (w > colWidths[c]) colWidths[c] = w
                }
            }

            // Pass 2: measure each cell at its column width to find exact row heights.
            val rowHeights = IntArray(rowCount)
            val firstPass = Array(rowCount) { r ->
                Array(colCount) { c ->
                    val p = measurables[r * colCount + c].measure(
                        Constraints(minWidth = colWidths[c], maxWidth = colWidths[c]),
                    )
                    if (p.height > rowHeights[r]) rowHeights[r] = p.height
                    p
                }
            }

            // Pass 3: re-measure cells shorter than their row height so cell backgrounds cover the full row.
            val placeables = Array(rowCount) { r ->
                Array(colCount) { c ->
                    val p = firstPass[r][c]
                    if (p.height == rowHeights[r]) {
                        p
                    } else {
                        measurables[r * colCount + c].measure(
                            Constraints.fixed(colWidths[c], rowHeights[r]),
                        )
                    }
                }
            }

            val totalWidth = colWidths.sum() + borderPx * (colCount + 1)
            val totalHeight = rowHeights.sum() + borderPx * (rowCount + 1)

            layout(totalWidth, totalHeight) {
                var y = borderPx
                for (r in 0 until rowCount) {
                    var x = borderPx
                    for (c in 0 until colCount) {
                        placeables[r][c].placeRelative(x, y)
                        x += colWidths[c] + borderPx
                    }
                    y += rowHeights[r] + borderPx
                }
            }
        }
    }
}

@Composable
private fun ImageBlock(
    src: String,
    alt: String,
    resId: String?,
    prose: RenderProseTokens,
    palette: RenderPalette,
    viewportHeightDp: Double,
    strings: Strings,
    callbacks: RenderCallbacks,
) {
    val im = prose.image
    val radiusDp = im.radius.dp
    val maxHeightDp = im.maxHeight.resolve(prose.base.size, viewportHeightDp).dp
    val placeholderHeightDp = im.placeholderHeight.dp
    val placeholderColor = im.placeholder.resolveColor(palette)
    val mutedColor = palette.muted.toComposeColor()

    var attempt by remember(src, resId) { mutableIntStateOf(0) }
    val syncCached = remember(src, resId, callbacks.cachedImage) {
        callbacks.cachedImage?.invoke(src, resId)
    }
    var bitmap by remember(src, resId, syncCached) { mutableStateOf<ImageBitmap?>(syncCached) }
    var failed by remember(src, resId, syncCached) { mutableStateOf(false) }

    LaunchedEffect(src, resId, attempt, syncCached) {
        if (syncCached != null) {
            bitmap = syncCached
            failed = false
            return@LaunchedEffect
        }
        val loader = callbacks.loadImage
        if (loader == null) {
            failed = true
            return@LaunchedEffect
        }
        failed = false
        val loaded = loader(src, resId)
        if (loaded != null) {
            bitmap = loaded
            failed = false
        } else {
            failed = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val availW = maxWidth.value.coerceAtLeast(40f)
        val maxH = maxHeightDp.value.coerceAtLeast(80f)
        val loaded = bitmap
        if (loaded != null) {
            // Spec §5.8: scale down to fit available width & maxHeight, NEVER upscale beyond natural size.
            val natW = loaded.width.toFloat().coerceAtLeast(1f)
            val natH = loaded.height.toFloat().coerceAtLeast(1f)
            val scale = minOf(1f, availW / natW, maxH / natH)
            val fitW = floor(natW * scale).dp
            val fitH = floor(natH * scale).dp

            Image(
                bitmap = loaded,
                contentDescription = alt.ifEmpty { null },
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .size(fitW, fitH)
                    .clip(RoundedCornerShape(radiusDp)),
            )
        } else {
            // Reserve exact aspect-ratio height when natural dimensions are already known (spec §7).
            val known = callbacks.knownImageSize?.invoke(src, resId)
            val (boxW, boxH) = if (known != null && known.first > 0 && known.second > 0) {
                val scale = minOf(1f, availW / known.first, maxH / known.second)
                floor(known.first * scale).dp to floor(known.second * scale).dp
            } else {
                maxWidth to placeholderHeightDp
            }
            Box(
                modifier = Modifier
                    .size(boxW, boxH)
                    .clip(RoundedCornerShape(radiusDp))
                    .background(placeholderColor)
                    .then(if (failed) Modifier.clickable { attempt++ } else Modifier)
                    .semantics {
                        if (alt.isNotEmpty()) contentDescription = alt
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (failed) {
                    Text(
                        text = "${strings.imageLoadFailed} · ${strings.imageTapToRetry}",
                        style = TextStyle(
                            fontFamily = RenderFonts.resolve(prose.base.font),
                            fontSize = 13.sp,
                            color = mutedColor,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun FileCardBlock(
    name: String,
    prose: RenderProseTokens,
    palette: RenderPalette,
    onClick: () -> Unit,
) {
    val fc = prose.fileCard
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(fc.radius.dp))
            .background(fc.background.resolveColor(palette))
            .clickable(onClick = onClick)
            .padding(horizontal = fc.padX.dp, vertical = fc.padY.dp),
    ) {
        Text(
            text = "📎 $name",
            style = TextStyle(
                fontFamily = RenderFonts.resolve(prose.base.font),
                fontSize = fc.size.sp,
                color = fc.color.resolveColor(palette),
            ),
            maxLines = 2,
        )
    }
}
