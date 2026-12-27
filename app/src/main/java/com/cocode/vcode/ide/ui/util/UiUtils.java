package com.cocode.vcode.ide.ui.util;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.Spanned;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.widget.EditText;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.views.util.ViewDisplayUtils;

import java.io.File;

/**
 * UI utility methods for density conversions, soft keyboard management, Snackbars,
 * window insets, view styling, and external file launching.
 */
public class UiUtils {

    private UiUtils() {
    }

    public static boolean isNightMode(Context context) {
        return ViewDisplayUtils.isNightMode(context);
    }

    public static int dpToPx(Context ctx, float dp) {
        return ViewDisplayUtils.dpToPx(ctx, dp);
    }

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

    public static void showKeyboard(View view) {
        if (view == null) return;
        view.requestFocus();
        InputMethodManager imm = (InputMethodManager)
                view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    public static void showSnackbar(View anchor, String message, int duration) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, duration == -2 ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
    }

    public static void showErrorSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    public static void showSuccessSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    public static void showWarningSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    public static void showInfoSnackbar(View anchor, String message) {
        if (anchor == null || message == null) return;
        Toast.makeText(anchor.getContext(), message, Toast.LENGTH_SHORT).show();
    }

    public static void applySystemBarInsets(View view) {
        if (view == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(view, (v, insets) -> {
            Insets systemBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
            );
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });
    }

    public static void applySystemBarInsets(View drawerLayout, View mainContent, View drawerContainer) {
        ViewCompat.setOnApplyWindowInsetsListener(drawerLayout, (v, insets) -> {
            Insets systemAndImeBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
                            | WindowInsetsCompat.Type.ime()
            );
            Insets drawerSystemBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
            );

            mainContent.setPadding(
                    systemAndImeBars.left,
                    systemAndImeBars.top,
                    systemAndImeBars.right,
                    systemAndImeBars.bottom
            );
            // Keep the start-gravity drawer free of IME bottom shrinking and right-edge padding.
            drawerContainer.setPadding(
                    drawerSystemBars.left,
                    drawerSystemBars.top,
                    0,
                    drawerSystemBars.bottom
            );
            return WindowInsetsCompat.CONSUMED;
        });
    }

    public static void setViewRounded(View view, float radius, int color) {
        setViewRounded(view, radius, color, 0, 0);
    }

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

    public static void applyAccentToEditText(EditText editText) {
        if (editText == null) return;
        Context context = editText.getContext();
        int selectionColor = ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_selection_color);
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

    public static Spanned parseMarkdownToSpanned(Context context, String markdown) {
        return ViewDisplayUtils.parseMarkdownToSpanned(context, markdown);
    }

    /**
     * Launches a system chooser intent to open the specified file with an external application.
     */
    public static void openFileExternally(Context context, File file) {
        if (context == null || file == null) return;
        try {
            String authority = context.getPackageName() + ".fileprovider";
            Uri uri = FileProvider.getUriForFile(context, authority, file);

            String mimeType = "*/*";
            String extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString());
            if (extension != null && !extension.isEmpty()) {
                String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase());
                if (type != null) {
                    mimeType = type;
                }
            }

            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, mimeType);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

            context.startActivity(Intent.createChooser(intent, "Open " + file.getName() + " with..."));
        } catch (Exception e) {
            Toast.makeText(context, R.string.vcode_no_app_found_to_open_file, Toast.LENGTH_SHORT).show();
        }
    }
}
