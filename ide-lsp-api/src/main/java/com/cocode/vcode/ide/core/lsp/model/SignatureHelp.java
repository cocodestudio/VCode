package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Canonical LSP 3.17 SignatureHelp model with optional opening-parenthesis document offset.
 */
public final class SignatureHelp {

    public final List<SignatureInformation> signatures;
    public final int activeSignature;
    public final int activeParameter;
    public final int openParenOffset;

    public SignatureHelp(List<SignatureInformation> signatures,
                         int activeSignature,
                         int activeParameter,
                         int openParenOffset) {
        this.signatures = signatures != null
                ? Collections.unmodifiableList(new ArrayList<>(signatures))
                : Collections.emptyList();
        this.activeSignature = activeSignature;
        this.activeParameter = activeParameter;
        this.openParenOffset = openParenOffset;
    }

    public SignatureHelp(List<SignatureInformation> signatures, int activeSignature, int activeParameter) {
        this(signatures, activeSignature, activeParameter, -1);
    }

    public SignatureHelp(List<SignatureInformation> signatures) {
        this(signatures, 0, 0, -1);
    }

    @NonNull
    @Override
    public String toString() {
        return "SignatureHelp{activeSig=" + activeSignature
                + ", activeParam=" + activeParameter
                + ", openParen=" + openParenOffset
                + ", sigs=" + signatures.size() + '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SignatureHelp)) return false;
        SignatureHelp that = (SignatureHelp) o;
        return activeSignature == that.activeSignature &&
                activeParameter == that.activeParameter &&
                openParenOffset == that.openParenOffset &&
                Objects.equals(signatures, that.signatures);
    }

    @Override
    public int hashCode() {
        return Objects.hash(signatures, activeSignature, activeParameter, openParenOffset);
    }
}
