package app.ivynote.core.render

import app.ivynote.core.EnStrings
import app.ivynote.core.Tasks
import app.ivynote.core.ZhStrings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

class RenderASTTest {
    private val json = Json { ignoreUnknownKeys = false }

    private fun specDir(): File {
        val fromProp = System.getProperty("ivy.specDir")?.let(::File)
        if (fromProp != null && fromProp.isDirectory) return fromProp
        var cur = File(System.getProperty("user.dir")).canonicalFile
        repeat(4) {
            val candidate = File(cur, "spec/render")
            if (candidate.isDirectory) return candidate
            cur = cur.parentFile ?: return@repeat
        }
        error("Could not locate spec/render directory")
    }

    @Test
    fun allFixturesMatchGoldenAST() {
        val fixturesDir = File(specDir(), "fixtures")
        val mdFiles = fixturesDir.listFiles { f -> f.isFile && f.name.endsWith(".md") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue(mdFiles.isNotEmpty(), "No fixture .md files found in ${fixturesDir.absolutePath}")

        for (mdFile in mdFiles) {
            val name = mdFile.name.removeSuffix(".md")
            val astFile = File(fixturesDir, "$name.ast.json")
            assertTrue(astFile.exists(), "Missing golden AST file: ${astFile.name}")

            val markdown = mdFile.readText(Charsets.UTF_8)
            val expected = json.parseToJsonElement(astFile.readText(Charsets.UTF_8))
            val actual = MarkdownParser.parse(markdown).toJsonElement()

            val diff = firstJsonDifference(actual, expected, "")
            if (diff != null) {
                fail("Fixture $name diverged at ${diff.path}:\n  actual:   ${diff.actual}\n  expected: ${diff.expected}")
            }
        }
    }

    /** Each task's checked state, in `index` order. */
    private fun checks(doc: RenderDoc): List<Boolean> {
        val out = sortedMapOf<Int, Boolean>()
        fun walk(blocks: List<RenderBlock>) {
            for (b in blocks) when (b) {
                is RenderBlock.ListBlock -> b.children.forEach { item ->
                    item.task?.let { out[it.index] = it.checked }
                    walk(item.children)
                }
                is RenderBlock.Blockquote -> walk(b.children)
                else -> {}
            }
        }
        walk(doc.children)
        return out.values.toList()
    }

    // Spec §3: toggling task i and parsing again flips task i and no other.
    @Test
    fun toggleByIndexFlipsOnlyThatTaskInEveryFixture() {
        val fixtures = File(specDir(), "fixtures").listFiles { f -> f.name.endsWith(".md") }.orEmpty().sortedBy { it.name }
        assertTrue(fixtures.any { it.name == "09-task-index.md" })
        val today = LocalDate.of(2026, 12, 16)
        for (f in fixtures) {
            val src = f.readText(Charsets.UTF_8)
            val before = checks(MarkdownParser.parse(src))
            assertEquals(before.size, MarkdownParser.taskLines(src).size, "${f.name}: task lines")
            before.forEachIndexed { i, done ->
                val toggled = Tasks.toggleByIndex(src, i, today)
                // Checking a repeating task adds its next occurrence, open, above it.
                val repeated = toggled.count { it == '\n' } > src.count { it == '\n' }
                val want = before.take(i) + (if (repeated) listOf(false, true) else listOf(!done)) + before.drop(i + 1)
                assertEquals(want, checks(MarkdownParser.parse(toggled)), "${f.name}: toggling task $i")
            }
        }
    }

    @Test
    fun taskLinesFollowTheAST() {
        val src = File(specDir(), "fixtures/09-task-index.md").readText(Charsets.UTF_8)
        val lines = src.split('\n')
        assertEquals(
            listOf(
                "- [ ] first",
                "  - [x] child of first",
                "> - [ ] in a quote",
                "> - [x] also in the quote",
                "1. [ ] ordered",
                "   > - [ ] in a quote inside an item",
                "- [ ] last",
            ),
            MarkdownParser.taskLines(src).map { lines[it] },
        )
        assertEquals(listOf(3, 4), MarkdownParser.taskLines("---\nt: 1\n---\n- [ ] a\r\n- [x] b"))
        assertEquals("- [ ] a", Tasks.toggleByIndex("- [ ] a", 1))
    }

    @Test
    fun coreVersionMatchesSpecStamp() {
        val stamp = File(specDir(), "VERSION").readLines(Charsets.UTF_8)
        fun value(key: String): String? =
            stamp.firstOrNull { it.startsWith("$key=") }?.substring(key.length + 1)
        assertEquals(value("describe"), RenderTokens.coreDescribe)
        assertEquals(value("commit"), RenderTokens.coreCommit)
        assertNotEquals("unknown", RenderTokens.coreDescribe)
    }

    @Test
    fun renderTokensMatchSpecJson() {
        val bytes = File(specDir(), "tokens.json").readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(digest, RenderTokens.sourceSha256)
        assertEquals(1, RenderTokens.version)

        val standard = RenderTokens.prose(RenderVariant.STANDARD)
        assertEquals(16.0, standard.base.size)
        assertEquals(1.85, standard.base.lineHeight)
        assertEquals(25.6, standard.h1.size?.resolve(standard.base.size) ?: -1.0, 0.001)

        val custom = RenderTokens.prose(RenderVariant.STANDARD, baseFontSize = 20.0)
        assertEquals(20.0, custom.base.size)
        assertEquals(32.0, custom.h1.size?.resolve(custom.base.size) ?: -1.0, 0.001)

        val reading = RenderTokens.prose(RenderVariant.READING)
        assertEquals(1.9, reading.base.lineHeight)
        assertEquals(48.0, reading.h1.before.resolve(reading.base.size), 0.001)
        assertEquals(22.0, reading.paragraph.before.resolve(20.0), 0.001)

        val compact = RenderTokens.prose(RenderVariant.COMPACT)
        assertEquals(15.0, compact.base.size)
        assertEquals(1.8, compact.base.lineHeight)

        val ivy35 = RenderTokens.prose.blockquote.barColor.resolve(RenderTokens.lightPalette)
        assertEquals(0.35, ivy35.alpha, 0.001)
        assertEquals(0x28, ivy35.r)
    }

    @Test
    fun spacingCollapseAndContainerMerging() {
        val md = """
            # Title

            First paragraph.

            > Outer quote.
            >
            > > Inner quote.

            ---

            ```js
            code
            ```
        """.trimIndent()
        val doc = MarkdownParser.parse(md)
        val leaves = RenderLayoutPlanner.plan(doc, RenderTokens.prose)

        assertEquals(6, leaves.size)
        assertEquals(0.0, leaves[0].spaceBefore, 0.001)
        // H1 (after=12) -> P (before=16) => max(12, 16) = 16
        assertEquals(16.0, leaves[1].spaceBefore, 0.001)
        // P (after=16) -> Blockquote (before=20) wrapping P (before=16) => 20
        assertEquals(20.0, leaves[2].spaceBefore, 0.001)
        assertEquals(1, leaves[2].quotes.size)
        assertEquals(20.0, leaves[2].contentIndent, 0.001)
        // Outer P -> Inner Blockquote => 20, depth 2
        assertEquals(20.0, leaves[3].spaceBefore, 0.001)
        assertEquals(2, leaves[3].quotes.size)
        assertEquals(40.0, leaves[3].contentIndent, 0.001)
        // Outer Blockquote (after=20) -> Rule (before=36) => 36
        assertEquals(36.0, leaves[4].spaceBefore, 0.001)
        // Rule (after=36) -> CodeBlock (before=20) => 36
        assertEquals(36.0, leaves[5].spaceBefore, 0.001)
    }

    @Test
    fun tightAndLooseListSpacing() {
        val md = """
            - one
            - two
              - nested a

            A paragraph.

            - loose 1

            - loose 2

              second para
        """.trimIndent()
        val doc = MarkdownParser.parse(md)
        val leaves = RenderLayoutPlanner.plan(doc, RenderTokens.prose)
        assertEquals(7, leaves.size)
        assertEquals(0.0, leaves[0].spaceBefore, 0.001)
        assertEquals(6.0, leaves[1].spaceBefore, 0.001)
        assertEquals(6.0, leaves[2].spaceBefore, 0.001)
        assertEquals(16.0, leaves[3].spaceBefore, 0.001)
        assertEquals(16.0, leaves[4].spaceBefore, 0.001)
        assertEquals(6.0, leaves[5].spaceBefore, 0.001)
        assertEquals(6.0, leaves[6].spaceBefore, 0.001)
    }

    @Test
    fun toggleByIndexSkipsCodeBlocks() {
        val md = """
            ```md
            - [ ] not a task
            ```
            - [ ] first
            - [x] second
              - [ ] nested
        """.trimIndent()
        val toggled0 = Tasks.toggleByIndex(md, 0, LocalDate.of(2026, 12, 16))
        assertTrue(toggled0.contains("- [ ] not a task"))
        assertTrue(toggled0.contains("- [x] first"))

        val toggled2 = Tasks.toggleByIndex(md, 2, LocalDate.of(2026, 12, 16))
        assertTrue(toggled2.contains("  - [x] nested"))
    }

    @Test
    fun dueAndRepeatDescriptions() {
        val today = LocalDate.of(2026, 11, 14)
        val dueToday = Tasks.Due(today, null)
        val dueTomorrow = Tasks.Due(today.plusDays(1), LocalTime.of(9, 0))

        assertEquals("今天", ZhStrings.describeDue(dueToday, today))
        assertEquals("明天 09:00", ZhStrings.describeDue(dueTomorrow, today))
        assertEquals("Today", EnStrings.describeDue(dueToday, today))
        assertEquals("Tomorrow 09:00", EnStrings.describeDue(dueTomorrow, today))

        val monthly = Tasks.parseRepeat("every month")!!
        val twoWeeks = Tasks.parseRepeat("every 2 weeks")!!
        assertEquals("每月", ZhStrings.describeRepeat(monthly))
        assertEquals("每 2 周", ZhStrings.describeRepeat(twoWeeks))
        assertEquals("Every month", EnStrings.describeRepeat(monthly))
        assertEquals("Every 2 weeks", EnStrings.describeRepeat(twoWeeks))
    }

    @Test
    fun htmlRendererCoversSpecRules() {
        val md = """
            # Hello

            **Bold** and ==mark== and [bad](javascript:alert(1)).

            ```ivy-query
            from: #work
            ```
        """.trimIndent()
        val html = MarkdownHTMLRenderer.render(md, MarkdownHTMLRenderer.Options(strings = EnStrings))
        assertTrue(html.contains("<h1 id=\"hello\">Hello</h1>"))
        assertTrue(html.contains("<strong>Bold</strong>"))
        assertTrue(html.contains("<mark>mark</mark>"))
        assertFalse(html.contains("javascript:"))
        assertTrue(html.contains("Note query: open it in ivyNote to see its results."))
    }

    @Test
    fun edgeCaseNormalization() {
        // HTML entity inside mark & escapes
        val doc1 = MarkdownParser.parse("==a&amp;b== and \\*plain\\*")
        val p1 = doc1.children.single() as RenderBlock.Paragraph
        assertEquals(
            listOf(
                RenderInline.Mark("a&b"),
                RenderInline.Text(" and *plain*"),
            ),
            p1.children,
        )

        // Task starting directly with strong emphasis
        val doc2 = MarkdownParser.parse("- [x] **Done bold** 📅 2026-12-01")
        val list = doc2.children.single() as RenderBlock.ListBlock
        val item = list.children.single()
        assertEquals(RenderTaskInfo(checked = true, index = 0), item.task)
        val p2 = item.children.single() as RenderBlock.Paragraph
        assertEquals(
            listOf(
                RenderInline.Strong(listOf(RenderInline.Text("Done bold"))),
                RenderInline.Text(" "),
                RenderInline.Due(RenderDueKind.DATE, date = "2026-12-01"),
            ),
            p2.children,
        )

        // Link kinds
        assertEquals(RenderAST.LinkClassification(RenderLinkKind.URL), RenderAST.linkKind("https://ivynote.app"))
        assertEquals(RenderAST.LinkClassification(RenderLinkKind.NOTE, "note00001"), RenderAST.linkKind("ivy://note/note00001"))
        assertEquals(RenderAST.LinkClassification(RenderLinkKind.RES, "res000001"), RenderAST.linkKind("ivy://res/res000001"))
        assertEquals(RenderAST.LinkClassification(RenderLinkKind.OTHER), RenderAST.linkKind("#heading"))
        assertEquals(RenderAST.LinkClassification(RenderLinkKind.UNSAFE), RenderAST.linkKind("javascript:alert(1)"))
    }

    @Test
    fun largeDocumentParsesQuickly() {
        val body = buildString {
            repeat(500) { i ->
                append("## Section $i\n\n")
                append("Paragraph $i with **bold**, *italic*, `code`, ==mark== and [[Wiki $i]].\n\n")
                append("- [ ] Task $i 📅 2026-12-20 09:00\n")
                append("- [x] Done $i ✅ 2026-12-10\n\n")
            }
        }
        val doc = MarkdownParser.parse(body)
        val leaves = RenderLayoutPlanner.plan(doc, RenderTokens.prose)
        assertTrue(leaves.size >= 2000)
    }

    private data class JsonDiff(val path: String, val actual: String, val expected: String)

    private fun firstJsonDifference(actual: JsonElement, expected: JsonElement, path: String): JsonDiff? {
        val display = path.ifEmpty { "<root>" }
        if (actual is JsonNull && expected is JsonNull) return null
        if (actual is JsonNull || expected is JsonNull) {
            return JsonDiff(display, actual.toString(), expected.toString())
        }
        if (actual is JsonPrimitive && expected is JsonPrimitive) {
            if (actual.isString != expected.isString || actual.content != expected.content) {
                return JsonDiff(display, actual.toString(), expected.toString())
            }
            return null
        }
        if (actual is JsonArray && expected is JsonArray) {
            val count = minOf(actual.size, expected.size)
            for (i in 0 until count) {
                firstJsonDifference(actual[i], expected[i], "$path[$i]")?.let { return it }
            }
            if (actual.size != expected.size) {
                return JsonDiff("$display.size", actual.size.toString(), expected.size.toString())
            }
            return null
        }
        if (actual is JsonObject && expected is JsonObject) {
            val keys = (actual.keys + expected.keys).sorted()
            for (k in keys) {
                val childPath = if (path.isEmpty()) k else "$path.$k"
                val a = actual[k]
                val e = expected[k]
                when {
                    a == null && e != null -> return JsonDiff(childPath, "<missing>", e.toString())
                    a != null && e == null -> return JsonDiff(childPath, a.toString(), "<missing>")
                    a != null && e != null -> firstJsonDifference(a, e, childPath)?.let { return it }
                }
            }
            return null
        }
        return JsonDiff(display, actual.toString(), expected.toString())
    }
}
