package com.cocode.vcode.ide.core.language.json

import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.doc.Doc
import com.cocode.vcode.ide.core.formatting.doc.breakParent
import com.cocode.vcode.ide.core.formatting.doc.concat
import com.cocode.vcode.ide.core.formatting.doc.group
import com.cocode.vcode.ide.core.formatting.doc.hardline
import com.cocode.vcode.ide.core.formatting.doc.indent
import com.cocode.vcode.ide.core.formatting.doc.line
import com.cocode.vcode.ide.core.formatting.doc.lineSuffix
import com.cocode.vcode.ide.core.formatting.doc.softline
import com.cocode.vcode.ide.core.formatting.doc.text

/**
 * Converts a [JsonFormatParser.JsonDocument] into a Wadler-Lindig [Doc] tree.
 */
object JsonDocBuilder {

    fun build(doc: JsonFormatParser.JsonDocument, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()

        for (i in doc.leadingComments.indices) {
            val c = doc.leadingComments[i]
            if (i > 0 && c.hasBlankLineBefore) parts.add(hardline)
            parts.add(text(c.text))
            parts.add(hardline)
        }

        if (doc.root != null) {
            val rootDoc = if (doc.rootIgnored) {
                text(source.substring(doc.root.start, doc.root.end))
            } else {
                buildValue(doc.root, source, options)
            }
            parts.add(rootDoc)
        }

        for (c in doc.trailingComments) {
            parts.add(hardline)
            if (c.hasBlankLineBefore) parts.add(hardline)
            parts.add(text(c.text))
        }

        parts.add(hardline)
        return concat(parts)
    }

    private fun buildValue(
        value: JsonFormatParser.JsonValue,
        source: String,
        options: FormatterOptions
    ): Doc = when (value) {
        is JsonFormatParser.JsonString -> text(value.raw)
        is JsonFormatParser.JsonNumber -> text(value.normalized)
        is JsonFormatParser.JsonLiteral -> text(value.value)
        is JsonFormatParser.JsonObject -> buildObject(value, source, options)
        is JsonFormatParser.JsonArray -> buildArray(value, source, options)
    }

    private fun buildObject(
        obj: JsonFormatParser.JsonObject,
        source: String,
        options: FormatterOptions
    ): Doc {
        if (obj.properties.isEmpty() && obj.innerTrailingComments.isEmpty()) {
            return text("{}")
        }
        val inner = ArrayList<Doc>()

        for (i in obj.properties.indices) {
            val prop = obj.properties[i]
            if (i > 0) {
                inner.add(text(","))
                inner.add(hardline)
                if (prop.hasBlankLineBefore) inner.add(hardline)
            }
            if (prop.leadingComments.isNotEmpty()) {
                for (c in prop.leadingComments) {
                    if (c.hasBlankLineBefore && i == 0) inner.add(hardline)
                    inner.add(text(c.text))
                    inner.add(hardline)
                }
            }
            if (prop.ignored) {
                inner.add(text(source.substring(prop.start, prop.end)))
            } else {
                inner.add(text(prop.key.raw))
                inner.add(text(": "))
                inner.add(buildValue(prop.value, source, options))
            }
            if (prop.trailingComment != null) {
                inner.add(lineSuffix(text(" ${prop.trailingComment.text}")))
            }
        }

        for (c in obj.innerTrailingComments) {
            inner.add(hardline)
            if (c.hasBlankLineBefore) inner.add(hardline)
            inner.add(text(c.text))
        }

        return concat(
            text("{"),
            indent(concat(hardline, concat(inner))),
            hardline,
            text("}"),
            breakParent
        )
    }

    private fun buildArray(
        arr: JsonFormatParser.JsonArray,
        source: String,
        options: FormatterOptions
    ): Doc {
        if (arr.elements.isEmpty() && arr.innerTrailingComments.isEmpty()) {
            return text("[]")
        }
        val inner = ArrayList<Doc>()
        var hasComments = arr.innerTrailingComments.isNotEmpty()

        for (i in arr.elements.indices) {
            val elem = arr.elements[i]
            if (i > 0) {
                inner.add(text(","))
                inner.add(line)
                if (elem.hasBlankLineBefore) inner.add(hardline)
            }
            if (elem.leadingComments.isNotEmpty()) {
                hasComments = true
                for (c in elem.leadingComments) {
                    inner.add(text(c.text))
                    inner.add(hardline)
                }
            }
            if (elem.ignored) {
                inner.add(text(source.substring(elem.start, elem.end)))
            } else {
                inner.add(buildValue(elem.value, source, options))
            }
            if (elem.trailingComment != null) {
                hasComments = true
                inner.add(lineSuffix(text(" ${elem.trailingComment.text}")))
            }
        }

        for (c in arr.innerTrailingComments) {
            inner.add(hardline)
            if (c.hasBlankLineBefore) inner.add(hardline)
            inner.add(text(c.text))
        }

        if (hasComments) inner.add(breakParent)
        return group(
            concat(
                text("["),
                indent(concat(softline, concat(inner))),
                softline,
                text("]")
            ),
            shouldBreak = hasComments
        )
    }
}
