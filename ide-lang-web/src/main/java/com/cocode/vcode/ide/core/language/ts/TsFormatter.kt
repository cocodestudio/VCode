package com.cocode.vcode.ide.core.language.ts

import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.FormatterResult
import com.cocode.vcode.ide.core.language.js.JsFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken

/**
 * Formatter for TypeScript and TSX files, delegating to [JsFormatter]'s lossless
 * JS/TS/JSX parser and Doc-IR printer with `parser = "ts"`.
 */
class TsFormatter @JvmOverloads constructor(indent: String? = null) : JsFormatter(indent) {

    override fun format(
        code: String,
        options: FormatterOptions,
        cursorOffset: Int,
        token: CancellationToken?
    ): FormatterResult {
        val tsOptions = if (options.parser == null) options.copy(parser = "ts") else options
        return super.format(code, tsOptions, cursorOffset, token)
    }
}
