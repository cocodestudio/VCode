package com.cocode.vcode.ide.ui.filetree.helper;

import android.content.Context;
import android.widget.Toast;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.data.filetree.FilePathValidator;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileOperationManager;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Helper for cut, copy, and paste clipboard operations on single or multiple files and folders.
 */
public class FileClipboardHelper {

    public static void performPaste(Context context, File source, boolean isCut, File destinationDir, PasteCallback callback) {
        if (source == null || destinationDir == null) return;

        if (!source.exists()) {
            if (callback != null) callback.onPasteComplete(false, source, destinationDir);
            return;
        }

        // Block copying or moving a directory into itself or any nested descendant.
        if (source.isDirectory() && FilePathValidator.isSameOrDescendant(source, destinationDir)) {
            Toast.makeText(context, R.string.vcode_cannot_paste_into_self, Toast.LENGTH_SHORT).show();
            if (callback != null) callback.onPasteComplete(false, source, destinationDir);
            return;
        }

        FileOperationManager opManager = FileOperationManager.getInstance(context);
        opManager.startOperation("Pasting...");

        ExecutorProvider.getInstance().runOnIo(() -> {
            File target = resolveUniqueTarget(destinationDir, source.getName());
            boolean success = false;

            try {
                FileUtils.ProgressListener listener = getProgressListener(opManager);

                if (isCut) {
                    success = source.renameTo(target);
                    if (!success) {
                        if (source.isDirectory()) {
                            success = FileUtils.copyDirectory(source, target, opManager.getCancelToken(), listener) && FileUtils.deleteRecursive(source);
                        } else {
                            success = FileUtils.copyFile(source, target, opManager.getCancelToken(), listener) && source.delete();
                        }
                    }
                } else {
                    if (source.isDirectory()) {
                        success = FileUtils.copyDirectory(source, target, opManager.getCancelToken(), listener);
                    } else {
                        success = FileUtils.copyFile(source, target, opManager.getCancelToken(), listener);
                    }
                }

                if (opManager.getCancelToken().get()) {
                    success = false;
                }
                if (success) {
                    DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
                    vfs.invalidateDirectory(destinationDir);
                    if (isCut) {
                        vfs.invalidateDirectory(source.getParentFile());
                        if (source.isDirectory()) {
                            vfs.invalidateDirectory(source);
                        }
                    }
                }
            } catch (Exception e) {
                android.util.Log.e("VCode", "Paste failed", e);
                success = false;
            } finally {
                final boolean finalSuccess = success;
                final File finalTarget = target;
                ExecutorProvider.getInstance().runOnMain(() -> {
                    opManager.finishOperation("Paste", finalSuccess ? "Pasted successfully" : "Paste failed or cancelled", finalSuccess);
                    if (callback != null) callback.onPasteComplete(finalSuccess, source, finalTarget);
                });
            }
        });
    }

    /**
     * Copies or moves multiple items into {@code destinationDir} off the main thread,
     * skipping invalid/self-descendant targets and resolving unique names on collision.
     */
    public static void performPasteMultiple(Context context,
                                            List<File> sources,
                                            boolean isCut,
                                            File destinationDir,
                                            MultiPasteCallback callback) {
        if (sources == null || sources.isEmpty() || destinationDir == null) return;

        for (File src : sources) {
            if (src != null && src.isDirectory() && FilePathValidator.isSameOrDescendant(src, destinationDir)) {
                Toast.makeText(context, R.string.vcode_cannot_paste_into_self, Toast.LENGTH_SHORT).show();
                if (callback != null) callback.onMultiPasteComplete(false, new ArrayList<>(), new ArrayList<>());
                return;
            }
        }

        FileOperationManager opManager = FileOperationManager.getInstance(context);
        opManager.startOperation("Pasting...");

        List<File> sourcesCopy = new ArrayList<>(sources);
        ExecutorProvider.getInstance().runOnIo(() -> {
            List<File> movedSources = new ArrayList<>();
            List<File> movedTargets = new ArrayList<>();
            boolean allOk = true;
            try {
                FileUtils.ProgressListener listener = getProgressListener(opManager);
                DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
                for (File source : sourcesCopy) {
                    if (opManager.getCancelToken().get()) {
                        allOk = false;
                        break;
                    }
                    if (source == null || !source.exists()) {
                        allOk = false;
                        continue;
                    }
                    if (source.isDirectory() && FilePathValidator.isSameOrDescendant(source, destinationDir)) {
                        allOk = false;
                        continue;
                    }
                    File target = resolveUniqueTarget(destinationDir, source.getName());
                    boolean ok;
                    if (isCut) {
                        ok = source.renameTo(target);
                        if (!ok) {
                            ok = source.isDirectory()
                                    ? FileUtils.copyDirectory(source, target, opManager.getCancelToken(), listener) && FileUtils.deleteRecursive(source)
                                    : FileUtils.copyFile(source, target, opManager.getCancelToken(), listener) && source.delete();
                        }
                    } else {
                        ok = source.isDirectory()
                                ? FileUtils.copyDirectory(source, target, opManager.getCancelToken(), listener)
                                : FileUtils.copyFile(source, target, opManager.getCancelToken(), listener);
                    }
                    if (ok) {
                        movedSources.add(source);
                        movedTargets.add(target);
                        vfs.invalidateDirectory(destinationDir);
                        if (isCut) {
                            vfs.invalidateDirectory(source.getParentFile());
                            if (source.isDirectory()) {
                                vfs.invalidateDirectory(source);
                            }
                        }
                    } else {
                        allOk = false;
                    }
                }
            } catch (Exception e) {
                android.util.Log.e("VCode", "Multi paste failed", e);
                allOk = false;
            } finally {
                final boolean finalOk = allOk && !movedTargets.isEmpty();
                ExecutorProvider.getInstance().runOnMain(() -> {
                    opManager.finishOperation("Paste", finalOk ? "Pasted successfully" : "Paste failed or cancelled", finalOk);
                    if (callback != null) callback.onMultiPasteComplete(finalOk, movedSources, movedTargets);
                });
            }
        });
    }

    private static FileUtils.ProgressListener getProgressListener(FileOperationManager opManager) {
        long[] bytesCopied = new long[]{0};
        long[] lastUpdate = new long[]{0};
        return (file, read) -> {
            bytesCopied[0] += read;
            long now = System.currentTimeMillis();
            if (now - lastUpdate[0] > 500) {
                opManager.updateProgress("Pasting...", "Pasting: " + file.getName(), 0, 0);
                lastUpdate[0] = now;
            }
        };
    }

    /**
     * Resolves a non-colliding file or directory inside {@code destinationDir}
     * by appending {@code _1}, {@code _2}, etc. before any file extension.
     */
    public static File resolveUniqueTarget(File destinationDir, String originalName) {
        File target = new File(destinationDir, originalName);
        if (!target.exists()) {
            return target;
        }
        String baseName = originalName;
        String extension = "";
        int dotIndex = baseName.lastIndexOf('.');
        if (dotIndex > 0) {
            extension = baseName.substring(dotIndex);
            baseName = baseName.substring(0, dotIndex);
        }
        int counter = 1;
        while (target.exists()) {
            target = new File(destinationDir, baseName + "_" + counter + extension);
            counter++;
        }
        return target;
    }

    public interface PasteCallback {
        void onPasteComplete(boolean success, File source, File target);
    }

    public interface MultiPasteCallback {
        void onMultiPasteComplete(boolean success, List<File> sources, List<File> targets);
    }
}
