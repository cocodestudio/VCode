package com.cocode.vcode.ide.core.language.base;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Pure-Java holder for resolved ARGB syntax highlight colors so lexers and highlighters
 * never require Android {@code Context} or generated {@code R.color} constants.
 */
public final class SyntaxColorPalette {

    public static final String COLOR_COMMENT = "vcode_color_comment";
    public static final String COLOR_CSS_AT_RULE = "vcode_color_css_at_rule";
    public static final String COLOR_CSS_PROPERTY = "vcode_color_css_property";
    public static final String COLOR_CSS_SELECTOR = "vcode_color_css_selector";
    public static final String COLOR_CSS_VALUE = "vcode_color_css_value";
    public static final String COLOR_HTML_ATTRIBUTE = "vcode_color_html_attribute";
    public static final String COLOR_HTML_BRACKET = "vcode_color_html_bracket";
    public static final String COLOR_HTML_TAG = "vcode_color_html_tag";
    public static final String COLOR_HTML_VALUE = "vcode_color_html_value";
    public static final String COLOR_JS_BOOLEAN = "vcode_color_js_boolean";
    public static final String COLOR_JS_FUNCTION = "vcode_color_js_function";
    public static final String COLOR_JS_KEYWORD = "vcode_color_js_keyword";
    public static final String COLOR_JS_NUMBER = "vcode_color_js_number";
    public static final String COLOR_JS_OPERATOR = "vcode_color_js_operator";
    public static final String COLOR_JS_STRING = "vcode_color_js_string";
    public static final String COLOR_JSON_BOOLEAN = "vcode_color_json_boolean";
    public static final String COLOR_JSON_BRACKET = "vcode_color_json_bracket";
    public static final String COLOR_JSON_COLON = "vcode_color_json_colon";
    public static final String COLOR_JSON_COMMA = "vcode_color_json_comma";
    public static final String COLOR_JSON_KEY = "vcode_color_json_key";
    public static final String COLOR_JSON_NULL = "vcode_color_json_null";
    public static final String COLOR_JSON_NUMBER = "vcode_color_json_number";
    public static final String COLOR_JSON_STRING = "vcode_color_json_string";
    public static final String COLOR_MD_BOLD = "vcode_color_md_bold";
    public static final String COLOR_MD_CODE = "vcode_color_md_code";
    public static final String COLOR_MD_HEADER = "vcode_color_md_header";
    public static final String COLOR_MD_ITALIC = "vcode_color_md_italic";
    public static final String COLOR_MD_LINK = "vcode_color_md_link";
    public static final String COLOR_MD_LIST = "vcode_color_md_list";
    public static final String COLOR_MD_QUOTE = "vcode_color_md_quote";
    public static final String COLOR_MD_STRIKETHROUGH = "vcode_color_md_strikethrough";

    public static final SyntaxColorPalette DEFAULT = new Builder()
            .put(COLOR_COMMENT, 0xFF565F89)
            .put(COLOR_JS_STRING, 0xFF9ECE6A)
            .put(COLOR_JS_KEYWORD, 0xFFBB9AF7)
            .put(COLOR_JS_NUMBER, 0xFFFF9E64)
            .put(COLOR_JS_OPERATOR, 0xFF89DCEB)
            .put(COLOR_JS_FUNCTION, 0xFF7DCFFF)
            .put(COLOR_JS_BOOLEAN, 0xFFFF9E64)
            .put(COLOR_HTML_TAG, 0xFFF7768E)
            .put(COLOR_HTML_ATTRIBUTE, 0xFFE0AF68)
            .put(COLOR_HTML_VALUE, 0xFF9ECE6A)
            .put(COLOR_HTML_BRACKET, 0xFF89DCEB)
            .put(COLOR_CSS_SELECTOR, 0xFFF7768E)
            .put(COLOR_CSS_PROPERTY, 0xFF7AA2F7)
            .put(COLOR_CSS_VALUE, 0xFFBB9AF7)
            .put(COLOR_CSS_AT_RULE, 0xFFFF9E64)
            .put(COLOR_JSON_KEY, 0xFF7DCFFF)
            .put(COLOR_JSON_STRING, 0xFF9ECE6A)
            .put(COLOR_JSON_NUMBER, 0xFFFF9E64)
            .put(COLOR_JSON_BOOLEAN, 0xFFF7768E)
            .put(COLOR_JSON_NULL, 0xFFF7768E)
            .put(COLOR_JSON_BRACKET, 0xFF89DCEB)
            .put(COLOR_JSON_COLON, 0xFF89DCEB)
            .put(COLOR_JSON_COMMA, 0xFF89DCEB)
            .put(COLOR_MD_HEADER, 0xFF7AA2F7)
            .put(COLOR_MD_BOLD, 0xFFF7768E)
            .put(COLOR_MD_ITALIC, 0xFFBB9AF7)
            .put(COLOR_MD_CODE, 0xFF9ECE6A)
            .put(COLOR_MD_LINK, 0xFF7DCFFF)
            .put(COLOR_MD_LIST, 0xFFFF9E64)
            .put(COLOR_MD_QUOTE, 0xFF565F89)
            .put(COLOR_MD_STRIKETHROUGH, 0xFF565F89)
            .build();

    private final Map<String, Integer> colors;

    private SyntaxColorPalette(@NonNull Map<String, Integer> colors) {
        this.colors = Collections.unmodifiableMap(new HashMap<>(colors));
    }

    public int getColor(@Nullable String key) {
        return getColor(key, 0);
    }

    public int getColor(@Nullable String key, int fallbackArgb) {
        if (key == null) {
            return fallbackArgb;
        }
        Integer val = colors.get(key);
        return val != null ? val : fallbackArgb;
    }

    public static final class Builder {
        private final Map<String, Integer> colors = new HashMap<>();

        @NonNull
        public Builder put(@NonNull String key, int argb) {
            colors.put(key, argb);
            return this;
        }

        @NonNull
        public SyntaxColorPalette build() {
            return new SyntaxColorPalette(colors);
        }
    }

    /**
     * Active palette shared by UI-bound highlighters; headless JVM callers fall back to {@link #DEFAULT}.
     */
    public static final class Global {
        private static volatile SyntaxColorPalette active = DEFAULT;

        private Global() {
        }

        public static void set(@Nullable SyntaxColorPalette palette) {
            active = palette != null ? palette : DEFAULT;
        }

        @NonNull
        public static SyntaxColorPalette get() {
            return active;
        }
    }
}
