package app.ivynote.android.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.ivynote.core.EnStrings
import app.ivynote.core.ZhStrings
import app.ivynote.core.render.RenderTheme
import app.ivynote.core.render.RenderTokens
import app.ivynote.core.render.RenderVariant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import kotlin.test.assertTrue

/**
 * Renders every spec fixture in light and dark mode using the real Jetpack Compose
 * [NativeMarkdownView] on Robolectric native Skia graphics.
 *
 * Run with `-Divy.updateSnapshots=1` to write `spec/render/android/<fixture>.{light,dark}.png`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w760dp-h1800dp-xhdpi")
class RenderSnapshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun specDir(): File {
        val fromProp = System.getProperty("ivy.specDir")?.let(::File)
        if (fromProp != null && fromProp.isDirectory) return fromProp
        var cur = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(4) {
            val candidate = File(cur, "spec/render")
            if (candidate.isDirectory) return candidate
            cur = cur.parentFile ?: return@repeat
        }
        error("Could not locate spec/render directory")
    }

    private val updateSnapshots: Boolean
        get() = System.getProperty("ivy.updateSnapshots") == "1" || System.getenv("UPDATE_SNAPSHOTS") == "1"

    private fun makeReferenceSampleImage(): ImageBitmap {
        val bmp = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9EC9B0.toInt() }
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF287A52.toInt() }
        canvas.drawRect(0f, 0f, 480f, 240f, bg)
        canvas.drawCircle(120f, 120f, 60f, circle)
        return bmp.asImageBitmap()
    }

    private fun fixtureCallbacks(sample: ImageBitmap): RenderCallbacks = RenderCallbacks(
        resolveWikiTitle = { title ->
            if (title == "附件存储方案" || title == "Wiki") "note00001" else null
        },
        resourceKind = { id ->
            if (id.startsWith("file")) "file" else "image"
        },
        cachedImage = { src, resId ->
            if (resId != null || src == "https://example.com/a.png") sample else null
        },
    )

    private fun renderFixture(name: String, theme: RenderTheme) {
        val dir = specDir()
        val mdFile = File(dir, "fixtures/$name.md")
        val markdown = mdFile.readText(Charsets.UTF_8)
        val sample = makeReferenceSampleImage()
        val callbacks = fixtureCallbacks(sample)
        val fixedToday = LocalDate.of(2026, 12, 14)

        composeRule.setContent {
            NativeMarkdownView(
                markdown = markdown,
                variant = RenderVariant.STANDARD,
                theme = theme,
                interactiveTasks = true,
                maxColumnWidth = 680.dp,
                contentPadding = PaddingValues(horizontal = 36.dp, vertical = 32.dp),
                strings = ZhStrings,
                today = fixedToday,
                callbacks = callbacks,
                synchronousParse = true,
                modifier = Modifier.size(width = 752.dp, height = 1760.dp),
            )
        }
        composeRule.waitForIdle()

        val bgColor = RenderTokens.palette(theme).surface.toArgb(1.0)
        val raw = composeRule.runOnIdle {
            val content = composeRule.activity.findViewById<View>(android.R.id.content)
            val width = content.width.coerceAtLeast(1)
            val height = content.height.coerceAtLeast(1)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
                val canvas = Canvas(bmp)
                canvas.drawColor(bgColor)
                content.draw(canvas)
            }
        }
        val cropped = cropBottomBlankSpace(raw, bgColor, bottomMarginPx = 72)

        assertTrue(cropped.width > 100 && cropped.height > 60, "Rendered snapshot for $name/$theme is unexpectedly tiny")

        val outDir = File(dir, "android")
        val suffix = if (theme == RenderTheme.DARK) "dark" else "light"
        val outFile = File(outDir, "$name.$suffix.png")
        if (updateSnapshots) {
            outDir.mkdirs()
            outFile.outputStream().use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } else {
            assertTrue(outFile.exists(), "Missing committed snapshot: ${outFile.path} (run with -Divy.updateSnapshots=1)")
        }
    }

    /** Trims trailing uniform surface rows at the bottom while preserving a tidy margin. */
    private fun cropBottomBlankSpace(bmp: Bitmap, bgArgb: Int, bottomMarginPx: Int): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val row = IntArray(w)
        var lastContentY = 0
        for (y in h - 1 downTo 0) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            if (row.any { it != bgArgb }) {
                lastContentY = y
                break
            }
        }
        val targetH = (lastContentY + 1 + bottomMarginPx).coerceIn(120, h)
        return Bitmap.createBitmap(bmp, 0, 0, w, targetH)
    }

    @Test fun fixture01BlocksLight() = renderFixture("01-blocks", RenderTheme.LIGHT)
    @Test fun fixture01BlocksDark() = renderFixture("01-blocks", RenderTheme.DARK)
    @Test fun fixture02InlineLight() = renderFixture("02-inline", RenderTheme.LIGHT)
    @Test fun fixture02InlineDark() = renderFixture("02-inline", RenderTheme.DARK)
    @Test fun fixture03ListsTasksLight() = renderFixture("03-lists-tasks", RenderTheme.LIGHT)
    @Test fun fixture03ListsTasksDark() = renderFixture("03-lists-tasks", RenderTheme.DARK)
    @Test fun fixture04TableLight() = renderFixture("04-table", RenderTheme.LIGHT)
    @Test fun fixture04TableDark() = renderFixture("04-table", RenderTheme.DARK)
    @Test fun fixture05LinksLight() = renderFixture("05-links", RenderTheme.LIGHT)
    @Test fun fixture05LinksDark() = renderFixture("05-links", RenderTheme.DARK)
    @Test fun fixture06FrontmatterLight() = renderFixture("06-frontmatter", RenderTheme.LIGHT)
    @Test fun fixture06FrontmatterDark() = renderFixture("06-frontmatter", RenderTheme.DARK)
    @Test fun fixture07LockedLight() = renderFixture("07-locked", RenderTheme.LIGHT)
    @Test fun fixture07LockedDark() = renderFixture("07-locked", RenderTheme.DARK)
    @Test fun fixture08MixedLight() = renderFixture("08-mixed", RenderTheme.LIGHT)
    @Test fun fixture08MixedDark() = renderFixture("08-mixed", RenderTheme.DARK)

    @Test
    fun interactiveTaskToggleAndAccessibilitySemantics() {
        val toggled = mutableListOf<Int>()
        val md = """
            # Section One

            - [ ] first task
            - [x] second task
        """.trimIndent()

        composeRule.setContent {
            NativeMarkdownView(
                markdown = md,
                variant = RenderVariant.READING,
                theme = RenderTheme.LIGHT,
                interactiveTasks = true,
                strings = EnStrings,
                callbacks = RenderCallbacks(onToggleTask = { toggled.add(it) }),
                synchronousParse = true,
                modifier = Modifier.size(width = 600.dp, height = 400.dp),
            )
        }
        composeRule.waitForIdle()

        // Heading has accessibility heading semantic.
        composeRule.onNode(isHeading()).assertExists()

        // Two checkboxes: first unchecked, second checked; clicking each fires its source-order index.
        val checkboxes = composeRule.onAllNodes(isToggleable())
        checkboxes[0].assertIsOff().performClick()
        checkboxes[1].assertIsOn().performClick()
        composeRule.waitForIdle()

        assertTrue(toggled == listOf(0, 1), "Expected task indices [0, 1], got $toggled")
    }

    @Test
    fun lockedNoteRendersNoticeOnly() {
        val dir = specDir()
        val lockedMd = File(dir, "fixtures/07-locked.md").readText(Charsets.UTF_8)
        composeRule.setContent {
            NativeMarkdownView(
                markdown = lockedMd,
                strings = EnStrings,
                synchronousParse = true,
                modifier = Modifier.size(width = 600.dp, height = 200.dp),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("🔒 ${EnStrings.lockedNoteNotice}").assertExists()
        assertTrue(composeRule.onAllNodesWithText("ivy-encrypted", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
