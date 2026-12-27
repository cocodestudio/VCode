package com.cocode.vcode.ide.ui.filetree;

import android.graphics.PorterDuff;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.databinding.ItemFileTreeNodeBinding;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.ui.util.FileIconHelper;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * FileTreeAdapter manages the visual representation of the project's file hierarchy.
 * It transforms a nested {@link FileNode} structure into a flattened list for the RecyclerView,
 * supporting folder expansion/collapse, specialized file icons, and Git status indicators.
 */
public class FileTreeAdapter extends RecyclerView.Adapter<FileTreeAdapter.FileViewHolder> {

    public static final float CUT_OPACITY = 0.5f;
    public static final float IGNORED_OPACITY = 0.55f;
    public static final float NORMAL_OPACITY = 1.0f;
    public static final Object PAYLOAD_CLIPBOARD = new Object();
    public static final Object PAYLOAD_GIT_STATUS = new Object();

    private static final DiffUtil.ItemCallback<FileNode> NODE_DIFF_CALLBACK = new DiffUtil.ItemCallback<FileNode>() {
        @Override
        public boolean areItemsTheSame(@NonNull FileNode oldItem, @NonNull FileNode newItem) {
            return oldItem.getAbsolutePath().equals(newItem.getAbsolutePath());
        }

        @Override
        public boolean areContentsTheSame(@NonNull FileNode oldItem, @NonNull FileNode newItem) {
            return oldItem.isExpanded() == newItem.isExpanded()
                    && oldItem.getDepth() == newItem.getDepth()
                    && oldItem.isDirectory() == newItem.isDirectory()
                    && oldItem.isReadable() == newItem.isReadable()
                    && oldItem.getDisplayName().equals(newItem.getDisplayName())
                    && oldItem.getName().equals(newItem.getName());
        }
    };

    private final List<FileNode> flatNodes = new ArrayList<>();
    private AsyncListDiffer<FileNode> differ;
    private final AtomicLong treeVersion = new AtomicLong(0L);
    private final FileTreeListener listener;
    private final int indentWidthPx;
    private Map<String, FileStatus.Type> gitStatusMap;
    private Set<String> ignoredPaths;
    private String rootPath;
    private String projectName;

    private File clipboardFile = null;
    private boolean isCutAction = false;

    public FileTreeAdapter(FileTreeListener listener, int indentDp, float screenDensity) {
        this.listener = listener;
        this.indentWidthPx = (int) (indentDp * screenDensity);
    }

    private static String normalizePath(String path) {
        if (path == null) return null;
        String normalized = path.replace('\\', '/');
        if (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public void setRootPath(String rootPath) {
        this.rootPath = rootPath;
    }

    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    private AsyncListDiffer<FileNode> ensureDiffer() {
        if (differ == null) {
            differ = new AsyncListDiffer<>(this, NODE_DIFF_CALLBACK);
        }
        return differ;
    }

    private void submitSnapshot(@NonNull List<FileNode> snapshot) {
        ensureDiffer().submitList(snapshot);
    }

    @NonNull
    private List<FileNode> currentSnapshot() {
        return differ != null ? differ.getCurrentList() : flatNodes;
    }

    /**
     * Updates the file tree data on a background diff thread while preserving expanded folder state.
     *
     * @param rootNodes The new set of root-level nodes.
     */
    public void setTree(List<FileNode> rootNodes) {
        treeVersion.incrementAndGet();

        // Capture currently expanded paths before rebuilding the flattened snapshot
        Set<String> expandedPaths = new HashSet<>();
        for (FileNode node : flatNodes) {
            if (node.isDirectory() && node.isExpanded()) {
                expandedPaths.add(node.getAbsolutePath());
            }
        }

        restoreExpandedState(rootNodes, expandedPaths);

        List<FileNode> newFlatNodes = new ArrayList<>();
        flatten(rootNodes, newFlatNodes);

        flatNodes.clear();
        flatNodes.addAll(newFlatNodes);
        submitSnapshot(new ArrayList<>(newFlatNodes));
    }

    /**
     * Updates the clipboard state to visualize cut/copy operations.
     */
    public void setClipboardState(File file, boolean isCut) {
        File oldFile = this.clipboardFile;
        this.clipboardFile = file;
        this.isCutAction = isCut;

        String oldPath = normalizePath(oldFile != null ? oldFile.getAbsolutePath() : null);
        String newPath = normalizePath(file != null ? file.getAbsolutePath() : null);

        try {
            if (hasObservers()) {
                // Targeted notify with PAYLOAD_CLIPBOARD so ViewHolder updates in-place without DefaultItemAnimator resetting alpha
                for (int i = 0; i < flatNodes.size(); i++) {
                    File f = flatNodes.get(i).getFile();
                    if (f != null) {
                        String nodePath = normalizePath(f.getAbsolutePath());
                        boolean affectsOld = oldPath != null && (nodePath.equals(oldPath) || nodePath.startsWith(oldPath + "/"));
                        boolean affectsNew = newPath != null && (nodePath.equals(newPath) || nodePath.startsWith(newPath + "/"));
                        if (affectsOld || affectsNew) {
                            notifyItemChanged(i, PAYLOAD_CLIPBOARD);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Resets the clipboard state and restores normal node opacity via targeted payload updates.
     */
    public void clearClipboardState() {
        if (clipboardFile != null || isCutAction) {
            setClipboardState(null, false);
        }
    }

    /**
     * Returns true if the given node is currently marked as cut (including descendants of cut folders).
     */
    public boolean isNodeCut(FileNode node) {
        if (!isCutAction || clipboardFile == null || node == null || node.getFile() == null) {
            return false;
        }
        if (node.getFile().equals(clipboardFile)) {
            return true;
        }
        String nodePath = normalizePath(node.getFile().getAbsolutePath());
        String cutPath = normalizePath(clipboardFile.getAbsolutePath());
        if (nodePath == null || cutPath == null) {
            return false;
        }
        return nodePath.equals(cutPath) || nodePath.startsWith(cutPath + "/");
    }

    public File getClipboardFile() {
        return clipboardFile;
    }

    public boolean isCutAction() {
        return isCutAction;
    }

    /**
     * Recursively reapplies the "expanded" flag to folders based on their absolute paths.
     */
    private void restoreExpandedState(List<FileNode> nodes, Set<String> expandedPaths) {
        if (nodes == null) return;
        for (FileNode node : nodes) {
            if (node.isDirectory()) {
                if (expandedPaths.contains(node.getFile().getAbsolutePath())) {
                    node.setExpanded(true);
                }
                restoreExpandedState(node.getChildren(), expandedPaths);
            }
        }
    }

    /**
     * Updates the Git status mapping and refreshes the UI badges without rebinding entire items.
     */
    public void setGitStatuses(Map<String, FileStatus.Type> statuses) {
        if (Objects.equals(this.gitStatusMap, statuses)) {
            return;
        }
        this.gitStatusMap = statuses;
        if (!flatNodes.isEmpty()) {
            notifyItemRangeChanged(0, flatNodes.size(), PAYLOAD_GIT_STATUS);
        }
    }

    public void setIgnoredPaths(Set<String> ignoredPaths) {
        if (Objects.equals(this.ignoredPaths, ignoredPaths)) {
            return;
        }
        this.ignoredPaths = ignoredPaths;
        if (!flatNodes.isEmpty()) {
            notifyItemRangeChanged(0, flatNodes.size(), PAYLOAD_GIT_STATUS);
        }
    }

    /**
     * Converts a nested tree structure into a flat list, including only children
     * of folders that are currently expanded.
     */
    private void flatten(List<FileNode> nodes, List<FileNode> out) {
        if (nodes == null) return;
        for (FileNode node : nodes) {
            out.add(node);
            if (node.isDirectory() && node.isExpanded()) {
                flatten(node.getChildren(), out);
            }
        }
    }

    /**
     * Determines if a file is supported by the internal code editor or asset viewers.
     */
    private boolean isSupportedByEditor(File file) {
        String ext = FileUtils.getExtension(file.getName()).toLowerCase();
        if (ext.isEmpty()) return true; // Generic text files without extensions are allowed

        // Check for supported media and font types
        FileType fileType = FileType.fromExtension(ext);
        if (fileType == FileType.IMAGE || fileType == FileType.GIF ||
                fileType == FileType.ICO || fileType == FileType.BMP ||
                fileType == FileType.FONT) {
            return true;
        }

        // Support all generic text and code files dynamically.
        // If an extension isn't explicitly classified as a restricted binary asset (like Audio/Video/PDF),
        // we safely assume it's a readable text format and allow the editor to parse it.
        return fileType == null || fileType.isTextBased();
    }

    @NonNull
    @Override
    public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemFileTreeNodeBinding binding = ItemFileTreeNodeBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new FileViewHolder(binding, this);
    }

    @Override
    public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
        List<FileNode> current = currentSnapshot();
        if (position >= 0 && position < current.size()) {
            holder.bind(current.get(position));
        } else if (position >= 0 && position < flatNodes.size()) {
            holder.bind(flatNodes.get(position));
        }
    }

    @Override
    public void onBindViewHolder(@NonNull FileViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty()) {
            List<FileNode> current = currentSnapshot();
            FileNode node = (position >= 0 && position < current.size())
                    ? current.get(position)
                    : (position >= 0 && position < flatNodes.size() ? flatNodes.get(position) : null);
            if (node == null) return;
            if (payloads.contains(PAYLOAD_CLIPBOARD)) {
                holder.updateCutOpacity(node);
            }
            if (payloads.contains(PAYLOAD_GIT_STATUS)) {
                holder.updateGitStatus(node);
            }
        } else {
            super.onBindViewHolder(holder, position, payloads);
        }
    }

    @Override
    public int getItemCount() {
        return currentSnapshot().size();
    }

    /**
     * Listener interface for file tree interaction events.
     */
    public interface FileTreeListener {
        void onFileClick(File file);

        void onAddFileClick(File parentDir);

        void onAddFolderClick(File parentDir);

        void onNodeLongClick(View anchor, FileNode node);

        default void onNodeContextMenu(View anchor, FileNode node, float x, float y) {
            onNodeLongClick(anchor, node);
        }
    }

    /**
     * ViewHolder for a single node in the file tree.
     * Manages click, long-press, and expansion animations.
     */
    public static class FileViewHolder extends RecyclerView.ViewHolder {

        private final ItemFileTreeNodeBinding binding;
        private final FileTreeAdapter adapter;
        private FileNode boundNode;

        public FileViewHolder(@NonNull ItemFileTreeNodeBinding binding, FileTreeAdapter adapter) {
            super(binding.getRoot());
            this.binding = binding;
            this.adapter = adapter;
            setupClickListeners();
        }

        private int resolvePosition() {
            int pos = getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) {
                return pos;
            }
            pos = getAbsoluteAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) {
                return pos;
            }
            if (boundNode != null) {
                return adapter.flatNodes.indexOf(boundNode);
            }
            return RecyclerView.NO_POSITION;
        }

        private FileNode resolveNode() {
            int pos = resolvePosition();
            if (pos != RecyclerView.NO_POSITION && pos < adapter.flatNodes.size()) {
                return adapter.flatNodes.get(pos);
            }
            return boundNode;
        }

        private void setupClickListeners() {
            // "New File" action button
            binding.btnAddFile.setOnClickListener(v -> {
                FileNode node = resolveNode();
                if (node != null && node.isDirectory() && adapter.listener != null) {
                    adapter.listener.onAddFileClick(node.getFile());
                }
            });

            // "New Folder" action button
            binding.btnAddFolder.setOnClickListener(v -> {
                FileNode node = resolveNode();
                if (node != null && node.isDirectory() && adapter.listener != null) {
                    adapter.listener.onAddFolderClick(node.getFile());
                }
            });

            // Standard click to open file or toggle folder
            binding.getRoot().setOnClickListener(v -> {
                int pos = resolvePosition();
                FileNode node = (pos != RecyclerView.NO_POSITION && pos < adapter.flatNodes.size())
                        ? adapter.flatNodes.get(pos) : boundNode;
                if (node == null) return;

                if (node.isDirectory()) {
                    if (pos == RecyclerView.NO_POSITION) {
                        pos = adapter.flatNodes.indexOf(node);
                    }
                    if (pos != RecyclerView.NO_POSITION) {
                        handleDirectoryClick(node, pos);
                    }
                } else {
                    handleFileClick(node.getFile());
                }
            });

            // Long click to reveal rename, delete, copy, cut, paste actions
            binding.getRoot().setOnLongClickListener(v ->
                    triggerContextMenu(v.getWidth() / 2f, v.getHeight() / 2f));

            // Native Android context click (mouse right-click, trackpad context click, stylus button)
            binding.getRoot().setOnContextClickListener(v ->
                    triggerContextMenu(v.getWidth() / 2f, v.getHeight() / 2f));

            // Forward context click from chevron and action buttons to row context menu
            binding.ivChevron.setOnContextClickListener(v ->
                    triggerContextMenu(binding.getRoot().getWidth() / 2f, binding.getRoot().getHeight() / 2f));

            // Generic motion listener for ACTION_BUTTON_PRESS with secondary mouse button
            binding.getRoot().setOnGenericMotionListener((v, event) -> {
                if (event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_BUTTON_PRESS && event.getActionButton() == MotionEvent.BUTTON_SECONDARY) {
                        return triggerContextMenu(event.getX(), event.getY());
                    }
                }
                return false;
            });

            // Touch listener to handle external mouse/trackpad secondary button presses without triggering left-click actions
            binding.getRoot().setOnTouchListener(new View.OnTouchListener() {
                private boolean isSecondaryDown = false;
                private float downX = 0f;
                private float downY = 0f;

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    // Finger touches on touchscreens must never be consumed or delayed by mouse secondary-click logic
                    if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                        return false;
                    }

                    boolean isPointer = event.isFromSource(InputDevice.SOURCE_MOUSE)
                            || event.isFromSource(InputDevice.SOURCE_STYLUS);

                    int action = event.getActionMasked();
                    boolean hasSecondary = (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0
                            || event.getActionButton() == MotionEvent.BUTTON_SECONDARY;

                    if (isPointer && hasSecondary) {
                        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS) {
                            isSecondaryDown = true;
                            downX = event.getX();
                            downY = event.getY();
                            return true; // Consume so primary click doesn't trigger
                        }
                    }

                    if (isSecondaryDown) {
                        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_BUTTON_RELEASE) {
                            isSecondaryDown = false;
                            return triggerContextMenu(downX, downY);
                        } else if (action == MotionEvent.ACTION_CANCEL) {
                            isSecondaryDown = false;
                            return true;
                        } else if (action == MotionEvent.ACTION_MOVE) {
                            return true;
                        }
                    }

                    return false;
                }
            });

            // Keyboard shortcut listener for external keyboards (Menu key or Shift+F10)
            binding.getRoot().setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_MENU || (keyCode == KeyEvent.KEYCODE_F10 && event.isShiftPressed())) {
                        return triggerContextMenu(v.getWidth() / 2f, v.getHeight() / 2f);
                    }
                }
                return false;
            });
        }

        private long lastContextMenuTime = 0;

        private boolean triggerContextMenu(float x, float y) {
            long now = SystemClock.uptimeMillis();
            if (now - lastContextMenuTime < 250) {
                return true;
            }
            lastContextMenuTime = now;
            FileNode node = resolveNode();
            if (node != null && adapter.listener != null) {
                adapter.listener.onNodeContextMenu(binding.getRoot(), node, x, y);
                return true;
            }
            return false;
        }

        /**
         * Expands or collapses a directory and updates the flat list dynamically.
         */
        private void handleDirectoryClick(FileNode node, int pos) {
            node.setExpanded(!node.isExpanded());
            if (node.isExpanded()) {
                if (!node.isChildrenLoaded()) {
                    adapter.notifyItemChanged(pos);
                    final File dirFile = node.getFile();
                    final File rootFile = adapter.rootPath != null ? new File(adapter.rootPath) : dirFile;
                    final int childDepth = node.getDepth() + 1;
                    final long versionAtStart = adapter.treeVersion.get();
                    ExecutorProvider.getInstance().runOnIo(() -> {
                        List<FileNode> directChildren = FileUtils.buildDirectoryChildren(rootFile, dirFile, childDepth);
                        ExecutorProvider.getInstance().runOnMain(() -> {
                            // Discard stale expansion results if the tree was refreshed or folder collapsed.
                            if (adapter.treeVersion.get() != versionAtStart || !node.isExpanded()) {
                                return;
                            }
                            node.setChildren(directChildren);
                            node.setChildrenLoaded(true);
                            int currentPos = adapter.flatNodes.indexOf(node);
                            if (currentPos == RecyclerView.NO_POSITION) {
                                return;
                            }
                            if (!directChildren.isEmpty()) {
                                List<FileNode> toAdd = new ArrayList<>();
                                adapter.flatten(directChildren, toAdd);
                                adapter.flatNodes.addAll(currentPos + 1, toAdd);
                            }
                            adapter.submitSnapshot(new ArrayList<>(adapter.flatNodes));
                            adapter.notifyItemChanged(currentPos);
                        });
                    });
                    return;
                }
                List<FileNode> toAdd = new ArrayList<>();
                adapter.flatten(node.getChildren(), toAdd);
                adapter.flatNodes.addAll(pos + 1, toAdd);
            } else {
                // Remove all visible descendants of the collapsed folder
                int removeCount = 0;
                int nextPos = pos + 1;
                while (nextPos < adapter.flatNodes.size() && adapter.flatNodes.get(nextPos).getDepth() > node.getDepth()) {
                    removeCount++;
                    nextPos++;
                }
                if (removeCount > 0) {
                    adapter.flatNodes.subList(pos + 1, pos + 1 + removeCount).clear();
                }
            }
            adapter.submitSnapshot(new ArrayList<>(adapter.flatNodes));
            adapter.notifyItemChanged(pos); // Update chevron and icon
        }

        /**
         * Handles file selection; opens internal editor or delegates to system.
         */
        private void handleFileClick(File clickedFile) {
            if (adapter.isSupportedByEditor(clickedFile)) {
                if (adapter.listener != null) adapter.listener.onFileClick(clickedFile);
            } else {
                // Hand over unsupported formats (e.g., PDF) to external system apps
                UiUtils.openFileExternally(binding.getRoot().getContext(), clickedFile);
            }
        }

        public void updateCutOpacity(FileNode node) {
            float alpha = adapter.isNodeCut(node) ? CUT_OPACITY : NORMAL_OPACITY;
            binding.getRoot().setAlpha(alpha);
        }

        /**
         * Binds the file node data to the view components.
         */
        public void bind(FileNode node) {
            this.boundNode = node;
            // Apply indentation based on tree depth
            ViewGroup.LayoutParams params = binding.indentSpacer.getLayoutParams();
            params.width = node.getDepth() * adapter.indentWidthPx;
            binding.indentSpacer.setLayoutParams(params);

            // Special case for root node naming
            if (node.getFile().getAbsolutePath().equals(adapter.rootPath) && adapter.projectName != null) {
                binding.tvName.setText(adapter.projectName);
            } else {
                binding.tvName.setText(node.getName());
            }

            binding.ivIcon.setImageTintList(null);

            // Apply opacity if node is cut
            updateCutOpacity(node);

            if (node.isDirectory()) {
                bindDirectory(node);
            } else {
                bindFile(node);
            }
        }

        /**
         * Specialized binding for directory nodes.
         */
        private void bindDirectory(FileNode node) {
            binding.ivChevron.setVisibility(View.VISIBLE);
            binding.ivChevron.setRotation(node.isExpanded() ? 90f : 0f);

            binding.ivIcon.setVisibility(View.VISIBLE);
            binding.ivIcon.setImageResource(node.isExpanded() ? R.drawable.ic_folder_open : com.cocode.vcode.ide.editor.ui.R.drawable.ic_folder);

            int folderColor = ContextCompat.getColor(itemView.getContext(), com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary);
            binding.ivIcon.setColorFilter(folderColor, PorterDuff.Mode.SRC_IN);

            binding.tvLangBadge.setVisibility(View.GONE);
            updateGitStatus(node);
            binding.tvName.setTypeface(FontManager.getInstance().getUiSemiBold(itemView.getContext()));

            binding.btnAddFile.setVisibility(View.VISIBLE);
            binding.btnAddFile.setImageResource(R.drawable.ic_file_plus);
            binding.btnAddFile.clearColorFilter();
            binding.btnAddFile.setAlpha(1f);
            binding.btnAddFile.setTranslationX(0f);

            binding.btnAddFolder.setVisibility(View.VISIBLE);
            binding.btnAddFolder.setImageResource(R.drawable.ic_folder_plus);
            binding.btnAddFolder.clearColorFilter();
            binding.btnAddFolder.setAlpha(1f);
            binding.btnAddFolder.setTranslationX(0f);
        }

        /**
         * Specialized binding for file nodes.
         */
        private void bindFile(FileNode node) {
            binding.ivChevron.setVisibility(View.INVISIBLE);
            binding.tvLangBadge.setVisibility(View.GONE);
            binding.ivIcon.setVisibility(View.VISIBLE);
            binding.tvName.setTypeface(FontManager.getInstance().getUiMedium(itemView.getContext()));

            binding.btnAddFile.setVisibility(View.GONE);
            binding.btnAddFolder.setVisibility(View.GONE);

            FileIconHelper.setFileIconAndColor(binding.ivIcon, node.getFile().getName());

            updateGitStatus(node);
        }

        /**
         * Resolves the Git status for the node and displays a colored status dot if applicable.
         */
        private void updateGitStatus(FileNode node) {
            String relativePath = resolveRelativePath(node);
            boolean isIgnored = adapter.ignoredPaths != null && adapter.ignoredPaths.contains(relativePath);
            boolean isCut = adapter.isNodeCut(node);
            if (!isCut) {
                itemView.setAlpha(isIgnored ? IGNORED_OPACITY : NORMAL_OPACITY);
            } else {
                itemView.setAlpha(CUT_OPACITY);
            }
            if (adapter.gitStatusMap != null && adapter.rootPath != null) {
                FileStatus.Type status = adapter.gitStatusMap.get(relativePath);
                if (status != null) {
                    binding.gitStatusBadge.setVisibility(View.VISIBLE);
                    binding.gitStatusBadge.setStatus(status);
                } else {
                    binding.gitStatusBadge.setVisibility(View.GONE);
                }
            } else {
                binding.gitStatusBadge.setVisibility(View.GONE);
            }
        }

        private String resolveRelativePath(FileNode node) {
            if (node == null) return "";
            String cached = node.getRelativePath();
            if (!cached.isEmpty()) {
                return cached;
            }
            if (adapter.rootPath == null) return "";
            String computed = FileUtils.getRelativePath(new File(adapter.rootPath), node.getFile());
            node.setRelativePath(computed);
            return computed != null ? computed : "";
        }
    }
}