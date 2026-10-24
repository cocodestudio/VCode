package com.cocode.vcode.ide.core.lsp;

import java.io.File;
import java.io.IOException;

/**
 * Utility for resolving imported module paths to absolute file locations.
 */
public class ModuleResolver {

    /**
     * Resolves a module import path relative to the declaring document.
     *
     * @param docUri     the absolute URI of the document containing the import
     * @param importPath the raw path from the import statement (e.g. "./utils", "../utils/crypto.js")
     * @return the resolved LspLocation with a (0,0) range, or null if not found
     */
    public static LspLocation resolveModulePath(String docUri, String importPath) {
        if (docUri == null || importPath == null) return null;
        String cleanUri = docUri.startsWith("file://") ? docUri.substring(7) : docUri;

        com.cocode.vcode.ide.core.vfs.VirtualFile fromVf = com.cocode.vcode.ide.core.vfs.VirtualFile.fromPath(cleanUri);
        com.cocode.vcode.ide.core.vfs.VirtualFile resolved =
                com.cocode.vcode.ide.core.lsp.resolution.BundlerResolutionProfile.getInstance().resolveImport(fromVf, importPath);
        if (resolved != null && resolved.exists()) {
            File targetFile = resolved.toJavaFile();
            if (targetFile != null) {
                return new LspLocation(normalize(targetFile), new LspRange(0, 0, 0, 0));
            }
            return new LspLocation(resolved.getPath(), new LspRange(0, 0, 0, 0));
        }
        return null;
    }

    private static String normalize(File file) {
        try {
            String path = file.getCanonicalPath();
            String abs = file.getAbsolutePath();
            if (abs.length() >= 2 && abs.charAt(1) == ':' && path.length() >= 2 && path.charAt(1) == ':') {
                if (Character.toLowerCase(abs.charAt(0)) == Character.toLowerCase(path.charAt(0))) {
                    path = abs.charAt(0) + path.substring(1);
                }
            }
            return path;
        } catch (IOException e) {
            return file.getAbsolutePath();
        }
    }
}
