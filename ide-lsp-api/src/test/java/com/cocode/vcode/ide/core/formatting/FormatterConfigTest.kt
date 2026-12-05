package com.cocode.vcode.ide.core.formatting

import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FormatterConfigTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesCleanFlatYamlWithStrictBooleansAndComments() {
        val yaml = """
            # Project rules
            printWidth: 100
            tabWidth: 4
            useTabs: true
            semi: false
            singleQuote: true
            quoteProps: consistent
            trailingComma: es5
            arrowParens: avoid
            proseWrap: always
            htmlWhitespaceSensitivity: ignore
            endOfLine: crlf
            embeddedLanguageFormatting: off
            singleAttributePerLine: true
            unknownFutureKey: ignoredValue
            malformed line without colon

            json:
              tabWidth: 2
              trailingComma: none
        """.trimIndent()

        val overlay = FormatterConfigParser.parse(yaml)
        assertEquals(100, overlay.printWidth)
        assertEquals(4, overlay.tabWidth)
        assertEquals(true, overlay.useTabs)
        assertEquals(false, overlay.semi)
        assertEquals(true, overlay.singleQuote)
        assertEquals(QuoteProps.CONSISTENT, overlay.quoteProps)
        assertEquals(TrailingComma.ES5, overlay.trailingComma)
        assertEquals(ArrowParens.AVOID, overlay.arrowParens)
        assertEquals(ProseWrap.ALWAYS, overlay.proseWrap)
        assertEquals(HtmlWhitespaceSensitivity.IGNORE, overlay.htmlWhitespaceSensitivity)
        assertEquals(EndOfLine.CRLF, overlay.endOfLine)
        // Strict boolean: "off" must not be coerced to false; it must parse as EmbeddedLanguageFormatting.OFF
        assertEquals(EmbeddedLanguageFormatting.OFF, overlay.embeddedLanguageFormatting)
        assertEquals(true, overlay.singleAttributePerLine)

        val jsonResolved = overlay.forLanguage("json").mergeOnto(FormatterOptions.DEFAULT)
        assertEquals(100, jsonResolved.printWidth)
        assertEquals(2, jsonResolved.tabWidth)
        assertEquals(TrailingComma.NONE, jsonResolved.trailingComma)
    }

    @Test
    fun parsesJsoncWithCommentsTrailingCommasAndOverrides() {
        val jsonc = """
            // Line comment before root object
            {
              /* Block comment */
              "printWidth": 120,
              "singleQuote": true,
              "trailingComma": "none",
              "overrides": [
                {
                  "files": ["*.html", "*.htm"],
                  "options": {
                    "printWidth": 90,
                    "singleAttributePerLine": true,
                  }
                }
              ],
            }
        """.trimIndent()

        val overlay = FormatterConfigParser.parse(jsonc)
        assertEquals(120, overlay.printWidth)
        assertEquals(true, overlay.singleQuote)
        assertEquals(TrailingComma.NONE, overlay.trailingComma)

        val htmlOpts = overlay.forLanguage("html").mergeOnto(FormatterOptions.DEFAULT)
        assertEquals(90, htmlOpts.printWidth)
        assertEquals(true, htmlOpts.singleAttributePerLine)
        assertEquals(true, htmlOpts.singleQuote)
    }

    @Test
    fun serializeToYamlRoundTripsAllOptions() {
        val custom = FormatterOptions(
            printWidth = 100,
            tabWidth = 4,
            useTabs = true,
            semi = false,
            singleQuote = true,
            quoteProps = QuoteProps.CONSISTENT,
            jsxSingleQuote = true,
            trailingComma = TrailingComma.ES5,
            bracketSpacing = false,
            bracketSameLine = true,
            arrowParens = ArrowParens.AVOID,
            requirePragma = true,
            insertPragma = true,
            proseWrap = ProseWrap.ALWAYS,
            htmlWhitespaceSensitivity = HtmlWhitespaceSensitivity.STRICT,
            vueIndentScriptAndStyle = true,
            endOfLine = EndOfLine.CRLF,
            embeddedLanguageFormatting = EmbeddedLanguageFormatting.OFF,
            singleAttributePerLine = true
        )
        val yaml = FormatterConfigParser.serializeToYaml(custom)
        val reparsed = FormatterConfigParser.parse(yaml).mergeOnto(FormatterOptions.DEFAULT)
        assertEquals(custom, reparsed)
    }

    @Test
    fun resolvesFourLayerPrecedenceAndWalksUpwardWithCacheInvalidation() {
        val projectRoot = tempFolder.newFolder("project")
        val subDir = File(projectRoot, "src/nested")
        subDir.mkdirs()
        val targetFile = File(subDir, "app.js")
        targetFile.writeText("const x = 1;")

        val rootRc = File(projectRoot, ".formatterrc")
        rootRc.writeText("printWidth: 110\nsingleQuote: true\n")

        val resolver = FormatterConfigResolver(DefaultVirtualFileSystem.getInstance())

        val globalOverlay = FormatterOptionsOverlay(
            printWidth = 90,
            tabWidth = 4,
            semi = false
        )
        val workspaceOverlay = FormatterOptionsOverlay(
            tabWidth = 3 // e.g. .vcode/settings.json overrides global tabWidth
        )
        val callOverrides = FormatterOptionsOverlay(
            trailingComma = TrailingComma.NONE
        )

        val resolved = resolver.resolve(
            filePath = targetFile.absolutePath,
            projectRoot = projectRoot.absolutePath,
            languageId = "javascript",
            globalOverlay = globalOverlay,
            workspaceOverlay = workspaceOverlay,
            callOverrides = callOverrides
        )

        // Layer 4 (.formatterrc) overrides global printWidth (90 -> 110) and default singleQuote (false -> true)
        assertEquals(110, resolved.printWidth)
        assertEquals(true, resolved.singleQuote)
        // Layer 3 (.vcode/settings.json) overrides global tabWidth (4 -> 3)
        assertEquals(3, resolved.tabWidth)
        // Layer 2 (global) semi=false preserved when not overridden
        assertEquals(false, resolved.semi)
        // Per-call override applied last
        assertEquals(TrailingComma.NONE, resolved.trailingComma)

        // Nested .formatterrc takes precedence over root .formatterrc
        val nestedRc = File(subDir, ".formatterrc")
        nestedRc.writeText("printWidth: 64\n")
        val foundNested = resolver.findNearestFormatterRc(targetFile.absolutePath, projectRoot.absolutePath)
        assertNotNull(foundNested)
        assertEquals(nestedRc.canonicalPath, File(foundNested!!.path).canonicalPath)

        val nestedResolved = resolver.resolve(
            filePath = targetFile.absolutePath,
            projectRoot = projectRoot.absolutePath,
            languageId = "javascript",
            globalOverlay = globalOverlay
        )
        assertEquals(64, nestedResolved.printWidth)

        // Cache invalidation when .formatterrc is updated (different size + mod time)
        nestedRc.writeText("printWidth: 72\nsemi: true\n")
        nestedRc.setLastModified(System.currentTimeMillis() + 5000L)
        val updatedResolved = resolver.resolve(
            filePath = targetFile.absolutePath,
            projectRoot = projectRoot.absolutePath,
            languageId = "javascript",
            globalOverlay = globalOverlay
        )
        assertEquals(72, updatedResolved.printWidth)
        assertEquals(true, updatedResolved.semi)

        // Outside project root: returns null when no .formatterrc exists inside root
        nestedRc.delete()
        rootRc.delete()
        assertNull(resolver.findNearestFormatterRc(targetFile.absolutePath, projectRoot.absolutePath))
    }
}
