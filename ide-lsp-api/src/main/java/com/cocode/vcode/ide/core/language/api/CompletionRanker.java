package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Shared fuzzy matching and tier-preserving completion ranking engine used across
 * language completion providers and popup re-filtering.
 */
public final class CompletionRanker {

    public static final int DEFAULT_MAX_SUGGESTIONS = 35;

    private static final Comparator<CompletionItem> SCORE_COMPARATOR = (a, b) -> {
        int scoreDiff = Integer.compare(b.getSortScore(), a.getSortScore());
        if (scoreDiff != 0) {
            return scoreDiff;
        }
        int boostDiff = Integer.compare(b.getProximityBoost(), a.getProximityBoost());
        if (boostDiff != 0) {
            return boostDiff;
        }
        return Integer.compare(b.getTypePriority(), a.getTypePriority());
    };

    private static final Comparator<CompletionItem> LABEL_COMPARATOR =
            (a, b) -> a.getLabel().compareToIgnoreCase(b.getLabel());

    private CompletionRanker() {
    }

    @NonNull
    public static List<CompletionItem> filterAndRank(@Nullable List<CompletionItem> all,
                                                     @Nullable String prefix) {
        return filterAndRank(all, prefix, DEFAULT_MAX_SUGGESTIONS);
    }

    @NonNull
    public static List<CompletionItem> filterAndRank(@Nullable List<CompletionItem> all,
                                                     @Nullable String prefix,
                                                     int maxResults) {
        if (all == null || all.isEmpty() || maxResults <= 0) {
            return new ArrayList<>();
        }

        if (prefix == null || prefix.isEmpty()) {
            List<CompletionItem> copy = new ArrayList<>(all.size());
            for (CompletionItem item : all) {
                if (item == null) {
                    continue;
                }
                item.setSortScore(item.getProximityBoost());
                copy.add(item);
            }
            Collections.sort(copy, SCORE_COMPARATOR);
            return copy.size() > maxResults ? new ArrayList<>(copy.subList(0, maxResults)) : copy;
        }

        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        List<CompletionItem> matched = new ArrayList<>();

        for (CompletionItem item : all) {
            if (item == null) {
                continue;
            }
            int score = scoreCandidate(item, prefix, lowerPrefix, false);
            if (score > 0) {
                item.setSortScore(score + item.getProximityBoost());
                matched.add(item);
            }
        }

        Collections.sort(matched, SCORE_COMPARATOR);
        return matched.size() > maxResults ? new ArrayList<>(matched.subList(0, maxResults)) : matched;
    }

    /**
     * Scores a completion candidate against a non-empty typed prefix.
     * Returns {@code 0} when excluded (exact "Word" echo or non-subsequence).
     */
    public static int scoreCandidate(@NonNull CompletionItem item,
                                     @NonNull String prefix,
                                     @NonNull String lowerPrefix,
                                     boolean normalizeAngleTags) {
        String label = item.getLabel();
        if (label == null || label.isEmpty()) {
            return 0;
        }
        // Raw buffer words that merely repeat what is already typed add noise to the top slot.
        if ("word".equalsIgnoreCase(item.getDetail()) && label.equalsIgnoreCase(prefix)) {
            return 0;
        }

        int score = computeFuzzyScore(label, lowerPrefix);
        String filterText = item.getFilterText();
        if (!filterText.isEmpty() && !filterText.equals(label)) {
            int filterScore = computeFuzzyScore(filterText, lowerPrefix);
            if (filterScore > score) {
                score = filterScore;
            }
        }

        if (score == 0 && normalizeAngleTags && (lowerPrefix.startsWith("<") || label.startsWith("<"))) {
            String cleanPrefix = lowerPrefix.startsWith("<") ? lowerPrefix.substring(1) : lowerPrefix;
            String cleanLabel = label.startsWith("<")
                    ? (label.endsWith(">") ? label.substring(1, label.length() - 1) : label.substring(1))
                    : label;
            score = computeFuzzyScore(cleanLabel, cleanPrefix);
            if (!filterText.isEmpty()) {
                String cleanFilter = filterText.startsWith("<") ? filterText.substring(1) : filterText;
                int altScore = computeFuzzyScore(cleanFilter, cleanPrefix);
                if (altScore > score) {
                    score = altScore;
                }
            }
        }
        return score;
    }

    public static void sortByRank(@NonNull List<CompletionItem> items) {
        Collections.sort(items, SCORE_COMPARATOR);
    }

    public static void sortByLabel(@NonNull List<CompletionItem> items) {
        Collections.sort(items, LABEL_COMPARATOR);
    }

    /**
     * Computes a fuzzy match score between a candidate label and a lowercase query prefix.
     * Returns {@code 0} if the query is not a subsequence of the label.
     */
    public static int computeFuzzyScore(@Nullable String label, @Nullable String lowerQuery) {
        if (label == null || lowerQuery == null || lowerQuery.isEmpty()) {
            return 0;
        }

        String lowerLabel = label.toLowerCase(Locale.ROOT);
        int queryLen = lowerQuery.length();
        int labelLen = lowerLabel.length();

        if (lowerLabel.equals(lowerQuery)) {
            return 825;
        }

        if (lowerLabel.startsWith(lowerQuery)) {
            return 800 - (labelLen - queryLen);
        }

        for (int i = 1; i < labelLen; i++) {
            char prev = label.charAt(i - 1);
            char curr = label.charAt(i);
            boolean isBoundary = prev == '.' || prev == '_' || prev == '-' || prev == ' '
                    || (Character.isLowerCase(prev) && Character.isUpperCase(curr));
            if (isBoundary && lowerLabel.startsWith(lowerQuery, i)) {
                return 600 - i;
            }
        }

        int qi = 0;
        int score = 0;
        int consecutive = 0;
        int lastMatchIdx = -1;

        for (int li = 0; li < labelLen && qi < queryLen; li++) {
            if (lowerLabel.charAt(li) == lowerQuery.charAt(qi)) {
                boolean atBoundary = li == 0;
                if (!atBoundary) {
                    char prev = label.charAt(li - 1);
                    char curr = label.charAt(li);
                    atBoundary = prev == '.' || prev == '_' || prev == '-' || prev == ' '
                            || (Character.isLowerCase(prev) && Character.isUpperCase(curr));
                }
                score += atBoundary ? 15 : 5;

                if (lastMatchIdx == li - 1) {
                    consecutive++;
                    score += 5 + consecutive;
                } else {
                    consecutive = 0;
                    if (lastMatchIdx >= 0) {
                        score -= Math.min(3, (li - lastMatchIdx - 1));
                    }
                }

                lastMatchIdx = li;
                qi++;
            }
        }

        if (qi < queryLen) {
            return 0;
        }

        if (consecutive >= 1) {
            score += consecutive * 3;
        }

        return Math.max(1, score);
    }
}
