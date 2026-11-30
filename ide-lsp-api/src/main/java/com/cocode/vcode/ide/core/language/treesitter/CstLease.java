package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;

/**
 * Deterministic {@link AutoCloseable} read lease keeping a {@code CstHandle} alive while
 * highlighting, diagnostics, folding, symbols, or completion context resolution execute.
 */
public interface CstLease extends AutoCloseable {

    long nativeTreePtr();

    long documentVersion();

    @NonNull
    String uri();

    @NonNull
    String languageId();

    @NonNull
    TextSnapshot snapshot();

    @NonNull
    List<EmbeddedSubTree> embeddedTrees();

    @Nullable
    EmbeddedSubTree embeddedTreeAt(int offset);

    @Nullable
    Object getSyntaxTreeAttachment();

    @Nullable
    Object getScopeTreeAttachment();

    long handleId();

    boolean isIncremental();

    boolean isNative();

    boolean isClosed();

    @Override
    void close();
}
