package com.cocode.vcode.ide.core.lsp;

/**
 * Historical feature flags for the Language Server Protocol and language intelligence subsystems.
 * All flags are permanently active as the modern architecture is now the single source of truth.
 *
 * @deprecated All subsystems have permanently migrated to the unified architecture.
 */
@Deprecated
public final class FeatureFlags {

    @Deprecated public static boolean P0_SAFETY_FIXES_ENABLED = true;
    @Deprecated public static boolean LANGUAGE_FACADE_ENABLED = true;
    @Deprecated public static boolean TREE_SITTER_PARSER_ENABLED = true;
    @Deprecated public static boolean CHAINED_MEMBER_RESOLUTION_ENABLED = true;
    @Deprecated public static boolean VFS_INDEX_REFACTOR_ENABLED = true;
    @Deprecated public static boolean USE_REFACTORED_COMPLETION_INDEX = true;
    @Deprecated public static boolean MODULAR_DIAGNOSTICS_ENABLED = true;
    @Deprecated public static boolean NAVIGATION_OVERHAUL_ENABLED = true;
    @Deprecated public static boolean BUNDLER_RESOLUTION_ENABLED = true;
    @Deprecated public static boolean EXTENDED_LSP_CAPABILITIES_ENABLED = true;

    private FeatureFlags() {
        // Prevent instantiation
    }
}
