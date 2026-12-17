import groovy.json.JsonSlurper
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// Syncs vendored spec/render/ from sibling ../ivynote (or GitHub) locally;
// in CI (when CI env var is set) only verifies the committed copy against VERSION.
val syncRenderSpec = tasks.register<Exec>("syncRenderSpec") {
    group = "render"
    description = "Syncs or verifies spec/render/ against ivynote."
    workingDir = rootProject.projectDir
    commandLine("bash", rootProject.file("scripts/sync-render-spec.sh").absolutePath)
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
}

@CacheableTask
abstract class GenerateRenderTokensTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val tokensFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val stampFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val tokensBytes = tokensFile.get().asFile.readBytes()
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(tokensBytes)
            .joinToString("") { "%02x".format(it) }

        val stamp = mutableMapOf("describe" to "unknown", "commit" to "unknown")
        val sf = stampFile.get().asFile
        if (sf.exists()) {
            sf.readLines(Charsets.UTF_8).forEach { line ->
                val eq = line.indexOf('=')
                if (eq > 0) {
                    val key = line.substring(0, eq)
                    val value = line.substring(eq + 1)
                    if (key in stamp && value.isNotEmpty()) stamp[key] = value
                }
            }
        }

        @Suppress("UNCHECKED_CAST")
        val data = JsonSlurper().parse(tokensBytes, "UTF-8") as Map<String, Any?>
        val version = (data["version"] as Number).toInt()
        @Suppress("UNCHECKED_CAST")
        val colorMap = data["color"] as Map<String, Map<String, String>>
        val lightColors = colorMap.getValue("light")
        val darkColors = colorMap.getValue("dark")
        val colorKeys = lightColors.keys.toList()
        val knownTokens = colorKeys.toSet()
        require(darkColors.keys == knownTokens) { "color.light and color.dark keys do not match" }

        @Suppress("UNCHECKED_CAST")
        val fonts = data["font"] as Map<String, List<String>>
        @Suppress("UNCHECKED_CAST")
        val prose = data["prose"] as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val variants = (data["variant"] as? Map<String, Map<String, Any?>>).orEmpty()

        fun camelCase(name: String): String {
            val parts = name.split('-', '_')
            return parts.first() + parts.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) }
        }

        fun enumName(name: String): String = name.uppercase().replace('-', '_')

        fun ktString(s: String): String {
            val escaped = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\$", "\\\$").replace("\n", "\\n")
            return "\"$escaped\""
        }

        fun ktDouble(v: Number): String {
            val d = v.toDouble()
            val s = "%.6f".format(Locale.ROOT, d).trimEnd('0').trimEnd('.')
            return if ('.' in s) s else "$s.0"
        }

        fun parseHex(hex: String): Triple<Int, Int, Int> {
            val h = hex.removePrefix("#")
            require(h.length == 6) { "Expected 6-digit hex color, got '$hex'" }
            return Triple(h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16), h.substring(4, 6).toInt(16))
        }

        fun ktRgb(hex: String): String {
            val (r, g, b) = parseHex(hex)
            return "RenderRgb($r, $g, $b)"
        }

        fun ktLength(valObj: Any?): String = when (valObj) {
            is Number -> "RenderLength.Px(${ktDouble(valObj)})"
            else -> {
                val s = valObj.toString().trim()
                when {
                    s.endsWith("em") -> "RenderLength.Em(${ktDouble(s.removeSuffix("em").toDouble())})"
                    s.endsWith("vh") -> "RenderLength.Vh(${ktDouble(s.removeSuffix("vh").toDouble())})"
                    s.endsWith("px") -> "RenderLength.Px(${ktDouble(s.removeSuffix("px").toDouble())})"
                    else -> error("Unsupported length token: '$valObj'")
                }
            }
        }

        fun ktColorSpec(spec: String): String = when {
            spec == "transparent" -> "RenderColorSpec.Transparent"
            spec.startsWith("#") -> "RenderColorSpec.Fixed(${ktRgb(spec)}, 1.0)"
            '/' in spec -> {
                val (name, alpha) = spec.split('/', limit = 2)
                require(name in knownTokens) { "Unknown color token: '$name'" }
                "RenderColorSpec.Token(RenderColorToken.${enumName(name)}, ${ktDouble(alpha.toDouble())})"
            }
            else -> {
                require(spec in knownTokens) { "Unknown color token: '$spec'" }
                "RenderColorSpec.Token(RenderColorToken.${enumName(spec)}, 1.0)"
            }
        }

        fun ktFontFamily(name: String): String = when (name) {
            "sans" -> "RenderFontFamily.SANS"
            "serif" -> "RenderFontFamily.SERIF"
            "mono" -> "RenderFontFamily.MONO"
            else -> error("Unknown font family: '$name'")
        }

        fun ktUnderlineStyle(name: String): String = when (name) {
            "solid" -> "RenderUnderlineStyle.SOLID"
            "dashed" -> "RenderUnderlineStyle.DASHED"
            else -> error("Unknown underline style: '$name'")
        }

        @Suppress("UNCHECKED_CAST")
        fun mapOf(m: Map<String, Any?>, key: String): Map<String, Any?> = m.getValue(key) as Map<String, Any?>

        val lines = mutableListOf<String>()
        fun a(s: String = "") { lines += s }

        a("// @generated from spec/render/tokens.json by :core:generateRenderTokens — DO NOT EDIT.")
        a("package app.ivynote.core.render")
        a()
        a("data class RenderRgb(val r: Int, val g: Int, val b: Int) {")
        a("    fun toArgb(alpha: Double = 1.0): Int {")
        a("        val a = (alpha.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()")
        a("        return (a shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)")
        a("    }")
        a("}")
        a()
        a("data class RenderRgba(val r: Int, val g: Int, val b: Int, val alpha: Double) {")
        a("    val argb: Int get() = RenderRgb(r, g, b).toArgb(alpha)")
        a("    companion object {")
        a("        val TRANSPARENT = RenderRgba(0, 0, 0, 0.0)")
        a("    }")
        a("}")
        a()
        a("enum class RenderColorToken(val key: String) {")
        colorKeys.forEachIndexed { idx, k ->
            val sep = if (idx < colorKeys.lastIndex) "," else ";"
            a("    ${enumName(k)}(${ktString(k)})$sep")
        }
        a("}")
        a()
        a("sealed interface RenderColorSpec {")
        a("    data class Token(val token: RenderColorToken, val alpha: Double = 1.0) : RenderColorSpec")
        a("    data class Fixed(val rgb: RenderRgb, val alpha: Double = 1.0) : RenderColorSpec")
        a("    data object Transparent : RenderColorSpec")
        a()
        a("    fun resolve(palette: RenderPalette): RenderRgba = when (this) {")
        a("        is Token -> palette[token].let { RenderRgba(it.r, it.g, it.b, alpha) }")
        a("        is Fixed -> RenderRgba(rgb.r, rgb.g, rgb.b, alpha)")
        a("        Transparent -> RenderRgba.TRANSPARENT")
        a("    }")
        a("}")
        a()
        a("data class RenderPalette(")
        colorKeys.forEachIndexed { idx, k ->
            val comma = if (idx < colorKeys.lastIndex) "," else ""
            a("    val ${camelCase(k)}: RenderRgb$comma")
        }
        a(") {")
        a("    operator fun get(token: RenderColorToken): RenderRgb = when (token) {")
        for (k in colorKeys) {
            a("        RenderColorToken.${enumName(k)} -> ${camelCase(k)}")
        }
        a("    }")
        a("}")
        a()
        a("sealed interface RenderLength {")
        a("    data class Px(val value: Double) : RenderLength")
        a("    data class Em(val value: Double) : RenderLength")
        a("    data class Vh(val value: Double) : RenderLength")
        a()
        a("    fun resolve(fontSize: Double, viewportHeight: Double = 800.0): Double = when (this) {")
        a("        is Px -> value")
        a("        is Em -> value * fontSize")
        a("        is Vh -> (value / 100.0) * viewportHeight")
        a("    }")
        a("}")
        a()
        a("enum class RenderFontFamily { SANS, SERIF, MONO }")
        a("enum class RenderTheme { LIGHT, DARK }")
        a("enum class RenderVariant { STANDARD, ${variants.keys.joinToString(", ") { enumName(it) }} }")
        a("enum class RenderUnderlineStyle { SOLID, DASHED }")
        a()
        a("data class RenderBaseTokens(")
        a("    val font: RenderFontFamily,")
        a("    val size: Double,")
        a("    val lineHeight: Double,")
        a("    val color: RenderColorSpec,")
        a(")")
        a()
        a("data class RenderHeadingTokens(")
        a("    val font: RenderFontFamily?,")
        a("    val weight: Int,")
        a("    val size: RenderLength?,")
        a("    val lineHeight: Double?,")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a(")")
        a()
        a("data class RenderSpacingTokens(val before: RenderLength, val after: RenderLength)")
        a()
        a("data class RenderListTokens(")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a("    val indent: Double,")
        a("    val itemGap: Double,")
        a("    val nestedBefore: Double,")
        a("    val nestedAfter: Double,")
        a("    val marker: RenderColorSpec,")
        a(")")
        a()
        a("data class RenderTaskTokens(")
        a("    val box: RenderLength,")
        a("    val boxTop: RenderLength,")
        a("    val radius: RenderLength,")
        a("    val border: Double,")
        a("    val borderColor: RenderColorSpec,")
        a("    val checked: RenderColorSpec,")
        a("    val check: RenderColorSpec,")
        a("    val gap: Double,")
        a("    val doneColor: RenderColorSpec,")
        a("    val doneStrike: Boolean,")
        a(")")
        a()
        a("data class RenderLinkTokens(")
        a("    val color: RenderColorSpec,")
        a("    val underline: RenderColorSpec,")
        a("    val hoverUnderline: RenderColorSpec,")
        a("    val thickness: Double,")
        a("    val offset: Double,")
        a(")")
        a()
        a("data class RenderWikiMissingTokens(val color: RenderColorSpec, val style: RenderUnderlineStyle)")
        a()
        a("data class RenderStrongTokens(val weight: Int)")
        a()
        a("data class RenderInlineCodeTokens(")
        a("    val font: RenderFontFamily,")
        a("    val size: RenderLength,")
        a("    val background: RenderColorSpec,")
        a("    val radius: Double,")
        a("    val padX: Double,")
        a("    val padY: Double,")
        a(")")
        a()
        a("data class RenderCodeBlockTokens(")
        a("    val font: RenderFontFamily,")
        a("    val size: Double,")
        a("    val lineHeight: Double,")
        a("    val background: RenderColorSpec,")
        a("    val radius: Double,")
        a("    val padX: Double,")
        a("    val padY: Double,")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a(")")
        a()
        a("data class RenderBlockquoteTokens(")
        a("    val font: RenderFontFamily,")
        a("    val color: RenderColorSpec,")
        a("    val bar: Double,")
        a("    val barColor: RenderColorSpec,")
        a("    val padLeft: Double,")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a(")")
        a()
        a("data class RenderRuleTokens(val height: Double, val color: RenderColorSpec, val before: RenderLength, val after: RenderLength)")
        a()
        a("data class RenderImageTokens(")
        a("    val radius: Double,")
        a("    val maxHeight: RenderLength,")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a("    val placeholder: RenderColorSpec,")
        a("    val placeholderHeight: Double,")
        a(")")
        a()
        a("data class RenderTableTokens(")
        a("    val size: RenderLength,")
        a("    val lineHeight: Double,")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a("    val padX: Double,")
        a("    val padY: Double,")
        a("    val border: Double,")
        a("    val borderColor: RenderColorSpec,")
        a("    val headWeight: Int,")
        a("    val headColor: RenderColorSpec,")
        a("    val headBackground: RenderColorSpec,")
        a(")")
        a()
        a("data class RenderMarkTokens(val background: RenderColorSpec, val radius: Double, val padX: Double)")
        a()
        a("data class RenderFileCardTokens(")
        a("    val size: Double,")
        a("    val background: RenderColorSpec,")
        a("    val color: RenderColorSpec,")
        a("    val radius: Double,")
        a("    val padX: Double,")
        a("    val padY: Double,")
        a("    val gap: Double,")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a(")")
        a()
        a("data class RenderDueStateTokens(val color: RenderColorSpec, val background: RenderColorSpec)")
        a()
        a("data class RenderDueTokens(")
        a("    val size: RenderLength,")
        a("    val lineHeight: Double,")
        a("    val padX: Double,")
        a("    val marginLeft: Double,")
        a("    val radius: Double,")
        a("    val normal: RenderDueStateTokens,")
        a("    val today: RenderDueStateTokens,")
        a("    val over: RenderDueStateTokens,")
        a("    val repeat: RenderDueStateTokens,")
        a("    val done: RenderDueStateTokens,")
        a(")")
        a()
        a("data class RenderPropertiesTokens(")
        a("    val before: RenderLength,")
        a("    val after: RenderLength,")
        a("    val size: RenderLength,")
        a("    val background: RenderColorSpec,")
        a("    val radius: Double,")
        a("    val padX: Double,")
        a("    val padY: Double,")
        a("    val rowGap: Double,")
        a("    val keyMinWidth: RenderLength,")
        a("    val keyColor: RenderColorSpec,")
        a("    val keyGap: Double,")
        a(")")
        a()
        a("data class RenderNoticeTokens(val size: RenderLength, val color: RenderColorSpec)")
        a()
        a("data class RenderProseTokens(")
        a("    val base: RenderBaseTokens,")
        a("    val h1: RenderHeadingTokens,")
        a("    val h2: RenderHeadingTokens,")
        a("    val h3: RenderHeadingTokens,")
        a("    val h4: RenderHeadingTokens,")
        a("    val h5: RenderHeadingTokens,")
        a("    val h6: RenderHeadingTokens,")
        a("    val paragraph: RenderSpacingTokens,")
        a("    val list: RenderListTokens,")
        a("    val task: RenderTaskTokens,")
        a("    val link: RenderLinkTokens,")
        a("    val wikiMissing: RenderWikiMissingTokens,")
        a("    val strong: RenderStrongTokens,")
        a("    val inlineCode: RenderInlineCodeTokens,")
        a("    val codeBlock: RenderCodeBlockTokens,")
        a("    val blockquote: RenderBlockquoteTokens,")
        a("    val rule: RenderRuleTokens,")
        a("    val image: RenderImageTokens,")
        a("    val table: RenderTableTokens,")
        a("    val mark: RenderMarkTokens,")
        a("    val fileCard: RenderFileCardTokens,")
        a("    val due: RenderDueTokens,")
        a("    val properties: RenderPropertiesTokens,")
        a("    val notice: RenderNoticeTokens,")
        a("    val selection: RenderColorSpec,")
        a(") {")
        a("    fun heading(level: Int): RenderHeadingTokens = when (level) {")
        a("        1 -> h1")
        a("        2 -> h2")
        a("        3 -> h3")
        a("        4 -> h4")
        a("        5 -> h5")
        a("        else -> h6")
        a("    }")
        a("}")
        a()
        a("object RenderTokens {")
        a("    const val version: Int = $version")
        a("    const val sourceSha256: String = ${ktString(sha256)}")
        a("    /** The ivynote version (git describe) and commit the render spec comes from. */")
        a("    const val coreDescribe: String = ${ktString(stamp.getValue("describe"))}")
        a("    const val coreCommit: String = ${ktString(stamp.getValue("commit"))}")
        a()

        for ((themeName, cmap) in listOf("light" to lightColors, "dark" to darkColors)) {
            a("    val ${themeName}Palette = RenderPalette(")
            colorKeys.forEachIndexed { idx, k ->
                val comma = if (idx < colorKeys.lastIndex) "," else ""
                a("        ${camelCase(k)} = ${ktRgb(cmap.getValue(k))}$comma")
            }
            a("    )")
            a()
        }

        a("    fun palette(theme: RenderTheme): RenderPalette = if (theme == RenderTheme.DARK) darkPalette else lightPalette")
        a()
        a("    val fontSans: List<String> = listOf(${fonts.getValue("sans").joinToString(", ", transform = ::ktString)})")
        a("    val fontSerif: List<String> = listOf(${fonts.getValue("serif").joinToString(", ", transform = ::ktString)})")
        a("    val fontMono: List<String> = listOf(${fonts.getValue("mono").joinToString(", ", transform = ::ktString)})")
        a()
        a("    fun fontStack(family: RenderFontFamily): List<String> = when (family) {")
        a("        RenderFontFamily.SANS -> fontSans")
        a("        RenderFontFamily.SERIF -> fontSerif")
        a("        RenderFontFamily.MONO -> fontMono")
        a("    }")
        a()

        fun emitHeading(h: Map<String, Any?>): String {
            val font = (h["font"] as? String)?.let(::ktFontFamily) ?: "null"
            val weight = (h.getValue("weight") as Number).toInt()
            val size = h["size"]?.let(::ktLength) ?: "null"
            val lh = (h["lineHeight"] as? Number)?.let(::ktDouble) ?: "null"
            val before = ktLength(h.getValue("before"))
            val after = ktLength(h.getValue("after"))
            return "RenderHeadingTokens(font = $font, weight = $weight, size = $size, lineHeight = $lh, before = $before, after = $after)"
        }

        fun emitDueState(d: Map<String, Any?>): String =
            "RenderDueStateTokens(color = ${ktColorSpec(d.getValue("color") as String)}, background = ${ktColorSpec(d.getValue("background") as String)})"

        val b = mapOf(prose, "base")
        @Suppress("UNCHECKED_CAST")
        val headings = prose.getValue("heading") as Map<String, Map<String, Any?>>
        val pg = mapOf(prose, "paragraph")
        val ls = mapOf(prose, "list")
        val tk = mapOf(prose, "task")
        val lk = mapOf(prose, "link")
        val wm = mapOf(prose, "wikiMissing")
        val st = mapOf(prose, "strong")
        val ic = mapOf(prose, "inlineCode")
        val cb = mapOf(prose, "codeBlock")
        val bq = mapOf(prose, "blockquote")
        val rl = mapOf(prose, "rule")
        val im = mapOf(prose, "image")
        val tb = mapOf(prose, "table")
        val mk = mapOf(prose, "mark")
        val fc = mapOf(prose, "fileCard")
        val du = mapOf(prose, "due")
        val pr = mapOf(prose, "properties")
        val nt = mapOf(prose, "notice")

        a("    val prose = RenderProseTokens(")
        a("        base = RenderBaseTokens(font = ${ktFontFamily(b.getValue("font") as String)}, size = ${ktDouble(b.getValue("size") as Number)}, lineHeight = ${ktDouble(b.getValue("lineHeight") as Number)}, color = ${ktColorSpec(b.getValue("color") as String)}),")
        for (lvl in listOf("1", "2", "3", "4", "5", "6")) {
            a("        h$lvl = ${emitHeading(headings.getValue(lvl))},")
        }
        a("        paragraph = RenderSpacingTokens(before = ${ktLength(pg.getValue("before"))}, after = ${ktLength(pg.getValue("after"))}),")
        a("        list = RenderListTokens(before = ${ktLength(ls.getValue("before"))}, after = ${ktLength(ls.getValue("after"))}, indent = ${ktDouble(ls.getValue("indent") as Number)}, itemGap = ${ktDouble(ls.getValue("itemGap") as Number)}, nestedBefore = ${ktDouble(ls.getValue("nestedBefore") as Number)}, nestedAfter = ${ktDouble(ls.getValue("nestedAfter") as Number)}, marker = ${ktColorSpec(ls.getValue("marker") as String)}),")
        a("        task = RenderTaskTokens(box = ${ktLength(tk.getValue("box"))}, boxTop = ${ktLength(tk.getValue("boxTop"))}, radius = ${ktLength(tk.getValue("radius"))}, border = ${ktDouble(tk.getValue("border") as Number)}, borderColor = ${ktColorSpec(tk.getValue("borderColor") as String)}, checked = ${ktColorSpec(tk.getValue("checked") as String)}, check = ${ktColorSpec(tk.getValue("check") as String)}, gap = ${ktDouble(tk.getValue("gap") as Number)}, doneColor = ${ktColorSpec(tk.getValue("doneColor") as String)}, doneStrike = ${tk.getValue("doneStrike") as Boolean}),")
        a("        link = RenderLinkTokens(color = ${ktColorSpec(lk.getValue("color") as String)}, underline = ${ktColorSpec(lk.getValue("underline") as String)}, hoverUnderline = ${ktColorSpec(lk.getValue("hoverUnderline") as String)}, thickness = ${ktDouble(lk.getValue("thickness") as Number)}, offset = ${ktDouble(lk.getValue("offset") as Number)}),")
        a("        wikiMissing = RenderWikiMissingTokens(color = ${ktColorSpec(wm.getValue("color") as String)}, style = ${ktUnderlineStyle(wm.getValue("style") as String)}),")
        a("        strong = RenderStrongTokens(weight = ${(st.getValue("weight") as Number).toInt()}),")
        a("        inlineCode = RenderInlineCodeTokens(font = ${ktFontFamily(ic.getValue("font") as String)}, size = ${ktLength(ic.getValue("size"))}, background = ${ktColorSpec(ic.getValue("background") as String)}, radius = ${ktDouble(ic.getValue("radius") as Number)}, padX = ${ktDouble(ic.getValue("padX") as Number)}, padY = ${ktDouble(ic.getValue("padY") as Number)}),")
        a("        codeBlock = RenderCodeBlockTokens(font = ${ktFontFamily(cb.getValue("font") as String)}, size = ${ktDouble(cb.getValue("size") as Number)}, lineHeight = ${ktDouble(cb.getValue("lineHeight") as Number)}, background = ${ktColorSpec(cb.getValue("background") as String)}, radius = ${ktDouble(cb.getValue("radius") as Number)}, padX = ${ktDouble(cb.getValue("padX") as Number)}, padY = ${ktDouble(cb.getValue("padY") as Number)}, before = ${ktLength(cb.getValue("before"))}, after = ${ktLength(cb.getValue("after"))}),")
        a("        blockquote = RenderBlockquoteTokens(font = ${ktFontFamily(bq.getValue("font") as String)}, color = ${ktColorSpec(bq.getValue("color") as String)}, bar = ${ktDouble(bq.getValue("bar") as Number)}, barColor = ${ktColorSpec(bq.getValue("barColor") as String)}, padLeft = ${ktDouble(bq.getValue("padLeft") as Number)}, before = ${ktLength(bq.getValue("before"))}, after = ${ktLength(bq.getValue("after"))}),")
        a("        rule = RenderRuleTokens(height = ${ktDouble(rl.getValue("height") as Number)}, color = ${ktColorSpec(rl.getValue("color") as String)}, before = ${ktLength(rl.getValue("before"))}, after = ${ktLength(rl.getValue("after"))}),")
        a("        image = RenderImageTokens(radius = ${ktDouble(im.getValue("radius") as Number)}, maxHeight = ${ktLength(im.getValue("maxHeight"))}, before = ${ktLength(im.getValue("before"))}, after = ${ktLength(im.getValue("after"))}, placeholder = ${ktColorSpec(im.getValue("placeholder") as String)}, placeholderHeight = ${ktDouble(im.getValue("placeholderHeight") as Number)}),")
        a("        table = RenderTableTokens(size = ${ktLength(tb.getValue("size"))}, lineHeight = ${ktDouble(tb.getValue("lineHeight") as Number)}, before = ${ktLength(tb.getValue("before"))}, after = ${ktLength(tb.getValue("after"))}, padX = ${ktDouble(tb.getValue("padX") as Number)}, padY = ${ktDouble(tb.getValue("padY") as Number)}, border = ${ktDouble(tb.getValue("border") as Number)}, borderColor = ${ktColorSpec(tb.getValue("borderColor") as String)}, headWeight = ${(tb.getValue("headWeight") as Number).toInt()}, headColor = ${ktColorSpec(tb.getValue("headColor") as String)}, headBackground = ${ktColorSpec(tb.getValue("headBackground") as String)}),")
        a("        mark = RenderMarkTokens(background = ${ktColorSpec(mk.getValue("background") as String)}, radius = ${ktDouble(mk.getValue("radius") as Number)}, padX = ${ktDouble(mk.getValue("padX") as Number)}),")
        a("        fileCard = RenderFileCardTokens(size = ${ktDouble(fc.getValue("size") as Number)}, background = ${ktColorSpec(fc.getValue("background") as String)}, color = ${ktColorSpec(fc.getValue("color") as String)}, radius = ${ktDouble(fc.getValue("radius") as Number)}, padX = ${ktDouble(fc.getValue("padX") as Number)}, padY = ${ktDouble(fc.getValue("padY") as Number)}, gap = ${ktDouble(fc.getValue("gap") as Number)}, before = ${ktLength(fc.getValue("before"))}, after = ${ktLength(fc.getValue("after"))}),")
        a("        due = RenderDueTokens(size = ${ktLength(du.getValue("size"))}, lineHeight = ${ktDouble(du.getValue("lineHeight") as Number)}, padX = ${ktDouble(du.getValue("padX") as Number)}, marginLeft = ${ktDouble(du.getValue("marginLeft") as Number)}, radius = ${ktDouble(du.getValue("radius") as Number)}, normal = ${emitDueState(mapOf(du, "normal"))}, today = ${emitDueState(mapOf(du, "today"))}, over = ${emitDueState(mapOf(du, "over"))}, repeat = ${emitDueState(mapOf(du, "repeat"))}, done = ${emitDueState(mapOf(du, "done"))}),")
        a("        properties = RenderPropertiesTokens(before = ${ktLength(pr["before"] ?: 0)}, after = ${ktLength(pr["after"] ?: 0)}, size = ${ktLength(pr.getValue("size"))}, background = ${ktColorSpec(pr.getValue("background") as String)}, radius = ${ktDouble(pr.getValue("radius") as Number)}, padX = ${ktDouble(pr.getValue("padX") as Number)}, padY = ${ktDouble(pr.getValue("padY") as Number)}, rowGap = ${ktDouble(pr.getValue("rowGap") as Number)}, keyMinWidth = ${ktLength(pr.getValue("keyMinWidth"))}, keyColor = ${ktColorSpec(pr.getValue("keyColor") as String)}, keyGap = ${ktDouble(pr.getValue("keyGap") as Number)}),")
        a("        notice = RenderNoticeTokens(size = ${ktLength(nt.getValue("size"))}, color = ${ktColorSpec(nt.getValue("color") as String)}),")
        a("        selection = ${ktColorSpec(prose.getValue("selection") as String)},")
        a("    )")
        a()

        a("    fun prose(variant: RenderVariant = RenderVariant.STANDARD, baseFontSize: Double? = null): RenderProseTokens {")
        a("        var out = when (variant) {")
        a("            RenderVariant.STANDARD -> prose")
        for ((vname, vdata) in variants) {
            val parts = mutableListOf<String>()
            @Suppress("UNCHECKED_CAST")
            (vdata["base"] as? Map<String, Any?>)?.let { vb ->
                val baseArgs = mutableListOf<String>()
                (vb["font"] as? String)?.let { baseArgs += "font = ${ktFontFamily(it)}" }
                (vb["size"] as? Number)?.let { baseArgs += "size = ${ktDouble(it)}" }
                (vb["lineHeight"] as? Number)?.let { baseArgs += "lineHeight = ${ktDouble(it)}" }
                (vb["color"] as? String)?.let { baseArgs += "color = ${ktColorSpec(it)}" }
                if (baseArgs.isNotEmpty()) parts += "base = prose.base.copy(${baseArgs.joinToString(", ")})"
            }
            @Suppress("UNCHECKED_CAST")
            (vdata["heading"] as? Map<String, Map<String, Any?>>)?.forEach { (lvl, vh) ->
                val hArgs = mutableListOf<String>()
                (vh["font"] as? String)?.let { hArgs += "font = ${ktFontFamily(it)}" }
                (vh["weight"] as? Number)?.let { hArgs += "weight = ${it.toInt()}" }
                vh["size"]?.let { hArgs += "size = ${ktLength(it)}" }
                (vh["lineHeight"] as? Number)?.let { hArgs += "lineHeight = ${ktDouble(it)}" }
                vh["before"]?.let { hArgs += "before = ${ktLength(it)}" }
                vh["after"]?.let { hArgs += "after = ${ktLength(it)}" }
                if (hArgs.isNotEmpty()) parts += "h$lvl = prose.h$lvl.copy(${hArgs.joinToString(", ")})"
            }
            @Suppress("UNCHECKED_CAST")
            (vdata["paragraph"] as? Map<String, Any?>)?.let { vp ->
                val pArgs = mutableListOf<String>()
                vp["before"]?.let { pArgs += "before = ${ktLength(it)}" }
                vp["after"]?.let { pArgs += "after = ${ktLength(it)}" }
                if (pArgs.isNotEmpty()) parts += "paragraph = prose.paragraph.copy(${pArgs.joinToString(", ")})"
            }
            if (parts.isEmpty()) {
                a("            RenderVariant.${enumName(vname)} -> prose")
            } else {
                a("            RenderVariant.${enumName(vname)} -> prose.copy(${parts.joinToString(", ")})")
            }
        }
        a("        }")
        a("        if (baseFontSize != null) {")
        a("            out = out.copy(base = out.base.copy(size = baseFontSize))")
        a("        }")
        a("        return out")
        a("    }")
        a("}")
        a()

        val outFile = File(outputDir.get().asFile, "app/ivynote/core/render/RenderTokens.kt")
        outFile.parentFile.mkdirs()
        val content = lines.joinToString("\n")
        if (!outFile.exists() || outFile.readText(Charsets.UTF_8) != content) {
            outFile.writeText(content, Charsets.UTF_8)
        }
    }
}

val generateRenderTokens = tasks.register<GenerateRenderTokensTask>("generateRenderTokens") {
    group = "render"
    description = "Generates RenderTokens.kt from spec/render/tokens.json and spec/render/VERSION."
    dependsOn(syncRenderSpec)
    tokensFile.set(rootProject.file("spec/render/tokens.json"))
    stampFile.set(rootProject.file("spec/render/VERSION"))
    outputDir.set(layout.buildDirectory.dir("generated/source/renderTokens/kotlin"))
}

sourceSets.main {
    kotlin.srcDir(generateRenderTokens.map { it.outputDir })
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    implementation(libs.commonmark.ext.task.list.items)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
    systemProperty("ivy.specDir", rootProject.file("spec/render").absolutePath)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
