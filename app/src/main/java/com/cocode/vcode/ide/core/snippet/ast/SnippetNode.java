package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Base node in the TextMate snippet Abstract Syntax Tree.
 * Every marker in a snippet template (literals, tabstops, placeholders, choices, variables)
 * extends this base class to support recursive tree traversal and text generation.
 */
public abstract class SnippetNode {

    /**
     * Recursively appends the unformatted plain-text representation of this node
     * into the provided buffer, resolving default placeholder text and first choice values.
     *
     * @param sb Target buffer accumulating plain-text output.
     */
    public abstract void toPlainText(@NonNull StringBuilder sb);

    /**
     * Returns the plain-text value of this node.
     */
    @NonNull
    public String toPlainText() {
        StringBuilder sb = new StringBuilder();
        toPlainText(sb);
        return sb.toString();
    }

    /**
     * Recursively reconstructs the normalized TextMate snippet markup representation
     * of this node with proper syntax escaping.
     *
     * @param sb Target buffer accumulating snippet markup.
     */
    public abstract void toSnippetString(@NonNull StringBuilder sb);

    /**
     * Returns the normalized TextMate snippet markup string of this node.
     */
    @NonNull
    public String toSnippetString() {
        StringBuilder sb = new StringBuilder();
        toSnippetString(sb);
        return sb.toString();
    }
}

