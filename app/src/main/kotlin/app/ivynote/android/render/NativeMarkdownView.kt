package app.ivynote.android.render

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.ivynote.core.L10n
import app.ivynote.core.Strings
import app.ivynote.core.render.MarkdownParser
import app.ivynote.core.render.RenderDoc
import app.ivynote.core.render.RenderLayoutPlanner
import app.ivynote.core.render.RenderLayoutPlanner.LeafKind
import app.ivynote.core.render.RenderTheme
import app.ivynote.core.render.RenderTokens
import app.ivynote.core.render.RenderVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private const val SYNC_PARSE_CHAR_LIMIT = 8_000

/**
 * Pure native Jetpack Compose Markdown reader implementing Ivynote render spec v1.
 *
 * - Block-level [LazyColumn] (one item per flattened [RenderLayoutPlanner.LeafBlock])
 *   so 10k-line notes open and scroll smoothly.
 * - Large documents parse off the main thread without blanking the previous frame.
 * - Theme and base font size changes re-style without re-parsing.
 * - Text is selectable via [SelectionContainer].
 */
@Composable
fun NativeMarkdownView(
    markdown: String,
    modifier: Modifier = Modifier,
    variant: RenderVariant = RenderVariant.STANDARD,
    baseFontSize: Double? = null,
    theme: RenderTheme = if (isSystemInDarkTheme()) RenderTheme.DARK else RenderTheme.LIGHT,
    interactiveTasks: Boolean = false,
    maxColumnWidth: Dp = 680.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
    strings: Strings = L10n.s,
    today: LocalDate = LocalDate.now(),
    callbacks: RenderCallbacks = RenderCallbacks(),
    scrollToHeadingSlug: String? = null,
    onScrollToHeadingConsumed: () -> Unit = {},
    synchronousParse: Boolean = false,
) {
    val palette = remember(theme) { RenderTokens.palette(theme) }
    val prose = remember(variant, baseFontSize) { RenderTokens.prose(variant, baseFontSize) }
    val surfaceColor = remember(palette) { palette.surface.toComposeColor() }
    val selectionColors = remember(prose, palette) { prose.selectionColors(palette) }

    // Short notes parse inline for zero first-frame flicker; long notes parse on Dispatchers.Default.
    val canSyncParse = synchronousParse || markdown.length <= SYNC_PARSE_CHAR_LIMIT
    var doc by remember {
        mutableStateOf(
            if (canSyncParse) MarkdownParser.parse(markdown)
            else RenderDoc(children = emptyList()),
        )
    }

    if (canSyncParse) {
        val parsed = remember(markdown) { MarkdownParser.parse(markdown) }
        doc = parsed
    } else {
        LaunchedEffect(markdown) {
            doc = withContext(Dispatchers.Default) { MarkdownParser.parse(markdown) }
        }
    }

    val leaves = remember(doc, prose, callbacks.resourceKind) {
        RenderLayoutPlanner.plan(doc = doc, prose = prose, resourceKind = callbacks.resourceKind)
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun scrollToSlug(slug: String) {
        if (slug.isEmpty()) return
        val idx = leaves.indexOfFirst { it.kind is LeafKind.Heading && (it.kind as LeafKind.Heading).slug == slug }
        if (idx >= 0) {
            scope.launch { listState.animateScrollToItem(idx) }
        }
    }

    LaunchedEffect(scrollToHeadingSlug, leaves) {
        val slug = scrollToHeadingSlug ?: return@LaunchedEffect
        val idx = leaves.indexOfFirst { it.kind is LeafKind.Heading && (it.kind as LeafKind.Heading).slug == slug }
        if (idx >= 0) {
            listState.animateScrollToItem(idx)
            onScrollToHeadingConsumed()
        }
    }

    CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(surfaceColor),
            contentAlignment = Alignment.TopCenter,
        ) {
            val viewportHeightDp = maxHeight.value.toDouble().coerceAtLeast(320.0)
            SelectionContainer {
                LazyColumn(
                    state = listState,
                    contentPadding = contentPadding,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = maxColumnWidth),
                ) {
                    itemsIndexed(
                        items = leaves,
                        key = { index, _ -> index },
                    ) { index, leaf ->
                        val prevQuoteIds = if (index > 0) {
                            leaves[index - 1].quotes.mapTo(HashSet()) { it.id }
                        } else {
                            emptySet()
                        }
                        LeafBlockRow(
                            leaf = leaf,
                            prevQuoteIds = prevQuoteIds,
                            prose = prose,
                            palette = palette,
                            viewportHeightDp = viewportHeightDp,
                            interactiveTasks = interactiveTasks,
                            strings = strings,
                            today = today,
                            callbacks = callbacks,
                            onFragmentClick = ::scrollToSlug,
                        )
                    }
                }
            }
        }
    }
}
