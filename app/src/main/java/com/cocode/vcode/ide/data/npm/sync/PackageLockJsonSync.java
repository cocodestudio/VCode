package com.cocode.vcode.ide.data.npm.sync;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.utils.FileUtils;

import org.json.JSONObject;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Generates and synchronizes npm-compliant package-lock.json (lockfileVersion 3)
 * maintaining exact package versions, tarball download URLs, integrity hashes, and licenses.
 */
public final class PackageLockJsonSync {

    public static final String PACKAGE_LOCK_JSON = "package-lock.json";
    public static final int LOCKFILE_VERSION = 3;

    /**
     * Immutable in-memory snapshot of an installed package ready to be batched into package-lock.json.
     */
    public static final class LockedPackageRecord {
        @NonNull
        public final String packageName;
        @NonNull
        public final String version;
        @Nullable
        public final String tarballUrl;
        @Nullable
        public final String integrity;
        @Nullable
        public final String license;
        public final boolean isDev;
        public final boolean isDirect;
        @Nullable
        public final Map<String, String> packageDependencies;

        public LockedPackageRecord(@NonNull String packageName,
                                   @NonNull String version,
                                   @Nullable String tarballUrl,
                                   @Nullable String integrity,
                                   @Nullable String license,
                                   boolean isDev,
                                   boolean isDirect,
                                   @Nullable Map<String, String> packageDependencies) {
            this.packageName = packageName;
            this.version = version;
            this.tarballUrl = tarballUrl;
            this.integrity = integrity;
            this.license = license;
            this.isDev = isDev;
            this.isDirect = isDirect;
            this.packageDependencies = packageDependencies != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(packageDependencies))
                    : null;
        }
    }

    private PackageLockJsonSync() {
    }

    /**
     * Reads package-lock.json from the project root.
     */
    @Nullable
    public static JSONObject readPackageLockJson(@Nullable File projectRoot) {
        if (projectRoot == null) return null;
        File file = new File(projectRoot, PACKAGE_LOCK_JSON);
        if (!file.exists()) return null;

        try {
            String content = FileUtils.readFile(file);
            if (content == null || content.trim().isEmpty()) return null;
            return new JSONObject(content);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Ensures that a valid package-lock.json (lockfileVersion 3) structure exists in the project root.
     */
    @NonNull
    public static JSONObject ensurePackageLockJson(@NonNull File projectRoot) {
        JSONObject json = readPackageLockJson(projectRoot);
        if (json != null) return json;

        String rawProjectName = ProjectRepository.getProjectName(projectRoot);
        String safeName = rawProjectName.trim().toLowerCase()
                .replaceAll("[^a-z0-9_-]", "-")
                .replaceAll("^-+|-+$", "");
        if (safeName.isEmpty()) safeName = "vcode-project";

        json = new JSONObject();
        try {
            json.put("name", safeName);
            json.put("version", "1.0.0");
            json.put("lockfileVersion", LOCKFILE_VERSION);
            json.put("requires", true);

            JSONObject packages = new JSONObject();
            JSONObject rootPkg = new JSONObject();
            rootPkg.put("name", safeName);
            rootPkg.put("version", "1.0.0");
            rootPkg.put("dependencies", new JSONObject());
            rootPkg.put("devDependencies", new JSONObject());
            packages.put("", rootPkg);

            json.put("packages", packages);

            File file = new File(projectRoot, PACKAGE_LOCK_JSON);
            PackageJsonSync.writeManifestAndSync(projectRoot, file, json.toString(2));
        } catch (Exception ignored) {
        }
        return json;
    }

    /**
     * Records or updates an installed package entry in package-lock.json.
     *
     * @param projectRoot root directory of the project
     * @param packageName npm package name (e.g. "axios")
     * @param version     exact version installed (e.g. "1.7.9")
     * @param tarballUrl  resolved tarball URL from registry
     * @param integrity   sha512 integrity hash from registry dist
     * @param license     package license
     * @param isDev       whether installed as a devDependency
     * @return true if successfully persisted
     */
    public static boolean recordPackage(@NonNull File projectRoot,
                                        @NonNull String packageName,
                                        @NonNull String version,
                                        @Nullable String tarballUrl,
                                        @Nullable String integrity,
                                        @Nullable String license,
                                        boolean isDev) {
        return recordPackage(projectRoot, packageName, version, tarballUrl, integrity, license, isDev, true, null);
    }

    /**
     * Records an installed package in {@code package-lock.json}. Transitive dependencies
     * ({@code isDirect == false}) are recorded under {@code packages["node_modules/<pkg>"]}
     * without polluting the root workspace dependency list.
     */
    public static boolean recordPackage(@NonNull File projectRoot,
                                        @NonNull String packageName,
                                        @NonNull String version,
                                        @Nullable String tarballUrl,
                                        @Nullable String integrity,
                                        @Nullable String license,
                                        boolean isDev,
                                        boolean isDirect,
                                        @Nullable Map<String, String> packageDependencies) {
        return recordPackages(projectRoot, Collections.singletonList(
                new LockedPackageRecord(packageName, version, tarballUrl, integrity, license, isDev, isDirect, packageDependencies)));
    }

    /**
     * Records a batch of installed packages in {@code package-lock.json} in a single atomic disk write
     * and buffer synchronization, preventing thrashing across BFS dependency resolution loops.
     *
     * @param projectRoot the project root directory
     * @param records     collection of package records to register
     * @return true if successfully persisted and synchronized
     */
    public static boolean recordPackages(@NonNull File projectRoot,
                                         @NonNull Collection<LockedPackageRecord> records) {
        if (records.isEmpty()) {
            return true;
        }

        JSONObject lockJson = readPackageLockJson(projectRoot);
        if (lockJson == null) {
            lockJson = ensurePackageLockJson(projectRoot);
        }

        try {
            JSONObject packages = lockJson.optJSONObject("packages");
            if (packages == null) {
                packages = new JSONObject();
                lockJson.put("packages", packages);
            }

            for (LockedPackageRecord record : records) {
                if (record.isDirect) {
                    JSONObject rootPkg = packages.optJSONObject("");
                    if (rootPkg == null) {
                        rootPkg = new JSONObject();
                        rootPkg.put("name", lockJson.optString("name", "vcode-project"));
                        rootPkg.put("version", lockJson.optString("version", "1.0.0"));
                        packages.put("", rootPkg);
                    }

                    String semver = record.version;
                    if (!semver.startsWith("^") && !semver.startsWith("~") && !semver.startsWith("=")
                            && !semver.startsWith(">") && !semver.startsWith("*")) {
                        semver = "^" + semver;
                    }

                    JSONObject rootDeps = rootPkg.optJSONObject(PackageJsonSync.KEY_DEPENDENCIES);
                    if (rootDeps == null) {
                        rootDeps = new JSONObject();
                        rootPkg.put(PackageJsonSync.KEY_DEPENDENCIES, rootDeps);
                    }

                    JSONObject rootDevDeps = rootPkg.optJSONObject(PackageJsonSync.KEY_DEV_DEPENDENCIES);
                    if (rootDevDeps == null) {
                        rootDevDeps = new JSONObject();
                        rootPkg.put(PackageJsonSync.KEY_DEV_DEPENDENCIES, rootDevDeps);
                    }

                    if (record.isDev) {
                        rootDevDeps.put(record.packageName, semver);
                        rootDeps.remove(record.packageName);
                    } else {
                        rootDeps.put(record.packageName, semver);
                        rootDevDeps.remove(record.packageName);
                    }
                }

                String pkgKey = "node_modules/" + record.packageName;
                JSONObject pkgEntry = new JSONObject();
                pkgEntry.put("version", record.version);

                if (record.tarballUrl != null && !record.tarballUrl.isEmpty()) {
                    pkgEntry.put("resolved", record.tarballUrl);
                }
                if (record.integrity != null && !record.integrity.isEmpty()) {
                    pkgEntry.put("integrity", record.integrity);
                }
                if (record.license != null && !record.license.isEmpty()) {
                    pkgEntry.put("license", record.license);
                }
                if (record.isDev) {
                    pkgEntry.put("dev", true);
                }
                if (record.packageDependencies != null && !record.packageDependencies.isEmpty()) {
                    pkgEntry.put(PackageJsonSync.KEY_DEPENDENCIES, new JSONObject(record.packageDependencies));
                }

                packages.put(pkgKey, pkgEntry);
            }

            File file = new File(projectRoot, PACKAGE_LOCK_JSON);
            PackageJsonSync.writeManifestAndSync(projectRoot, file, lockJson.toString(2));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Removes an uninstalled package from package-lock.json.
     */
    public static boolean removePackage(@NonNull File projectRoot, @NonNull String packageName) {
        return removePackages(projectRoot, Collections.singletonList(packageName));
    }

    /**
     * Removes a collection of packages from package-lock.json in a single atomic commit.
     *
     * @param projectRoot  the project root directory
     * @param packageNames package names to remove
     * @return true if successfully saved
     */
    public static boolean removePackages(@NonNull File projectRoot, @NonNull Collection<String> packageNames) {
        if (packageNames.isEmpty()) {
            return true;
        }

        JSONObject lockJson = readPackageLockJson(projectRoot);
        if (lockJson == null) return false;

        boolean modified = false;
        try {
            JSONObject packages = lockJson.optJSONObject("packages");
            if (packages != null) {
                JSONObject rootPkg = packages.optJSONObject("");
                for (String packageName : packageNames) {
                    if (packageName == null || packageName.trim().isEmpty()) {
                        continue;
                    }
                    String cleanName = packageName.trim();
                    if (rootPkg != null) {
                        JSONObject rootDeps = rootPkg.optJSONObject(PackageJsonSync.KEY_DEPENDENCIES);
                        if (rootDeps != null && rootDeps.has(cleanName)) {
                            rootDeps.remove(cleanName);
                            modified = true;
                        }
                        JSONObject rootDevDeps = rootPkg.optJSONObject(PackageJsonSync.KEY_DEV_DEPENDENCIES);
                        if (rootDevDeps != null && rootDevDeps.has(cleanName)) {
                            rootDevDeps.remove(cleanName);
                            modified = true;
                        }
                    }

                    String pkgKey = "node_modules/" + cleanName;
                    if (packages.has(pkgKey)) {
                        packages.remove(pkgKey);
                        modified = true;
                    }
                }
            }

            if (modified) {
                File file = new File(projectRoot, PACKAGE_LOCK_JSON);
                PackageJsonSync.writeManifestAndSync(projectRoot, file, lockJson.toString(2));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
