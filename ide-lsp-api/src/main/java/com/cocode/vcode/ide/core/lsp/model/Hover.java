package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Objects;

/**
 * Canonical LSP 3.17 hover response holding markup documentation and optional target range.
 */
public final class Hover {

    public final MarkupContent contents;
    public final LspRange range;

    public Hover(MarkupContent contents, LspRange range) {
        this.contents = contents;
        this.range = range;
    }

    public Hover(MarkupContent contents) {
        this(contents, null);
    }

    public Hover(String markdownText) {
        this(MarkupContent.markdown(markdownText), null);
    }

    public Hover(String markdownText, LspRange range) {
        this(MarkupContent.markdown(markdownText), range);
    }

    /**
     * Parameter-ordered convenience overload matching legacy hover providers.
     */
    public Hover(@Nullable LspRange range, @Nullable String markdownText) {
        this(MarkupContent.markdown(markdownText), range);
    }

    @Nullable
    public LspRange getRange() {
        return range;
    }

    @NonNull
    public String getMarkdownContent() {
        return contents != null && contents.value != null ? contents.value : "";
    }

    @NonNull
    @Override
    public String toString() {
        return "Hover{" + contents + (range != null ? " at " + range : "") + '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Hover)) return false;
        Hover hover = (Hover) o;
        return Objects.equals(contents, hover.contents) && Objects.equals(range, hover.range);
    }

    @Override
    public int hashCode() {
        return Objects.hash(contents, range);
    }
}
