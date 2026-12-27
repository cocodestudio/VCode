package com.cocode.vcode.ide.views.util;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;

import java.util.EnumMap;
import java.util.Map;

/**
 * Shared helper for binding file-type and extension icons onto {@link ImageView}s
 * inside {@code views/} and {@code ui/} without reverse dependencies.
 */
public final class ViewIconHelper {

    private static final Map<FileType, Integer> ICON_MAP = new EnumMap<>(FileType.class);
    private static final Map<FileType, Integer> COLOR_MAP = new EnumMap<>(FileType.class);

    static {
        register(FileType.HTML, R.drawable.ic_html_icon, R.color.vcode_lang_html);
        register(FileType.CSS, R.drawable.ic_css_icon, R.color.vcode_lang_css);
        register(FileType.JAVASCRIPT, R.drawable.ic_js_icon, R.color.vcode_lang_js);
        register(FileType.TYPESCRIPT, R.drawable.ic_typescript_icon, R.color.vcode_lang_ts);
        register(FileType.JSON, R.drawable.ic_json_icon, R.color.vcode_lang_json);
        register(FileType.MARKDOWN, R.drawable.ic_md_icon, R.color.vcode_lang_md);
        register(FileType.SCSS, R.drawable.ic_css_icon, R.color.vcode_lang_css);
        register(FileType.CSV, R.drawable.ic_csv_icon, R.color.vcode_file_csv);
        register(FileType.MANIFEST, R.drawable.ic_gear, R.color.vcode_file_web_manifest);
        register(FileType.ENV, R.drawable.ic_env_icon, R.color.vcode_file_env);
        register(FileType.FIREBASE, R.drawable.ic_firebase_icon, R.color.vcode_file_firebase);
        register(FileType.LOG, R.drawable.ic_file_lines, R.color.vcode_file_log);
        register(FileType.BAK, R.drawable.ic_clock_rotate, R.color.vcode_file_bak);
        register(FileType.GITIGNORE, R.drawable.ic_git, R.color.vcode_file_git);
        register(FileType.GITCONFIG, R.drawable.ic_git, R.color.vcode_file_git);
        register(FileType.GITATTRIBUTES, R.drawable.ic_git, R.color.vcode_file_git);
        register(FileType.SVG, R.drawable.ic_bezier_curve, R.color.vcode_file_svg);
        register(FileType.IMAGE, R.drawable.ic_image_icon, R.color.vcode_file_img);
        register(FileType.GIF, R.drawable.ic_image_icon, R.color.vcode_file_gif);
        register(FileType.ICO, R.drawable.ic_image_icon, R.color.vcode_file_ico);
        register(FileType.BMP, R.drawable.ic_image_icon, R.color.vcode_file_bmp);
        register(FileType.FONT, R.drawable.ic_font_icon, R.color.vcode_file_font);
        register(FileType.AUDIO, R.drawable.ic_audio_icon, R.color.vcode_file_music);
        register(FileType.VIDEO, R.drawable.ic_video_icon, R.color.vcode_file_video);
        register(FileType.PDF, R.drawable.ic_pdf_icon, R.color.vcode_file_pdf);
        register(FileType.TEXT, R.drawable.ic_file_lines, R.color.vcode_accent_primary);
        register(FileType.API_TESTER, R.drawable.ic_globe, R.color.vcode_accent_primary);
        register(FileType.TERMINAL, R.drawable.ic_terminal, R.color.vcode_accent_primary);
    }

    private static void register(FileType type, int iconResId, int colorResId) {
        ICON_MAP.put(type, iconResId);
        COLOR_MAP.put(type, colorResId);
    }

    private ViewIconHelper() {
    }

    public static int getIconResId(@Nullable FileType fileType) {
        if (fileType == null) {
            return R.drawable.ic_file_lines;
        }
        Integer res = ICON_MAP.get(fileType);
        return res != null ? res : R.drawable.ic_file_lines;
    }

    public static int getColorResId(@Nullable FileType fileType) {
        if (fileType == null) {
            return R.color.vcode_accent_primary;
        }
        Integer res = COLOR_MAP.get(fileType);
        return res != null ? res : R.color.vcode_accent_primary;
    }

    public static void setFileIconAndColor(ImageView imageView, String fileName) {
        if (imageView == null || fileName == null) {
            return;
        }
        String ext = PlatformFileOps.getExtension(fileName.toLowerCase());
        FileType fileType = FileType.fromExtension(ext);
        imageView.setImageResource(getIconResId(fileType));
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
        int colorResId = getColorResId(fileType);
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
