package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Represents a choice tabstop presenting a constrained set of options (${1|GET,POST,PUT|}).
 */
public class ChoiceNode extends TabstopNode {

    private final List<String> choices;

    public ChoiceNode(int index, @NonNull List<String> choices) {
        super(index);
        this.choices = new ArrayList<>(Objects.requireNonNull(choices, "choices cannot be null"));
    }

    @NonNull
    public List<String> getChoices() {
        return Collections.unmodifiableList(choices);
    }

    @Override
    public void toPlainText(@NonNull StringBuilder sb) {
        if (!choices.isEmpty()) {
            sb.append(choices.get(0));
        }
    }

    @Override
    public void toSnippetString(@NonNull StringBuilder sb) {
        sb.append("${").append(getIndex()).append('|');
        for (int i = 0; i < choices.size(); i++) {
            if (i > 0) sb.append(',');
            String choice = choices.get(i);
            for (int j = 0; j < choice.length(); j++) {
                char c = choice.charAt(j);
                if (c == ',' || c == '|' || c == '\\') {
                    sb.append('\\');
                }
                sb.append(c);
            }
        }
        sb.append("|}");
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof ChoiceNode)) return false;
        if (!super.equals(obj)) return false;
        ChoiceNode other = (ChoiceNode) obj;
        return choices.equals(other.choices);
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), choices);
    }

    @NonNull
    @Override
    public String toString() {
        return "ChoiceNode($" + getIndex() + ", choices=" + choices + ")";
    }
}

