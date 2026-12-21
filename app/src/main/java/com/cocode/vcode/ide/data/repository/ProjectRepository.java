package com.cocode.vcode.ide.data.repository;

import android.content.Context;
import android.os.Build;

import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.core.template.FileTemplateManager;
import com.cocode.vcode.ide.data.model.Project;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Repository for managing projects (creation, discovery, metadata, renaming, duplication, deletion).
 */
public class ProjectRepository {

    public static final String VCODE_DIR = ".vcode";
    public static final String META_DIR = "meta";
    public static final String STATE_DIR = "state";
    public static final String VIRTUAL_DIR = "virtual";
    public static final String PROJECT_FILE = "project.json";
    public static final String LEGACY_META_FILE = "project_meta.json";
    private static final String KEY_ID = "id";
    private static final String KEY_NAME = "name";
    private static final String KEY_CREATED_AT = "createdAt";
    private static final String KEY_LAST_MODIFIED_AT = "lastModifiedAt";
    private static final String KEY_MAIN_FILE = "mainFile";
    private static final String KEY_FILE_COUNT = "fileCount";
    private final Context appContext;
    private final ProjectMetadataCache metadataCache;

    public ProjectRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.metadataCache = ProjectMetadataCache.getInstance(this.appContext);
    }

    @NonNull
    public ProjectMetadataCache getMetadataCache() {
        return metadataCache;
    }

    public void invalidateProjectCache(@Nullable String projectId) {
        if (projectId == null || projectId.trim().isEmpty()) {
            return;
        }
        File projectDir = new File(FileUtils.getProjectsDir(appContext), projectId);
        metadataCache.invalidate(projectDir.getAbsolutePath());
        metadataCache.persistIfDirtyAsync();
    }

    public void invalidateProjectCache(@Nullable File projectDir) {
        if (projectDir == null) {
            return;
        }
        metadataCache.invalidate(projectDir.getAbsolutePath());
        metadataCache.persistIfDirtyAsync();
    }

    public static File findProjectRoot(File file) {
        if (file == null) return null;
        File current = file.isDirectory() ? file : file.getParentFile();
        while (current != null) {
            File vcodeMeta = new File(new File(new File(current, VCODE_DIR), META_DIR), PROJECT_FILE);
            if (vcodeMeta.exists() || new File(current, LEGACY_META_FILE).exists()) {
                return current;
            }
            // Heuristic root discovery: check for package.json or .git
            if (new File(current, "package.json").exists() || new File(current, ".git").exists()) {
                return current;
            }
            current = current.getParentFile();
        }
        return null;
    }

    public static File getProjectMetaFile(File projectRoot) {
        File legacyMeta = new File(projectRoot, LEGACY_META_FILE);
        if (legacyMeta.exists()) {
            return legacyMeta;
        }
        return new File(new File(new File(projectRoot, VCODE_DIR), META_DIR), PROJECT_FILE);
    }

    public static File getSessionStateFile(File projectRoot) {
        File legacySession = new File(projectRoot, "session.json");
        if (legacySession.exists()) {
            return legacySession;
        }
        return new File(new File(new File(projectRoot, VCODE_DIR), STATE_DIR), "session.json");
    }

    public static File getVirtualDir(File projectRoot) {
        return new File(new File(projectRoot, VCODE_DIR), VIRTUAL_DIR);
    }

    /**
     * Reads the human-readable project name from .vcode/meta/project.json (or legacy project_meta.json)
     * for a project directory or any file/folder within it.
     *
     * @param file A file or folder inside the project, or the project root directory.
     * @return The project name stored in project.json, or root folder name as fallback, or empty string if file is null.
     */
    @NonNull
    public static String getProjectName(@Nullable File file) {
        if (file == null) {
            return "";
        }
        if (file.isDirectory() && (FileTemplateManager.TEMPLATES_DIR_NAME.equalsIgnoreCase(file.getName())
                || "templates".equalsIgnoreCase(file.getName()))) {
            return "templates";
        }
        File projectRoot = findProjectRoot(file);
        if (projectRoot == null) {
            projectRoot = FileUtils.resolveProjectRoot(file);
        }
        if (projectRoot == null) {
            projectRoot = file.isDirectory() ? file : file.getParentFile();
        }
        if (projectRoot != null) {
            if (FileTemplateManager.TEMPLATES_DIR_NAME.equalsIgnoreCase(projectRoot.getName())
                    || "templates".equalsIgnoreCase(projectRoot.getName())) {
                return "templates";
            }
            File metaFile = getProjectMetaFile(projectRoot);
            if (metaFile.exists() && metaFile.isFile()) {
                try {
                    String jsonString = FileUtils.readFile(metaFile);
                    JSONObject json = new JSONObject(jsonString);
                    String name = json.optString(KEY_NAME, "");
                    if (name.trim().isEmpty()) {
                        name = json.optString("projectName", "");
                    }
                    if (!name.trim().isEmpty()) {
                        return name.trim();
                    }
                } catch (Exception ignored) {
                }
            }
            return projectRoot.getName();
        }
        return file.getName();
    }

    /**
     * Loads all projects from the application projects directory, sorted by last modified date descending.
     */
    public LiveData<Result<List<Project>>> getAllProjects() {
        MutableLiveData<Result<List<Project>>> liveData = new MutableLiveData<>();
        loadProjectsProgressive(liveData::setValue, null);
        return liveData;
    }

    /**
     * Two-phase progressive project discovery:
     * Phase A emits the sorted project list immediately using cached metadata where fresh.
     * Phase B runs a single-pass directory scan only for uncached or stale projects and emits an update.
     */
    public void loadProjectsProgressive(@NonNull java.util.function.Consumer<Result<List<Project>>> onBatch,
                                        @Nullable Runnable onComplete) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File projectsDir = FileUtils.getProjectsDir(appContext);
                List<Project> projects = new ArrayList<>();
                List<StaleProjectEntry> staleEntries = new ArrayList<>();

                metadataCache.ensureLoaded();

                File[] entries = projectsDir.listFiles();
                if (entries != null) {
                    for (File dir : entries) {
                        if (!dir.isDirectory()) {
                            continue;
                        }
                        String dirName = dir.getName();
                        if (dirName.startsWith(".")
                                || dirName.equalsIgnoreCase(FileTemplateManager.TEMPLATES_DIR_NAME)
                                || dirName.equalsIgnoreCase("templates")) {
                            File vcodeDir = new File(dir, VCODE_DIR);
                            if (vcodeDir.exists()) {
                                FileUtils.deleteRecursive(vcodeDir);
                            }
                            continue;
                        }
                        File vcodeDir = new File(dir, VCODE_DIR);
                        File metaDir = new File(vcodeDir, META_DIR);
                        File stateDir = new File(vcodeDir, STATE_DIR);
                        File meta = new File(metaDir, PROJECT_FILE);
                        File legacyMeta = new File(dir, LEGACY_META_FILE);

                        if (!meta.exists() && legacyMeta.exists()) {
                            try {
                                String jsonString = FileUtils.readFile(legacyMeta);
                                org.json.JSONObject json = new org.json.JSONObject(jsonString);
                                if (dir.getName().equals(json.optString(KEY_ID))) {
                                    metaDir.mkdirs();
                                    stateDir.mkdirs();
                                    FileUtils.writeFile(meta, jsonString);
                                    legacyMeta.delete();

                                    File legacySession = new File(dir, "session.json");
                                    if (legacySession.exists()) {
                                        File newSession = new File(stateDir, "session.json");
                                        FileUtils.writeFile(newSession, FileUtils.readFile(legacySession));
                                        legacySession.delete();
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        }

                        if (meta.exists()) {
                            try {
                                Project p = readProjectMeta(meta, dir);
                                long dirMod = dir.lastModified();
                                long metaMod = meta.lastModified();
                                ProjectMetadataCache.Entry cached = metadataCache.get(dir.getAbsolutePath());
                                if (cached != null
                                        && cached.dirLastModified == dirMod
                                        && cached.metaLastModified == metaMod) {
                                    p.setFileCount(cached.fileCount);
                                    p.setTopExtensions(cached.topExtensions);
                                } else {
                                    if (cached != null && !cached.topExtensions.isEmpty()) {
                                        p.setTopExtensions(cached.topExtensions);
                                    }
                                    staleEntries.add(new StaleProjectEntry(p, dir, dirMod, metaMod, cached));
                                }
                                projects.add(p);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    projects.sort((a, b) -> Long.compare(b.getLastModifiedAt(), a.getLastModifiedAt()));
                }

                List<Project> phaseACopy = new ArrayList<>(projects);
                ExecutorProvider.getInstance().runOnMain(() -> onBatch.accept(Result.success(phaseACopy)));

                if (!staleEntries.isEmpty()) {
                    List<Project> phaseBList = new ArrayList<>(projects.size());
                    for (Project existing : projects) {
                        phaseBList.add(copyProjectSummary(existing));
                    }
                    Map<String, Project> byId = new HashMap<>();
                    for (Project copy : phaseBList) {
                        if (copy.getId() != null) {
                            byId.put(copy.getId(), copy);
                        }
                    }

                    boolean anyChanged = false;
                    for (StaleProjectEntry stale : staleEntries) {
                        ProjectMetadataCache.ScanStats stats = ProjectMetadataCache.scanProjectStats(stale.dir);
                        ProjectMetadataCache.Entry prev = stale.previousCache;
                        metadataCache.put(new ProjectMetadataCache.Entry(
                                stale.dir.getAbsolutePath(),
                                stale.dirMod,
                                stale.metaMod,
                                stats.fileCount,
                                stats.topExtensions,
                                prev != null ? prev.gitHeadStamp : "",
                                prev != null ? prev.commitsTodayDateKey : "",
                                prev != null ? prev.commitsTodayCount : -1
                        ));
                        Project target = stale.project.getId() != null ? byId.get(stale.project.getId()) : null;
                        if (target != null) {
                            if (target.getFileCount() != stats.fileCount
                                    || !target.getTopExtensions().equals(stats.topExtensions)) {
                                anyChanged = true;
                            }
                            target.setFileCount(stats.fileCount);
                            target.setTopExtensions(stats.topExtensions);
                        }
                    }
                    metadataCache.persistSync();

                    if (anyChanged) {
                        ExecutorProvider.getInstance().runOnMain(() -> onBatch.accept(Result.success(phaseBList)));
                    }
                }

                if (onComplete != null) {
                    ExecutorProvider.getInstance().runOnMain(onComplete);
                }
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    onBatch.accept(Result.error("Failed to load projects: " + e.getMessage()));
                    if (onComplete != null) {
                        onComplete.run();
                    }
                });
            }
        });
    }

    private static final class StaleProjectEntry {
        final Project project;
        final File dir;
        final long dirMod;
        final long metaMod;
        @Nullable final ProjectMetadataCache.Entry previousCache;

        StaleProjectEntry(Project project, File dir, long dirMod, long metaMod,
                          @Nullable ProjectMetadataCache.Entry previousCache) {
            this.project = project;
            this.dir = dir;
            this.dirMod = dirMod;
            this.metaMod = metaMod;
            this.previousCache = previousCache;
        }
    }

    private static Project copyProjectSummary(@NonNull Project src) {
        Project copy = new Project(
                src.getId(), src.getName(), src.getCreatedAt(),
                src.getLastModifiedAt(), src.getMainFile(), src.getFileCount());
        copy.setRootDir(src.getRootDir());
        copy.setTopExtensions(src.getTopExtensions());
        return copy;
    }

    /**
     * Reads base structural boilerplate template sheets packaged inside raw application asset sectors.
     */
    private String readTemplateFromAssets(String fileName) {
        StringBuilder sb = new StringBuilder();
        try (InputStream is = appContext.getAssets().open("templates/" + fileName);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            if (sb.length() > 0) {
                sb.deleteCharAt(sb.length() - 1); // Clean up trailing line break adjustments
            }
        } catch (Exception e) {
            return "";
        }
        return sb.toString();
    }

    private void applyProjectTemplate(File projectDir, String templateChoice, String resolvedMainFile) throws Exception {
        boolean applied = false;
        try {
            String configJson = readTemplateFromAssets("templates_config.json");
            if (configJson != null && !configJson.isEmpty()) {
                JSONObject root = new JSONObject(configJson);
                if (root.has("projectTemplates")) {
                    JSONObject templates = root.getJSONObject("projectTemplates");
                    if (templates.has(templateChoice)) {
                        JSONArray files = templates.getJSONArray(templateChoice);
                        for (int i = 0; i < files.length(); i++) {
                            JSONObject fileObj = files.getJSONObject(i);
                            String targetName = fileObj.getString("targetFile");
                            if ("{mainFile}".equals(targetName)) {
                                targetName = resolvedMainFile;
                            }
                            String tplName = fileObj.getString("template");
                            String content = readTemplateFromAssets(tplName);
                            FileUtils.writeFile(new File(projectDir, targetName), content);
                        }
                        applied = true;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (!applied) {
            if ("HTML+CSS+JS".equals(templateChoice)) {
                String htmlContent = readTemplateFromAssets("template_html_css_js.html");
                String cssContent = readTemplateFromAssets("template_blank.css");
                String jsContent = readTemplateFromAssets("template_blank.js");
                FileUtils.writeFile(new File(projectDir, resolvedMainFile), htmlContent);
                FileUtils.writeFile(new File(projectDir, "style.css"), cssContent);
                FileUtils.writeFile(new File(projectDir, "app.js"), jsContent);
            } else if ("HTML".equals(templateChoice)) {
                String htmlContent = readTemplateFromAssets("template_blank.html");
                FileUtils.writeFile(new File(projectDir, resolvedMainFile), htmlContent);
            } else {
                File target = new File(projectDir, resolvedMainFile);
                if (!target.exists()) {
                    FileUtils.writeFile(target, "");
                }
            }
        }
    }

    /**
     * Creates a new project with the given template, optionally initializing a Git repository.
     */
    public LiveData<Result<Project>> createProject(String name, String mainFile, String templateChoice, boolean initGit, String defaultBranch) {
        MutableLiveData<Result<Project>> liveData = new MutableLiveData<>();
        if (name == null || name.trim().isEmpty()) {
            liveData.setValue(Result.error("Project name cannot be empty"));
            return liveData;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                String id = UUID.randomUUID().toString();
                File projectsDir = FileUtils.getProjectsDir(appContext);

                File projectDir = new File(projectsDir, id);
                if (!projectDir.mkdirs())
                    throw new Exception("Could not create project directory");

                String resolvedMainFile = (mainFile != null && !mainFile.isEmpty()) ? mainFile : "index.html";
                long now = System.currentTimeMillis();

                Project project = new Project(id, name.trim(), now, now, resolvedMainFile, 0);
                project.setRootDir(projectDir);
                applyProjectTemplate(projectDir, templateChoice, resolvedMainFile);
                attachDefaultFacets(project, projectDir);

                if (initGit) {
                    GitRepository git = new GitRepository();
                    git.setConfiguredDefaultBranch(defaultBranch);
                    git.openRepository(projectDir);
                }

                ProjectMetadataCache.ScanStats stats = ProjectMetadataCache.scanProjectStats(projectDir);
                project.setFileCount(stats.fileCount);
                project.setTopExtensions(stats.topExtensions);
                writeProjectMeta(projectDir, project);
                metadataCache.invalidate(projectDir.getAbsolutePath());
                metadataCache.persistIfDirtyAsync();

                ExecutorProvider.getInstance().runOnMain(() -> liveData.setValue(Result.success(project)));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(
                        () -> liveData.setValue(Result.error("Failed to create project: " + e.getMessage())));
            }
        });
        return liveData;
    }

    /**
     * Renames a project and updates its metadata.
     */
    public LiveData<Result<Project>> renameProject(Project project, String newName) {
        MutableLiveData<Result<Project>> liveData = new MutableLiveData<>();
        if (project == null || newName == null || newName.trim().isEmpty()) {
            liveData.setValue(Result.error("Invalid project or name"));
            return liveData;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File projectDir = new File(FileUtils.getProjectsDir(appContext), project.getId());
                if (!projectDir.exists())
                    throw new Exception("Project directory not found");

                project.setName(newName.trim());
                project.setLastModifiedAt(System.currentTimeMillis());
                writeProjectMeta(projectDir, project);
                metadataCache.invalidate(projectDir.getAbsolutePath());
                metadataCache.persistIfDirtyAsync();

                ExecutorProvider.getInstance().runOnMain(() -> liveData.setValue(Result.success(project)));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(
                        () -> liveData.setValue(Result.error("Failed to rename project: " + e.getMessage())));
            }
        });
        return liveData;
    }

    /**
     * Deletes a project and its directory recursively.
     */
    public LiveData<Result<Boolean>> deleteProject(Project project) {
        MutableLiveData<Result<Boolean>> liveData = new MutableLiveData<>();
        if (project == null || project.getId() == null) {
            liveData.setValue(Result.error("Invalid project"));
            return liveData;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            File projectDir = new File(FileUtils.getProjectsDir(appContext), project.getId());
            boolean deleted = FileUtils.deleteRecursive(projectDir);
            if (deleted) {
                FileUtils.deleteRecursive(WorkspaceStoragePaths.indexCacheDir(projectDir));
                File historyDir = WorkspaceStoragePaths.terminalHistoryFile(projectDir).getParentFile();
                if (historyDir != null) {
                    FileUtils.deleteRecursive(historyDir);
                }
                metadataCache.invalidate(projectDir.getAbsolutePath());
                metadataCache.persistIfDirtyAsync();
                ExecutorProvider.getInstance().runOnMain(() -> liveData.setValue(Result.success(true)));
            } else {
                ExecutorProvider.getInstance().runOnMain(
                        () -> liveData.setValue(Result.error("Failed to delete project: " + project.getName())));
            }
        });
        return liveData;
    }

    /**
     * Duplicates an existing project into a new directory with a generated UUID.
     */
    public LiveData<Result<Project>> duplicateProject(Project source) {
        MutableLiveData<Result<Project>> liveData = new MutableLiveData<>();
        if (source == null || source.getId() == null) {
            liveData.setValue(Result.error("Invalid source project"));
            return liveData;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File projectsDir = FileUtils.getProjectsDir(appContext);
                File srcDir = new File(projectsDir, source.getId());
                if (!srcDir.exists())
                    throw new Exception("Source project directory not found");

                String newId = UUID.randomUUID().toString();
                File destDir = new File(projectsDir, newId);

                boolean copied = FileUtils.copyDirectory(srcDir, destDir);
                if (!copied)
                    throw new Exception("Directory copy failed");

                long now = System.currentTimeMillis();
                String copyName = "Copy of " + source.getName();
                Project copy = new Project(newId, copyName, now, now, source.getMainFile(), 0);
                copy.setRootDir(destDir);
                ProjectMetadataCache.ScanStats stats = ProjectMetadataCache.scanProjectStats(destDir);
                copy.setFileCount(stats.fileCount);
                copy.setTopExtensions(stats.topExtensions);
                attachDefaultFacets(copy, destDir);

                writeProjectMeta(destDir, copy);
                metadataCache.invalidate(destDir.getAbsolutePath());
                metadataCache.persistIfDirtyAsync();

                ExecutorProvider.getInstance().runOnMain(() -> liveData.setValue(Result.success(copy)));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(
                        () -> liveData.setValue(Result.error("Failed to duplicate project: " + e.getMessage())));
            }
        });
        return liveData;
    }

    /**
     * Updates the last modified timestamp and file count for a project by ID.
     */
    public void touchProjectById(String projectId) {
        if (projectId == null || projectId.trim().isEmpty()
                || projectId.equalsIgnoreCase(FileTemplateManager.TEMPLATES_DIR_NAME)
                || projectId.equalsIgnoreCase("templates")) {
            return;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File projectDir = new File(FileUtils.getProjectsDir(appContext), projectId);
                if (!projectDir.exists()) return;

                File meta = new File(new File(new File(projectDir, VCODE_DIR), META_DIR), PROJECT_FILE);
                if (!meta.exists()) return;

                Project project = readProjectMeta(meta, projectDir);
                project.setLastModifiedAt(System.currentTimeMillis());
                writeProjectMeta(projectDir, project);
                metadataCache.invalidate(projectDir.getAbsolutePath());
                metadataCache.persistIfDirtyAsync();
            } catch (Exception ignored) {
            }
        });
    }

    private void writeProjectMeta(File projectDir, Project project) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put(KEY_ID, project.getId() != null ? project.getId() : "");
        obj.put(KEY_NAME, project.getName() != null ? project.getName() : "Untitled");
        obj.put(KEY_CREATED_AT, project.getCreatedAt());
        obj.put(KEY_LAST_MODIFIED_AT, project.getLastModifiedAt());
        obj.put(KEY_MAIN_FILE, project.getMainFile() != null ? project.getMainFile() : "index.html");
        obj.put(KEY_FILE_COUNT, project.getFileCount());

        File metaFile = new File(new File(new File(projectDir, VCODE_DIR), META_DIR), PROJECT_FILE);
        metaFile.getParentFile().mkdirs();
        FileUtils.writeFile(metaFile, obj.toString(4));
    }

    private Project readProjectMeta(File metaFile, File projectDir) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(metaFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }

        JSONObject obj = new JSONObject(sb.toString());

        String id = obj.optString(KEY_ID, projectDir.getName());
        String name = obj.optString(KEY_NAME, "Untitled");
        long createdAt = obj.optLong(KEY_CREATED_AT, 0L);
        long lastModifiedAt = obj.optLong(KEY_LAST_MODIFIED_AT, createdAt);
        String mainFile = obj.optString(KEY_MAIN_FILE, "index.html");
        int fileCount = obj.optInt(KEY_FILE_COUNT, 0);

        Project project = new Project(id, name, createdAt, lastModifiedAt, mainFile, fileCount);
        project.setRootDir(projectDir);
        attachDefaultFacets(project, projectDir);
        return project;
    }

    /**
     * Inspects project directory and attaches known facets (e.g. NpmProjectFacet if package.json exists).
     */
    public static void attachDefaultFacets(@NonNull Project project, @NonNull File projectDir) {
        if (new File(projectDir, com.cocode.vcode.ide.data.npm.sync.PackageJsonSync.PACKAGE_JSON).exists()) {
            if (!project.hasFacet(com.cocode.vcode.ide.data.npm.NpmProjectFacet.class)) {
                project.addFacet(new com.cocode.vcode.ide.data.npm.NpmProjectFacet(projectDir));
            }
        }
    }

    /**
     * Obtains or synthesizes a Project instance for an arbitrary directory, with root heuristic and facets attached.
     */
    @NonNull
    public static Project getProjectForDirectory(@NonNull File dir) {
        File metaFile = getProjectMetaFile(dir);
        if (metaFile.exists() && metaFile.isFile()) {
            try {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(metaFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                }
                JSONObject obj = new JSONObject(sb.toString());
                String id = obj.optString(KEY_ID, dir.getName());
                String name = obj.optString(KEY_NAME, "Untitled");
                long createdAt = obj.optLong(KEY_CREATED_AT, 0L);
                long lastModifiedAt = obj.optLong(KEY_LAST_MODIFIED_AT, createdAt);
                String mainFile = obj.optString(KEY_MAIN_FILE, "index.html");
                int fileCount = obj.optInt(KEY_FILE_COUNT, 0);

                Project project = new Project(id, name, createdAt, lastModifiedAt, mainFile, fileCount);
                project.setRootDir(dir);
                attachDefaultFacets(project, dir);
                return project;
            } catch (Exception ignored) {
            }
        }

        String name = getProjectName(dir);
        long now = System.currentTimeMillis();
        String mainFile = "index.html";
        File pkgFile = new File(dir, com.cocode.vcode.ide.data.npm.sync.PackageJsonSync.PACKAGE_JSON);
        if (pkgFile.exists()) {
            try {
                JSONObject json = com.cocode.vcode.ide.data.npm.sync.PackageJsonSync.readPackageJson(dir);
                if (json != null && json.has("main")) {
                    mainFile = json.optString("main", "index.html");
                }
            } catch (Exception ignored) {
            }
        }
        Project project = new Project(dir.getName(), name, now, now, mainFile, FileUtils.countFilesInDir(dir));
        project.setRootDir(dir);
        attachDefaultFacets(project, dir);
        return project;
    }
}