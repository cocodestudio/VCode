package com.cocode.vcode.ide.views.editor;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Verifies O(log H) binary search lookup over sorted gutter diff markers and conflict ranges.
 */
public class GutterDiffLookupTest {

    @Test
    public void findFirstVisibleIndex_handlesEmptySingleMultiSpanAndBounds() {
        GutterDiffMarker[] empty = new GutterDiffMarker[0];
        assertEquals(0, GutterDiffMarker.findFirstVisibleIndex(empty, 0));

        GutterDiffMarker[] markers = new GutterDiffMarker[] {
                new GutterDiffMarker(2, 2, GutterDiffMarker.Kind.ADDED),
                new GutterDiffMarker(10, 15, GutterDiffMarker.Kind.MODIFIED),
                new GutterDiffMarker(30, 30, GutterDiffMarker.Kind.DELETED)
        };

        assertEquals(0, GutterDiffMarker.findFirstVisibleIndex(markers, 0));
        assertEquals(0, GutterDiffMarker.findFirstVisibleIndex(markers, 2));
        assertEquals(1, GutterDiffMarker.findFirstVisibleIndex(markers, 3));
        assertEquals(1, GutterDiffMarker.findFirstVisibleIndex(markers, 12));
        assertEquals(1, GutterDiffMarker.findFirstVisibleIndex(markers, 15));
        assertEquals(2, GutterDiffMarker.findFirstVisibleIndex(markers, 16));
        assertEquals(2, GutterDiffMarker.findFirstVisibleIndex(markers, 30));
        assertEquals(3, GutterDiffMarker.findFirstVisibleIndex(markers, 31));
    }

    @Test
    public void findFirstVisibleConflictIndex_handlesBoundaries() {
        GutterDiffMarker.ConflictHighlightRange[] ranges = new GutterDiffMarker.ConflictHighlightRange[] {
                new GutterDiffMarker.ConflictHighlightRange(5, 7, 10),
                new GutterDiffMarker.ConflictHighlightRange(20, 22, 25)
        };

        assertEquals(0, GutterDiffMarker.ConflictHighlightRange.findFirstVisibleConflictIndex(ranges, 0));
        assertEquals(0, GutterDiffMarker.ConflictHighlightRange.findFirstVisibleConflictIndex(ranges, 10));
        assertEquals(1, GutterDiffMarker.ConflictHighlightRange.findFirstVisibleConflictIndex(ranges, 11));
        assertEquals(1, GutterDiffMarker.ConflictHighlightRange.findFirstVisibleConflictIndex(ranges, 25));
        assertEquals(2, GutterDiffMarker.ConflictHighlightRange.findFirstVisibleConflictIndex(ranges, 26));
    }
}
