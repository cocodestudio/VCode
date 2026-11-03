package com.cocode.vcode.ide.utils;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.cocode.vcode.ide.R;
import android.widget.Toast;

/**
 * UI utility methods for density conversions, soft keyboard management, Snackbars, window insets, and view styling.
 */
public class UiUtils {

    private UiUtils() {
    }

    /**
     * Checks if the given context is currently operating in night/dark mode.
     */
    public static boolean isNightMode(Context context) {
        if (context == null) return false;
        int nightModeFlags = context.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return nightModeFlags == android.content.res.Configuration.UI_MODE_NIGHT_YES;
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
     * Hides the soft input keyboard for the given activity.
     */
    public static void hideKeyboard(Activity activity) {
        if (activity == null) return;
        View view = activity.getCurrentFocus();
        if (view == null) view = new View(activity);
        InputMethodManager imm = (InputMethodManager)
                activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    /**
     * Shows the soft input keyboard for the given focused view.
     */
    public static void showKeyboard(View view) {
        if (view == null) return;
        view.requestFocus();
        InputMethodManager imm = (InputMethodManager)
                view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    /**
     * Displays a standard toast message.
     */
    public static void showSnackbar(View anchor, String message, int duration) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, duration == -2 ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }

    /**
     * Displays an error toast message.
     */
    public static void showErrorSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    /**
     * Displays a success toast message.
     */
    public static void showSuccessSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    /**
     * Displays a warning toast message.
     */
    public static void showWarningSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    /**
     * Displays an info toast message.
     */
    public static void showInfoSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    /**
     * Applies system bar insets (status bar and navigation bar) as padding to the given view.
     */
    public static void applySystemBarInsets(View view) {
        if (view == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(view, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
    }

    /**
     * Applies system and IME bar insets as padding to main content and drawer views.
     */
    public static void applySystemBarInsets(View drawerLayout, View mainContent, View drawerContainer) {
        ViewCompat.setOnApplyWindowInsetsListener(drawerLayout, (v, insets) -> {
            Insets systemAndImeBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
            );

            mainContent.setPadding(
                    systemAndImeBars.left,
                    systemAndImeBars.top,
                    systemAndImeBars.right,
                    systemAndImeBars.bottom
            );
            drawerContainer.setPadding(
                    systemAndImeBars.left,
                    systemAndImeBars.top,
                    systemAndImeBars.right,
                    systemAndImeBars.bottom
            );
            return WindowInsetsCompat.CONSUMED;
        });
    }

    /**
     * Applies a rounded rectangle background shape with the specified corner radius and color to a view.
     *
     * @param view   the target view
     * @param radius corner radius in pixels
     * @param color  fill color
     */
    public static void setViewRounded(View view, float radius, int color) {
        setViewRounded(view, radius, color, 0, 0);
    }

    /**
     * Applies a rounded rectangle background shape with the specified corner radius, fill color,
     * and optional outline stroke to a view, preserving existing padding.
     *
     * @param view        the target view
     * @param radius      corner radius in pixels
     * @param color       fill color
     * @param strokeWidth stroke width in pixels (0 for no stroke)
     * @param strokeColor stroke color
     */
    public static void setViewRounded(View view, float radius, int color, int strokeWidth, int strokeColor) {
        if (view == null) return;
        int pl = view.getPaddingLeft();
        int pt = view.getPaddingTop();
        int pr = view.getPaddingRight();
        int pb = view.getPaddingBottom();

        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(radius);
        shape.setColor(color);
        if (strokeWidth > 0) {
            shape.setStroke(strokeWidth, strokeColor);
        }
        view.setBackground(shape);
        view.setClipToOutline(true);
        view.setPadding(pl, pt, pr, pb);
    }

    /**
     * Configures an EditText to use the application's primary accent color for its
     * cursor, selection handles, and highlight color.
     *
     * @param editText the target EditText
     */
    public static void applyAccentToEditText(EditText editText) {
        if (editText == null) return;
        Context context = editText.getContext();
        int selectionColor = ContextCompat.getColor(context, R.color.vcode_selection_color);
        editText.setHighlightColor(selectionColor);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Drawable cursor = ContextCompat.getDrawable(context, R.drawable.vcode_cursor_drawable);
            if (cursor != null) editText.setTextCursorDrawable(cursor);

            Drawable handleMiddle = ContextCompat.getDrawable(context, R.drawable.vcode_text_select_handle_middle);
            if (handleMiddle != null) editText.setTextSelectHandle(handleMiddle);

            Drawable handleLeft = ContextCompat.getDrawable(context, R.drawable.vcode_text_select_handle_left);
            if (handleLeft != null) editText.setTextSelectHandleLeft(handleLeft);

            Drawable handleRight = ContextCompat.getDrawable(context, R.drawable.vcode_text_select_handle_right);
            if (handleRight != null) editText.setTextSelectHandleRight(handleRight);
        }
    }

    /**
     * Converts markdown documentation text into formatted {@link android.text.Spanned} text for display in popups.
     * Escapes standard XML characters first to protect type parameters (e.g. Map&lt;K,V&gt;) from
     * being stripped as HTML tags.
     */
    public static android.text.Spanned parseMarkdownToSpanned(Context context, String markdown) {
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

    private static android.text.Spanned fromHtmlCompat(String html) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                return android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY);
            }
        } catch (Throwable ignored) {
        }
        return android.text.Html.fromHtml(html);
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
