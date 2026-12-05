package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

/**
 * Callback port allowing native {@code CstHandle} instances and generic {@code ParseResult}
 * wrappers to lazily project language-specific semantic trees (e.g. {@code JsSyntaxTree},
 * {@code ScopeTree}) without importing language modules downward.
 */
public interface SemanticProjectionPort {

    final class Projection {
        @Nullable public final Object syntaxTree;
        @Nullable public final Object scopeTree;

        public Projection(@Nullable Object syntaxTree, @Nullable Object scopeTree) {
            this.syntaxTree = syntaxTree;
            this.scopeTree = scopeTree;
        }
    }

    @Nullable
    Projection projectJsSemantics(long nativeTreePtr, @NonNull String languageId, @NonNull TextSnapshot snapshot);

    @Nullable
    Object flattenNativeJsTree(long nativeTreePtr, int estimatedCapacity);

    @Nullable
    Object buildJsScopeTree(@Nullable Object syntaxTree);

    SemanticProjectionPort NO_OP = new SemanticProjectionPort() {
        @Nullable @Override
        public Projection projectJsSemantics(long nativeTreePtr, @NonNull String languageId, @NonNull TextSnapshot snapshot) {
            return null;
        }

        @Nullable @Override
        public Object flattenNativeJsTree(long nativeTreePtr, int estimatedCapacity) {
            return null;
        }

        @Nullable @Override
        public Object buildJsScopeTree(@Nullable Object syntaxTree) {
            return null;
        }
    };

    final class Global {
        private static volatile SemanticProjectionPort instance = NO_OP;

        private Global() {
        }

        public static void set(@Nullable SemanticProjectionPort port) {
            instance = port != null ? port : NO_OP;
        }

        @NonNull
        public static SemanticProjectionPort get() {
            return instance;
        }
    }
}
