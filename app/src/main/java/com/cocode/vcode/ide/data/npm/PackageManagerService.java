package com.cocode.vcode.ide.data.npm;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.data.npm.extractor.NpmTarballExtractor;
import com.cocode.vcode.ide.data.npm.model.NpmPackageInfo;
import com.cocode.vcode.ide.data.npm.registry.NpmRegistryClient;
import com.cocode.vcode.ide.data.npm.safeguard.StorageSafeguardManager;
import com.cocode.vcode.ide.data.npm.sync.PackageJsonSync;
import com.cocode.vcode.ide.data.npm.sync.PackageLockJsonSync;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.utils.ExecutorProvider;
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

    private static PackageManagerService instance;

    private PackageManagerService() {
    }

    public static synchronized PackageManagerService getInstance() {
        if (instance == null) {
            instance = new PackageManagerService();
        }
        return instance;
    }

    /**
     * Searches npm registry and annotates results with local installation statuses.
     */
    public void searchPackages(@NonNull File projectRoot,
                               @NonNull String query,
                               @NonNull PackageListCallback callback) {
        ExecutorProvider.getInstance().runOnPackage(() -> {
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

                ExecutorProvider.getInstance().runOnMain(() -> callback.onResult(results));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() ->
                        callback.onError(e.getMessage() != null ? e.getMessage() : "Search failed"));
            }
        });
    }

    /**
     * Retrieves all installed packages parsed from package.json and node_modules.
     */
    public void getInstalledPackages(@NonNull File projectRoot,
                                     @NonNull PackageListCallback callback) {
        ExecutorProvider.getInstance().runOnPackage(() -> {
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

                ExecutorProvider.getInstance().runOnMain(() -> callback.onResult(installedList));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() ->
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
        ExecutorProvider.getInstance().runOnPackage(() -> {
            try {
                String resolvedVersion = installPackageSynchronously(projectRoot, packageName, targetVersion, isDev, progress);
                ExecutorProvider.getInstance().runOnMain(() ->
                        callback.onSuccess("Successfully installed " + packageName + "@" + resolvedVersion));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() ->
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
        ExecutorProvider.getInstance().runOnPackage(() -> {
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

                    ExecutorProvider.getInstance().runOnMain(() ->
                            callback.onProgress(currentIdx, total, pkg.getName(),
                                    "Installing " + pkg.getName() + " (" + currentIdx + "/" + total + ")…", overallPct));

                    try {
                        installPackageSynchronously(projectRoot, pkg.getName(), pkg.getVersion(), isDev, (msg, pct) -> {
                            int currentPackagePct = (int) (((currentIdx - 1) * 100.0 + pct) / total);
                            ExecutorProvider.getInstance().runOnMain(() ->
                                    callback.onProgress(currentIdx, total, pkg.getName(), msg, currentPackagePct));
                        });
                        successCount++;
                    } catch (Exception e) {
                        failCount++;
                        errors.add(pkg.getName() + ": " + (e.getMessage() != null ? e.getMessage() : "Error"));
                    }
                }
            } finally {
                ProjectFileWatcher.getInstance().resumeWatching();
            }

            final int finalSuccess = successCount;
            final int finalFail = failCount;
            ExecutorProvider.getInstance().runOnMain(() ->
                    callback.onComplete(finalSuccess, finalFail, errors));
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
        ProjectFileWatcher.getInstance().pauseWatching();
        try {
            notifyProgress(progress, "Applying storage safeguards…", 10);
            StorageSafeguardManager.ensureSafeguards(projectRoot);
            File nodeModules = new File(projectRoot, StorageSafeguardManager.NODE_MODULES);

            Queue<PackageRequest> queue = new ArrayDeque<>();
            Set<String> installedPackages = new HashSet<>();
            Set<String> queuedPackages = new HashSet<>();
            List<String> installedThisSession = new ArrayList<>();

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

                if (pkgDest.exists()) {
                    deleteRecursively(pkgDest);
                }
                pkgDest.mkdirs();

                NpmTarballExtractor.extractFromUrl(tarballUrl, pkgDest, req.isDirect ? (bytesRead, totalBytes) -> {
                    if (totalBytes > 0) {
                        int pct = 40 + (int) ((bytesRead * 35) / totalBytes);
                        notifyProgress(progress, "Extracting files (" + pct + "%)…", pct);
                    }
                } : null);

                StorageSafeguardManager.ensureNomediaShield(nodeModules);

                // Read the extracted package.json so transitive "dependencies" reflect the exact tarball.
                Map<String, String> subDeps = readDependenciesFromPackageJson(new File(pkgDest, "package.json"));

                if (req.isDirect) {
                    rootResolvedVersion = resolvedVersion;
                    notifyProgress(progress, "Updating package.json & lockfile…", 82);
                    PackageJsonSync.addDependency(projectRoot, req.packageName, resolvedVersion, req.isDev);
                }

                PackageLockJsonSync.recordPackage(
                        projectRoot,
                        req.packageName,
                        resolvedVersion,
                        tarballUrl,
                        metadata.getIntegrity(),
                        metadata.getLicense(),
                        req.isDev,
                        req.isDirect,
                        subDeps
                );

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
                    notifyProgress(progress, "Checking TypeScript definitions…", 90);
                    String typesPkgName = "@types/" + (packageName.startsWith("@") && packageName.contains("/") ?
                            packageName.substring(1).replace("/", "__") : packageName);
                    NpmPackageInfo typesInfo = NpmRegistryClient.fetchPackageMetadata(typesPkgName, null);
                    if (typesInfo != null && typesInfo.getTarballUrl() != null && !typesInfo.getTarballUrl().isEmpty()) {
                        notifyProgress(progress, "Downloading types for " + packageName + "…", 92);
                        File atTypesDir = new File(nodeModules, typesPkgName);
                        if (atTypesDir.exists()) {
                            deleteRecursively(atTypesDir);
                        }
                        atTypesDir.mkdirs();
                        NpmTarballExtractor.extractFromUrl(typesInfo.getTarballUrl(), atTypesDir, null);
                        Map<String, String> typesDeps = readDependenciesFromPackageJson(new File(atTypesDir, "package.json"));
                        PackageLockJsonSync.recordPackage(
                                projectRoot,
                                typesPkgName,
                                typesInfo.getVersion(),
                                typesInfo.getTarballUrl(),
                                typesInfo.getIntegrity(),
                                typesInfo.getLicense(),
                                true,
                                false,
                                typesDeps
                        );
                    }
                } catch (Exception ignored) {
                    // ATA is best-effort; failure falls back to JS package indexing
                }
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
    }

    /**
     * Uninstalls a package by removing its folder from node_modules, updating package.json,
     * and purging its symbols from ProjectSymbolIndex.
     */
    public void uninstallPackage(@NonNull File projectRoot,
                                 @NonNull String packageName,
                                 @NonNull PackageOperationCallback callback) {
        ExecutorProvider.getInstance().runOnPackage(() -> {
            try {
                uninstallPackageSynchronously(projectRoot, packageName);
                ExecutorProvider.getInstance().runOnMain(() ->
                        callback.onSuccess("Successfully uninstalled " + packageName));
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() ->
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
        ExecutorProvider.getInstance().runOnPackage(() -> {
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

                    ExecutorProvider.getInstance().runOnMain(() ->
                            callback.onProgress(currentIdx, total, pkg.getName(),
                                    "Uninstalling " + pkg.getName() + " (" + currentIdx + "/" + total + ")…", overallPct));

                    try {
                        uninstallPackageSynchronously(projectRoot, pkg.getName());
                        successCount++;
                    } catch (Exception e) {
                        failCount++;
                        errors.add(pkg.getName() + ": " + (e.getMessage() != null ? e.getMessage() : "Error"));
                    }
                }
            } finally {
                ProjectFileWatcher.getInstance().resumeWatching();
            }

            final int finalSuccess = successCount;
            final int finalFail = failCount;
            ExecutorProvider.getInstance().runOnMain(() ->
                    callback.onComplete(finalSuccess, finalFail, errors));
        });
    }

    public void uninstallPackageSynchronously(@NonNull File projectRoot, @NonNull String packageName) throws Exception {
        ProjectFileWatcher.getInstance().pauseWatching();
        try {
            File pkgDir = new File(projectRoot, StorageSafeguardManager.NODE_MODULES + "/" + packageName);
            if (pkgDir.exists()) {
                deleteRecursively(pkgDir);
            }
            PackageJsonSync.removeDependency(projectRoot, packageName);
            PackageLockJsonSync.removePackage(projectRoot, packageName);
            ProjectSymbolIndex.getInstance().unregisterDependencySymbols(packageName);
            PackageManifestCache.getInstance().invalidateProject(projectRoot);
            TypeDefinitionIndexer.clearIndexedPackages();
        } finally {
            ProjectFileWatcher.getInstance().resumeWatching();
        }
    }

    private static boolean isPackageSatisfiedOnDisk(@NonNull File packageJsonFile, @Nullable String requiredRange) {
        if (!packageJsonFile.exists() || !packageJsonFile.isFile()) {
            return false;
        }
        try {
            String content = FileUtils.readFile(packageJsonFile);
            if (content == null || content.trim().isEmpty()) {
                return false;
            }
            JSONObject manifest = new JSONObject(content);
            String diskVersion = manifest.optString("version", "");
            if (diskVersion.isEmpty()) {
                return false;
            }
            return NpmRegistryClient.satisfies(diskVersion, requiredRange);
        } catch (Exception ignored) {
            return false;
        }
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
            ExecutorProvider.getInstance().runOnMain(() -> callback.onProgress(status, percent));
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
