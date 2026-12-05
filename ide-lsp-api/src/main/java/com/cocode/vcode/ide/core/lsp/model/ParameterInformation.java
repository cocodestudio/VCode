package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Objects;

/**
 * Canonical LSP 3.17 parameter entry inside a {@link SignatureInformation}.
 */
public final class ParameterInformation {

    public final String label;
    public final MarkupContent documentation;

    public ParameterInformation(String label, MarkupContent documentation) {
        this.label = label != null ? label : "";
        this.documentation = documentation;
    }

    public ParameterInformation(String label, @Nullable String documentationMarkdown) {
        this(label, (documentationMarkdown != null && !documentationMarkdown.isEmpty())
                ? MarkupContent.markdown(documentationMarkdown)
                : null);
    }

    public ParameterInformation(String label) {
        this(label, (MarkupContent) null);
    }

    @Nullable
    public String getDocumentationText() {
        return documentation != null ? documentation.value : null;
    }

    @NonNull
    @Override
    public String toString() {
        return label;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ParameterInformation)) return false;
        ParameterInformation that = (ParameterInformation) o;
        return Objects.equals(label, that.label) && Objects.equals(documentation, that.documentation);
    }

    @Override
    public int hashCode() {
        return Objects.hash(label, documentation);
    }
}
