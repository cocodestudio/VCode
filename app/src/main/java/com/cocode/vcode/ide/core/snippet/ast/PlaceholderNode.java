package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Represents a tabstop placeholder containing default content (${1:default}).
 * Placeholders can contain nested snippets or inner placeholders (${1:fn(${2:param})}).
 */
public class PlaceholderNode extends TabstopNode {

    private final List<SnippetNode> children;

    public PlaceholderNode(int index) {
        this(index, new ArrayList<>());
    }

    public PlaceholderNode(int index, @NonNull List<SnippetNode> children) {
        super(index);
        this.children = new ArrayList<>(Objects.requireNonNull(children, "children cannot be null"));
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
        for (SnippetNode child : children) {
            child.toPlainText(sb);
        }
    }

    @Override
    public void toSnippetString(@NonNull StringBuilder sb) {
        sb.append("${").append(getIndex()).append(':');
        for (SnippetNode child : children) {
            if (child instanceof TextNode) {
                ((TextNode) child).toSnippetString(sb, true);
            } else {
                child.toSnippetString(sb);
            }
        }
        sb.append('}');
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof PlaceholderNode)) return false;
        if (!super.equals(obj)) return false;
        PlaceholderNode other = (PlaceholderNode) obj;
        return children.equals(other.children);
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), children);
    }

    @NonNull
    @Override
    public String toString() {
        return "PlaceholderNode($" + getIndex() + ", children=" + children + ")";
    }
}

