package com.cocode.vcode.ide.ui.editor;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Toast;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.data.model.EditorFile.ExternalWriteMode;
import com.cocode.vcode.ide.platform.AndroidUriBridge;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;

/**
 * Transparent trampoline Activity that handles ACTION_VIEW / ACTION_EDIT intents for supported
 * file types dispatched by external apps (file managers, email clients, browsers).
 * <p>
 * Resolves the incoming URI, detects upfront write capability, and immediately launches
 * {@link EditorActivity} in isolated External Single-File Mode before finishing itself.
 */
public class FileOpenActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIntent(getIntent());
    }

    private void handleIntent(Intent intent) {
        if (intent == null) {
            finish();
            return;
        }

        Uri uri = intent.getData();
        if (uri == null) {
            finish();
            return;
        }

        final int incomingFlags = intent.getFlags();
        final boolean isContentUri = "content".equalsIgnoreCase(uri.getScheme());

        IdeScheduler.getInstance().runOnIo(() -> {
            FileUtils.cleanupStaleOpenCache(FileOpenActivity.this);

            File file = FileUtils.resolveUri(FileOpenActivity.this, AndroidUriBridge.toVfsUri(uri));
            if (file == null || !file.exists() || !file.isFile()) {
                runOnUiThread(() -> {
                    Toast.makeText(this, R.string.vcode_could_not_open_file, Toast.LENGTH_SHORT).show();
                    finish();
                });
                return;
            }

            FileType fileType = FileType.fromFileName(file.getName());
            if (fileType != null && !fileType.isTextBased()) {
                runOnUiThread(() -> {
                    Toast.makeText(this, R.string.vcode_vcode_cannot_edit_binary_files, Toast.LENGTH_SHORT).show();
                    finish();
                });
                return;
            }

            final boolean isCachedCopy = FileUtils.isInsideOpenCache(FileOpenActivity.this, file);
            final String sourceUriString = isContentUri ? uri.toString() : null;
            final ExternalWriteMode writeMode = detectWriteMode(uri, incomingFlags, isContentUri, file, isCachedCopy);

            // Use the file's direct parent folder instead of walking ancestors for .git/package.json
            // so opening a standalone external file never hijacks an unrelated workspace.
            File parentDir = file.getParentFile();
            File projectRoot = (parentDir != null && parentDir.exists()) ? parentDir : file;
            String projectName = isCachedCopy ? file.getName() : projectRoot.getName();
            String projectId = "ext_" + FileUtils.hashUriShort(
                    sourceUriString != null ? sourceUriString : file.getAbsolutePath());

            runOnUiThread(() -> {
                Intent editorIntent = new Intent(this, EditorActivity.class);
                editorIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                if (isContentUri) {
                    int grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
                    if ((incomingFlags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
                        grantFlags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    }
                    editorIntent.addFlags(grantFlags);
                    editorIntent.setClipData(ClipData.newRawUri(file.getName(), uri));
                }
                editorIntent.putExtra(EditorActivity.EXTRA_PROJECT_PATH, projectRoot.getAbsolutePath());
                editorIntent.putExtra(EditorActivity.EXTRA_PROJECT_ID, projectId);
                editorIntent.putExtra(EditorActivity.EXTRA_PROJECT_NAME, projectName);
                editorIntent.putExtra(EditorActivity.EXTRA_OPEN_FILE_PATH, file.getAbsolutePath());
                editorIntent.putExtra(EditorActivity.EXTRA_FROM_INTENT, true);
                editorIntent.putExtra(EditorActivity.EXTRA_EXTERNAL_SINGLE_FILE, true);
                editorIntent.putExtra(EditorActivity.EXTRA_IS_CACHED_COPY, isCachedCopy);
                editorIntent.putExtra(EditorActivity.EXTRA_WRITE_MODE, writeMode.name());
                if (sourceUriString != null) {
                    editorIntent.putExtra(EditorActivity.EXTRA_SOURCE_URI, sourceUriString);
                }
                startActivity(editorIntent);
                finish();
            });
        });
    }

    private ExternalWriteMode detectWriteMode(Uri uri,
                                              int incomingFlags,
                                              boolean isContentUri,
                                              File resolvedFile,
                                              boolean isCachedCopy) {
        if (!isContentUri) {
            return resolvedFile.canWrite() ? ExternalWriteMode.DIRECT_FILE : ExternalWriteMode.READ_ONLY;
        }

        boolean hasWriteGrant = (incomingFlags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0;
        Boolean providerSupportsWrite = queryProviderSupportsWrite(uri);
        boolean explicitlyReadOnly = Boolean.FALSE.equals(providerSupportsWrite);

        if (!isCachedCopy && resolvedFile.canWrite()) {
            return ExternalWriteMode.DIRECT_FILE;
        }
        if (hasWriteGrant && !explicitlyReadOnly) {
            return ExternalWriteMode.SAF_WRITE_BACK;
        }
        return ExternalWriteMode.READ_ONLY;
    }

    private Boolean queryProviderSupportsWrite(Uri uri) {
        if (!DocumentsContract.isDocumentUri(this, uri)) {
            return null;
        }
        try (Cursor cursor = getContentResolver().query(
                uri, new String[]{DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS);
                if (idx >= 0 && !cursor.isNull(idx)) {
                    int flags = cursor.getInt(idx);
                    return (flags & DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
