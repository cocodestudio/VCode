package com.cocode.vcode.ide.views.util;

import android.content.Context;
import android.content.res.Configuration;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;

/**
 * Resolves {@link SyntaxColorPalette} ARGB integers from Android theme color resources,
 * caching the resolved palette per DayNight {@code uiMode} mask.
 */
public final class SyntaxColorPaletteLoader {

    private static final Object CACHE_LOCK = new Object();
    private static volatile int cachedNightModeMask = -1;
    private static volatile SyntaxColorPalette cachedPalette;

    private SyntaxColorPaletteLoader() {
    }

    @NonNull
    public static SyntaxColorPalette load(@Nullable Context context) {
        if (context == null) {
            return SyntaxColorPalette.DEFAULT;
        }
        Context app = context.getApplicationContext();
        Context ctx = app != null ? app : context;
        int nightMask = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        SyntaxColorPalette existing = cachedPalette;
        if (existing != null && cachedNightModeMask == nightMask) {
            return existing;
        }
        synchronized (CACHE_LOCK) {
            if (cachedPalette != null && cachedNightModeMask == nightMask) {
                return cachedPalette;
            }
            SyntaxColorPalette palette = new SyntaxColorPalette.Builder()
                .put(SyntaxColorPalette.COLOR_COMMENT, color(ctx, R.color.vcode_color_comment))
                .put(SyntaxColorPalette.COLOR_CSS_AT_RULE, color(ctx, R.color.vcode_color_css_at_rule))
                .put(SyntaxColorPalette.COLOR_CSS_PROPERTY, color(ctx, R.color.vcode_color_css_property))
                .put(SyntaxColorPalette.COLOR_CSS_SELECTOR, color(ctx, R.color.vcode_color_css_selector))
                .put(SyntaxColorPalette.COLOR_CSS_VALUE, color(ctx, R.color.vcode_color_css_value))
                .put(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE, color(ctx, R.color.vcode_color_html_attribute))
                .put(SyntaxColorPalette.COLOR_HTML_BRACKET, color(ctx, R.color.vcode_color_html_bracket))
                .put(SyntaxColorPalette.COLOR_HTML_TAG, color(ctx, R.color.vcode_color_html_tag))
                .put(SyntaxColorPalette.COLOR_HTML_VALUE, color(ctx, R.color.vcode_color_html_value))
                .put(SyntaxColorPalette.COLOR_JS_BOOLEAN, color(ctx, R.color.vcode_color_js_boolean))
                .put(SyntaxColorPalette.COLOR_JS_FUNCTION, color(ctx, R.color.vcode_color_js_function))
                .put(SyntaxColorPalette.COLOR_JS_KEYWORD, color(ctx, R.color.vcode_color_js_keyword))
                .put(SyntaxColorPalette.COLOR_JS_NUMBER, color(ctx, R.color.vcode_color_js_number))
                .put(SyntaxColorPalette.COLOR_JS_OPERATOR, color(ctx, R.color.vcode_color_js_operator))
                .put(SyntaxColorPalette.COLOR_JS_STRING, color(ctx, R.color.vcode_color_js_string))
                .put(SyntaxColorPalette.COLOR_JSON_BOOLEAN, color(ctx, R.color.vcode_color_json_boolean))
                .put(SyntaxColorPalette.COLOR_JSON_BRACKET, color(ctx, R.color.vcode_color_json_bracket))
                .put(SyntaxColorPalette.COLOR_JSON_COLON, color(ctx, R.color.vcode_color_json_colon))
                .put(SyntaxColorPalette.COLOR_JSON_COMMA, color(ctx, R.color.vcode_color_json_comma))
                .put(SyntaxColorPalette.COLOR_JSON_KEY, color(ctx, R.color.vcode_color_json_key))
                .put(SyntaxColorPalette.COLOR_JSON_NULL, color(ctx, R.color.vcode_color_json_null))
                .put(SyntaxColorPalette.COLOR_JSON_NUMBER, color(ctx, R.color.vcode_color_json_number))
                .put(SyntaxColorPalette.COLOR_JSON_STRING, color(ctx, R.color.vcode_color_json_string))
                .put(SyntaxColorPalette.COLOR_MD_BOLD, color(ctx, R.color.vcode_color_md_bold))
                .put(SyntaxColorPalette.COLOR_MD_CODE, color(ctx, R.color.vcode_color_md_code))
                .put(SyntaxColorPalette.COLOR_MD_HEADER, color(ctx, R.color.vcode_color_md_header))
                .put(SyntaxColorPalette.COLOR_MD_ITALIC, color(ctx, R.color.vcode_color_md_italic))
                .put(SyntaxColorPalette.COLOR_MD_LINK, color(ctx, R.color.vcode_color_md_link))
                .put(SyntaxColorPalette.COLOR_MD_LIST, color(ctx, R.color.vcode_color_md_list))
                .put(SyntaxColorPalette.COLOR_MD_QUOTE, color(ctx, R.color.vcode_color_md_quote))
                    .put(SyntaxColorPalette.COLOR_MD_STRIKETHROUGH, color(ctx, R.color.vcode_color_md_strikethrough))
                    .build();
            cachedPalette = palette;
            cachedNightModeMask = nightMask;
            SyntaxColorPalette.Global.set(palette);
            return palette;
        }
    }

    private static int color(@NonNull Context ctx, int resId) {
        try {
            return ContextCompat.getColor(ctx, resId);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
