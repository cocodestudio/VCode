package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Represents a numeric tabstop marker in a snippet template ($1, $2, or $0 for final cursor exit).
 */
public class TabstopNode extends SnippetNode {

    private final int index;

    public TabstopNode(int index) {
        this.index = index;
    }

    /**
     * Gets the zero-based or one-based index of this tabstop.
     * Index 0 always designates the final exit position of the snippet session.
     */
    public int getIndex() {
        return index;
    }

    /**
     * Checks if this tabstop represents the final exit position ($0).
     */
    public boolean isFinalTabstop() {
        return index == 0;
    }

    @Override
    public void toPlainText(@NonNull StringBuilder sb) {
        // Plain tabstops without default values contribute zero text to the plain preview
    }

    @Override
    public void toSnippetString(@NonNull StringBuilder sb) {
        sb.append('$').append(index);
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof TabstopNode)) return false;
        TabstopNode other = (TabstopNode) obj;
        return index == other.index;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(index);
    }

    @NonNull
    @Override
    public String toString() {
        return "TabstopNode($" + index + ")";
    }
}

