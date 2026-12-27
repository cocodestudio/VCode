package com.cocode.vcode.ide.data.filetree;

import java.util.Objects;

/**
 * Immutable diagnostic count summary attached to a file or rolled up to an ancestor folder.
 */
public final class DiagnosticCountBadge {

    public static final DiagnosticCountBadge EMPTY = new DiagnosticCountBadge(0, 0);

    private final int errorCount;
    private final int warningCount;

    public DiagnosticCountBadge(int errorCount, int warningCount) {
        this.errorCount = Math.max(0, errorCount);
        this.warningCount = Math.max(0, warningCount);
    }

    public int getErrorCount() {
        return errorCount;
    }

    public int getWarningCount() {
        return warningCount;
    }

    public boolean hasAny() {
        return errorCount > 0 || warningCount > 0;
    }

    public boolean hasErrors() {
        return errorCount > 0;
    }

    public DiagnosticCountBadge plus(DiagnosticCountBadge other) {
        if (other == null || !other.hasAny()) {
            return this;
        }
        return new DiagnosticCountBadge(errorCount + other.errorCount, warningCount + other.warningCount);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DiagnosticCountBadge)) return false;
        DiagnosticCountBadge that = (DiagnosticCountBadge) o;
        return errorCount == that.errorCount && warningCount == that.warningCount;
    }

    @Override
    public int hashCode() {
        return Objects.hash(errorCount, warningCount);
    }
}
