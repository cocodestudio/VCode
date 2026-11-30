package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.index.ExportTableSnapshot;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;

/**
 * Type-safe bridge casting generic {@link CstLease}, {@link IndexedParseState}, and
 * {@link ExportTableSnapshot} contracts to JS/web AST and export table types inside the
 * language-implementation module.
 */
public final class JsCstSupport {

    private JsCstSupport() {
    }

    @Nullable
    public static JsSyntaxTree tree(@Nullable CstLease lease) {
        if (lease == null || lease.isClosed()) {
            return null;
        }
        Object raw = lease.getSyntaxTreeAttachment();
        return raw instanceof JsSyntaxTree ? (JsSyntaxTree) raw : null;
    }

    @Nullable
    public static ScopeTree scope(@Nullable CstLease lease) {
        if (lease == null || lease.isClosed()) {
            return null;
        }
        Object raw = lease.getScopeTreeAttachment();
        return raw instanceof ScopeTree ? (ScopeTree) raw : null;
    }

    @Nullable
    public static JsSyntaxTree tree(@Nullable com.cocode.vcode.ide.core.language.ParseResult parseResult) {
        return parseResult != null ? parseResult.getSyntaxTree(JsSyntaxTree.class) : null;
    }

    @Nullable
    public static ParseResult parseState(@Nullable IndexedParseState state) {
        return state instanceof ParseResult ? (ParseResult) state : null;
    }

    @Nullable
    public static ParseResult getParseResult(@Nullable WorkspaceIndex index, @Nullable String uri) {
        return index != null && uri != null ? parseState(index.getParseResult(uri)) : null;
    }

    @Nullable
    public static ParseResult getOrParseJsFile(@Nullable WorkspaceIndex index, @Nullable File file) {
        return index != null && file != null ? parseState(index.getOrParseJsFile(file)) : null;
    }

    @Nullable
    public static JsExportTable exportTable(@Nullable ExportTableSnapshot snapshot) {
        return snapshot instanceof JsExportTable ? (JsExportTable) snapshot : null;
    }
}
