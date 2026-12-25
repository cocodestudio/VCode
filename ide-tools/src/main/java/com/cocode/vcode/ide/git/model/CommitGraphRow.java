package com.cocode.vcode.ide.git.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Precomputed visual lane and edge geometry for a single commit row in the DAG graph.
 */
public final class CommitGraphRow {

    public static final class GraphEdge {
        private final int fromLane;
        private final int toLane;
        private final int colorIndex;
        private final boolean isMergeEdge;
        private final boolean isIncoming;

        public GraphEdge(int fromLane, int toLane, int colorIndex, boolean isMergeEdge) {
            this(fromLane, toLane, colorIndex, isMergeEdge, false);
        }

        public GraphEdge(int fromLane, int toLane, int colorIndex, boolean isMergeEdge, boolean isIncoming) {
            this.fromLane = fromLane;
            this.toLane = toLane;
            this.colorIndex = colorIndex;
            this.isMergeEdge = isMergeEdge;
            this.isIncoming = isIncoming;
        }

        public int getFromLane() { return fromLane; }
        public int getToLane() { return toLane; }
        public int getColorIndex() { return colorIndex; }
        public boolean isMergeEdge() { return isMergeEdge; }
        /** True for edges drawn in the top half (0 -> nodeY), false for outgoing edges (nodeY -> height). */
        public boolean isIncoming() { return isIncoming; }
    }

    private final String sha;
    private final int lane;
    private final int colorIndex;
    private final int totalLanes;
    private final boolean isMerge;
    private final List<Integer> activeLanesBefore;
    private final List<Integer> activeLanesAfter;
    private final List<GraphEdge> edges;

    public CommitGraphRow(@NonNull String sha,
                          int lane,
                          int colorIndex,
                          int totalLanes,
                          boolean isMerge,
                          @NonNull List<Integer> activeLanesBefore,
                          @NonNull List<Integer> activeLanesAfter,
                          @NonNull List<GraphEdge> edges) {
        this.sha = sha;
        this.lane = lane;
        this.colorIndex = colorIndex;
        this.totalLanes = totalLanes;
        this.isMerge = isMerge;
        this.activeLanesBefore = Collections.unmodifiableList(new ArrayList<>(activeLanesBefore));
        this.activeLanesAfter = Collections.unmodifiableList(new ArrayList<>(activeLanesAfter));
        this.edges = Collections.unmodifiableList(new ArrayList<>(edges));
    }

    @NonNull public String getSha() { return sha; }
    public int getLane() { return lane; }
    public int getColorIndex() { return colorIndex; }
    public int getTotalLanes() { return totalLanes; }
    public boolean isMerge() { return isMerge; }
    @NonNull public List<Integer> getActiveLanesBefore() { return activeLanesBefore; }
    @NonNull public List<Integer> getActiveLanesAfter() { return activeLanesAfter; }
    @NonNull public List<GraphEdge> getEdges() { return edges; }
}
