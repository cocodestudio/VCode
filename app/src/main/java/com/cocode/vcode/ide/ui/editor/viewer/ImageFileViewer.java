package com.cocode.vcode.ide.ui.editor.viewer;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.RequiresApi;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.ZoomImageView;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * File viewer tab component for displaying raster, animated GIF, and vector images.
 */
public class ImageFileViewer implements IFileViewer {

    // Guard against OOM on oversized image files while keeping display output sharp.
    private static final int MAX_DECODE_DIMENSION_PX = 2048;

    private final AtomicLong loadToken = new AtomicLong(0L);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ZoomImageView imageView;
    private Context context;

    @Override
    public View getView(Context context, ViewGroup parent) {
        if (imageView == null) {
            this.context = context;
            imageView = new ZoomImageView(context);
            imageView.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            imageView.setBackgroundColor(Color.TRANSPARENT);
        }
        return imageView;
    }

    @Override
    public void bindFile(EditorFile file, EditorViewModel viewModel) {
        if (imageView == null || file == null || file.getFile() == null) return;

        clearCurrentDrawable();
        File targetFile = file.getFile();
        FileType type = file.getFileType();

        if (type == FileType.GIF) {
            loadGifAsync(targetFile, loadToken.get());
        } else {
            imageView.setImageURI(Uri.fromFile(targetFile));
        }
    }

    private void loadGifAsync(File file, long token) {
        Context ctx = this.context;
        if (ctx == null) return;
        final Resources resources = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext().getResources()
                : ctx.getResources();

        IdeScheduler.getInstance().runOnIo(() -> {
            if (loadToken.get() != token) return;

            Drawable decoded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? decodeWithImageDecoder(file)
                    : decodeStaticFallback(file, resources);

            if (decoded == null) return;

            mainHandler.post(() -> {
                if (imageView == null || loadToken.get() != token) {
                    stopIfAnimated(decoded);
                    return;
                }
                imageView.setImageDrawable(decoded);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        && decoded instanceof AnimatedImageDrawable) {
                    ((AnimatedImageDrawable) decoded).start();
                }
            });
        });
    }

    @RequiresApi(api = Build.VERSION_CODES.P)
    private static Drawable decodeWithImageDecoder(File file) {
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(file);
            return ImageDecoder.decodeDrawable(source, (decoder, info, src) -> {
                Size size = info.getSize();
                int width = size.getWidth();
                int height = size.getHeight();
                if (width > MAX_DECODE_DIMENSION_PX || height > MAX_DECODE_DIMENSION_PX) {
                    float scale = Math.min(
                            (float) MAX_DECODE_DIMENSION_PX / width,
                            (float) MAX_DECODE_DIMENSION_PX / height);
                    int targetW = Math.max(1, Math.round(width * scale));
                    int targetH = Math.max(1, Math.round(height * scale));
                    decoder.setTargetSize(targetW, targetH);
                }
            });
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Drawable decodeStaticFallback(File file, Resources resources) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = calculateInSampleSize(
                    bounds.outWidth, bounds.outHeight, MAX_DECODE_DIMENSION_PX);
            Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (bitmap == null) return null;
            return new BitmapDrawable(resources, bitmap);
        } catch (OutOfMemoryError | RuntimeException e) {
            return null;
        }
    }

    private static int calculateInSampleSize(int width, int height, int maxDim) {
        int sampleSize = 1;
        while (width / sampleSize > maxDim || height / sampleSize > maxDim) {
            sampleSize *= 2;
        }
        return sampleSize;
    }

    private void clearCurrentDrawable() {
        loadToken.incrementAndGet();
        mainHandler.removeCallbacksAndMessages(null);
        if (imageView != null) {
            stopIfAnimated(imageView.getDrawable());
            imageView.setImageDrawable(null);
        }
    }

    private static void stopIfAnimated(Drawable drawable) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                && drawable instanceof AnimatedImageDrawable) {
            ((AnimatedImageDrawable) drawable).stop();
        }
    }

    @Override
    public void onResume() {
        if (imageView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Drawable drawable = imageView.getDrawable();
            if (drawable instanceof AnimatedImageDrawable) {
                ((AnimatedImageDrawable) drawable).start();
            }
        }
    }

    @Override
    public void onPause() {
        if (imageView != null) {
            stopIfAnimated(imageView.getDrawable());
        }
    }

    @Override
    public void destroy() {
        clearCurrentDrawable();
        imageView = null;
        context = null;
    }

    @Override
    public CodeEditText getCodeEditor() {
        return null;
    }
}
