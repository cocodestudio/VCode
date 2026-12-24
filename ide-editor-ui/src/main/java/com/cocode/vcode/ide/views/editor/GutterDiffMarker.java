package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;

/**
 * Pure-data marker models for editor gutter diff bars and inline merge-conflict line tinting.
 * Keeps {@code :ide-editor-ui} decoupled from JGit and {@code :ide-tools}.
 */
public final class GutterDiffMarker {

    public enum Kind {
        ADDED,
        MODIFIED,
        DELETED
    }

    public final int startLine;
    public final int endLine;
    @NonNull
    public final Kind kind;

    public GutterDiffMarker(int startLine, int endLine, @NonNull Kind kind) {
        this.startLine = startLine;
        this.endLine = Math.max(startLine, endLine);
        this.kind = kind;
    }

    /**
     * Binary-searches a sorted, non-overlapping marker array for the first entry whose
     * {@code endLine >= firstVisibleLine}. Runs in O(log H) with zero allocations.
     */
    public static int findFirstVisibleIndex(@NonNull GutterDiffMarker[] sorted, int firstVisibleLine) {
        int lo = 0;
        int hi = sorted.length - 1;
        int result = sorted.length;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted[mid].endLine >= firstVisibleLine) {
                result = mid;
                hi = mid - 1;
            } else {
                lo = mid + 1;
            }
        }
        return result;
    }

    /**
     * Line coordinates (0-based inclusive) for a single merge conflict block in the editor canvas.
     */
    public static final class ConflictHighlightRange {
        public final int startLine;
        public final int separatorLine;
        public final int endLine;

        public ConflictHighlightRange(int startLine, int separatorLine, int endLine) {
            this.startLine = startLine;
            this.separatorLine = separatorLine;
            this.endLine = endLine;
        }

        /**
         * Binary-searches sorted conflict ranges for the first block with
         * {@code endLine >= firstVisibleLine}. Runs in O(log C) with zero allocations.
         */
        public static int findFirstVisibleConflictIndex(@NonNull ConflictHighlightRange[] sorted,
                                                        int firstVisibleLine) {
            int lo = 0;
            int hi = sorted.length - 1;
            int result = sorted.length;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (sorted[mid].endLine >= firstVisibleLine) {
                    result = mid;
                    hi = mid - 1;
                } else {
                    lo = mid + 1;
                }
            }
            return result;
        }
    }
}
