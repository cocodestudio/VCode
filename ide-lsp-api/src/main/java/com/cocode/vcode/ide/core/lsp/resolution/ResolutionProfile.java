package com.cocode.vcode.ide.core.lsp.resolution;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.vfs.VirtualFile;

/**
 * Strategy contract for resolving module specifiers (relative, absolute, or bare npm packages)
 * to target files within the virtual file system.
 */
public interface ResolutionProfile {

    /**
     * Resolves an import module specifier relative to the importing file.
     *
     * @param fromFile the virtual file containing the import declaration
     * @param moduleSpecifier the specifier string (e.g. "./utils", "../app", "axios", "lodash/map")
     * @return the resolved target VirtualFile, or null if unresolved
     */
    @Nullable
    VirtualFile resolveImport(@NonNull VirtualFile fromFile, @NonNull String moduleSpecifier);
}
