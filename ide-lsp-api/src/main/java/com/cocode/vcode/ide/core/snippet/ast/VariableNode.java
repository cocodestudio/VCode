package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Represents a dynamic editor variable node in a snippet ($TM_FILENAME or ${TM_FILENAME:default}).
 */
public class VariableNode extends SnippetNode {

    private final String name;
    private final List<SnippetNode> children;

    public VariableNode(@NonNull String name) {
        this(name, new ArrayList<>());
    }

    public VariableNode(@NonNull String name, @NonNull List<SnippetNode> children) {
        this.name = Objects.requireNonNull(name, "name cannot be null");
        this.children = new ArrayList<>(Objects.requireNonNull(children, "children cannot be null"));
    }

    @NonNull
    public String getName() {
        return name;
    }

    public boolean hasChildren() {
        return !children.isEmpty();
    }

    public void addChild(@NonNull SnippetNode child) {
        this.children.add(Objects.requireNonNull(child, "child cannot be null"));
    }

    @NonNull
    public List<SnippetNode> getChildren() {
        return Collections.unmodifiableList(children);
    }

    @Override
    public void toPlainText(@NonNull StringBuilder sb) {
        // Output fallback children if variable was unresolved
        for (SnippetNode child : children) {
            child.toPlainText(sb);
        }
    }

    @Override
    public void toSnippetString(@NonNull StringBuilder sb) {
        if (children.isEmpty()) {
            sb.append('$').append(name);
        } else {
            sb.append("${").append(name).append(':');
            for (SnippetNode child : children) {
                if (child instanceof TextNode) {
                    ((TextNode) child).toSnippetString(sb, true);
                } else {
                    child.toSnippetString(sb);
                }
            }
            sb.append('}');
        }
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof VariableNode)) return false;
        VariableNode other = (VariableNode) obj;
        return name.equals(other.name) && children.equals(other.children);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, children);
    }

    @NonNull
    @Override
    public String toString() {
        return "VariableNode($" + name + (children.isEmpty() ? "" : ", children=" + children) + ")";
    }
}

