package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

/**
 * Service Provider Interface for extracting indexable workspace symbols from a document.
 * Implementations are registered on {@link LanguagePlugin#indexExtractor()} and shared
 * across live-buffer indexing and on-disk segment persistence.
 */
public interface SymbolIndexExtractor {

    @NonNull
    ExtractedFileSymbols extract(@NonNull VfsUri uri,
                                 @NonNull String relPath,
                                 @NonNull TextSnapshot snapshot,
                                 @Nullable CstLease cst);
}
