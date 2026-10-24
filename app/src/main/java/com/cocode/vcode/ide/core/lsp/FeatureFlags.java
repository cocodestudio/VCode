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

    /**
     * Phase 5: TwoTierIndex zero-allocation prefix queries, replacement of FastTrie
     * across all language engines, context-keyed schema restructuring, streaming
     * completion asset reader, and runtime binary cache generation.
     */
    public static boolean USE_REFACTORED_COMPLETION_INDEX = true;

    /**
     * Phase 6: Fast and slow diagnostic lanes, modular DiagnosticRuleRegistry,
     * HTML tag balancing, CSS property validation, Markdown broken link checks,
     * and code-keyed quick fixes without re-parsing.
     */
    public static boolean MODULAR_DIAGNOSTICS_ENABLED = true;

    /**
     * Phase 7: Navigation overhaul routing Go to Definition, Find References, Rich Hover,
     * Signature Help, and Symbol Rename through LanguageServiceFacade, with cross-language
     * navigation and space-padded virtual embedded language projection.
     */
    public static boolean NAVIGATION_OVERHAUL_ENABLED = true;

    /**
     * Phase 8: Package resolution with swappable ResolutionProfile (BundlerResolutionProfile),
     * compact package-lock manifest cache without crawling node_modules, bare npm import resolution,
     * and lazy .d.ts type definition loading.
     */
    public static boolean BUNDLER_RESOLUTION_ENABLED = true;

    /**
     * Phase 9: Extended LSP capabilities including hierarchical document symbol outlines,
     * code block folding range analysis, and extensible language module registry.
     */
    public static boolean EXTENDED_LSP_CAPABILITIES_ENABLED = true;

    private FeatureFlags() {
        // Prevent instantiation of utility class
    }
}
