package com.cocode.vcode.ide.ui.git;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.event.WorkspaceEventManager;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.git.core.GitCredentialStore;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper;
import com.cocode.vcode.ide.git.model.BranchItem;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.git.model.RemoteItem;
import com.cocode.vcode.ide.git.model.RepoStateInfo;
import com.cocode.vcode.ide.git.model.StashItem;
import com.cocode.vcode.ide.git.model.TagItem;
import com.cocode.vcode.ide.utils.DateUtils;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import org.eclipse.jgit.revwalk.RevCommit;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * GitViewModel manages the business logic and state for Git operations.
 * It interfaces with the {@link GitRepository} to perform JGit-based actions
 * (staging, committing, branching, etc.) on a background thread and publishes
 * updates to the UI via LiveData.
 */
public class GitViewModel extends AndroidViewModel {

    private final GitRepository repository;
    private final GitCredentialStore credentialStore;

    public static final int COMMIT_HISTORY_PAGE_SIZE = 50;

    // Reactive data streams for Git status and history
    private final MutableLiveData<List<GitFileItem>> stagedFiles = new MutableLiveData<>();
    private final MutableLiveData<List<GitFileItem>> unstagedFiles = new MutableLiveData<>();
    private final MutableLiveData<List<CommitItem>> commitHistory = new MutableLiveData<>();
    private final MutableLiveData<Boolean> hasMoreCommits = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> isLoadingMoreCommits = new MutableLiveData<>(false);
    private final MutableLiveData<List<BranchItem>> localBranches = new MutableLiveData<>();
    private final MutableLiveData<List<BranchItem>> remoteBranches = new MutableLiveData<>();
    private final MutableLiveData<String> currentBranch = new MutableLiveData<>();
    private final MutableLiveData<AheadBehindInfo> aheadBehind = new MutableLiveData<>(null);
    private final MutableLiveData<List<StashItem>> stashes = new MutableLiveData<>();
    private final MutableLiveData<List<TagItem>> tags = new MutableLiveData<>(Collections.emptyList());
    private final MutableLiveData<List<RemoteItem>> remotes = new MutableLiveData<>(Collections.emptyList());
    private final MutableLiveData<RepoStateInfo> repoState = new MutableLiveData<>(RepoStateInfo.SAFE);

    // UI state indicators
    private final MutableLiveData<String> logOutput = new MutableLiveData<>("");
    private final MutableLiveData<GitRepository.GitConflictException> conflictEvent = new MutableLiveData<>();
    private final MutableLiveData<String> branchNotMergedEvent = new MutableLiveData<>();
    private final MutableLiveData<String> errorMessage = new MutableLiveData<>();
    private final MutableLiveData<Boolean> isLoading = new MutableLiveData<>();
    private final AtomicInteger activeOperations = new AtomicInteger(0);
    private final MutableLiveData<Boolean> isNotRepository = new MutableLiveData<>(false);

    private static final String PREF_KEY_DRAFT_COMMIT_PREFIX = "git_draft_commit_msg_";
    private File currentProjectDir;
    private String draftCommitMessage = "";


    public GitViewModel(@NonNull Application application) {
        super(application);
        this.repository = new GitRepository();
        this.credentialStore = new GitCredentialStore();
    }

    private SharedPreferences getDefaultPreferences() {
        Application app = getApplication();
        return app.getSharedPreferences(app.getPackageName() + "_preferences", Context.MODE_PRIVATE);
    }

    /**
     * Resolves the default branch name from shared preferences.
     */
    private String resolveDefaultBranchFromPreferences() {
        SharedPreferences prefs = getDefaultPreferences();
        return prefs.getString("gitDefaultBranch", prefs.getString("git_default_branch", "main"));
    }

    /**
     * Initializes the Git repository for the specified directory.
     *
     * @param projectDir            The root directory of the project.
     * @param explicitDefaultBranch Optional branch name to use as default.
     */
    private void beginLoading() {
        activeOperations.incrementAndGet();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            isLoading.setValue(true);
        } else {
            isLoading.postValue(true);
        }
    }

    private void endLoading() {
        if (activeOperations.decrementAndGet() <= 0) {
            activeOperations.set(0);
            isLoading.postValue(false);
        }
    }

    boolean hasActiveOperations() {
        return activeOperations.get() > 0;
    }

    public void initRepo(File projectDir, String explicitDefaultBranch) {
        this.currentProjectDir = projectDir;
        loadDraftCommitMessage();
        beginLoading();
        String fallbackBranch = (explicitDefaultBranch != null && !explicitDefaultBranch.isEmpty())
                ? explicitDefaultBranch : resolveDefaultBranchFromPreferences();
        repository.setConfiguredDefaultBranch(fallbackBranch);

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File gitFolder = new File(projectDir, ".git");
                if (!gitFolder.exists()) {
                    isNotRepository.postValue(true);
                    return;
                }
                repository.openRepository(projectDir);
                isNotRepository.postValue(false);
                syncAuthorConfig();
                refreshAll();
            } catch (Exception e) {
                postError("Initialization failed: " + e.getMessage());
            } finally {
                endLoading();
            }
        });
    }

    /**
     * Forcefully initializes a new Git repository in the specified directory.
     */
    public void executeExplicitRepoInitialization(File projectDir) {
        beginLoading();
        repository.setConfiguredDefaultBranch(resolveDefaultBranchFromPreferences());

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                repository.openRepository(projectDir);
                isNotRepository.postValue(false);
                syncAuthorConfig();
                refreshAll();
            } catch (Exception e) {
                postError("Failed to instantiate standard repository context layout: " + e.getMessage());
            } finally {
                endLoading();
            }
        });
    }

    public LiveData<Boolean> getIsNotRepository() {
        return isNotRepository;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        if (repository != null) {
            repository.close();
        }
    }

    /**
     * Refreshes all Git data (staged/unstaged files, history, branches) from the repository.
     */
    public void refreshAll() {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                List<GitFileItem> staged = repository.getStagedFiles();
                List<GitFileItem> unstaged = repository.getUnstagedFiles();
                GitRepository.CommitPage firstPage = repository.getCommitHistoryPage(COMMIT_HISTORY_PAGE_SIZE, 0);
                List<BranchItem> locals = repository.getBranches(false);
                List<BranchItem> remotes = repository.getBranches(true);

                // Handle the case of an empty repository with an unborn branch
                if (locals != null && locals.isEmpty()) {
                    String unbornBranchName = repository.getCurrentBranchName();
                    locals.add(new BranchItem(unbornBranchName, true, false, "No commits yet"));
                }

                stagedFiles.postValue(staged);
                unstagedFiles.postValue(unstaged);
                commitHistory.postValue(new ArrayList<>(firstPage.getCommits()));
                hasMoreCommits.postValue(firstPage.hasMore());
                isLoadingMoreCommits.postValue(false);
                localBranches.postValue(locals);
                remoteBranches.postValue(remotes);

                Collection<RevCommit> stashCommits = repository.stashList();
                List<StashItem> stashItems = new ArrayList<>();
                int idx = 0;
                if (stashCommits != null) {
                    for (RevCommit commit : stashCommits) {
                        stashItems.add(new StashItem(
                                idx++,
                                "stash@{" + (idx - 1) + "}",
                                commit.getShortMessage(),
                                DateUtils.formatDate(commit.getAuthorIdent().getWhen())
                        ));
                    }
                }
                stashes.postValue(stashItems);

                List<TagItem> tagItems = Collections.emptyList();
                try {
                    tagItems = repository.listTags();
                } catch (Exception ignored) {
                }
                tags.postValue(tagItems);

                List<RemoteItem> remoteItems = Collections.emptyList();
                try {
                    remoteItems = repository.listRemotes();
                } catch (Exception ignored) {
                }
                this.remotes.postValue(remoteItems);

                repoState.postValue(repository.getRepositoryStateSummary());

                String activeBranchName = null;
                if (locals != null) {
                    for (BranchItem branch : locals) {
                        if (branch.isActive()) {
                            activeBranchName = branch.getName();
                            break;
                        }
                    }
                }
                if (activeBranchName == null || activeBranchName.isEmpty()) {
                    activeBranchName = repository.getCurrentBranchName();
                }
                currentBranch.postValue(activeBranchName);

                // Compute ahead/behind counts when a matching origin tracking ref exists.
                AheadBehindInfo syncInfo = null;
                if (activeBranchName != null && !activeBranchName.isEmpty() && remotes != null) {
                    String trackingRef = "origin/" + activeBranchName;
                    boolean hasTracking = false;
                    for (BranchItem remote : remotes) {
                        if (trackingRef.equals(remote.getName())) {
                            hasTracking = true;
                            break;
                        }
                    }
                    if (hasTracking) {
                        try {
                            GitRepository.BranchComparison cmp = repository.getBranchComparison(activeBranchName, trackingRef);
                            if (cmp != null) {
                                syncInfo = new AheadBehindInfo(cmp.getAheadCount(), cmp.getBehindCount());
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
                aheadBehind.postValue(syncInfo);
            } catch (Exception e) {
                postError("State synchronization refresh failed: " + e.getMessage());
            }
        });
    }

    public static final class AheadBehindInfo {
        public final int ahead;
        public final int behind;

        public AheadBehindInfo(int ahead, int behind) {
            this.ahead = ahead;
            this.behind = behind;
        }
    }

    public static class AuthorInfo {
        private final String name;
        private final String email;

        public AuthorInfo(String name, String email) {
            this.name = name;
            this.email = email;
        }

        public String getName() {
            return name;
        }

        public String getEmail() {
            return email;
        }
    }

    /**
     * Resolves the author details, prioritizing GitHub credentials over local author configuration.
     * Returns null if neither is configured.
     */
    public AuthorInfo resolveAuthor() {
        android.content.Context ctx = getApplication();
        if (credentialStore.hasCredentials(ctx)) {
            String name = credentialStore.getUsername(ctx);
            if (name == null || name.trim().isEmpty()) {
                name = "GitHub User";
            }
            String email = name.toLowerCase().replaceAll("\\s+", "") + "@users.noreply.github.com";
            return new AuthorInfo(name, email);
        } else if (credentialStore.hasLocalAuthor(ctx)) {
            return new AuthorInfo(credentialStore.getLocalAuthorName(ctx), credentialStore.getLocalAuthorEmail(ctx));
        }
        return null;
    }

    /**
     * Determines if the user needs to configure their Git name and email.
     */
    public boolean shouldPromptForAuthor() {
        return resolveAuthor() == null;
    }

    /**
     * Persists the Git author information locally and syncs to repository configuration.
     */
    public void saveLocalAuthor(String name, String email) {
        credentialStore.saveLocalAuthor(getApplication(), name, email);
        SettingsRepository settingsRepo = new SettingsRepository(getApplication());
        AppSettings current = settingsRepo.loadSettings();
        current.gitAuthorName = name != null ? name.trim() : "";
        current.gitAuthorEmail = email != null ? email.trim() : "";
        settingsRepo.saveSettings(current);
        syncAuthorConfig();
    }

    /**
     * Synchronizes active author credentials to .git/config so merges and commits don't default to 'root'.
     */
    public void syncAuthorConfig() {
        AuthorInfo author = resolveAuthor();
        if (author != null) {
            ExecutorProvider.getInstance().runOnIo(() -> {
                try {
                    repository.ensureUserConfig(author.getName(), author.getEmail());
                } catch (Exception ignored) {
                }
            });
        }
    }

    /**
     * Commits the currently staged changes with the provided message.
     */
    public void commit(String message) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            String resolvedName = author != null ? author.getName() : "GitHub User";
            String resolvedEmail = author != null ? author.getEmail() : "user@noreply.github.com";

            repository.commit(message, resolvedName, resolvedEmail);
            clearDraftCommitMessage();
        });
    }

    public void stageAll() {
        runAction(repository::stageAll);
    }

    public void stageFiles(@NonNull List<String> paths) {
        if (paths.isEmpty()) return;
        runAction(() -> repository.stageFiles(paths));
    }

    public void unstageAll() {
        runAction(repository::unstageAll);
    }

    public void unstageFile(String path) {
        runAction(() -> repository.unstageFile(path));
    }

    public void amendCommit(String message) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            String resolvedName = author != null ? author.getName() : null;
            String resolvedEmail = author != null ? author.getEmail() : null;
            repository.amendCommit(message, resolvedName, resolvedEmail);
            clearDraftCommitMessage();
        });
    }

    public void loadMoreCommits() {
        if (Boolean.TRUE.equals(isLoadingMoreCommits.getValue())) return;
        if (!Boolean.TRUE.equals(hasMoreCommits.getValue())) return;

        List<CommitItem> current = commitHistory.getValue();
        int skip = current != null ? current.size() : 0;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            isLoadingMoreCommits.setValue(true);
        } else {
            isLoadingMoreCommits.postValue(true);
        }

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                GitRepository.CommitPage page = repository.getCommitHistoryPage(COMMIT_HISTORY_PAGE_SIZE, skip);
                List<CommitItem> existing = commitHistory.getValue();
                List<CommitItem> merged = existing != null ? new ArrayList<>(existing) : new ArrayList<>();
                merged.addAll(page.getCommits());
                commitHistory.postValue(merged);
                hasMoreCommits.postValue(page.hasMore());
            } catch (Exception e) {
                postError("Failed to load more commits: " + e.getMessage());
            } finally {
                isLoadingMoreCommits.postValue(false);
            }
        });
    }

    public GitRepository getRepository() {
        return repository;
    }

    public LiveData<List<com.cocode.vcode.ide.git.model.StashItem>> getStashes() {
        return stashes;
    }

    public void stashCreate() {
        runAction(() -> repository.stashCreate(), SyncMode.OVERWRITE_DIRTY);
    }

    public void stashCreate(String message) {
        runAction(() -> repository.stashCreate(message, false), SyncMode.OVERWRITE_DIRTY);
    }

    public void stashCreate(String message, boolean includeUntracked) {
        runAction(() -> repository.stashCreate(message, includeUntracked), SyncMode.OVERWRITE_DIRTY);
    }

    public void stashApply(int id) {
        runAction(() -> repository.stashApply(id), SyncMode.OVERWRITE_DIRTY);
    }

    public void stashPop(int id) {
        runAction(() -> repository.stashPop(id), SyncMode.OVERWRITE_DIRTY);
    }

    public void stashDrop(int id) {
        runAction(() -> repository.stashDrop(id));
    }

    public void clearStashes() {
        runAction(repository::clearStashes);
    }

    public void createBranchFromStash(int stashIndex, @NonNull String branchName) {
        runAction(() -> repository.createBranchFromStash(stashIndex, branchName), SyncMode.OVERWRITE_DIRTY);
    }

    public void createTag(@NonNull String name, @Nullable String targetSha, boolean annotated, @Nullable String message) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            repository.createTag(
                    name,
                    targetSha,
                    annotated,
                    message,
                    author != null ? author.getName() : null,
                    author != null ? author.getEmail() : null
            );
        });
    }

    public void deleteTag(@NonNull String name) {
        runAction(() -> repository.deleteTag(name));
    }

    public void checkoutTag(@NonNull String name) {
        runAction(() -> repository.checkoutTag(name), SyncMode.OVERWRITE_DIRTY);
    }

    public void pushTags(@NonNull String remoteName, @Nullable String pat, @Nullable String username, @Nullable Consumer<String> onDone) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                isLoading.postValue(true);
                String summary = repository.pushTags(remoteName, pat, username);
                refreshAll();
                if (onDone != null) {
                    ExecutorProvider.getInstance().runOnMain(() -> onDone.accept(summary));
                }
            } catch (Exception e) {
                postError("Push tags failed: " + e.getMessage());
            } finally {
                isLoading.postValue(false);
            }
        });
    }

    public void deleteRemoteTag(@NonNull String remoteName, @NonNull String tagName, @Nullable String pat, @Nullable String username, @Nullable Consumer<String> onDone) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                isLoading.postValue(true);
                String summary = repository.deleteRemoteTag(remoteName, tagName, pat, username);
                refreshAll();
                if (onDone != null) {
                    ExecutorProvider.getInstance().runOnMain(() -> onDone.accept(summary));
                }
            } catch (Exception e) {
                postError("Delete remote tag failed: " + e.getMessage());
            } finally {
                isLoading.postValue(false);
            }
        });
    }

    public void addRemote(@NonNull String name, @NonNull String url) {
        runAction(() -> repository.addRemote(name, url));
    }

    public void setRemoteUrl(@NonNull String name, @NonNull String url) {
        runAction(() -> repository.setRemoteUrl(name, url));
    }

    public void renameRemote(@NonNull String oldName, @NonNull String newName) {
        runAction(() -> repository.renameRemote(oldName, newName));
    }

    public void removeRemote(@NonNull String name) {
        runAction(() -> repository.removeRemote(name));
    }

    public void fetchAll(@Nullable String pat, @Nullable String username, @Nullable Consumer<String> onDone) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                isLoading.postValue(true);
                String summary = repository.fetchAll(pat, username);
                refreshAll();
                if (onDone != null) {
                    ExecutorProvider.getInstance().runOnMain(() -> onDone.accept(summary));
                }
            } catch (Exception e) {
                postError("Fetch all failed: " + e.getMessage());
            } finally {
                isLoading.postValue(false);
            }
        });
    }

    @NonNull
    public String pullFromRemoteSync(@NonNull String remoteName,
                                     @Nullable String pat,
                                     @Nullable String username,
                                     @Nullable String branch,
                                     boolean rebase,
                                     boolean autostash) throws Exception {
        GitWorkspaceSyncHelper.PreMutationSnapshot pre = GitWorkspaceSyncHelper.capturePreState(repository);
        try {
            AuthorInfo author = resolveAuthor();
            String summary = repository.pullFromRemote(
                    remoteName,
                    pat,
                    username,
                    branch,
                    author != null ? author.getName() : null,
                    author != null ? author.getEmail() : null,
                    rebase,
                    autostash
            );
            GitWorkspaceSyncHelper.syncAfterGitMutation(repository, resolveProjectDir(), pre, null, true);
            return summary;
        } catch (GitRepository.GitConflictException e) {
            GitWorkspaceSyncHelper.syncAfterGitMutation(repository, resolveProjectDir(), pre, e.getConflictingFiles(), false);
            throw e;
        }
    }

    @NonNull
    public String syncWithRemoteSync(@NonNull String remoteName,
                                     @Nullable String pat,
                                     @Nullable String username,
                                     @Nullable String branch,
                                     boolean rebase,
                                     boolean autostash) throws Exception {
        GitWorkspaceSyncHelper.PreMutationSnapshot pre = GitWorkspaceSyncHelper.capturePreState(repository);
        try {
            AuthorInfo author = resolveAuthor();
            String summary = repository.syncWithRemote(
                    remoteName,
                    pat,
                    username,
                    branch,
                    author != null ? author.getName() : null,
                    author != null ? author.getEmail() : null,
                    rebase,
                    autostash
            );
            GitWorkspaceSyncHelper.syncAfterGitMutation(repository, resolveProjectDir(), pre, null, true);
            return summary;
        } catch (GitRepository.GitConflictException e) {
            GitWorkspaceSyncHelper.syncAfterGitMutation(repository, resolveProjectDir(), pre, e.getConflictingFiles(), false);
            throw e;
        }
    }

    public void pushToRemote(@NonNull String remoteName,
                             @Nullable String pat,
                             @Nullable String username,
                             @Nullable String branch,
                             boolean forceWithLease,
                             @Nullable Consumer<String> onSuccess,
                             @Nullable Consumer<Exception> onError) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            isLoading.setValue(true);
        } else {
            isLoading.postValue(true);
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                String summary = repository.pushToRemote(remoteName, pat, username, branch, forceWithLease);
                refreshAll();
                if (onSuccess != null) {
                    ExecutorProvider.getInstance().runOnMain(() -> onSuccess.accept(summary));
                }
            } catch (Exception e) {
                if (onError != null) {
                    ExecutorProvider.getInstance().runOnMain(() -> onError.accept(e));
                } else {
                    postError(e.getMessage());
                }
            } finally {
                isLoading.postValue(false);
            }
        });
    }

    public void pull(String remoteUrl, String pat, String branch) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            String name = author != null ? author.getName() : null;
            String email = author != null ? author.getEmail() : null;
            repository.pull(remoteUrl, pat, branch, name, email);
        }, SyncMode.OVERWRITE_DIRTY);
    }

    /**
     * Executes a synchronous pull (intended for worker-thread callers such as the Remote tab)
     * and synchronizes open documents, live editors, and the workspace delta index afterward.
     */
    @NonNull
    public String pullSync(String remoteUrl, String pat, String branch) throws Exception {
        GitWorkspaceSyncHelper.PreMutationSnapshot pre = GitWorkspaceSyncHelper.capturePreState(repository);
        try {
            AuthorInfo author = resolveAuthor();
            String name = author != null ? author.getName() : null;
            String email = author != null ? author.getEmail() : null;
            String summary = repository.pull(remoteUrl, pat, branch, name, email);
            GitWorkspaceSyncHelper.syncAfterGitMutation(
                    repository, resolveProjectDir(), pre, null, true);
            return summary;
        } catch (GitRepository.GitConflictException e) {
            GitWorkspaceSyncHelper.syncAfterGitMutation(
                    repository, resolveProjectDir(), pre, e.getConflictingFiles(), false);
            throw e;
        }
    }

    public void fetch(String remoteUrl, String pat) {
        runAction(() -> repository.fetch(remoteUrl, pat));
    }

    /**
     * Pushes the target branch to the remote repository off the main thread so callers
     * do not need to invoke {@link GitRepository#push} directly.
     */
    public void push(String remoteUrl,
                     String pat,
                     String branch,
                     @Nullable Runnable onSuccess,
                     @Nullable Consumer<Exception> onError) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            isLoading.setValue(true);
        } else {
            isLoading.postValue(true);
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                repository.push(remoteUrl, pat, branch);
                refreshAll();
                if (onSuccess != null) {
                    ExecutorProvider.getInstance().runOnMain(onSuccess);
                }
            } catch (Exception e) {
                if (onError != null) {
                    ExecutorProvider.getInstance().runOnMain(() -> onError.accept(e));
                } else {
                    postError(e.getMessage());
                }
            } finally {
                isLoading.postValue(false);
            }
        });
    }

    public void updateAheadBehind(int ahead, int behind) {
        aheadBehind.postValue(new AheadBehindInfo(ahead, behind));
    }

    public void revertCommit(String commitSha) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            String resolvedName = author != null ? author.getName() : "GitHub User";
            String resolvedEmail = author != null ? author.getEmail() : "user@noreply.github.com";

            repository.revertCommit(commitSha, resolvedName, resolvedEmail);
            ExecutorProvider.getInstance().runOnMain(() ->
                    android.widget.Toast.makeText(getApplication(), R.string.vcode_revert_successful, android.widget.Toast.LENGTH_SHORT).show());
        }, SyncMode.OVERWRITE_DIRTY);
    }

    public void revertCommit(String commitSha, String authorName, String authorEmail) {
        runAction(() -> {
            repository.revertCommit(commitSha, authorName, authorEmail);
            ExecutorProvider.getInstance().runOnMain(() ->
                    android.widget.Toast.makeText(getApplication(), R.string.vcode_revert_successful, android.widget.Toast.LENGTH_SHORT).show());
        }, SyncMode.OVERWRITE_DIRTY);
    }

    public void clearConflictEvent() {
        conflictEvent.setValue(null);
    }

    public void createBranch(String name, String from) {
        runAction(() -> repository.createBranch(name, from));
    }

    public void checkoutBranch(String name) {
        runAction(() -> repository.checkoutBranch(name), SyncMode.OVERWRITE_DIRTY);
    }

    public void checkoutRemoteAsBranch(String remoteName) {
        runAction(() -> repository.checkoutRemoteBranchAsLocal(remoteName), SyncMode.OVERWRITE_DIRTY);
    }

    public void mergeBranch(String branchName) {
        mergeBranch(branchName, GitRepository.MergeMode.DEFAULT);
    }

    public void mergeBranch(String branchName, @NonNull GitRepository.MergeMode mode) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            String name = author != null ? author.getName() : null;
            String email = author != null ? author.getEmail() : null;
            repository.mergeBranch(branchName, mode, name, email);
        }, SyncMode.OVERWRITE_DIRTY);
    }

    public void cherryPick(@NonNull String commitSha) {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            String name = author != null ? author.getName() : null;
            String email = author != null ? author.getEmail() : null;
            repository.cherryPick(commitSha, name, email);
        }, SyncMode.OVERWRITE_DIRTY);
    }

    public void rebase(@NonNull String upstreamRef) {
        runAction(() -> repository.rebase(upstreamRef), SyncMode.OVERWRITE_DIRTY);
    }

    public void rebaseContinue() {
        runAction(() -> {
            AuthorInfo author = resolveAuthor();
            repository.rebaseContinue(
                    author != null ? author.getName() : null,
                    author != null ? author.getEmail() : null
            );
        }, SyncMode.OVERWRITE_DIRTY);
    }

    public void rebaseSkip() {
        runAction(repository::rebaseSkip, SyncMode.OVERWRITE_DIRTY);
    }

    public void rebaseAbort() {
        runAction(repository::rebaseAbort, SyncMode.OVERWRITE_DIRTY);
    }

    public void checkoutCommitDetached(@NonNull String commitSha) {
        runAction(() -> repository.checkoutCommitDetached(commitSha), SyncMode.OVERWRITE_DIRTY);
    }

    public void abortConflictState() {
        runAction(repository::abortConflictState, SyncMode.OVERWRITE_DIRTY);
    }

    public void removeStaleIndexLock() {
        runAction(repository::removeStaleIndexLock);
    }

    public void renameBranch(String oldName, String newName) {
        runAction(() -> repository.renameBranch(oldName, newName));
    }

    public void deleteBranch(String name) {
        deleteBranch(name, false);
    }

    public void deleteBranch(String name, boolean force) {
        runAction(() -> repository.deleteBranch(name, force));
    }

    public void clearBranchNotMergedEvent() {
        branchNotMergedEvent.setValue(null);
    }

    public void softReset(String commitRef) {
        runAction(() -> repository.softReset(commitRef), SyncMode.PRESERVE_DIRTY);
    }

    public void mixedReset(String commitRef) {
        runAction(() -> repository.mixedReset(commitRef), SyncMode.PRESERVE_DIRTY);
    }

    public void hardReset(String commitRef) {
        runAction(() -> repository.hardReset(commitRef), SyncMode.OVERWRITE_DIRTY);
    }

    public void stageFile(String path) {
        runAction(() -> repository.stageFile(path));
    }

    public void discardFile(String path) {
        runAction(() -> repository.discardFile(path), SyncMode.OVERWRITE_DIRTY,
                path != null ? Collections.singletonList(path) : null);
    }

    public void discardAll() {
        runAction(() -> repository.discardAll(), SyncMode.OVERWRITE_DIRTY);
    }

    @Nullable
    private File resolveProjectDir() {
        if (currentProjectDir != null) return currentProjectDir;
        return repository != null ? repository.getRepoDir() : null;
    }

    /**
     * Internal helper to execute Git actions asynchronously and manage the loading state.
     * Automatically triggers a full refresh upon successful execution.
     */
    private void runAction(GitAction action) {
        runAction(action, SyncMode.NONE, null);
    }

    private void runAction(GitAction action, SyncMode syncMode) {
        runAction(action, syncMode, null);
    }

    private void runAction(GitAction action, SyncMode syncMode, @Nullable Collection<String> explicitRelPaths) {
        beginLoading();
        ExecutorProvider.getInstance().runOnIo(() -> {
            GitWorkspaceSyncHelper.PreMutationSnapshot pre = syncMode != SyncMode.NONE
                    ? GitWorkspaceSyncHelper.capturePreState(repository)
                    : null;
            try {
                action.execute();
                if (syncMode != SyncMode.NONE) {
                    GitWorkspaceSyncHelper.syncAfterGitMutation(
                            repository,
                            resolveProjectDir(),
                            pre,
                            explicitRelPaths,
                            syncMode == SyncMode.OVERWRITE_DIRTY
                    );
                } else if (resolveProjectDir() != null) {
                    WorkspaceEventManager.getInstance().notifyWorkspaceFilesChanged(resolveProjectDir());
                }
                refreshAll();
            } catch (GitRepository.GitBranchNotMergedException e) {
                branchNotMergedEvent.postValue(e.getBranchName());
            } catch (GitRepository.GitConflictException e) {
                if (syncMode != SyncMode.NONE) {
                    GitWorkspaceSyncHelper.syncAfterGitMutation(
                            repository,
                            resolveProjectDir(),
                            pre,
                            e.getConflictingFiles(),
                            false
                    );
                }
                conflictEvent.postValue(e);
            } catch (Exception e) {
                postError(e.getMessage());
            } finally {
                endLoading();
            }
        });
    }

    private enum SyncMode {
        NONE,
        PRESERVE_DIRTY,
        OVERWRITE_DIRTY
    }

    public void clearErrorMessage() {
        errorMessage.setValue(null);
    }

    /**
     * Updates the remote 'origin' URL for the repository.
     */
    public void updateRemoteUrl(String url) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                repository.setRemoteUrl(url);
            } catch (Exception e) {
                postError("Failed to update remote URL configuration: " + e.getMessage());
            }
        });
    }

    /**
     * Posts an error message to the LiveData stream for UI consumption.
     */
    private void postError(String message) {
        errorMessage.postValue(message);
    }

    // --- Getters for reactive data ---
    public LiveData<List<GitFileItem>> getStagedFiles() {
        return stagedFiles;
    }

    public LiveData<List<GitFileItem>> getUnstagedFiles() {
        return unstagedFiles;
    }

    public LiveData<List<CommitItem>> getCommitHistory() {
        return commitHistory;
    }

    public LiveData<Boolean> getHasMoreCommits() {
        return hasMoreCommits;
    }

    public LiveData<Boolean> getIsLoadingMoreCommits() {
        return isLoadingMoreCommits;
    }

    public LiveData<String> getBranchNotMergedEvent() {
        return branchNotMergedEvent;
    }

    public LiveData<List<BranchItem>> getLocalBranches() {
        return localBranches;
    }

    public LiveData<List<BranchItem>> getRemoteBranches() {
        return remoteBranches;
    }

    public LiveData<String> getCurrentBranch() {
        return currentBranch;
    }

    public LiveData<AheadBehindInfo> getAheadBehind() {
        return aheadBehind;
    }

    public LiveData<List<TagItem>> getTags() {
        return tags;
    }

    public LiveData<List<RemoteItem>> getRemotes() {
        return remotes;
    }

    public LiveData<RepoStateInfo> getRepoState() {
        return repoState;
    }

    public LiveData<String> getLogOutput() {
        return logOutput;
    }

    public LiveData<GitRepository.GitConflictException> getConflictEvent() {
        return conflictEvent;
    }

    public LiveData<String> getErrorMessage() {
        return errorMessage;
    }

    public LiveData<Boolean> getIsLoading() {
        return isLoading;
    }

    /**
     * Represents a single Git operation that may throw an exception.
     */
    @FunctionalInterface
    private interface GitAction {
        void execute() throws Exception;
    }

    private String getDraftPrefKey() {
        if (currentProjectDir == null) return PREF_KEY_DRAFT_COMMIT_PREFIX + "default";
        return PREF_KEY_DRAFT_COMMIT_PREFIX + currentProjectDir.getAbsolutePath().hashCode();
    }

    private void loadDraftCommitMessage() {
        SharedPreferences prefs = getDefaultPreferences();
        draftCommitMessage = prefs.getString(getDraftPrefKey(), "");
    }

    public String getDraftCommitMessage() {
        return draftCommitMessage != null ? draftCommitMessage : "";
    }

    public void setDraftCommitMessage(String message) {
        this.draftCommitMessage = message != null ? message : "";
        SharedPreferences prefs = getDefaultPreferences();
        prefs.edit().putString(getDraftPrefKey(), this.draftCommitMessage).apply();
    }

    public void clearDraftCommitMessage() {
        this.draftCommitMessage = "";
        SharedPreferences prefs = getDefaultPreferences();
        prefs.edit().remove(getDraftPrefKey()).apply();
    }
}