package com.cocode.vcode.ide.ui.util;

import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.Nullable;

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
}
