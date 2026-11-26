package com.cocode.vcode.ide.data.npm;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.data.npm.extractor.NpmTarballExtractor;
import com.cocode.vcode.ide.data.npm.model.NpmPackageInfo;
import com.cocode.vcode.ide.data.npm.registry.NpmRegistryClient;
import com.cocode.vcode.ide.data.npm.safeguard.StorageSafeguardManager;
import com.cocode.vcode.ide.data.npm.sync.PackageJsonSync;
import com.cocode.vcode.ide.data.npm.sync.PackageLockJsonSync;
import com.cocode.vcode.ide.data.npm.sync.PackageLockJsonSync.LockedPackageRecord;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.utils.FileUtils;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * High-level orchestration service for the Zero-Node Package Manager.
 * Coordinates package search, tarball downloads, extraction, storage safeguards,
 * package.json synchronization, and targeted type indexing.
 */
public class PackageManagerService {

    public interface PackageOperationCallback {
        void onSuccess(@NonNull String message);
        void onError(@NonNull String error);
    }

    public interface PackageListCallback {
        void onResult(@NonNull List<NpmPackageInfo> packages);
        void onError(@NonNull String error);
    }

    public interface PackageProgressCallback {
        void onProgress(@NonNull String status, int percent);
    }

    public interface BatchOperationCallback {
        void onProgress(int current, int total, @NonNull String currentPackage, @NonNull String message, int percent);
        void onComplete(int successCount, int failCount, @NonNull List<String> errors);
    }

    /**
     * Queue entry representing a direct or transitive dependency to resolve and install.
     */
    public static final class PackageRequest {
        @NonNull
        public final String packageName;
        @Nullable
        public final String versionRange;
        public final boolean isDev;
        public final boolean isDirect;
        public final int depth;

        public PackageRequest(@NonNull String packageName,
                              @Nullable String versionRange,
                              boolean isDev,
                              boolean isDirect,
                              int depth) {
            this.packageName = packageName;
            this.versionRange = versionRange;
            this.isDev = isDev;
            this.isDirect = isDirect;
            this.depth = depth;
        }
    }

    private static volatile PackageManagerService instance;
    private static final ConcurrentHashMap<String, ReentrantLock> PROJECT_LOCKS = new ConcurrentHashMap<>();

    private final IdeScheduler scheduler;
    private final PackageManifestCache manifestCache;

    @NonNull
    private static ReentrantLock getProjectLock(@NonNull File projectRoot) {
        String key;
        try {
            key = projectRoot.getCanonicalPath();
        } catch (Exception e) {
            key = projectRoot.getAbsolutePath();
        }
        return PROJECT_LOCKS.computeIfAbsent(key, k -> new ReentrantLock());
    }

    public PackageManagerService(@NonNull IdeScheduler scheduler,
                                 @NonNull PackageManifestCache manifestCache) {
        this.scheduler = scheduler;
        this.manifestCache = manifestCache;
    }

    private PackageManagerService() {
        this(IdeScheduler.getInstance(), PackageManifestCache.getInstance());
    }

    public static synchronized PackageManagerService getInstance() {
        if (instance == null) {
            instance = new PackageManagerService();
        }
        return instance;
    }

    public static synchronized void installInstance(@NonNull PackageManagerService custom) {
        instance = custom;
    }

    public static synchronized void resetForTest() {
        instance = null;
    }

    /**
     * Searches npm registry and annotates results with local installation statuses.
     */
    public void searchPackages(@NonNull File projectRoot,
                               @NonNull String query,
                               @NonNull PackageListCallback callback) {
        scheduler.runOnIo(() -> {
            try {
                List<NpmPackageInfo> results = NpmRegistryClient.searchPackages(query, 25);
                Map<String, String> deps = PackageJsonSync.getDependencies(projectRoot);
                Map<String, String> devDeps = PackageJsonSync.getDevDependencies(projectRoot);

                for (NpmPackageInfo info : results) {
                    String name = info.getName();
                    if (deps.containsKey(name)) {
                        info.setInstalledVersion(deps.get(name));
                        info.setDev(false);
                    } else if (devDeps.containsKey(name)) {
                        info.setInstalledVersion(devDeps.get(name));
                        info.setDev(true);
                    }
                }

                scheduler.runOnUi(() -> callback.onResult(results));
            } catch (Exception e) {
                scheduler.runOnUi(() ->
                        callback.onError(e.getMessage() != null ? e.getMessage() : "Search failed"));
            }
        });
    }

    /**
     * Retrieves all installed packages parsed from package.json and node_modules.
     */
    public void getInstalledPackages(@NonNull File projectRoot,
                                     @NonNull PackageListCallback callback) {
        scheduler.runOnIo(() -> {
            try {
                List<NpmPackageInfo> installedList = new ArrayList<>();
                Map<String, String> deps = PackageJsonSync.getDependencies(projectRoot);
                Map<String, String> devDeps = PackageJsonSync.getDevDependencies(projectRoot);

                for (Map.Entry<String, String> entry : deps.entrySet()) {
                    String name = entry.getKey();
                    String reqVer = entry.getValue();
                    String actualVer = PackageJsonSync.getInstalledPackageVersion(projectRoot, name);

                    NpmPackageInfo info = new NpmPackageInfo(name, actualVer != null ? actualVer : reqVer);
                    info.setInstalledVersion(actualVer != null ? actualVer : reqVer);
                    info.setDev(false);
                    installedList.add(info);
                }

                for (Map.Entry<String, String> entry : devDeps.entrySet()) {
                    String name = entry.getKey();
                    String reqVer = entry.getValue();
                    String actualVer = PackageJsonSync.getInstalledPackageVersion(projectRoot, name);

                    NpmPackageInfo info = new NpmPackageInfo(name, actualVer != null ? actualVer : reqVer);
                    info.setInstalledVersion(actualVer != null ? actualVer : reqVer);
                    info.setDev(true);
                    installedList.add(info);
                }

                scheduler.runOnUi(() -> callback.onResult(installedList));
            } catch (Exception e) {
                scheduler.runOnUi(() ->
                        callback.onError(e.getMessage() != null ? e.getMessage() : "Failed to load dependencies"));
            }
        });
    }

    /**
     * Installs or updates an npm package asynchronously.
     */
    public void installPackage(@NonNull File projectRoot,
                               @NonNull String packageName,
                               @Nullable String targetVersion,
                               boolean isDev,
                               @Nullable PackageProgressCallback progress,
                               @NonNull PackageOperationCallback callback) {
        scheduler.runOnIo(() -> {
            try {
                String resolvedVersion = installPackageSynchronously(projectRoot, packageName, targetVersion, isDev, progress);
                scheduler.runOnUi(() ->
                        callback.onSuccess("Successfully installed " + packageName + "@" + resolvedVersion));
            } catch (Exception e) {
                scheduler.runOnUi(() ->
                        callback.onError(e.getMessage() != null ? e.getMessage() : "Installation failed"));
            }
        });
    }

    /**
     * Installs multiple packages sequentially in the background with live batch progress.
     */
    public void installPackagesBatch(@NonNull File projectRoot,
                                     @NonNull List<NpmPackageInfo> packagesToInstall,
                                     boolean isDev,
                                     @NonNull BatchOperationCallback callback) {
        scheduler.runOnIo(() -> {
            ReentrantLock lock = getProjectLock(projectRoot);
            lock.lock();
            try {
                ProjectFileWatcher.getInstance().pauseWatching();
                int total = packagesToInstall.size();
                int successCount = 0;
                int failCount = 0;
                List<String> errors = new ArrayList<>();

                try {
                    for (int i = 0; i < total; i++) {
                        NpmPackageInfo pkg = packagesToInstall.get(i);
                        final int currentIdx = i + 1;
                        final int overallPct = (int) (((currentIdx - 1) * 100.0) / total);

                        scheduler.runOnUi(() ->
                                callback.onProgress(currentIdx, total, pkg.getName(),
                                        "Installing " + pkg.getName() + " (" + currentIdx + "/" + total + ")…", overallPct));

                        try {
                            installPackageSynchronously(projectRoot, pkg.getName(), pkg.getVersion(), isDev, (msg, pct) -> {
                                int currentPackagePct = (int) (((currentIdx - 1) * 100.0 + pct) / total);
                                scheduler.runOnUi(() ->
                                        callback.onProgress(currentIdx, total, pkg.getName(), msg, currentPackagePct));
                            });
                            successCount++;
                        } catch (Exception e) {
                            failCount++;
                            errors.add(pkg.getName() + ": " + (e.getMessage() != null ? e.getMessage() : "Error"));
                        }
                    }
                    PackageManifestCache.getInstance().invalidateProject(projectRoot);
                } finally {
                    ProjectFileWatcher.getInstance().resumeWatching();
                }

                final int finalSuccess = successCount;
                final int finalFail = failCount;
                scheduler.runOnUi(() ->
                        callback.onComplete(finalSuccess, finalFail, errors));
            } finally {
                lock.unlock();
            }
        });
    }

    /**
     * Synchronous package installer for worker threads. Resolves and installs transitive
     * dependencies breadth-first while pausing workspace file watching around extraction.
     */
    public String installPackageSynchronously(@NonNull File projectRoot,
                                              @NonNull String packageName,
                                              @Nullable String targetVersion,
                                              boolean isDev,
                                              @Nullable PackageProgressCallback progress) throws Exception {
        ReentrantLock lock = getProjectLock(projectRoot);
        lock.lock();
        try {
            ProjectFileWatcher.getInstance().pauseWatching();
            try {
            notifyProgress(progress, "Applying storage safeguards…", 10);
            StorageSafeguardManager.ensureSafeguards(projectRoot);
            File nodeModules = new File(projectRoot, StorageSafeguardManager.NODE_MODULES);

            Queue<PackageRequest> queue = new ArrayDeque<>();
            Set<String> installedPackages = new HashSet<>();
            Set<String> queuedPackages = new HashSet<>();
            List<String> installedThisSession = new ArrayList<>();
            List<LockedPackageRecord> lockedRecordsToCommit = new ArrayList<>();
            Map<String, String> directDepsToCommit = new LinkedHashMap<>();

            queue.add(new PackageRequest(packageName, targetVersion, isDev, true, 0));
            queuedPackages.add(packageName);

            String rootResolvedVersion = null;
            int processedCount = 0;

            while (!queue.isEmpty()) {
                PackageRequest req = queue.poll();
                if (req == null) continue;
                if (!req.isDirect && installedPackages.contains(req.packageName)) {
                    continue;
                }

                processedCount++;
                File pkgDest = new File(nodeModules, req.packageName);
                File existingManifest = new File(pkgDest, "package.json");

                // Reuse compatible transitive packages already extracted on disk instead of
                // downloading them again, while still walking their declared dependencies.
                boolean satisfiedOnDisk = !req.isDirect
                        && isPackageSatisfiedOnDisk(existingManifest, req.versionRange);

                if (satisfiedOnDisk) {
                    installedPackages.add(req.packageName);
                    Map<String, String> existingSubDeps = readDependenciesFromPackageJson(existingManifest);
                    enqueueTransitiveDependencies(existingSubDeps, req, installedPackages, queuedPackages, queue);
                    continue;
                }

                int resolvePct = req.isDirect ? 20 : Math.min(82, 50 + processedCount * 3);
                notifyProgress(progress, "Resolving metadata for " + req.packageName + "…", resolvePct);
                NpmPackageInfo metadata = NpmRegistryClient.fetchPackageMetadata(req.packageName, req.versionRange);
                String resolvedVersion = metadata.getVersion();
                String tarballUrl = metadata.getTarballUrl();

                if (tarballUrl == null || tarballUrl.isEmpty()) {
                    throw new Exception("Could not resolve download tarball for " + req.packageName);
                }

                if (req.isDirect) {
                    notifyProgress(progress, "Downloading " + req.packageName + "@" + resolvedVersion + "…", 40);
                } else {
                    notifyProgress(progress, "Installing dependency " + req.packageName + "@" + resolvedVersion + "…", resolvePct);
                }

                NpmTarballExtractor.extractFromUrl(tarballUrl, pkgDest, req.isDirect ? (bytesRead, totalBytes) -> {
                    if (totalBytes > 0) {
                        int pct = 40 + (int) ((bytesRead * 35) / totalBytes);
                        notifyProgress(progress, "Extracting files (" + pct + "%)…", pct);
                    }
                } : null);

                StorageSafeguardManager.ensureNomediaShield(nodeModules);

                // Read extracted package.json so transitive dependencies reflect the tarball contents
                Map<String, String> subDeps = readDependenciesFromPackageJson(new File(pkgDest, "package.json"));

                if (req.isDirect) {
                    rootResolvedVersion = resolvedVersion;
                    directDepsToCommit.put(req.packageName, resolvedVersion);
                }

                // Accumulate locked record in memory across BFS queue to avoid lockfile thrashing
                lockedRecordsToCommit.add(new LockedPackageRecord(
                        req.packageName,
                        resolvedVersion,
                        tarballUrl,
                        metadata.getIntegrity(),
                        metadata.getLicense(),
                        req.isDev,
                        req.isDirect,
                        subDeps
                ));

                installedPackages.add(req.packageName);
                installedThisSession.add(req.packageName);

                enqueueTransitiveDependencies(subDeps, req, installedPackages, queuedPackages, queue);
            }

            if (rootResolvedVersion == null) {
                rootResolvedVersion = targetVersion != null ? targetVersion : "";
            }

            // Automatic Type Acquisition (ATA): Check if direct package has bundled types.
            File dtsFile = TypeDefinitionIndexer.resolveTypeDefinitionFile(projectRoot, packageName);
            if (dtsFile == null && !packageName.startsWith("@types/")) {
                try {
                    notifyProgress(progress, "Checking TypeScript definitions…", 88);
                    String typesPkgName = "@types/" + (packageName.startsWith("@") && packageName.contains("/") ?
                            packageName.substring(1).replace("/", "__") : packageName);
                    NpmPackageInfo typesInfo = NpmRegistryClient.fetchPackageMetadata(typesPkgName, null);
                    if (typesInfo != null && typesInfo.getTarballUrl() != null && !typesInfo.getTarballUrl().isEmpty()) {
                        notifyProgress(progress, "Downloading types for " + packageName + "…", 90);
                        File atTypesDir = new File(nodeModules, typesPkgName);
                        NpmTarballExtractor.extractFromUrl(typesInfo.getTarballUrl(), atTypesDir, null);
                        Map<String, String> typesDeps = readDependenciesFromPackageJson(new File(atTypesDir, "package.json"));
                        lockedRecordsToCommit.add(new LockedPackageRecord(
                                typesPkgName,
                                typesInfo.getVersion(),
                                typesInfo.getTarballUrl(),
                                typesInfo.getIntegrity(),
                                typesInfo.getLicense(),
                                true,
                                false,
                                typesDeps
                        ));
                        installedThisSession.add(typesPkgName);
                    }
                } catch (Exception ignored) {
                    // ATA is best-effort; failure falls back to JS package indexing
                }
            }

            // Perform single package.json write and single package-lock.json batch commit
            notifyProgress(progress, "Updating package.json & lockfile…", 92);
            if (!directDepsToCommit.isEmpty()) {
                PackageJsonSync.addDependencies(projectRoot, directDepsToCommit, isDev);
            }
            if (!lockedRecordsToCommit.isEmpty()) {
                PackageLockJsonSync.recordPackages(projectRoot, lockedRecordsToCommit);
            }

            notifyProgress(progress, "Indexing type declarations…", 95);
            for (String installedPkg : installedThisSession) {
                TypeDefinitionIndexer.invalidatePackage(projectRoot, installedPkg);
                TypeDefinitionIndexer.indexPackage(projectRoot, installedPkg);
            }
            PackageManifestCache.getInstance().invalidateProject(projectRoot);

            notifyProgress(progress, "Complete!", 100);
            return rootResolvedVersion;
        } finally {
            ProjectFileWatcher.getInstance().resumeWatching();
        }
    } finally {
        lock.unlock();
    }
}

    /**
     * Uninstalls a package by removing its folder from node_modules, updating package.json,
     * and purging its symbols from ProjectSymbolIndex.
     */
    public void uninstallPackage(@NonNull File projectRoot,
                                 @NonNull String packageName,
                                 @NonNull PackageOperationCallback callback) {
        scheduler.runOnIo(() -> {
            try {
                uninstallPackageSynchronously(projectRoot, packageName);
                scheduler.runOnUi(() ->
                        callback.onSuccess("Successfully uninstalled " + packageName));
            } catch (Exception e) {
                scheduler.runOnUi(() ->
                        callback.onError(e.getMessage() != null ? e.getMessage() : "Uninstall failed"));
            }
        });
    }

    /**
     * Uninstalls multiple packages sequentially in the background with live batch progress.
     */
    public void uninstallPackagesBatch(@NonNull File projectRoot,
                                       @NonNull List<NpmPackageInfo> packagesToUninstall,
                                       @NonNull BatchOperationCallback callback) {
        scheduler.runOnIo(() -> {
            ReentrantLock lock = getProjectLock(projectRoot);
            lock.lock();
            try {
                ProjectFileWatcher.getInstance().pauseWatching();
                int total = packagesToUninstall.size();
                int successCount = 0;
                int failCount = 0;
                List<String> errors = new ArrayList<>();

                try {
                    for (int i = 0; i < total; i++) {
                        NpmPackageInfo pkg = packagesToUninstall.get(i);
                        final int currentIdx = i + 1;
                        final int overallPct = (int) (((currentIdx - 1) * 100.0) / total);

                        scheduler.runOnUi(() ->
                                callback.onProgress(currentIdx, total, pkg.getName(),
                                        "Uninstalling " + pkg.getName() + " (" + currentIdx + "/" + total + ")…", overallPct));

                        try {
                            PackageJsonSync.removeDependency(projectRoot, pkg.getName());
                            successCount++;
                        } catch (Exception e) {
                            failCount++;
                            errors.add(pkg.getName() + ": " + (e.getMessage() != null ? e.getMessage() : "Error"));
                        }
                    }

                    // After removing all direct target packages, compute reachable dependency graph
                    // and prune any orphaned transitive packages
                    pruneOrphanedDependencies(projectRoot);
                    PackageManifestCache.getInstance().invalidateProject(projectRoot);
                    TypeDefinitionIndexer.clearIndexedPackages();
                } finally {
                    ProjectFileWatcher.getInstance().resumeWatching();
                }

                final int finalSuccess = successCount;
                final int finalFail = failCount;
                scheduler.runOnUi(() ->
                        callback.onComplete(finalSuccess, finalFail, errors));
            } finally {
                lock.unlock();
            }
        });
    }

    public void uninstallPackageSynchronously(@NonNull File projectRoot, @NonNull String packageName) throws Exception {
        ReentrantLock lock = getProjectLock(projectRoot);
        lock.lock();
        try {
            ProjectFileWatcher.getInstance().pauseWatching();
            try {
                PackageJsonSync.removeDependency(projectRoot, packageName);

                // Compute reachable dependency graph starting from remaining direct dependencies and prune orphans
                pruneOrphanedDependencies(projectRoot);

                PackageManifestCache.getInstance().invalidateProject(projectRoot);
                TypeDefinitionIndexer.clearIndexedPackages();
            } finally {
                ProjectFileWatcher.getInstance().resumeWatching();
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Traverses the project dependency graph starting from root direct dependencies in package.json
     * and lockfile, pruning any orphaned transitive packages from node_modules/ and package-lock.json.
     *
     * @param projectRoot the project root directory
     * @return the set of orphaned package names removed during pruning
     */
    @NonNull
    public Set<String> pruneOrphanedDependencies(@NonNull File projectRoot) {
        ReentrantLock lock = getProjectLock(projectRoot);
        lock.lock();
        try {
            Set<String> prunedPackages = new HashSet<>();
            JSONObject lockJson = PackageLockJsonSync.readPackageLockJson(projectRoot);
            if (lockJson == null) {
                PackageManifestCache.getInstance().invalidateProject(projectRoot);
                return prunedPackages;
            }

            JSONObject packages = lockJson.optJSONObject("packages");
            if (packages == null) {
                PackageManifestCache.getInstance().invalidateProject(projectRoot);
                return prunedPackages;
            }

            File nodeModulesDir = new File(projectRoot, StorageSafeguardManager.NODE_MODULES);

            // Gather remaining direct dependencies and devDependencies from root package.json
            Map<String, String> rootDeps = PackageJsonSync.getDependencies(projectRoot);
            Map<String, String> rootDevDeps = PackageJsonSync.getDevDependencies(projectRoot);

            Set<String> reachable = new HashSet<>();
            Queue<String> queue = new ArrayDeque<>();

            for (String dep : rootDeps.keySet()) {
                if (dep != null && !dep.trim().isEmpty()) {
                    String cleanDep = dep.trim();
                    if (reachable.add(cleanDep)) {
                        queue.add(cleanDep);
                    }
                }
            }
            for (String devDep : rootDevDeps.keySet()) {
                if (devDep != null && !devDep.trim().isEmpty()) {
                    String cleanDev = devDep.trim();
                    if (reachable.add(cleanDev)) {
                        queue.add(cleanDev);
                    }
                }
            }

            // BFS reachable dependency graph traversal
            while (!queue.isEmpty()) {
                String currentPkg = queue.poll();
                if (currentPkg == null) continue;

                Set<String> dependencies = getPackageDependenciesFromLockOrDisk(packages, nodeModulesDir, currentPkg);
                for (String dep : dependencies) {
                    if (dep != null && !dep.trim().isEmpty()) {
                        String cleanDep = dep.trim();
                        if (reachable.add(cleanDep)) {
                            queue.add(cleanDep);
                        }
                    }
                }
            }

            // Retain ATA @types declarations if corresponding parent package is reachable
            for (String pkg : new ArrayList<>(reachable)) {
                String typesPkg = "@types/" + (pkg.startsWith("@") && pkg.contains("/") ?
                        pkg.substring(1).replace("/", "__") : pkg);
                if (packages.has("node_modules/" + typesPkg) || new File(nodeModulesDir, typesPkg).exists()) {
                    reachable.add(typesPkg);
                }
            }

            // Identify all installed packages registered in package-lock.json and on disk
            Set<String> allPackages = new HashSet<>();
            Iterator<String> keys = packages.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (key != null && key.startsWith("node_modules/")) {
                    String pkgName = key.substring("node_modules/".length());
                    if (!pkgName.isEmpty() && !pkgName.startsWith(".") && !pkgName.contains("/.")) {
                        allPackages.add(pkgName);
                    }
                }
            }

            if (nodeModulesDir.exists() && nodeModulesDir.isDirectory()) {
                collectPackagesOnDisk(nodeModulesDir, "", allPackages);
            }

            // Determine orphans not reachable from any direct dependency
            for (String pkg : allPackages) {
                if (!pkg.startsWith(".") && !pkg.contains("/.") && !reachable.contains(pkg)) {
                    prunedPackages.add(pkg);
                }
            }

            boolean lockModified = false;

            // Synchronize rootPkg direct dependencies/devDependencies in package-lock.json with root package.json
            JSONObject rootPkg = packages.optJSONObject("");
            if (rootPkg != null) {
                JSONObject rootDepsObj = rootPkg.optJSONObject(PackageJsonSync.KEY_DEPENDENCIES);
                if (rootDepsObj != null) {
                    Iterator<String> it = rootDepsObj.keys();
                    while (it.hasNext()) {
                        String d = it.next();
                        if (!rootDeps.containsKey(d)) {
                            it.remove();
                            lockModified = true;
                        }
                    }
                }
                JSONObject rootDevDepsObj = rootPkg.optJSONObject(PackageJsonSync.KEY_DEV_DEPENDENCIES);
                if (rootDevDepsObj != null) {
                    Iterator<String> it = rootDevDepsObj.keys();
                    while (it.hasNext()) {
                        String d = it.next();
                        if (!rootDevDeps.containsKey(d)) {
                            it.remove();
                            lockModified = true;
                        }
                    }
                }
            }

            if (!prunedPackages.isEmpty()) {
                for (String orphan : prunedPackages) {
                    if (orphan.startsWith(".") || orphan.contains("/.")) {
                        continue;
                    }
                    File orphanDir = new File(nodeModulesDir, orphan);
                    if (orphanDir.exists()) {
                        deleteRecursively(orphanDir);
                        if (orphan.contains("/")) {
                            File scopeDir = orphanDir.getParentFile();
                            if (scopeDir != null && scopeDir.isDirectory()) {
                                File[] remaining = scopeDir.listFiles();
                                if (remaining == null || remaining.length == 0) {
                                    scopeDir.delete();
                                }
                            }
                        }
                    }

                    String pkgKey = "node_modules/" + orphan;
                    if (packages.has(pkgKey)) {
                        packages.remove(pkgKey);
                        lockModified = true;
                    }

                    ProjectSymbolIndex.getInstance().unregisterDependencySymbols(orphan);
                    TypeDefinitionIndexer.invalidatePackage(projectRoot, orphan);
                }
            }

            if (lockModified) {
                File lockFile = new File(projectRoot, PackageLockJsonSync.PACKAGE_LOCK_JSON);
                try {
                    PackageJsonSync.writeManifestAndSync(projectRoot, lockFile, lockJson.toString(2));
                } catch (Exception ignored) {
                }
            }

            PackageManifestCache.getInstance().invalidateProject(projectRoot);
            return prunedPackages;
        } finally {
            lock.unlock();
        }
    }

    @NonNull
    private static Set<String> getPackageDependenciesFromLockOrDisk(@NonNull JSONObject packages,
                                                                   @NonNull File nodeModulesDir,
                                                                   @NonNull String packageName) {
        Set<String> deps = new HashSet<>();
        String pkgKey = "node_modules/" + packageName;
        JSONObject pkgEntry = packages.optJSONObject(pkgKey);
        if (pkgEntry != null) {
            JSONObject depsObj = pkgEntry.optJSONObject(PackageJsonSync.KEY_DEPENDENCIES);
            if (depsObj != null) {
                Iterator<String> it = depsObj.keys();
                while (it.hasNext()) {
                    String d = it.next();
                    if (d != null && !d.trim().isEmpty()) {
                        deps.add(d.trim());
                    }
                }
            }
        }

        File pkgJsonFile = new File(nodeModulesDir, packageName + "/package.json");
        if (pkgJsonFile.exists() && pkgJsonFile.isFile()) {
            Map<String, String> diskDeps = readDependenciesFromPackageJson(pkgJsonFile);
            deps.addAll(diskDeps.keySet());
        }

        return deps;
    }

    private static void collectPackagesOnDisk(@NonNull File dir, @NonNull String prefix, @NonNull Set<String> result) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = f.getName();
            if (name == null || name.startsWith(".")) {
                continue;
            }
            if (f.isDirectory()) {
                if (name.startsWith("@")) {
                    collectPackagesOnDisk(f, name + "/", result);
                } else {
                    String fullPkg = prefix + name;
                    if (!fullPkg.contains("/.")) {
                        result.add(fullPkg);
                    }
                }
            }
        }
    }

    public static boolean isPackageSatisfiedOnDisk(@NonNull File packageJsonFile, @Nullable String requiredRange) {
        if (!packageJsonFile.exists() || !packageJsonFile.isFile()) {
            return false;
        }
        try {
            File pkgDir = packageJsonFile.getParentFile();
            if (pkgDir == null || !pkgDir.isDirectory()) {
                return false;
            }
            String content = FileUtils.readFile(packageJsonFile);
            if (content == null || content.trim().isEmpty()) {
                return false;
            }
            JSONObject manifest = new JSONObject(content);
            if (!hasValidCompletionOrMain(pkgDir, manifest)) {
                return false;
            }
            String diskVersion = manifest.optString("version", "");
            if (diskVersion.isEmpty()) {
                return false;
            }
            return NpmRegistryClient.satisfies(diskVersion, requiredRange);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean hasValidCompletionOrMain(@NonNull File pkgDir, @NonNull JSONObject manifest) {
        File completeMarker = new File(pkgDir, NpmTarballExtractor.COMPLETION_MARKER);
        if (completeMarker.exists() && completeMarker.isFile()) {
            return true;
        }

        String main = manifest.optString("main", null);
        if (main != null && !main.trim().isEmpty()) {
            String cleanMain = main.trim();
            if (cleanMain.startsWith("./")) {
                cleanMain = cleanMain.substring(2);
            }
            File mainFile = new File(pkgDir, cleanMain);
            if (mainFile.exists() && mainFile.isFile()) {
                return true;
            }
            if (new File(pkgDir, cleanMain + ".js").isFile()
                    || new File(pkgDir, cleanMain + ".json").isFile()
                    || new File(pkgDir, cleanMain + "/index.js").isFile()) {
                return true;
            }
        }

        return new File(pkgDir, "index.js").isFile()
                || new File(pkgDir, "index.mjs").isFile()
                || new File(pkgDir, "index.cjs").isFile()
                || new File(pkgDir, "index.d.ts").isFile();
    }

    @NonNull
    private static Map<String, String> readDependenciesFromPackageJson(@NonNull File packageJsonFile) {
        Map<String, String> deps = new LinkedHashMap<>();
        if (!packageJsonFile.exists() || !packageJsonFile.isFile()) {
            return deps;
        }
        try {
            String content = FileUtils.readFile(packageJsonFile);
            if (content == null || content.trim().isEmpty()) {
                return deps;
            }
            JSONObject manifest = new JSONObject(content);
            JSONObject depsObj = manifest.optJSONObject("dependencies");
            if (depsObj == null) {
                return deps;
            }
            Iterator<String> keys = depsObj.keys();
            while (keys.hasNext()) {
                String depName = keys.next();
                String depRange = depsObj.optString(depName, "");
                if (depName != null && !depName.trim().isEmpty()) {
                    deps.put(depName.trim(), depRange != null ? depRange.trim() : "*");
                }
            }
        } catch (Exception ignored) {
        }
        return deps;
    }

    private static void enqueueTransitiveDependencies(@NonNull Map<String, String> subDeps,
                                                      @NonNull PackageRequest parentReq,
                                                      @NonNull Set<String> installedPackages,
                                                      @NonNull Set<String> queuedPackages,
                                                      @NonNull Queue<PackageRequest> queue) {
        for (Map.Entry<String, String> entry : subDeps.entrySet()) {
            String depName = entry.getKey();
            String depRange = entry.getValue();
            if (depName == null || depName.isEmpty()) continue;
            if (installedPackages.contains(depName) || queuedPackages.contains(depName)) {
                continue;
            }
            queuedPackages.add(depName);
            queue.add(new PackageRequest(depName, depRange, parentReq.isDev, false, parentReq.depth + 1));
        }
    }

    private void notifyProgress(@Nullable PackageProgressCallback callback, @NonNull String status, int percent) {
        if (callback != null) {
            scheduler.runOnUi(() -> callback.onProgress(status, percent));
        }
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }
}
