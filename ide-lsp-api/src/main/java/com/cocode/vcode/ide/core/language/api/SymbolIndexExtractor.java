package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * Service Provider Interface for extracting indexable workspace symbols from a document.
 * Implementations are registered on {@link LanguagePlugin#indexExtractor()} and shared
 * across live-buffer indexing and on-disk segment persistence.
 */
public interface SymbolIndexExtractor {

    final class LinkedScriptRef {
        @NonNull public final File file;
        public final boolean isModule;

        public LinkedScriptRef(@NonNull File file, boolean isModule) {
            this.file = file;
            this.isModule = isModule;
        }
    }

    @NonNull
    ExtractedFileSymbols extract(@NonNull VfsUri uri,
                                 @NonNull String relPath,
                                 @NonNull TextSnapshot snapshot,
                                 @Nullable CstLease cst);

    @NonNull
    default List<File> extractReferencedImports(@NonNull File file,
                                                @NonNull String content,
                                                @Nullable File projectRoot,
                                                @Nullable Predicate<File> openDocChecker) {
        return Collections.emptyList();
    }

    @NonNull
    default List<LinkedScriptRef> extractLinkedScriptRefs(@NonNull File htmlFile, @NonNull String content) {
        return Collections.emptyList();
    }
}
