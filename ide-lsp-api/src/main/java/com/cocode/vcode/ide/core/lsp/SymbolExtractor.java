package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Facade delegating AST-driven symbol and index-entry extraction to {@link LanguageHub}
 * and the per-language {@link com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor} SPI.
 */
public final class SymbolExtractor {

    private SymbolExtractor() {
    }

    public static String extractWord(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return "";
        int start = offset;
        while (start > 0 && isIdentChar(text.charAt(start - 1))) {
            start--;
        }
        int end = offset;
        while (end < text.length() && isIdentChar(text.charAt(end))) {
            end++;
        }
        return text.substring(start, end);
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    @NonNull
    public static List<SymbolEntry> extractSymbols(@Nullable TextSnapshot snapshot) {
        if (snapshot == null || snapshot.getText().isEmpty()) {
            return new ArrayList<>();
        }
        return LanguageHub.getInstance().extractSymbols(snapshot);
    }

    @NonNull
    public static List<IndexSymbolEntry> extractIndexEntries(@Nullable TextSnapshot snapshot,
                                                             @Nullable String relativePath,
                                                             int fileId) {
        if (snapshot == null || snapshot.getText().isEmpty()) {
            return Collections.emptyList();
        }
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";
        String uriStr = !snapshot.getUri().isEmpty() ? snapshot.getUri() : rel;
        VfsUri vfsUri = VfsUri.fromPath(uriStr);

        ExtractedFileSymbols bundle = ExtractedFileSymbols.EMPTY;
        String langId = snapshot.getLanguageId();
        boolean isCstLang = "javascript".equals(langId) || "typescript".equals(langId) || "html".equals(langId);
        if (isCstLang && TreeSitterNativePort.Global.get().isAvailable() && !snapshot.getUri().isEmpty()) {
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.getUri(), snapshot, null)) {
                bundle = LanguageHub.getInstance().extractIndexSymbols(vfsUri, rel, snapshot, lease);
            } catch (Throwable ignored) {
            }
        } else {
            bundle = LanguageHub.getInstance().extractIndexSymbols(vfsUri, rel, snapshot, null);
        }

        if (bundle == ExtractedFileSymbols.EMPTY && (langId == null || langId.isEmpty() || "plaintext".equals(langId))) {
            return extractIndexEntries(uriStr, snapshot.getText(), rel, fileId);
        }
        return fileId > 0 ? new ArrayList<>(bundle.entriesWithFileId(fileId)) : new ArrayList<>(bundle.getEntries());
    }

    @NonNull
    public static List<IndexSymbolEntry> extractIndexEntries(@Nullable String fileNameOrPath,
                                                             @Nullable String text,
                                                             @Nullable String relativePath,
                                                             int fileId) {
        if (text == null || text.isEmpty()) {
            return Collections.emptyList();
        }
        String rel = relativePath != null ? relativePath.replace('\\', '/') : "";
        String targetPath = fileNameOrPath != null && !fileNameOrPath.isEmpty() ? fileNameOrPath : rel;
        String langId = targetPath != null && !targetPath.isEmpty()
                ? FileType.fromFileName(targetPath).getLspLanguageId() : "plaintext";
        TextSnapshot snapshot = new TextSnapshot(targetPath != null ? targetPath : "", 0, langId, text);
        ExtractedFileSymbols bundle = LanguageHub.getInstance()
                .extractIndexSymbols(VfsUri.fromPath(snapshot.getUri()), rel, snapshot, null);
        return fileId > 0 ? new ArrayList<>(bundle.entriesWithFileId(fileId)) : new ArrayList<>(bundle.getEntries());
    }

    @NonNull
    public static LspPosition offsetToPosition(@NonNull String text, int offset) {
        return SymbolSyntaxUtils.offsetToPosition(text, offset);
    }
}
