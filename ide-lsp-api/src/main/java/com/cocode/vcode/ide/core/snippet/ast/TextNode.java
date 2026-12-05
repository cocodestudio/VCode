package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.Objects;

/**
 * Represents a literal text segment in a snippet template.
 */
public class TextNode extends SnippetNode {

    private final String text;

    public TextNode(@NonNull String text) {
        this.text = Objects.requireNonNull(text, "text cannot be null");
    }

    @NonNull
    public String getText() {
        return text;
    }

    @Override
    public void toPlainText(@NonNull StringBuilder sb) {
        sb.append(text);
    }

    @Override
    public void toSnippetString(@NonNull StringBuilder sb) {
        toSnippetString(sb, false);
    }

    /**
     * Serializes this text node, conditionally escaping closing braces if nested within a placeholder.
     */
    public void toSnippetString(@NonNull StringBuilder sb, boolean insidePlaceholder) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '$' || c == '\\' || (insidePlaceholder && c == '}')) {
                sb.append('\\');
            }
            sb.append(c);
        }
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof TextNode)) return false;
        TextNode other = (TextNode) obj;
        return text.equals(other.text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @NonNull
    @Override
    public String toString() {
        return "TextNode(\"" + text + "\")";
    }
}

