package com.cocode.vcode.ide.views.util;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.utils.FileUtils;

/**
 * Shared helper for binding file-type and extension icons onto {@link ImageView}s
 * inside {@code views/} and {@code ui/} without reverse dependencies.
 */
public final class ViewIconHelper {

    private ViewIconHelper() {
    }

    public static void setFileIconAndColor(ImageView imageView, String fileName) {
        if (imageView == null || fileName == null) {
            return;
        }
        String ext = FileUtils.getExtension(fileName.toLowerCase());
        FileType fileType = FileType.fromExtension(ext);
        imageView.setImageResource(fileType.getIconResId());
        applyFileTypeColor(imageView, fileType);
    }

    public static void setCustomIconAndColor(ImageView imageView, Drawable drawable, @Nullable Integer colorResId) {
        if (imageView == null) return;
        imageView.setImageDrawable(drawable);
        if (colorResId == null || colorResId == 0) {
            imageView.clearColorFilter();
        } else {
            imageView.setColorFilter(
                    ContextCompat.getColor(imageView.getContext(), colorResId),
                    PorterDuff.Mode.SRC_IN
            );
        }
    }

    public static void applyFileTypeColor(ImageView imageView, FileType fileType) {
        if (imageView == null || fileType == null) return;
        int colorResId = fileType.getColorResId();
        if (colorResId == 0) {
            imageView.clearColorFilter();
        } else {
            Context context = imageView.getContext();
            imageView.setColorFilter(
                    ContextCompat.getColor(context, colorResId),
                    PorterDuff.Mode.SRC_IN
            );
        }
    }
}
