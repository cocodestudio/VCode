package com.cocode.vcode.ide.ui.editor.helper;

import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.ui.editor.EditorActivity;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.ui.preview.PreviewActivity;
import com.cocode.vcode.ide.utils.LocalWebServer;

import java.util.List;

/**
 * Helper for managing live web preview server initialization, navigation, and file synchronization.
 */
public class EditorPreviewHelper {

    public static LocalWebServer handleRunAction(EditorActivity activity, EditorViewModel viewModel, LocalWebServer localWebServer, PreviewCallbacks callbacks, Runnable stopServerUI, Runnable startServerUI) {
        if (localWebServer != null && localWebServer.isRunning()) {
            localWebServer.stop();
            stopServerUI.run();
            ServerNotificationHelper.cancelServerNotification(activity);
            Toast.makeText(activity, R.string.vcode_server_stopped, Toast.LENGTH_SHORT).show();
            callbacks.updateToolbarVisibility();
            return localWebServer;
        }

        int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();

        if (files == null || activeIndex < 0 || activeIndex >= files.size()) {
            Toast.makeText(activity, R.string.vcode_open_a_file_first_to, Toast.LENGTH_SHORT).show();
            return localWebServer;
        }

        if (localWebServer == null) {
            localWebServer = new LocalWebServer(viewModel.getProjectRoot());
        }
        if (viewModel.isExternalSingleFileMode()) {
            localWebServer.setRestrictedSingleFile(files.get(activeIndex).getFile());
        } else {
            localWebServer.setRestrictedSingleFile(null);
        }

        LocalWebServer finalLocalWebServer = localWebServer;
        Runnable startAction = () -> {
            finalLocalWebServer.start();
            startServerUI.run();
            ServerNotificationHelper.showServerNotification(
                    activity,
                    finalLocalWebServer.getPort(),
                    viewModel.getProjectName(),
                    () -> {
                        if (finalLocalWebServer.isRunning()) {
                            finalLocalWebServer.stop();
                        }
                        stopServerUI.run();
                        callbacks.updateToolbarVisibility();
                        Toast.makeText(activity.getApplicationContext(), R.string.vcode_server_stopped, Toast.LENGTH_SHORT).show();
                    }
            );
            callbacks.executeActiveFilePreviewIntent();
            callbacks.updateToolbarVisibility();
        };

        if (viewModel.hasUnsavedFiles()) {
            viewModel.saveAll(startAction);
        } else {
            startAction.run();
        }

        return localWebServer;
    }

    public static void toggleInlinePreview(EditorViewModel viewModel, PreviewCallbacks callbacks) {
        int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        if (files == null || activeIndex < 0 || activeIndex >= files.size()) return;

        EditorFile activeFile = files.get(activeIndex);
        FileType type = activeFile.getFileType();
        if (!LanguageHub.getInstance().supportsInlinePreview(type)) return;

        String relPath = activeFile.getRelativePath(viewModel.getProjectRoot());
        boolean isPreviewMode = viewModel.getPreviewState(relPath);

        viewModel.setPreviewState(relPath, !isPreviewMode);
        callbacks.updateActiveViewer(activeFile, !isPreviewMode);
    }

    public static void executeActiveFilePreviewIntent(EditorActivity activity, EditorViewModel viewModel, LocalWebServer localWebServer) {
        if (localWebServer == null) return;
        int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        String path = "";
        if (files != null && activeIndex >= 0 && activeIndex < files.size()) {
            path = files.get(activeIndex).getRelativePath(viewModel.getProjectRoot());
        }

        String serverUrl = localWebServer.getUrl(path);
        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        boolean openInApp = settings == null || settings.openPreviewInApp;

        if (openInApp) {
            Intent intent = new Intent(activity, PreviewActivity.class);
            intent.putExtra(PreviewActivity.EXTRA_URL, serverUrl);
            if (viewModel.getProjectRoot() != null) {
                intent.putExtra(PreviewActivity.EXTRA_PROJECT_PATH, viewModel.getProjectRoot().getAbsolutePath());
            }
            activity.startActivity(intent);
        } else {
            try {
                Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(serverUrl));
                activity.startActivity(browserIntent);
            } catch (Exception e) {
                Toast.makeText(activity, R.string.vcode_no_browser_app_found_to, Toast.LENGTH_SHORT).show();
            }
        }
    }

    public interface PreviewCallbacks {
        void updateToolbarVisibility();

        void executeActiveFilePreviewIntent();

        void updateActiveViewer(EditorFile file, boolean isPreview);
    }
}
