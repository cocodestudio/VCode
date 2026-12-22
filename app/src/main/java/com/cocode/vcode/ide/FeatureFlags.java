package com.cocode.vcode.ide;

/**
 * Compile-time switches for toggling app features and menu entries on or off.
 * Flip a flag to {@code true} to expose the corresponding UI entry point again.
 */
public final class FeatureFlags {

    /** Shows the Plugins & Extensions entry on the settings home screen. */
    public static final boolean ENABLE_EXTENSIONS_SETTINGS = false;

    /** Shows Package Manager entry points in the editor options sheet and file tree menus. */
    public static final boolean ENABLE_PACKAGE_MANAGER = false;

    private FeatureFlags() {
    }
}
