package com.cocode.vcode.ide.core.lsp.resolution;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.data.repository.ProjectRepository;

import java.io.File;

/**
 * Default {@link ResolutionProfile} implementation modeling modern JavaScript bundler and Node.js
 * resolution semantics (Vite, Webpack, esbuild, TypeScript).
 *
 * <h3>Resolution Rules</h3>
 * <ol>
 *   <li><b>Relative and Absolute Specifiers:</b> Resolves relative to the importing file directory,
 *       probing extensions ({@code .ts, .tsx, .d.ts, .js, .jsx, .mjs, .cjs, .json}), Node16 ESM
 *       {@code .js -> .ts} mapping, and directory {@code package.json} or {@code index} files.</li>
 *   <li><b>Bare Package Specifiers:</b> Traverses parent directories for {@code node_modules/<pkg>},
 *       inspects cached {@link PackageManifest} metadata (evaluating {@code exports}, {@code module},
 *       {@code main}, {@code types}), and falls back to {@code index.js} without crawling node_modules.</li>
 * </ol>
 */
public final class BundlerResolutionProfile implements ResolutionProfile {

    private static final String[] EXTENSIONS = new String[]{
            ".ts", ".tsx", ".d.ts", ".js", ".jsx", ".mjs", ".cjs", ".json"
    };

    private static final String[] INDEX_NAMES = new String[]{
            "index.ts", "index.tsx", "index.d.ts", "index.js", "index.jsx", "index.mjs", "index.cjs"
    };

    private static volatile BundlerResolutionProfile sInstance;

    public BundlerResolutionProfile() {
    }

    @NonNull
    public static BundlerResolutionProfile getInstance() {
        if (sInstance == null) {
            synchronized (BundlerResolutionProfile.class) {
                if (sInstance == null) {
                    sInstance = new BundlerResolutionProfile();
                }
            }
        }
        return sInstance;
    }

    @Nullable
    @Override
    public VirtualFile resolveImport(@NonNull VirtualFile fromFile, @NonNull String moduleSpecifier) {
        if (moduleSpecifier == null || moduleSpecifier.trim().isEmpty()) {
            return null;
        }

        String specifier = moduleSpecifier.trim();

        // 1. Relative or absolute path import
        if (specifier.startsWith("./") || specifier.startsWith("../") || specifier.startsWith("/")) {
            return resolveRelativeImport(fromFile, specifier);
        }

        // 2. Bare npm package import (e.g. "axios", "lodash/map", "@angular/core")
        return resolveBarePackageImport(fromFile, specifier);
    }

    @Nullable
    public VirtualFile resolveTypeDefinition(@NonNull VirtualFile fromFile, @NonNull String moduleSpecifier) {
        if (moduleSpecifier == null || moduleSpecifier.trim().isEmpty()) {
            return null;
        }

        String specifier = moduleSpecifier.trim();

        if (specifier.startsWith("./") || specifier.startsWith("../") || specifier.startsWith("/")) {
            VirtualFile resolved = resolveRelativeImport(fromFile, specifier);
            if (resolved == null) return null;
            if (resolved.getName().endsWith(".d.ts")) return resolved;

            File javaFile = resolved.toJavaFile();
            if (javaFile != null) {
                File dts = findAdjacentDts(javaFile);
                if (dts != null) return VirtualFile.fromFile(dts);
            }
            return resolved;
        }

        // Bare package type definition resolution
        PackageCoordinates coords = parsePackageCoordinates(specifier);
        File pkgDir = findPackageDirectory(fromFile, coords.packageName);

        // 1. Check in-package package.json types / typings
        if (pkgDir != null) {
            PackageManifest manifest = PackageManifestCache.getInstance().getManifest(pkgDir);
            if (manifest != null && manifest.getTypes() != null && !manifest.getTypes().isEmpty()) {
                File typesFile = new File(pkgDir, manifest.getTypes());
                if (typesFile.isFile()) return VirtualFile.fromFile(typesFile);
                File withExt = new File(pkgDir, manifest.getTypes() + ".d.ts");
                if (withExt.isFile()) return VirtualFile.fromFile(withExt);
            }
        }

        // 2. Check node_modules/@types/<pkg> (e.g. node_modules/@types/react)
        File atTypesDir = findAtTypesDirectory(fromFile, coords.packageName);
        if (atTypesDir != null) {
            File atTypesIndex = new File(atTypesDir, "index.d.ts");
            if (atTypesIndex.isFile()) return VirtualFile.fromFile(atTypesIndex);

            PackageManifest atManifest = PackageManifestCache.getInstance().getManifest(atTypesDir);
            if (atManifest != null && atManifest.getTypes() != null) {
                File atFile = new File(atTypesDir, atManifest.getTypes());
                if (atFile.isFile()) return VirtualFile.fromFile(atFile);
            }
        }

        // 3. Fallback: package root index.d.ts
        if (pkgDir != null) {
            File indexDts = new File(pkgDir, "index.d.ts");
            if (indexDts.isFile()) return VirtualFile.fromFile(indexDts);

            // 4. Default back to standard entry file
            return resolveBarePackageImport(fromFile, specifier);
        }

        return null;
    }

    @Nullable
    private VirtualFile resolveRelativeImport(@NonNull VirtualFile fromFile, @NonNull String specifier) {
        File baseDir = getBaseDirectory(fromFile);
        if (baseDir == null) return null;

        File target = new File(baseDir, specifier);

        // Exact match
        if (target.isFile()) {
            return VirtualFile.fromFile(target);
        }

        // Extension probing
        for (String ext : EXTENSIONS) {
            File withExt = new File(baseDir, specifier + ext);
            if (withExt.isFile()) {
                return VirtualFile.fromFile(withExt);
            }
        }

        // Node16 / TS ESM .js -> .ts / .tsx / .d.ts mapping
        if (specifier.endsWith(".js") || specifier.endsWith(".jsx")) {
            String bare = specifier.substring(0, specifier.lastIndexOf('.'));
            for (String tsExt : new String[]{".ts", ".tsx", ".d.ts"}) {
                File tsTarget = new File(baseDir, bare + tsExt);
                if (tsTarget.isFile()) {
                    return VirtualFile.fromFile(tsTarget);
                }
            }
        }

        // Directory index resolution
        if (target.isDirectory()) {
            File dirPkgJson = new File(target, "package.json");
            if (dirPkgJson.isFile()) {
                PackageManifest dirManifest = PackageManifestCache.getInstance().getManifest(target);
                if (dirManifest != null) {
                    String entry = dirManifest.resolveEntryPath(".");
                    if (entry != null) {
                        File entryFile = new File(target, entry);
                        if (entryFile.isFile()) return VirtualFile.fromFile(entryFile);
                    }
                }
            }

            for (String idxName : INDEX_NAMES) {
                File idx = new File(target, idxName);
                if (idx.isFile()) {
                    return VirtualFile.fromFile(idx);
                }
            }
        }

        return null;
    }

    @Nullable
    private VirtualFile resolveBarePackageImport(@NonNull VirtualFile fromFile, @NonNull String specifier) {
        PackageCoordinates coords = parsePackageCoordinates(specifier);
        File pkgDir = findPackageDirectory(fromFile, coords.packageName);
        if (pkgDir == null) {
            return null;
        }

        PackageManifest manifest = PackageManifestCache.getInstance().getManifest(pkgDir);
        if (manifest != null) {
            String resolvedRel = manifest.resolveEntryPath(coords.subpath);
            if (resolvedRel != null) {
                File entry = new File(pkgDir, resolvedRel);
                if (entry.isFile()) {
                    return VirtualFile.fromFile(entry);
                }

                // Probe extensions on resolved export path
                for (String ext : EXTENSIONS) {
                    File withExt = new File(pkgDir, resolvedRel + ext);
                    if (withExt.isFile()) {
                        return VirtualFile.fromFile(withExt);
                    }
                }

                if (entry.isDirectory()) {
                    for (String idx : INDEX_NAMES) {
                        File idxFile = new File(entry, idx);
                        if (idxFile.isFile()) return VirtualFile.fromFile(idxFile);
                    }
                }
            }
        }

        // Fallback resolution if manifest or export did not yield a file
        if (coords.subpath == null || coords.subpath.isEmpty()) {
            for (String idx : INDEX_NAMES) {
                File idxFile = new File(pkgDir, idx);
                if (idxFile.isFile()) return VirtualFile.fromFile(idxFile);
            }
        } else {
            File subTarget = new File(pkgDir, coords.subpath);
            if (subTarget.isFile()) return VirtualFile.fromFile(subTarget);
            for (String ext : EXTENSIONS) {
                File withExt = new File(pkgDir, coords.subpath + ext);
                if (withExt.isFile()) return VirtualFile.fromFile(withExt);
            }
            if (subTarget.isDirectory()) {
                for (String idx : INDEX_NAMES) {
                    File idxFile = new File(subTarget, idx);
                    if (idxFile.isFile()) return VirtualFile.fromFile(idxFile);
                }
            }
        }

        return null;
    }

    @Nullable
    private File findPackageDirectory(@NonNull VirtualFile fromFile, @NonNull String packageName) {
        File current = getBaseDirectory(fromFile);
        while (current != null) {
            File candidate = new File(current, "node_modules/" + packageName);
            if (candidate.exists() && candidate.isDirectory()) {
                return candidate;
            }
            current = current.getParentFile();
        }

        File projectRoot = findProjectRoot(fromFile);
        if (projectRoot != null) {
            File candidate = new File(projectRoot, "node_modules/" + packageName);
            if (candidate.exists() && candidate.isDirectory()) {
                return candidate;
            }
        }
        return null;
    }

    @Nullable
    private File findAtTypesDirectory(@NonNull VirtualFile fromFile, @NonNull String packageName) {
        File current = getBaseDirectory(fromFile);
        while (current != null) {
            File candidate = new File(current, "node_modules/@types/" + packageName);
            if (candidate.exists() && candidate.isDirectory()) {
                return candidate;
            }
            current = current.getParentFile();
        }

        File projectRoot = findProjectRoot(fromFile);
        if (projectRoot != null) {
            File candidate = new File(projectRoot, "node_modules/@types/" + packageName);
            if (candidate.exists() && candidate.isDirectory()) {
                return candidate;
            }
        }
        return null;
    }

    @Nullable
    private File findProjectRoot(@NonNull VirtualFile fromFile) {
        File javaFile = fromFile.toJavaFile();
        if (javaFile != null) {
            File root = ProjectRepository.findProjectRoot(javaFile);
            if (root != null) return root;
            return javaFile.getParentFile();
        }
        return null;
    }

    @Nullable
    private File getBaseDirectory(@NonNull VirtualFile fromFile) {
        File javaFile = fromFile.toJavaFile();
        if (javaFile != null) {
            return fromFile.isDirectory() ? javaFile : javaFile.getParentFile();
        }
        VirtualFile parent = fromFile.getParent();
        return parent != null && parent.toJavaFile() != null ? parent.toJavaFile() : null;
    }

    @Nullable
    private static File findAdjacentDts(@NonNull File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String bare = name.substring(0, dot);
            File dts = new File(file.getParentFile(), bare + ".d.ts");
            if (dts.isFile()) return dts;
        }
        return null;
    }

    @NonNull
    private static PackageCoordinates parsePackageCoordinates(@NonNull String specifier) {
        if (specifier.startsWith("@")) {
            int firstSlash = specifier.indexOf('/');
            if (firstSlash > 0) {
                int secondSlash = specifier.indexOf('/', firstSlash + 1);
                if (secondSlash > 0) {
                    return new PackageCoordinates(specifier.substring(0, secondSlash), specifier.substring(secondSlash + 1));
                }
            }
            return new PackageCoordinates(specifier, null);
        } else {
            int slash = specifier.indexOf('/');
            if (slash > 0) {
                return new PackageCoordinates(specifier.substring(0, slash), specifier.substring(slash + 1));
            }
            return new PackageCoordinates(specifier, null);
        }
    }

    private static final class PackageCoordinates {
        final String packageName;
        final String subpath;

        PackageCoordinates(String packageName, String subpath) {
            this.packageName = packageName;
            this.subpath = subpath;
        }
    }
}
