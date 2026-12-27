package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Rolls per-file diagnostic counts up to every ancestor directory relative to the project root.
 */
public final class FileTreeDiagnosticsAggregator {

    private FileTreeDiagnosticsAggregator() {
    }

    @NonNull
    public static Map<String, DiagnosticCountBadge> aggregateByPathWithAncestors(
            @Nullable File projectRoot,
            @Nullable Map<String, DiagnosticCountBadge> perFileCounts
    ) {
        if (perFileCounts == null || perFileCounts.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, DiagnosticCountBadge> aggregated = new HashMap<>();
        String rootNorm = projectRoot != null ? normalize(projectRoot.getAbsolutePath()) : null;
        String rootPrefix = rootNorm != null
                ? (rootNorm.endsWith("/") ? rootNorm : rootNorm + "/")
                : null;

        for (Map.Entry<String, DiagnosticCountBadge> entry : perFileCounts.entrySet()) {
            DiagnosticCountBadge badge = entry.getValue();
            if (badge == null || !badge.hasAny()) {
                continue;
            }
            String relPath = toRelativeKey(entry.getKey(), rootNorm, rootPrefix);
            if (relPath.isEmpty()) {
                continue;
            }

            addCount(aggregated, relPath, badge);
            int slash = relPath.lastIndexOf('/');
            while (slash > 0) {
                String dirPath = relPath.substring(0, slash);
                addCount(aggregated, dirPath, badge);
                slash = dirPath.lastIndexOf('/');
            }
            // Also accumulate onto the project root key ("") when inside the workspace.
            if (rootPrefix != null && toRelativeKey(entry.getKey(), rootNorm, rootPrefix).equals(relPath)) {
                addCount(aggregated, "", badge);
            }
        }
        return aggregated;
    }

    private static void addCount(@NonNull Map<String, DiagnosticCountBadge> map,
                                 @NonNull String key,
                                 @NonNull DiagnosticCountBadge delta) {
        DiagnosticCountBadge existing = map.get(key);
        map.put(key, existing != null ? existing.plus(delta) : delta);
    }

    @NonNull
    private static String toRelativeKey(@Nullable String rawPath,
                                        @Nullable String rootNorm,
                                        @Nullable String rootPrefix) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "";
        }
        String norm = normalize(rawPath);
        if (rootNorm != null && norm.equals(rootNorm)) {
            return "";
        }
        if (rootPrefix != null && norm.startsWith(rootPrefix)) {
            return norm.substring(rootPrefix.length());
        }
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        return norm;
    }

    @NonNull
    private static String normalize(@NonNull String path) {
        String norm = path.replace('\\', '/');
        if (norm.length() > 1 && norm.endsWith("/")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        return norm;
    }
}
