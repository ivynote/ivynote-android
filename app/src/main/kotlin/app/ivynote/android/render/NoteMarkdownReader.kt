package app.ivynote.android.render

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.ivynote.android.IvyApp
import app.ivynote.android.LibrarySession
import app.ivynote.android.editor.EditorHost
import app.ivynote.android.ui.LocalStrings
import app.ivynote.android.ui.shareFile
import app.ivynote.android.ui.shareUri
import app.ivynote.android.ui.toast
import app.ivynote.core.Attachment
import app.ivynote.core.Links
import app.ivynote.core.render.RenderTheme
import app.ivynote.core.render.RenderVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thin app-level bridge connecting [NativeMarkdownView] to a [LibrarySession]:
 * authenticated attachment loading, wiki link resolution, note/URL navigation,
 * and system viewer opening for attachment cards.
 */
@Composable
fun NoteMarkdownReader(
    lib: LibrarySession,
    markdown: String,
    modifier: Modifier = Modifier,
    variant: RenderVariant = RenderVariant.STANDARD,
    baseFontSize: Double? = null,
    interactiveTasks: Boolean = false,
    maxColumnWidth: Dp = 680.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
    scrollToHeadingSlug: String? = null,
    onScrollToHeadingConsumed: () -> Unit = {},
    onOpenNote: ((id: String, title: String) -> Unit)? = null,
    onToggleTask: ((index: Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = LocalStrings.current
    val dark = isSystemInDarkTheme()
    val engine = lib.engine
    val revision by engine.revision.collectAsState()
    val imageLoader = remember(lib) { RenderImageLoader(lib.attachments) }

    // Keep local MIME map synced without needing to boot the WebView.
    LaunchedEffect(revision, lib) {
        val types = HashMap<String, String>()
        for (u in engine.uploads.values) types[u.id] = u.mime
        if (engine.isLocal) {
            for (a in engine.attachments.values) types[a.id] = a.mime.ifEmpty { "application/octet-stream" }
        }
        lib.attachments.localTypes = types
    }

    val callbacks = remember(revision, lib, onOpenNote, onToggleTask, context) {
        val liveNotes = engine.liveNotes
        val attachments = engine.attachments
        val uploads = engine.uploads

        RenderCallbacks(
            resolveWikiTitle = { title ->
                val key = Links.normalizeTitle(title)
                if (key.isEmpty()) {
                    null
                } else {
                    liveNotes
                        .filter { Links.normalizeTitle(it.title) == key }
                        .maxWithOrNull(compareBy<app.ivynote.core.Note> { it.updatedAt }.thenByDescending { it.id })
                        ?.id
                }
            },
            resourceKind = { id ->
                attachments[id]?.kind ?: uploads[id]?.let { Attachment.kindOf(it.mime) }
            },
            cachedImage = { src, resId -> imageLoader.cached(src, resId) },
            knownImageSize = { src, resId -> imageLoader.knownSize(src, resId) },
            loadImage = { src, resId -> imageLoader.load(src, resId) },
            onOpenUrl = { url ->
                runCatching { Uri.parse(url) }.getOrNull()?.let { EditorHost.openExternally(context, it) }
            },
            onOpenNote = { id, _ ->
                onOpenNote?.invoke(id, "")
            },
            onOpenWiki = { target, noteId, _ ->
                onOpenNote?.invoke(noteId.orEmpty(), target)
            },
            onOpenResource = { id, name ->
                val resolvedName = name.ifEmpty { attachments[id]?.name ?: id }
                scope.launch {
                    val fetched = withContext(Dispatchers.IO) {
                        val file = lib.attachments.fetch(id, thumb = false) ?: return@withContext null
                        val mime = attachments[id]?.mime?.ifEmpty { null }
                            ?: uploads[id]?.mime?.ifEmpty { null }
                            ?: lib.attachments.typeOf(id)
                            ?: "application/octet-stream"
                        file to mime
                    }
                    if (fetched == null) {
                        toast(context, s.cannotGetFile)
                    } else {
                        openAttachmentFile(context, fetched.first, resolvedName, fetched.second)
                    }
                }
            },
            onToggleTask = onToggleTask,
        )
    }

    NativeMarkdownView(
        markdown = markdown,
        modifier = modifier,
        variant = variant,
        baseFontSize = baseFontSize,
        theme = if (dark) RenderTheme.DARK else RenderTheme.LIGHT,
        interactiveTasks = interactiveTasks,
        maxColumnWidth = maxColumnWidth,
        contentPadding = contentPadding,
        strings = s,
        callbacks = callbacks,
        scrollToHeadingSlug = scrollToHeadingSlug,
        onScrollToHeadingConsumed = onScrollToHeadingConsumed,
    )
}

private fun openAttachmentFile(context: Context, source: File, name: String, mime: String) {
    val dir = File(IvyApp.instance.transferDir(), "view-" + System.nanoTime()).apply { mkdirs() }
    val safeName = name.replace(Regex("""[\\/:*?"<>|]"""), "-").ifBlank { "file" }
    val copy = File(dir, safeName)
    source.copyTo(copy, overwrite = true)
    val uri = shareUri(context, copy)
    val viewIntent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime.ifEmpty { "application/octet-stream" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(viewIntent)
    } catch (_: ActivityNotFoundException) {
        shareFile(context, source, name, mime)
    }
}
