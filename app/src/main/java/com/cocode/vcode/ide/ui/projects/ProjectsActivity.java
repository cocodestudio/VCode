package com.cocode.vcode.ide.ui.projects;

import android.Manifest;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.OneShotPreDrawListener;

import com.cocode.vcode.ide.di.IdeAppGraph;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.transition.AutoTransition;
import androidx.transition.TransitionManager;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.data.model.Project;
import com.cocode.vcode.ide.data.repository.ProjectMetadataCache;
import com.cocode.vcode.ide.databinding.ActivityProjectsBinding;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.ui.editor.AndroidKeyInputMapper;
import com.cocode.vcode.ide.data.git.GitHubAuthSessionManager;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.git.model.CommitInfo;
import com.cocode.vcode.ide.ui.base.BaseActivity;
import com.cocode.vcode.ide.ui.editor.EditorActivity;
import com.cocode.vcode.ide.ui.settings.SettingsActivity;
import com.cocode.vcode.ide.ui.dialogs.UnifiedConfirmDialog;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets;
import com.cocode.vcode.ide.ui.sheets.editor.KeyboardShortcutsBottomSheet;
import com.cocode.vcode.ide.ui.sheets.files.NewProjectBottomSheet;
import com.cocode.vcode.ide.ui.sheets.git.CloneRepoBottomSheet;
import com.cocode.vcode.ide.ui.sheets.git.GitHubLoginBottomSheet;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.focora.FocoraShape;
import com.cocode.vcode.ide.ui.tour.TourCoordinator;
import com.cocode.vcode.ide.ui.tour.TourKeys;
import com.cocode.vcode.ide.ui.tour.TourStepSpec;
import com.cocode.vcode.ide.ui.util.MarginItemDecorator;
import com.cocode.vcode.ide.ui.util.UiUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ProjectsActivity is the entry point of the VCode IDE.
 * It provides a workspace overview, allows users to manage projects (create, rename, delete),
 * and facilitates cloning repositories from GitHub.
 */
public class ProjectsActivity extends BaseActivity {

    private static final int REQUEST_CODE_STORAGE_PERMISSION = 1001;
    private ActivityProjectsBinding binding;
    private ProjectsViewModel viewModel;
    private final android.content.BroadcastReceiver cloneCompleteReceiver = new android.content.BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent intent) {
            if ("com.cocode.vcode.ide.ACTION_CLONE_COMPLETE".equals(intent.getAction()) && viewModel != null) {
                binding.getRoot().post(() -> {
                    viewModel.loadProjects();
                });
            }
        }
    };
    private ProjectsAdapter adapter;
    @Nullable
    private ProjectsHeaderAdapter headerAdapter;
    /**
     * Cached list of all projects for local filtering/searching.
     */
    private List<Project> allProjects = new ArrayList<>();
    private boolean hasPausedSinceCreate = false;
    private boolean hasReportedFullyDrawn = false;
    @Nullable
    private String lastOpenedProjectId = null;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicLong commitsCalcSeq = new AtomicLong(0L);
    @Nullable
    private Runnable pendingCommitsRunnable = null;
    private TourCoordinator tourCoordinator;
    private boolean projectsTourTriggered = false;
    @Nullable
    private Runnable pendingTourRunnable = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivityProjectsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // Standard edge-to-edge system bar padding
        UiUtils.applySystemBarInsets(binding.getRoot());
        tourCoordinator = new TourCoordinator(this);

        // Initialize ViewModel
        ProjectsViewModelFactory factory = new ProjectsViewModelFactory(this);
        viewModel = new ViewModelProvider(this, factory).get(ProjectsViewModel.class);

        ProjectsViewModel.onCloneCompleteListener = () -> {
            binding.getRoot().post(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    viewModel.loadProjects();
                }
            });
        };

        getSupportFragmentManager().setFragmentResultListener(
                NewProjectBottomSheet.REQUEST_KEY,
                this,
                (requestKey, result) -> {
                    String name = result.getString(NewProjectBottomSheet.RESULT_PROJECT_NAME);
                    String mainFile = result.getString(NewProjectBottomSheet.RESULT_MAIN_FILE);
                    String templateId = result.getString(NewProjectBottomSheet.RESULT_TEMPLATE_ID);
                    boolean initGit = result.getBoolean(NewProjectBottomSheet.RESULT_INIT_GIT, true);
                    if (name != null && !name.isEmpty()) {
                        viewModel.createProject(name, mainFile, templateId, initGit);
                    }
                }
        );

        // Configure the project list adapter with interaction callbacks
        adapter = new ProjectsAdapter(new ProjectsAdapter.ProjectClickListener() {
            @Override
            public void onProjectClick(Project project) {
                // Navigate to the editor for the selected project
                File projectDir = new File(FileUtils.getProjectsDir(ProjectsActivity.this), project.getId());
                openProject(projectDir.getAbsolutePath(), project.getId(), project.getName());
            }

            @Override
            public void onProjectRenameClick(Project project) {
                // Trigger the rename workflow via a bottom sheet
                UnifiedInputPresets.showRename(
                        getSupportFragmentManager(),
                        ProjectsActivity.this,
                        UnifiedInputPresets.RenameType.PROJECT,
                        project.getName(),
                        newName -> {
                            viewModel.renameProject(project, newName);
                            project.setName(newName);
                            // Force an immediate UI update for the specific card
                            adapter.forceItemUpdate(project.getId());
                        }
                );
            }

            @Override
            public void onProjectDeleteClick(Project project) {
                // Confirm and execute project deletion
                UnifiedConfirmDialog.showDelete(
                        getSupportFragmentManager(),
                        ProjectsActivity.this,
                        UnifiedConfirmDialog.DeleteType.PROJECT,
                        project.getName(),
                        null,
                        () -> viewModel.deleteProject(project)
                );
            }
        });

        // Setup RecyclerView with layout manager and custom item decorations
        binding.rvProjects.setLayoutManager(new LinearLayoutManager(this));
        if (binding.cardWorkspaceOverview == null) {
            headerAdapter = new ProjectsHeaderAdapter(this::filterProjects);
            binding.rvProjects.setAdapter(new ConcatAdapter(headerAdapter, adapter));
            final int dp8 = UiUtils.dpToPx(this, 8);
            final int dp24 = UiUtils.dpToPx(this, 24);
            final int dp12 = UiUtils.dpToPx(this, 12);
            binding.rvProjects.addItemDecoration(new RecyclerView.ItemDecoration() {
                @Override
                public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                                           @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
                    int pos = parent.getChildAdapterPosition(view);
                    if (pos == RecyclerView.NO_POSITION || pos == 0) {
                        return;
                    }
                    int count = state.getItemCount();
                    int top = (pos == 1) ? dp8 : 0;
                    int bottom = (pos == count - 1) ? dp24 : dp12;
                    outRect.set(0, top, 0, bottom);
                }
            });
        } else {
            binding.rvProjects.setAdapter(adapter);
            binding.rvProjects.addItemDecoration(new MarginItemDecorator(
                    UiUtils.dpToPx(this, 24), UiUtils.dpToPx(this, 24), UiUtils.dpToPx(this, 12)));
        }

        // Auto-close open swipe menus when the user starts scrolling the list
        binding.rvProjects.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    adapter.closeSwipedItem();
                }
            }
        });

        binding.rvProjects.setItemAnimator(new androidx.recyclerview.widget.DefaultItemAnimator());

        // Apply UI styling and wire up listeners/observers
        designUI();
        setupListeners();
        setupObservers();

        refreshUIState(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hasPausedSinceCreate) {
            hasPausedSinceCreate = false;
            if (lastOpenedProjectId != null) {
                viewModel.invalidateProjectCache(lastOpenedProjectId);
                lastOpenedProjectId = null;
            }
            refreshUIState(true);
        }

        IntentFilter filter = new IntentFilter("com.cocode.vcode.ide.ACTION_CLONE_COMPLETE");
        ContextCompat.registerReceiver(this, cloneCompleteReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);

        GitHubAuthSessionManager.addAuthCompletionListener(githubAuthCompletionListener);
        GitHubAuthSessionManager.resumePendingAuthIfNeeded(this);
    }

    private final GitHubAuthSessionManager.AuthCompletionListener githubAuthCompletionListener = (username, token) -> {
        if (!isFinishing() && !isDestroyed()) {
            Toast.makeText(ProjectsActivity.this, getString(R.string.vcode_signed_in_as, username), Toast.LENGTH_SHORT).show();
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (pendingTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingTourRunnable);
            pendingTourRunnable = null;
        }
        if (tourCoordinator != null) {
            tourCoordinator.dismissActiveTour();
        }
        if (pendingCommitsRunnable != null) {
            mainHandler.removeCallbacks(pendingCommitsRunnable);
            pendingCommitsRunnable = null;
        }
        if (ProjectsViewModel.onCloneCompleteListener != null) {
            ProjectsViewModel.onCloneCompleteListener = null;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        hasPausedSinceCreate = true;
        GitHubAuthSessionManager.removeAuthCompletionListener(githubAuthCompletionListener);
        try {
            unregisterReceiver(cloneCompleteReceiver);
        } catch (IllegalArgumentException e) {
            // Ignored if receiver was not registered
        }
    }

    /**
     * Toggles between the project list and the permission-grant empty state
     * based on current system permissions.
     */
    private void refreshUIState(boolean forceRefresh) {
        if (!hasStoragePermission()) {
            binding.layoutEmptyState.setVisibility(View.VISIBLE);
            binding.rvProjects.setVisibility(View.GONE);
            setOverviewCardVisible(false, false);
            binding.fabAddProject.setVisibility(View.GONE);
            binding.progressLoading.setVisibility(View.GONE);

            binding.tvNoProjectsYet.setText(R.string.vcode_storage_access_required);
            binding.tvTapPlusToCreate.setText(R.string.vcode_storage_access_desc);
            binding.btnCreateProjectEmpty.setText(R.string.vcode_grant_permission);

            binding.btnCreateProjectEmpty.setOnClickListener(v -> requestStoragePermission());
            scheduleReportFullyDrawn();
        } else {
            // Permission granted; show standard loading state only if no projects are displayed yet
            if (allProjects.isEmpty()) {
                binding.progressLoading.setVisibility(View.VISIBLE);
            }
            binding.tvNoProjectsYet.setText(R.string.vcode_no_projects_yet);
            binding.tvTapPlusToCreate.setText(R.string.vcode_create_project_hint);
            binding.btnCreateProjectEmpty.setText(R.string.vcode_action_create_project);

            binding.btnCreateProjectEmpty.setOnClickListener(v -> showNewProjectSheet());

            if (forceRefresh) {
                viewModel.refreshProjects(true);
            } else {
                viewModel.loadProjectsIfNeeded();
            }
        }
    }

    /**
     * Checks if the app has permission to manage external storage.
     * Uses the appropriate API check based on the Android version.
     */
    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        } else {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
    }

    /**
     * Requests the necessary storage permissions from the user.
     */
    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                // Navigate to the system settings page for "All Files Access"
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                Uri uri = Uri.fromParts("package", getPackageName(), null);
                intent.setData(uri);
                startActivity(intent);
            } catch (Exception e) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                startActivity(intent);
            }
        } else {
            // Standard runtime permission request for older Android versions
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_CODE_STORAGE_PERMISSION);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CODE_STORAGE_PERMISSION) {
            refreshUIState(true);
        }
    }

    /**
     * Initializes click and text-change listeners for UI interactivity.
     */
    private void setupListeners() {
        /*
        binding.tvWorkspaceOverview.setOnClickListener(v -> {
            throw new RuntimeException("Error");
        });
         */
        binding.fabAddProject.setOnClickListener(v -> showNewProjectSheet());

        binding.iconSettings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));

        // Real-time project filtering based on the search query (tablet layout; phone uses ProjectsHeaderAdapter)
        if (binding.etSearch != null) {
            binding.etSearch.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    filterProjects(s.toString());
                }

                @Override
                public void afterTextChanged(Editable s) {
                }
            });
        }

        // Clear search queries via in-bar icon (tablet layout)
        if (binding.btnClearSearchInput != null) {
            binding.btnClearSearchInput.setOnClickListener(v -> {
                if (binding.etSearch != null) {
                    binding.etSearch.setText("");
                }
            });
        }


        // Clone Repository workflow
        binding.iconCloneRepo.setOnClickListener(v -> CloneRepoBottomSheet.show(getSupportFragmentManager(), () -> {
            viewModel.loadProjects();
        }));

        // GitHub Authentication workflow
        binding.iconGithub.setOnClickListener(v -> GitHubLoginBottomSheet.show(getSupportFragmentManager()));
    }

    /**
     * Connects UI observers to the ViewModel's reactive data streams.
     */
    private void setupObservers() {
        viewModel.getProjectsLiveData().observe(this, result -> {
            if (!hasStoragePermission()) return;

            binding.progressLoading.setVisibility(View.GONE);
            if (result.isSuccess() && result.getData() != null) {
                allProjects = result.getData();

                // Refresh the adapter with the new dataset, maintaining current search filters
                String currentQuery = getSearchQuery();
                filterProjects(currentQuery);

                // Update workspace overview statistics
                updateTotalProjectsCount(allProjects.size());
                scheduleCommitsTodayCalculation(allProjects);
            } else {
                Toast.makeText(this, R.string.vcode_failed_to_load_projects, Toast.LENGTH_SHORT).show();
                updateEmptyStateVisibility(true);
            }
            scheduleReportFullyDrawn();
            scheduleProjectsTour();
        });
    }

    private void scheduleProjectsTour() {
        if (projectsTourTriggered || !hasStoragePermission() || isFinishing() || isDestroyed()) {
            return;
        }
        if (pendingTourRunnable != null) {
            binding.getRoot().removeCallbacks(pendingTourRunnable);
        }
        pendingTourRunnable = () -> {
            pendingTourRunnable = null;
            if (projectsTourTriggered || !hasStoragePermission() || isFinishing() || isDestroyed()) {
                return;
            }
            if (binding == null || binding.progressLoading.getVisibility() == View.VISIBLE) {
                return;
            }

            List<TourStepSpec> steps = new ArrayList<>(3);
            if (binding.fabAddProject != null && binding.fabAddProject.getVisibility() == View.VISIBLE) {
                steps.add(TourStepSpec.forView(
                        binding.fabAddProject,
                        getString(R.string.vcode_tour_projects_create_title),
                        getString(R.string.vcode_tour_projects_create_desc),
                        FocoraShape.CIRCLE
                ));
            } else if (binding.btnCreateProjectEmpty != null
                    && binding.btnCreateProjectEmpty.getVisibility() == View.VISIBLE) {
                steps.add(TourStepSpec.forView(
                        binding.btnCreateProjectEmpty,
                        getString(R.string.vcode_tour_projects_create_title),
                        getString(R.string.vcode_tour_projects_create_desc),
                        FocoraShape.PILL
                ));
            }

            steps.add(TourStepSpec.forView(
                    binding.iconCloneRepo,
                    getString(R.string.vcode_tour_projects_clone_title),
                    getString(R.string.vcode_tour_projects_clone_desc),
                    FocoraShape.CIRCLE
            ));
            steps.add(TourStepSpec.forView(
                    binding.iconGithub,
                    getString(R.string.vcode_tour_projects_github_title),
                    getString(R.string.vcode_tour_projects_github_desc),
                    FocoraShape.CIRCLE
            ));

            if (tourCoordinator != null && tourCoordinator.tryStartTour(TourKeys.PROJECTS, steps)) {
                projectsTourTriggered = true;
            }
        };
        binding.getRoot().postDelayed(pendingTourRunnable, 250L);
    }

    private String getSearchQuery() {
        if (headerAdapter != null) {
            return headerAdapter.getSearchQuery();
        }
        return binding.etSearch != null ? binding.etSearch.getText().toString() : "";
    }

    private void updateTotalProjectsCount(int count) {
        if (headerAdapter != null) {
            headerAdapter.setTotalProjectsCount(count);
        } else if (binding.tvTotalProjectsCount != null) {
            binding.tvTotalProjectsCount.setText(String.valueOf(count));
        }
    }

    private void setOverviewCardVisible(boolean visible, boolean animate) {
        if (headerAdapter != null) {
            headerAdapter.setOverviewVisible(visible, animate);
        } else if (binding.cardWorkspaceOverview != null) {
            if (!visible) {
                binding.cardWorkspaceOverview.setVisibility(View.GONE);
            } else {
                binding.cardWorkspaceOverview.setVisibility(View.VISIBLE);
                if (animate) {
                    binding.cardWorkspaceOverview.setAlpha(0f);
                    binding.cardWorkspaceOverview.setTranslationY(80f);
                    binding.cardWorkspaceOverview.animate().alpha(1f).translationY(0f)
                            .setDuration(500).setStartDelay(100)
                            .setInterpolator(new OvershootInterpolator(1.2f)).start();
                }
            }
        }
    }

    private void setSearchEmptyVisible(boolean visible) {
        if (headerAdapter != null) {
            headerAdapter.setSearchEmptyVisible(visible);
        } else if (binding.layoutSearchEmptyState != null) {
            binding.layoutSearchEmptyState.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    private void scheduleReportFullyDrawn() {
        if (hasReportedFullyDrawn) {
            return;
        }
        OneShotPreDrawListener.add(binding.getRoot(), () -> {
            if (!hasReportedFullyDrawn && !isFinishing() && !isDestroyed()) {
                hasReportedFullyDrawn = true;
                try {
                    reportFullyDrawn();
                } catch (SecurityException ignored) {
                }
                binding.getRoot().post(() -> IdeAppGraph.getInstance().schedulePostFirstFrameWarmUp());
            }
        });
    }

    /**
     * Filters the project list based on a case-insensitive name match.
     * Keeps workspace overview and search input visible while toggling between
     * the project list and dedicated search empty state.
     *
     * @param query The search text.
     */
    private void filterProjects(String query) {
        boolean hasQuery = query != null && !query.trim().isEmpty();
        if (!hasQuery) {
            if (binding.btnClearSearchInput != null) {
                binding.btnClearSearchInput.setVisibility(View.GONE);
            }
            setSearchEmptyVisible(false);
            adapter.setProjects(allProjects);

            // If the workspace has zero projects overall, show the full empty state
            updateEmptyStateVisibility(allProjects.isEmpty());
            if (!allProjects.isEmpty()) {
                binding.rvProjects.setVisibility(View.VISIBLE);
            }
        } else {
            if (binding.btnClearSearchInput != null) {
                binding.btnClearSearchInput.setVisibility(View.VISIBLE);
            }
            List<Project> filtered = new ArrayList<>(allProjects.size());
            String trimmedQuery = query.trim();
            for (Project p : allProjects) {
                if (containsIgnoreCase(p.getName(), trimmedQuery)) {
                    filtered.add(p);
                }
            }
            adapter.setProjects(filtered);

            // The full-screen empty state is not used during search filtering
            binding.layoutEmptyState.setVisibility(View.GONE);

            if (filtered.isEmpty()) {
                if (headerAdapter != null) {
                    binding.rvProjects.setVisibility(View.VISIBLE);
                } else {
                    binding.rvProjects.setVisibility(View.GONE);
                }
                setSearchEmptyVisible(true);
            } else {
                setSearchEmptyVisible(false);
                binding.rvProjects.setVisibility(View.VISIBLE);
            }
        }
    }

    /**
     * Checks if the source string contains the search substring ignoring case, without allocating strings.
     */
    private static boolean containsIgnoreCase(String src, String what) {
        if (src == null || what == null) return false;
        final int length = what.length();
        if (length == 0) return true;
        final int max = src.length() - length;
        for (int i = 0; i <= max; i++) {
            if (src.regionMatches(true, i, what, 0, length)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Manages the visibility and animation of the full-screen empty state vs the project workspace.
     * This is strictly for when there are 0 projects in the workspace or permissions are required.
     *
     * @param isEmpty Whether the entire project list is empty.
     */
    private void updateEmptyStateVisibility(boolean isEmpty) {
        boolean isCurrentlyEmpty = binding.layoutEmptyState.getVisibility() == View.VISIBLE;
        if (isEmpty == isCurrentlyEmpty) {
            if (!isEmpty) {
                setOverviewCardVisible(true, false);
            }
            return;
        }

        TransitionManager.beginDelayedTransition(binding.getRoot(), new AutoTransition().setDuration(300));

        if (isEmpty) {
            binding.layoutEmptyState.setVisibility(View.VISIBLE);
            binding.rvProjects.setVisibility(View.GONE);
            binding.fabAddProject.setVisibility(View.GONE);
            setOverviewCardVisible(false, false);
            setSearchEmptyVisible(false);
        } else {
            binding.layoutEmptyState.setVisibility(View.GONE);
            setSearchEmptyVisible(false);
            binding.rvProjects.setVisibility(View.VISIBLE);

            setOverviewCardVisible(true, true);

            binding.fabAddProject.setVisibility(View.VISIBLE);
            binding.fabAddProject.setScaleX(0f);
            binding.fabAddProject.setScaleY(0f);
            binding.fabAddProject.animate().scaleX(1f).scaleY(1f).setDuration(400).setStartDelay(200).setInterpolator(new OvershootInterpolator(1.5f)).start();
        }
    }

    /**
     * Applies branding fonts and custom styling to UI elements.
     */
    private void designUI() {
        FontManager fm = FontManager.getInstance();
        binding.appBarTitle.setTypeface(fm.getUiSemiBold(this));
        binding.yourProjectsText.setTypeface(fm.getUiMedium(this));
        binding.tvNoProjectsYet.setTypeface(fm.getUiSemiBold(this));
        binding.tvTapPlusToCreate.setTypeface(fm.getUiFont(this));
        binding.btnCreateProjectEmpty.setTypeface(fm.getUiSemiBold(this));

        if (binding.tvEnvActive != null) binding.tvEnvActive.setTypeface(fm.getUiMedium(this));
        if (binding.tvWorkspaceOverview != null) binding.tvWorkspaceOverview.setTypeface(fm.getUiSemiBold(this));
        if (binding.tvTotalProjects != null) binding.tvTotalProjects.setTypeface(fm.getUiFont(this));
        if (binding.tvTotalCommitsToday != null) binding.tvTotalCommitsToday.setTypeface(fm.getUiFont(this));
        if (binding.tvTotalProjectsCount != null) binding.tvTotalProjectsCount.setTypeface(fm.getUiMedium(this));
        if (binding.tvTotalCommitsCount != null) binding.tvTotalCommitsCount.setTypeface(fm.getUiFont(this));
        if (binding.etSearch != null) binding.etSearch.setTypeface(fm.getUiMedium(this));
        if (binding.tvSearchEmptyTitle != null) binding.tvSearchEmptyTitle.setTypeface(fm.getUiSemiBold(this));
        if (binding.tvSearchEmptyDesc != null) binding.tvSearchEmptyDesc.setTypeface(fm.getUiFont(this));

        if (binding.searchBarLayout != null) {
            UiUtils.setViewRounded(binding.searchBarLayout, UiUtils.dpToPx(this, 10),
                    ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated));
        }
        if (binding.viewMiddleLine != null) {
            UiUtils.setViewRounded(binding.viewMiddleLine, UiUtils.dpToPx(this, 990),
                    ContextCompat.getColor(this, com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated));
        }
        if (binding.etSearch != null) {
            UiUtils.applyAccentToEditText(binding.etSearch);
        }
    }

    private void scheduleCommitsTodayCalculation(List<Project> projects) {
        if (pendingCommitsRunnable != null) {
            mainHandler.removeCallbacks(pendingCommitsRunnable);
        }
        final List<Project> snapshot = new ArrayList<>(projects);
        pendingCommitsRunnable = () -> calculateCommitsToday(snapshot);
        mainHandler.postDelayed(pendingCommitsRunnable, 120L);
    }

    /**
     * Asynchronously computes today's Git commit count across projects using {@link ProjectMetadataCache},
     * opening JGit only for repositories whose HEAD/ref/log stamp or date key changed.
     */
    private void calculateCommitsToday(List<Project> projects) {
        final long seq = commitsCalcSeq.incrementAndGet();
        if (headerAdapter != null) {
            headerAdapter.setTotalCommitsText(getString(R.string.vcode_empty));
        } else if (binding.tvTotalCommitsCount != null) {
            binding.tvTotalCommitsCount.setText(R.string.vcode_empty);
        }

        final ProjectMetadataCache cache = viewModel.getMetadataCache();
        final File projectsRoot = FileUtils.getProjectsDir(this);

        ExecutorProvider.getInstance().runOnIo(() -> {
            if (commitsCalcSeq.get() != seq) {
                return;
            }
            cache.ensureLoaded();
            int count = 0;
            String todayKey = ProjectMetadataCache.todayDateKey();

            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.clear(Calendar.MINUTE);
            cal.clear(Calendar.SECOND);
            cal.clear(Calendar.MILLISECOND);
            long startOfDay = cal.getTimeInMillis() / 1000L;

            for (Project p : projects) {
                if (commitsCalcSeq.get() != seq) {
                    return;
                }
                File projectDir = new File(projectsRoot, p.getId());
                String headStamp = ProjectMetadataCache.computeGitHeadStamp(projectDir);
                if (headStamp.isEmpty()) {
                    continue;
                }
                String path = projectDir.getAbsolutePath();
                ProjectMetadataCache.Entry cached = cache.get(path);
                if (cached != null
                        && headStamp.equals(cached.gitHeadStamp)
                        && todayKey.equals(cached.commitsTodayDateKey)
                        && cached.commitsTodayCount >= 0) {
                    count += cached.commitsTodayCount;
                    continue;
                }

                int repoCount = 0;
                GitRepository git = null;
                try {
                    git = new GitRepository();
                    git.setRepoDir(projectDir);
                    if (git.isGitRepo()) {
                        git.open();
                        List<CommitInfo> logs = git.getCommitLog(50, 0);
                        for (CommitInfo commit : logs) {
                            if (commit.getTimestamp() >= startOfDay) {
                                repoCount++;
                            } else {
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (git != null) {
                        git.close();
                    }
                }
                count += repoCount;
                cache.put(new ProjectMetadataCache.Entry(
                        path,
                        cached != null ? cached.dirLastModified : projectDir.lastModified(),
                        cached != null ? cached.metaLastModified : 0L,
                        cached != null ? cached.fileCount : p.getFileCount(),
                        cached != null ? cached.topExtensions : p.getTopExtensions(),
                        headStamp,
                        todayKey,
                        repoCount
                ));
            }
            cache.persistIfDirtyAsync();

            if (commitsCalcSeq.get() != seq) {
                return;
            }
            final int finalCount = count;
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (commitsCalcSeq.get() != seq || isFinishing() || isDestroyed()) {
                    return;
                }
                String text = String.valueOf(finalCount);
                if (headerAdapter != null) {
                    headerAdapter.setTotalCommitsText(text);
                } else if (binding.tvTotalCommitsCount != null) {
                    binding.tvTotalCommitsCount.setText(text);
                }
            });
        });
    }

    /**
     * Launches the bottom sheet to create a new project.
     */
    private void showNewProjectSheet() {
        NewProjectBottomSheet.show(getSupportFragmentManager());
    }

    /**
     * Transitions to the EditorActivity for the selected project.
     */
    private void openProject(String absolutePath, String projectId, String projectName) {
        UiUtils.hideKeyboard(this);
        lastOpenedProjectId = projectId;
        viewModel.saveLastProjectId(projectId);
        Intent intent = new Intent(this, EditorActivity.class);
        intent.putExtra(EditorActivity.EXTRA_PROJECT_PATH, absolutePath);
        intent.putExtra(EditorActivity.EXTRA_PROJECT_ID, projectId);
        intent.putExtra(EditorActivity.EXTRA_PROJECT_NAME, projectName);
        startActivity(intent);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (tourCoordinator != null && tourCoordinator.isShowing()) {
            if (super.dispatchKeyEvent(event)) {
                return true;
            }
            if (tourCoordinator.handleKeyEvent(event)) {
                return true;
            }
            return event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE && event.getAction() == KeyEvent.ACTION_DOWN;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
                if (headerAdapter != null && headerAdapter.clearSearchIfFocusedOrNonEmpty()) {
                    UiUtils.hideKeyboard(this);
                    return true;
                }
                if (binding.etSearch != null && (binding.etSearch.hasFocus() || binding.etSearch.length() > 0)) {
                    binding.etSearch.setText("");
                    binding.etSearch.clearFocus();
                    UiUtils.hideKeyboard(this);
                    return true;
                }
            }

            KeyCommand cmd = KeybindingManager.getInstance().findCommand(
                    AndroidKeyInputMapper.fromKeyEvent(event));
            if (cmd != null) {
                switch (cmd) {
                    case OPEN_SETTINGS:
                        startActivity(new Intent(this, SettingsActivity.class));
                        return true;
                    case FIND:
                        if (headerAdapter != null) {
                            headerAdapter.focusSearch();
                        } else if (binding.etSearch != null) {
                            binding.etSearch.requestFocus();
                            UiUtils.showKeyboard(binding.etSearch);
                        }
                        return true;
                    case SHOW_SHORTCUTS:
                        KeyboardShortcutsBottomSheet.show(getSupportFragmentManager());
                        return true;
                    default:
                        break;
                }
            }

            boolean isCtrl = event.isCtrlPressed() || event.isMetaPressed();
            if (isCtrl && event.getKeyCode() == KeyEvent.KEYCODE_N) {
                showNewProjectSheet();
                return true;
            }
            if (isCtrl && event.isShiftPressed() && event.getKeyCode() == KeyEvent.KEYCODE_O) {
                CloneRepoBottomSheet.show(getSupportFragmentManager(), () -> viewModel.loadProjects());
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_F5 || (isCtrl && event.getKeyCode() == KeyEvent.KEYCODE_R)) {
                viewModel.loadProjects();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
}