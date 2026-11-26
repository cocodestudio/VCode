package com.cocode.vcode.ide.platform;

import android.content.Context;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Android {@link IdeStringProvider} resolving core message keys to localized {@code strings.xml} entries.
 */
public final class AndroidStringProvider implements IdeStringProvider {

    private static final Map<String, Integer> KEY_TO_RES_ID;

    static {
        Map<String, Integer> map = new HashMap<>();
        map.put(KEY_QUICK_FIX_ADD_IMPORT, R.string.quick_fix_add_import);
        map.put(KEY_QUICK_FIX_CHANGE_PROPERTY, R.string.quick_fix_change_property);
        map.put(KEY_QUICK_FIX_REMOVE_DUPLICATE_KEY, R.string.quick_fix_remove_duplicate_key);
        map.put(KEY_QUICK_FIX_INSERT_CLOSING_TAG, R.string.quick_fix_insert_closing_tag);
        map.put(KEY_KEY_UNASSIGNED, R.string.vcode_key_unassigned);
        KEY_TO_RES_ID = Collections.unmodifiableMap(map);
    }

    private final Context appContext;

    public AndroidStringProvider(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    @NonNull
    @Override
    public String format(@NonNull String key, @NonNull String fallbackPattern, Object... args) {
        Integer resId = KEY_TO_RES_ID.get(key);
        if (resId != null) {
            try {
                return appContext.getString(resId, args);
            } catch (Throwable ignored) {
            }
        }
        return (args == null || args.length == 0) ? fallbackPattern : String.format(fallbackPattern, args);
    }
}
