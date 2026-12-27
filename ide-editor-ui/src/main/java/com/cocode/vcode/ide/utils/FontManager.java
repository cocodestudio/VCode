package com.cocode.vcode.ide.utils;

import android.content.Context;
import android.graphics.Typeface;

import androidx.annotation.FontRes;
import androidx.core.content.res.ResourcesCompat;

import com.cocode.vcode.ide.editor.ui.R;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Typeface manager and cache for application fonts.
 * Caches bundled font resources (JetBrains Mono for code, Sora for UI) to avoid repeated lookups.
 */
public class FontManager {

    private static volatile FontManager instance;
    private final Map<Integer, Typeface> cache = new ConcurrentHashMap<>();

    private FontManager() {
    }

    /**
     * Returns the singleton instance of FontManager.
     */
    public static FontManager getInstance() {
        if (instance == null) {
            synchronized (FontManager.class) {
                if (instance == null) {
                    instance = new FontManager();
                }
            }
        }
        return instance;
    }

    private Typeface load(Context ctx, @FontRes int fontResId, Typeface fallback) {
        Typeface cached = cache.get(fontResId);
        if (cached != null) return cached;
        if (ctx == null) return fallback;
        try {
            Context appCtx = ctx.getApplicationContext();
            Typeface tf = ResourcesCompat.getFont(appCtx != null ? appCtx : ctx, fontResId);
            if (tf != null) {
                cache.put(fontResId, tf);
                return tf;
            }
        } catch (RuntimeException ignored) {
        }
        return fallback;
    }

    public Typeface getCodeFont(Context ctx) {
        return load(ctx, R.font.jetbrains_mono_regular, Typeface.MONOSPACE);
    }

    public Typeface getCodeFontBold(Context ctx) {
        return load(ctx, R.font.jetbrains_mono_bold, Typeface.MONOSPACE);
    }

    public Typeface getUiFont(Context ctx) {
        return load(ctx, R.font.sora_regular, Typeface.DEFAULT);
    }

    public Typeface getUiMedium(Context ctx) {
        return load(ctx, R.font.sora_medium, Typeface.DEFAULT);
    }

    public Typeface getUiSemiBold(Context ctx) {
        return load(ctx, R.font.sora_semibold, Typeface.DEFAULT);
    }
}