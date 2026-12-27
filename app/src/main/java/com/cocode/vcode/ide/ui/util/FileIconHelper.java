package com.cocode.vcode.ide.ui.util;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.views.util.ViewIconHelper;

/**
 * UI utility class for setting file icons and their corresponding colors.
 * Delegates rendering to {@link ViewIconHelper} so view components can share
 * the same icon logic without upward dependencies.
 */
public class FileIconHelper {

    public static final class FileIconSpec {
        @DrawableRes
        public final int iconResId;
        @Nullable
        @ColorInt
        public final Integer tintColorInt;

        public FileIconSpec(@DrawableRes int iconResId, @Nullable @ColorInt Integer tintColorInt) {
            this.iconResId = iconResId;
            this.tintColorInt = tintColorInt;
        }
    }

    /**
     * Resolves the icon drawable and optional tint color directly from {@link ViewIconHelper}
     * so Compose sheets match the file tree row icons from a single source of truth.
     */
    @NonNull
    public static FileIconSpec resolveFileIconSpec(@NonNull Context context,
                                                   @Nullable String fileName,
                                                   boolean isDirectory) {
        if (isDirectory) {
            return new FileIconSpec(
                    com.cocode.vcode.ide.editor.ui.R.drawable.ic_folder,
                    ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary)
            );
        }
        String ext = fileName != null ? PlatformFileOps.getExtension(fileName.toLowerCase()) : "";
        FileType fileType = FileType.fromExtension(ext);
        int iconRes = ViewIconHelper.getIconResId(fileType);
        int colorRes = ViewIconHelper.getColorResId(fileType);
        Integer tint = colorRes != 0 ? ContextCompat.getColor(context, colorRes) : null;
        return new FileIconSpec(iconRes, tint);
    }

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
