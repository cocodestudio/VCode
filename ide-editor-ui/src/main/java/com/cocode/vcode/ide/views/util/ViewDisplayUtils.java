package com.cocode.vcode.ide.views.util;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Build;
import android.text.Html;
import android.text.Spanned;
import android.util.TypedValue;

import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;

/**
 * Shared display, theme, and lightweight rich-text helpers usable by custom views
 * under {@code views/} without depending on upper {@code ui/} classes.
 */
public final class ViewDisplayUtils {

    private ViewDisplayUtils() {
    }

    /**
     * Checks if the given context is currently operating in night/dark mode.
     */
    public static boolean isNightMode(Context context) {
        if (context == null) return false;
        int nightModeFlags = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightModeFlags == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Converts density-independent pixels (dp) to device pixels (px).
     */
    public static int dpToPx(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp,
                ctx.getResources().getDisplayMetrics()));
    }

    /**
     * Converts markdown documentation text into formatted {@link Spanned} text for display in popups.
     * Escapes standard XML characters first to protect type parameters (e.g. Map&lt;K,V&gt;) from
     * being stripped as HTML tags.
     */
    public static Spanned parseMarkdownToSpanned(Context context, String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return fromHtmlCompat("");
        }
        int accentCol = safeGetColor(context, R.color.vcode_accent_primary, 0x6C72CB);
        int secondaryCol = safeGetColor(context, R.color.vcode_accent_secondary, 0x4B9DA9);
        int typeCol = safeGetColor(context, R.color.vcode_lang_md, 0x8E5EA2);
        int errorCol = safeGetColor(context, R.color.vcode_accent_error, 0xE06C75);
        String accentHex = String.format("#%06X", (0xFFFFFF & accentCol));
        String secondaryHex = String.format("#%06X", (0xFFFFFF & secondaryCol));
        String typeHex = String.format("#%06X", (0xFFFFFF & typeCol));
        String errorHex = String.format("#%06X", (0xFFFFFF & errorCol));

        String escaped = markdown
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");

        String html = escaped
                .replaceAll("### `([^`]+)`", "<b><font color=\"" + accentHex + "\">$1</font></b><br/>")
                .replaceAll("### ([^\n]+)", "<b><font color=\"" + accentHex + "\">$1</font></b><br/>")
                .replaceAll("```[a-z]*\n([\\s\\S]*?)\n```", "<tt><font color=\"" + accentHex + "\">$1</font></tt><br/>")
                .replaceAll("\\[([^\\]]+)\\]\\(([^)]+)\\)", "<a href=\"$2\"><font color=\"" + accentHex + "\">$1</font></a>")
                .replaceAll("@param `([a-zA-Z0-9_$.]+):\\s*([^`]+)`", "<font color=\"" + secondaryHex + "\"><b>@param</b></font> <b><font color=\"" + accentHex + "\">$1</font></b><font color=\"" + typeHex + "\">: $2</font>")
                .replaceAll("@param `([a-zA-Z0-9_$.]+)`", "<font color=\"" + secondaryHex + "\"><b>@param</b></font> <b><font color=\"" + accentHex + "\">$1</font></b>")
                .replaceAll("@param\\s*\\{([^}]+)\\}\\s*(\\[?[a-zA-Z0-9_$.=]+\\]?)", "<font color=\"" + secondaryHex + "\"><b>@param</b></font> <b><font color=\"" + accentHex + "\">$2</font></b> <font color=\"" + typeHex + "\">{$1}</font>")
                .replaceAll("@returns `([^`]+)`", "<font color=\"" + secondaryHex + "\"><b>@returns</b></font> <font color=\"" + typeHex + "\"><b>$1</b></font>")
                .replaceAll("@returns\\s*\\{([^}]+)\\}", "<font color=\"" + secondaryHex + "\"><b>@returns</b></font> <font color=\"" + typeHex + "\">{$1}</font>")
                .replaceAll("@throws `([^`]+)`", "<font color=\"" + secondaryHex + "\"><b>@throws</b></font> <font color=\"" + errorHex + "\"><b>$1</b></font>")
                .replaceAll("@throws\\s*\\{([^}]+)\\}", "<font color=\"" + secondaryHex + "\"><b>@throws</b></font> <font color=\"" + errorHex + "\">{$1}</font>")
                .replaceAll("(@(?:param|returns?|throws?|exception|typedef|property|see|example|deprecated|template|type|default))\\b", "<font color=\"" + secondaryHex + "\"><b>$1</b></font>")
                .replaceAll("(?<![\\w`])\\{([a-zA-Z0-9_$|\\[\\].?]+)\\}", "<font color=\"" + typeHex + "\">{$1}</font>")
                .replaceAll("\\*\\*([^*]+)\\*\\*", "<b>$1</b>")
                .replaceAll("`([^`]+)`", "<tt><font color=\"" + secondaryHex + "\">$1</font></tt>")
                .replace("\n\n", "<br/><br/>")
                .replace("\n", "<br/>");

        return fromHtmlCompat(html);
    }

    private static Spanned fromHtmlCompat(String html) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                return Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY);
            }
        } catch (Throwable ignored) {
        }
        return Html.fromHtml(html);
    }

    private static int safeGetColor(Context context, int resId, int defaultColor) {
        if (context == null) return defaultColor;
        try {
            return ContextCompat.getColor(context, resId);
        } catch (Throwable t) {
            try {
                return context.getResources().getColor(resId);
            } catch (Throwable ignored) {
                return defaultColor;
            }
        }
    }
}
