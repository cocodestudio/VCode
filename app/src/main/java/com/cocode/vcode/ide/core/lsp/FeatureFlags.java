package com.cocode.vcode.ide.core.lsp;

/**
 * Feature flags for the Language Server Protocol and language intelligence subsystems.
 * Governs staged rollouts and provides instant rollback mechanisms for each architectural phase.
 */
public final class FeatureFlags {

    /**
     * Phase 0: Memory eviction of closed documents from WorkspaceIndexService,
     * thread-safe symbol and member collections with atomic snapshot swapping,
     * and cheap main-thread editor snapshot reuse.
     */
    public static boolean P0_SAFETY_FIXES_ENABLED = true;

    /**
     * Phase 1: DocumentStore, Scheduler, LanguageExtensionRegistry, and LanguageServiceFacade.
     */
    public static boolean LANGUAGE_FACADE_ENABLED = true;

    /**
     * Phase 2: Native Tree-sitter C99 runtime bridge spike and in-memory AST adapter.
     */
    public static boolean TREE_SITTER_PARSER_ENABLED = true;

    /**
     * Phase 3: Left-to-right chained member receiver evaluation, super. completion,
     * object literal this., cross-file class inheritance, and private identifier isolation.
     */
    public static boolean CHAINED_MEMBER_RESOLUTION_ENABLED = true;

    /**
     * Phase 4: Virtual File System (IVirtualFileSystem), MemoryBufferOverlay,
     * in-memory InvertedSymbolIndex, and indexed workspace search.
     */
    public static boolean VFS_INDEX_REFACTOR_ENABLED = true;

    private FeatureFlags() {
        // Prevent instantiation of utility class
    }
}
