package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * {@link java.util.ServiceLoader} provider exposing the active {@link WorkspaceIndexService}
 * to modules depending only on {@code :ide-lsp-api}.
 */
public final class WorkspaceIndexServiceProvider implements WorkspaceIndex.WorkspaceIndexProvider {

    @NonNull
    @Override
    public WorkspaceIndex getIndex() {
        return WorkspaceIndexService.getInstance();
    }
}
