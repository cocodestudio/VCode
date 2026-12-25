package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.git.model.CommitGraphRow;
import com.cocode.vcode.ide.git.model.CommitGraphRow.GraphEdge;
import com.cocode.vcode.ide.git.model.CommitItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Computes lane assignments and connecting edges for a topologically ordered commit list
 * (newest first). Safely handles merge commits, branch collapses, and paginated slices
 * whose parent SHAs are not yet loaded.
 */
public final class GitGraphLayoutEngine {

    private static final int PALETTE_SIZE = 6;

    private static final class LaneSlot {
        String expectedSha;
        int colorIndex;

        LaneSlot(String expectedSha, int colorIndex) {
            this.expectedSha = expectedSha;
            this.colorIndex = colorIndex;
        }
    }

    private GitGraphLayoutEngine() {
    }

    @NonNull
    public static List<CommitGraphRow> computeLayout(@NonNull List<CommitItem> commits) {
        if (commits.isEmpty()) {
            return Collections.emptyList();
        }

        List<LaneSlot> activeSlots = new ArrayList<>();
        List<CommitGraphRow> rows = new ArrayList<>(commits.size());
        int nextColor = 0;

        for (CommitItem commit : commits) {
            String sha = commit.getSha() != null ? commit.getSha() : "";
            List<String> parents = commit.getParentShas();
            boolean isMerge = parents.size() > 1;

            List<Integer> activeBefore = snapshotActiveLanes(activeSlots);

            int commitLane = -1;
            int commitColor = 0;
            List<Integer> duplicateLanes = new ArrayList<>();

            for (int i = 0; i < activeSlots.size(); i++) {
                LaneSlot slot = activeSlots.get(i);
                if (slot != null && sha.equals(slot.expectedSha)) {
                    if (commitLane == -1) {
                        commitLane = i;
                        commitColor = slot.colorIndex;
                    } else {
                        duplicateLanes.add(i);
                    }
                }
            }

            if (commitLane == -1) {
                commitLane = findFreeSlot(activeSlots);
                commitColor = nextColor++ % PALETTE_SIZE;
                setSlot(activeSlots, commitLane, new LaneSlot(sha, commitColor));
            }

            List<GraphEdge> edges = new ArrayList<>();

            // Incoming branch lines that also pointed to this commit collapse into commitLane in the top half.
            for (int dupLane : duplicateLanes) {
                LaneSlot dupSlot = activeSlots.get(dupLane);
                int dupColor = dupSlot != null ? dupSlot.colorIndex : commitColor;
                edges.add(new GraphEdge(dupLane, commitLane, dupColor, true, true));
                activeSlots.set(dupLane, null);
            }

            // First parent continues down the commit's primary lane when present.
            if (!parents.isEmpty()) {
                String firstParent = parents.get(0);
                int existingFirstLane = findSlotForSha(activeSlots, firstParent, commitLane);
                if (existingFirstLane != -1) {
                    edges.add(new GraphEdge(commitLane, existingFirstLane, commitColor, false));
                    activeSlots.set(commitLane, null);
                } else {
                    activeSlots.set(commitLane, new LaneSlot(firstParent, commitColor));
                    edges.add(new GraphEdge(commitLane, commitLane, commitColor, false));
                }
            } else {
                activeSlots.set(commitLane, null);
            }

            // Secondary parents on merge commits branch into existing or newly allocated lanes.
            for (int p = 1; p < parents.size(); p++) {
                String parentSha = parents.get(p);
                int parentLane = findSlotForSha(activeSlots, parentSha, -1);
                int edgeColor;
                if (parentLane == -1) {
                    parentLane = findFreeSlot(activeSlots);
                    edgeColor = nextColor++ % PALETTE_SIZE;
                    setSlot(activeSlots, parentLane, new LaneSlot(parentSha, edgeColor));
                } else {
                    LaneSlot slot = activeSlots.get(parentLane);
                    edgeColor = slot != null ? slot.colorIndex : commitColor;
                }
                edges.add(new GraphEdge(commitLane, parentLane, edgeColor, true));
            }

            // Compact freed trailing lanes so narrow mobile screens keep maximum space for messages.
            trimTrailingNulls(activeSlots);
            List<Integer> activeAfter = snapshotActiveLanes(activeSlots);

            int totalLanes = Math.max(activeBefore.size(), activeAfter.size());
            totalLanes = Math.max(totalLanes, commitLane + 1);
            for (GraphEdge edge : edges) {
                totalLanes = Math.max(totalLanes, Math.max(edge.getFromLane(), edge.getToLane()) + 1);
            }

            rows.add(new CommitGraphRow(
                    sha,
                    commitLane,
                    commitColor,
                    totalLanes,
                    isMerge,
                    activeBefore,
                    activeAfter,
                    edges
            ));
        }

        return rows;
    }

    private static List<Integer> snapshotActiveLanes(List<LaneSlot> slots) {
        List<Integer> snapshot = new ArrayList<>(slots.size());
        for (LaneSlot slot : slots) {
            snapshot.add(slot != null ? slot.colorIndex : -1);
        }
        return snapshot;
    }

    private static int findFreeSlot(List<LaneSlot> slots) {
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i) == null) {
                return i;
            }
        }
        return slots.size();
    }

    private static void setSlot(List<LaneSlot> slots, int index, LaneSlot slot) {
        while (slots.size() <= index) {
            slots.add(null);
        }
        slots.set(index, slot);
    }

    private static int findSlotForSha(List<LaneSlot> slots, String sha, int skipIndex) {
        for (int i = 0; i < slots.size(); i++) {
            if (i == skipIndex) continue;
            LaneSlot slot = slots.get(i);
            if (slot != null && sha.equals(slot.expectedSha)) {
                return i;
            }
        }
        return -1;
    }

    private static void trimTrailingNulls(List<LaneSlot> slots) {
        while (!slots.isEmpty() && slots.get(slots.size() - 1) == null) {
            slots.remove(slots.size() - 1);
        }
    }
}
