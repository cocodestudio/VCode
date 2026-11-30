package com.cocode.vcode.ide.core.snippet;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import java.util.Objects;

/**
 * Encapsulates a declared TextMate snippet definition, containing its display title,
 * trigger prefix, snippet body template, documentation description, and language scope.
 */
public class TextMateSnippet {

    private final String name;
    private final String prefix;
    private final String body;
    private final String description;
    private final String scope;

    public TextMateSnippet(
            @NonNull String name,
            @NonNull String prefix,
            @NonNull String body,
            @NonNull String description,
            @Nullable String scope) {
        this.name = Objects.requireNonNull(name, "name cannot be null");
        this.prefix = Objects.requireNonNull(prefix, "prefix cannot be null");
        this.body = Objects.requireNonNull(body, "body cannot be null");
        this.description = Objects.requireNonNull(description, "description cannot be null");
        this.scope = scope;
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public String getPrefix() {
        return prefix;
    }

    @NonNull
    public String getBody() {
        return body;
    }

    @NonNull
    public String getDescription() {
        return description;
    }

    @Nullable
    public String getScope() {
        return scope;
    }

    /**
     * Converts this TextMate snippet into an IDE {@link CompletionItem} for code completion popups.
     */
    @NonNull
    public CompletionItem toCompletionItem() {
        String label = (name != null && !name.isEmpty()) ? name : prefix;
        CompletionItem item = new CompletionItem(label, body, description, CompletionItem.Type.SNIPPET, 0);
        item.setFilterText(prefix);
        item.setSnippet(true);
        item.setInsertTextFormat(com.cocode.vcode.ide.core.lsp.model.InsertTextFormat.SNIPPET);
        return item;
    }

    @NonNull
    @Override
    public String toString() {
        return "TextMateSnippet(prefix='" + prefix + "', name='" + name + "')";
    }
}

