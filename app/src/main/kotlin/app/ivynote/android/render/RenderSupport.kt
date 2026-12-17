package app.ivynote.android.render

import android.os.Build
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import app.ivynote.core.render.RenderColorSpec
import app.ivynote.core.render.RenderFontFamily
import app.ivynote.core.render.RenderPalette
import app.ivynote.core.render.RenderProseTokens
import app.ivynote.core.render.RenderRgb
import app.ivynote.core.render.RenderRgba

/** Color conversions from platform-independent [RenderTokens] to Compose [Color]. */
fun RenderRgb.toComposeColor(alpha: Float = 1f): Color =
    Color(red = r, green = g, blue = b, alpha = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt())

fun RenderRgba.toComposeColor(): Color =
    Color(red = r, green = g, blue = b, alpha = (alpha.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt())

fun RenderColorSpec.resolveColor(palette: RenderPalette): Color =
    resolve(palette).toComposeColor()

/** Composites a translucent [Color] over an opaque [background] color. */
fun Color.opaqueOver(background: Color): Color {
    if (alpha >= 0.999f) return this
    val a = alpha
    return Color(
        red = red * a + background.red * (1f - a),
        green = green * a + background.green * (1f - a),
        blue = blue * a + background.blue * (1f - a),
        alpha = 1f,
    )
}

fun RenderProseTokens.selectionColors(palette: RenderPalette): TextSelectionColors =
    TextSelectionColors(
        handleColor = palette.ivy.toComposeColor(),
        backgroundColor = selection.resolveColor(palette),
    )

/**
 * Font family resolution per `spec/render/README.md` §4.3:
 * Latin-first font stacks with matching CJK fallback (serif headings and
 * blockquotes use a serif CJK font where available, never falling back to sans).
 */
object RenderFonts {
    private val weights = listOf(FontWeight.Normal, FontWeight.SemiBold, FontWeight.Bold)
    private val styles = listOf(FontStyle.Normal, FontStyle.Italic)

    val sans: FontFamily = buildDeviceFamily("sans-serif", FontFamily.SansSerif)
    val serif: FontFamily = buildDeviceFamily("serif", FontFamily.Serif)
    val mono: FontFamily = buildDeviceFamily("monospace", FontFamily.Monospace)

    fun resolve(family: RenderFontFamily): FontFamily = when (family) {
        RenderFontFamily.SANS -> sans
        RenderFontFamily.SERIF -> serif
        RenderFontFamily.MONO -> mono
    }

    private fun buildDeviceFamily(systemName: String, fallback: FontFamily): FontFamily {
        // Android's `fonts.xml` already configures Latin-first stacks with script-matched
        // CJK fallbacks (NotoSerif -> NotoSerifCJK for `serif`; Roboto -> NotoSansCJK for
        // `sans-serif`; DroidSansMono -> NotoSansCJK for `monospace`) across weights.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val name = DeviceFontFamilyName(systemName)
            FontFamily(
                weights.flatMap { w -> styles.map { s -> Font(name, weight = w, style = s) } },
            )
        } else {
            fallback
        }
    }
}

/** Host callbacks injected into [NativeMarkdownView]. */
@Immutable
data class RenderCallbacks(
    /** Resolves a wiki target title to an existing note ID, or null if missing. */
    val resolveWikiTitle: ((String) -> String?)? = null,
    /** Resolves an `ivy://res/<id>` attachment kind (`"image"`, `"video"`, `"audio"`, `"file"`). */
    val resourceKind: ((String) -> String?)? = null,
    /** Synchronous memory-cache lookup for an image (avoids placeholder flash). */
    val cachedImage: ((src: String, resId: String?) -> ImageBitmap?)? = null,
    /** Previously known natural dimensions `(width, height)` for an image to reserve height without layout jump. */
    val knownImageSize: ((src: String, resId: String?) -> Pair<Int, Int>?)? = null,
    /** Asynchronous image loader (`ivy://res` or `https://`). */
    val loadImage: (suspend (src: String, resId: String?) -> ImageBitmap?)? = null,
    /** Opens an external URL (`http:`, `https:`, `mailto:`, `tel:`). */
    val onOpenUrl: ((String) -> Unit)? = null,
    /** Opens a note by ID (`ivy://note/<id>`). */
    val onOpenNote: ((id: String, heading: String?) -> Unit)? = null,
    /** Opens or creates a wiki link target (`[[Target#Heading|Alias]]`). */
    val onOpenWiki: ((target: String, noteId: String?, heading: String?) -> Unit)? = null,
    /** Opens an attachment (`ivy://res/<id>` file/video/audio card). */
    val onOpenResource: ((id: String, name: String) -> Unit)? = null,
    /** Toggles the task checkbox at [index] (0-based in source order). */
    val onToggleTask: ((index: Int) -> Unit)? = null,
)
