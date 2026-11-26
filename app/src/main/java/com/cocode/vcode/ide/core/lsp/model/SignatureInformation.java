package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Canonical LSP 3.17 callable overload signature.
 */
public final class SignatureInformation {

    public final String label;
    public final MarkupContent documentation;
    public final List<ParameterInformation> parameters;
    public final int activeParameter;

    public SignatureInformation(String label,
                                MarkupContent documentation,
                                List<ParameterInformation> parameters,
                                int activeParameter) {
        this.label = label != null ? label : "";
        this.documentation = documentation;
        this.parameters = parameters != null
                ? Collections.unmodifiableList(new ArrayList<>(parameters))
                : Collections.emptyList();
        this.activeParameter = activeParameter;
    }

    public SignatureInformation(String label, MarkupContent documentation, List<ParameterInformation> parameters) {
        this(label, documentation, parameters, -1);
    }

    public SignatureInformation(String label, @Nullable String documentationMarkdown, List<ParameterInformation> parameters) {
        this(label,
                (documentationMarkdown != null && !documentationMarkdown.isEmpty())
                        ? MarkupContent.markdown(documentationMarkdown)
                        : null,
                parameters,
                -1);
    }

    public SignatureInformation(String label, List<ParameterInformation> parameters) {
        this(label, (MarkupContent) null, parameters, -1);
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
        if (!(o instanceof SignatureInformation)) return false;
        SignatureInformation that = (SignatureInformation) o;
        return activeParameter == that.activeParameter &&
                Objects.equals(label, that.label) &&
                Objects.equals(documentation, that.documentation) &&
                Objects.equals(parameters, that.parameters);
    }

    @Override
    public int hashCode() {
        return Objects.hash(label, documentation, parameters, activeParameter);
    }
}
