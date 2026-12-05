package com.cocode.vcode.ide.platform;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Android {@link SafContentPort} executing SAF document operations through {@link ContentResolver}
 * and {@link DocumentsContract}.
 */
public final class AndroidSafContentPort implements SafContentPort {

    private final Context appContext;

    public AndroidSafContentPort(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        Context app = context.getApplicationContext();
        this.appContext = app != null ? app : context;
    }

    @Nullable
    @Override
    public ContentMetadata queryMetadata(@NonNull VfsUri vfsUri) {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        if (uri == null) return null;
        ContentResolver resolver = appContext.getContentResolver();
        if (resolver == null) return null;

        String displayName = null;
        long size = 0L;
        boolean isDirectory = false;
        try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx != -1 && !cursor.isNull(nameIdx)) {
                    displayName = cursor.getString(nameIdx);
                }
                int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx);
                }
                int mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                if (mimeIdx != -1 && !cursor.isNull(mimeIdx)) {
                    isDirectory = DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(mimeIdx));
                }
                return new ContentMetadata(displayName, size, isDirectory);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    @Override
    public InputStream openInputStream(@NonNull VfsUri vfsUri) throws IOException {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        ContentResolver resolver = appContext.getContentResolver();
        if (uri == null || resolver == null) {
            return null;
        }
        try {
            return resolver.openInputStream(uri);
        } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
            throw new IOException("Cannot open SAF input stream: " + vfsUri, e);
        }
    }

    @Override
    public boolean exists(@NonNull VfsUri vfsUri) {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        ContentResolver resolver = appContext.getContentResolver();
        if (uri == null || resolver == null) return false;
        try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try (AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
            return afd != null;
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public void writeUtf8(@NonNull VfsUri vfsUri, @NonNull String content) throws IOException {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        if (uri == null) {
            throw new IOException("URI is null");
        }
        ContentResolver resolver = appContext.getContentResolver();
        if (resolver == null) {
            throw new IOException("ContentResolver is unavailable");
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = resolver.openOutputStream(uri, "wt")) {
            if (out == null) {
                throw new IOException("Cannot open output stream for URI: " + vfsUri);
            }
            out.write(bytes);
            out.flush();
        } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
            throw new IOException("Failed to write output stream for URI: " + vfsUri, e);
        }
    }

    @Override
    public boolean delete(@NonNull VfsUri vfsUri) {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        ContentResolver resolver = appContext.getContentResolver();
        if (uri == null || resolver == null) return false;
        try {
            if (DocumentsContract.isDocumentUri(appContext, uri)) {
                return DocumentsContract.deleteDocument(resolver, uri);
            }
            return resolver.delete(uri, null, null) > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    @Override
    public VfsUri createDocument(@NonNull VfsUri parentUri, @NonNull String mimeType, @NonNull String name) {
        Uri parent = AndroidUriBridge.toAndroidUri(parentUri);
        ContentResolver resolver = appContext.getContentResolver();
        if (parent == null || resolver == null) return null;
        try {
            Uri created = DocumentsContract.createDocument(resolver, parent, mimeType, name);
            return AndroidUriBridge.toVfsUri(created);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    @Override
    public VfsUri renameDocument(@NonNull VfsUri vfsUri, @NonNull String newName) {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        ContentResolver resolver = appContext.getContentResolver();
        if (uri == null || resolver == null) return null;
        try {
            Uri renamed = DocumentsContract.renameDocument(resolver, uri, newName);
            return AndroidUriBridge.toVfsUri(renamed);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    @Override
    public String getMimeType(@NonNull VfsUri vfsUri) {
        Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
        ContentResolver resolver = appContext.getContentResolver();
        if (uri == null || resolver == null) return null;
        try {
            return resolver.getType(uri);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
