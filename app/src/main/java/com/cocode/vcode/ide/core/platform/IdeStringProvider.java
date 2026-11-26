package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Pure-Java localization port decoupling core quick-fix and keybinding formatting from Android
 * {@code R.string} resource lookups and {@code VCodeApplication.getInstance()}.
 */
public interface IdeStringProvider {

    String KEY_QUICK_FIX_ADD_IMPORT = "quick_fix_add_import";
    String KEY_QUICK_FIX_CHANGE_PROPERTY = "quick_fix_change_property";
    String KEY_QUICK_FIX_REMOVE_DUPLICATE_KEY = "quick_fix_remove_duplicate_key";
    String KEY_QUICK_FIX_INSERT_CLOSING_TAG = "quick_fix_insert_closing_tag";
    String KEY_KEY_UNASSIGNED = "vcode_key_unassigned";

    /**
     * Resolves the localized string for {@code key} and formats it with {@code args},
     * falling back to {@code fallbackPattern} in pure-JVM environments.
     */
    @NonNull
    String format(@NonNull String key, @NonNull String fallbackPattern, Object... args);

    /**
     * Pure-Java fallback implementation formatting directly against {@code fallbackPattern}.
     */
    @NonNull
    static IdeStringProvider fallback() {
        return (key, fallbackPattern, args) ->
                (args == null || args.length == 0) ? fallbackPattern : String.format(fallbackPattern, args);
    }
}
