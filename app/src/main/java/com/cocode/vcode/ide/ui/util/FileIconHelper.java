package com.cocode.vcode.ide.ui.util;

import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.views.util.ViewIconHelper;

/**
 * UI utility class for setting file icons and their corresponding colors.
 * Delegates rendering to {@link ViewIconHelper} so view components can share
 * the same icon logic without upward dependencies.
 */
public class FileIconHelper {

    public static void setFileIconAndColor(ImageView imageView, String fileName) {
        ViewIconHelper.setFileIconAndColor(imageView, fileName);
    }

    public static void setCustomIconAndColor(ImageView imageView, Drawable drawable, @Nullable Integer colorResId) {
        ViewIconHelper.setCustomIconAndColor(imageView, drawable, colorResId);
    }

    public static void applyFileTypeColor(ImageView imageView, FileType fileType) {
        ViewIconHelper.applyFileTypeColor(imageView, fileType);
    }

    /**
     * Resolves an inline preview toggle drawable strictly inside the UI layer from
     * a pure-Java {@link LanguageDescriptor.PreviewKind} token.
     */
    @DrawableRes
    public static int getPreviewIconResId(@Nullable LanguageDescriptor.PreviewKind previewKind) {
        if (previewKind == null) {
            return com.cocode.vcode.ide.editor.ui.R.drawable.ic_image_icon;
        }
        switch (previewKind) {
            case CSV:
                return com.cocode.vcode.ide.editor.ui.R.drawable.ic_csv_icon;
            case MARKDOWN:
                return com.cocode.vcode.ide.editor.ui.R.drawable.ic_md_icon;
            case HTML:
                return com.cocode.vcode.ide.editor.ui.R.drawable.ic_html_icon;
            case SVG:
            case NONE:
            default:
                return com.cocode.vcode.ide.editor.ui.R.drawable.ic_image_icon;
        }
    }
}
