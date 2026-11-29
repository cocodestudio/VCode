package com.cocode.vcode.ide.core.lsp.servers;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Shared pure-Java utilities for in-process LSP servers covering word extraction,
 * URI/file normalization, LSP kind/severity mapping, and document lifecycle lookup.
 */
public final class LspServerSupport {

    private LspServerSupport() {
    }

    public static void applyDidOpen(@Nullable TextDocumentItem document,
                                    String defaultLanguageId,
                                    Map<String, TextSnapshot> openDocs) {
        if (document == null || document.uri == null) {
            return;
        }
        String langId = document.languageId != null ? document.languageId : defaultLanguageId;
        TextSnapshot doc = new TextSnapshot(document.uri, document.version, langId, document.text);
        openDocs.put(document.uri, doc);
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            wis.updateDocument(doc);
        }
    }

    public static void applyDidChange(@Nullable VersionedTextDocumentIdentifier document,
                                      @Nullable List<TextDocumentContentChangeEvent> contentChanges,
                                      String defaultLanguageId,
                                      Map<String, TextSnapshot> openDocs,
                                      @Nullable WorkspaceIndex projectIndex,
                                      boolean preferDocumentStoreSnapshot) {
        if (document == null || document.uri == null || contentChanges == null) {
            return;
        }
        if (preferDocumentStoreSnapshot) {
            TextSnapshot existing = DocumentStore.getInstance().getSnapshot(document.uri);
            if (existing != null) {
                openDocs.put(document.uri, existing);
                WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
                if (wis != null) {
                    wis.updateDocument(existing);
                }
                return;
            }
        }

        TextSnapshot prev = preferDocumentStoreSnapshot
                ? openDocs.get(document.uri)
                : resolveDocument(document.uri, defaultLanguageId, openDocs, projectIndex);
        String currentText = prev != null ? prev.getText() : "";

        for (TextDocumentContentChangeEvent change : contentChanges) {
            if (change.range == null) {
                currentText = change.text != null ? change.text : "";
            } else if (prev != null) {
                int startOffset = prev.toOffset(change.range.start);
                int endOffset = prev.toOffset(change.range.end);
                if (startOffset >= 0 && endOffset >= startOffset && endOffset <= currentText.length()) {
                    currentText = currentText.substring(0, startOffset)
                            + (change.text != null ? change.text : "")
                            + currentText.substring(endOffset);
                } else if (change.text != null) {
                    currentText = change.text;
                }
            } else if (change.text != null) {
                currentText = change.text;
            }
        }

        String langId = (prev != null && !prev.getLanguageId().isEmpty())
                ? prev.getLanguageId()
                : defaultLanguageId;
        TextSnapshot updated = new TextSnapshot(document.uri, document.version, langId, currentText);
        openDocs.put(document.uri, updated);
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            wis.updateDocument(updated);
        }
    }

    public static void applyDidSave(@Nullable TextDocumentIdentifier document,
                                    String defaultLanguageId,
                                    Map<String, TextSnapshot> openDocs,
                                    @Nullable WorkspaceIndex projectIndex) {
        if (document == null || document.uri == null) {
            return;
        }
        TextSnapshot doc = resolveDocument(document.uri, defaultLanguageId, openDocs, projectIndex);
        if (doc != null) {
            WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
            if (wis != null) {
                wis.updateDocument(doc);
            }
        }
    }

    @Nullable
    public static TextSnapshot resolveDocument(@Nullable String uri,
                                               String defaultLanguageId,
                                               Map<String, TextSnapshot> openDocs,
                                               @Nullable WorkspaceIndex projectIndex) {
        if (uri == null) {
            return null;
        }
        TextSnapshot doc = DocumentStore.getInstance().getSnapshot(uri);
        if (doc != null) {
            return doc;
        }
        doc = openDocs.get(uri);
        if (doc != null) {
            return doc;
        }
        if (projectIndex != null) {
            doc = projectIndex.getDocument(uri);
            if (doc != null) {
                return doc;
            }
        }
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        if (wis != null) {
            doc = wis.getDocument(uri);
            if (doc != null) {
                return doc;
            }
        }
        try {
            File file = uriToFile(uri);
            if (file != null && file.exists() && file.isFile()) {
                String text = FileUtils.readFile(file);
                if (text != null) {
                    return new TextSnapshot(uri, 1, defaultLanguageId, text);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String extractWord(@Nullable String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) {
            return "";
        }
        int start = Math.min(offset, text.length() - 1);
        while (start > 0 && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        int end = offset;
        while (end < text.length() && isWordChar(text.charAt(end))) {
            end++;
        }
        return start < end ? text.substring(start, end) : "";
    }

    public static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    public static boolean isSameUri(@Nullable String u1, @Nullable String u2) {
        if (u1 == null || u2 == null) {
            return false;
        }
        if (u1.equals(u2)) {
            return true;
        }
        String c1 = canonicalize(u1);
        String c2 = canonicalize(u2);
        return c1 != null && c1.equals(c2);
    }

    @Nullable
    public static String canonicalize(@Nullable String uri) {
        if (uri == null) {
            return null;
        }
        if (UriNormalizer.isContentUri(uri)) {
            return uri;
        }
        File file = uriToFile(uri);
        if (file != null) {
            try {
                return file.getAbsolutePath();
            } catch (Exception ignored) {
            }
        }
        return uri.startsWith("file://") ? uri.substring(7) : uri;
    }

    @Nullable
    public static File uriToFile(@Nullable String uri) {
        if (uri == null || uri.trim().isEmpty()) {
            return null;
        }
        String path = uri.trim();
        if (path.startsWith("file:///")) {
            path = path.substring(7);
            if (path.length() > 2 && path.charAt(0) == '/'
                    && Character.isLetter(path.charAt(1)) && path.charAt(2) == ':') {
                path = path.substring(1);
            }
        } else if (path.startsWith("file://")) {
            path = path.substring(7);
        }
        return new File(path);
    }

    public static CompletionItemKind mapCompletionKind(@Nullable CompletionItem.Type type) {
        return CompletionItem.mapKind(type);
    }

    public static DiagnosticSeverity mapSeverity(@Nullable Problem.Severity severity) {
        if (severity == null) {
            return DiagnosticSeverity.INFORMATION;
        }
        switch (severity) {
            case ERROR:
                return DiagnosticSeverity.ERROR;
            case WARNING:
                return DiagnosticSeverity.WARNING;
            case INFO:
            default:
                return DiagnosticSeverity.INFORMATION;
        }
    }

    public static LspRange toModelRange(TextSnapshot doc, int startOffset, int endOffset) {
        int len = doc.length();
        int s = Math.max(0, Math.min(startOffset, len));
        int e = Math.max(s, Math.min(endOffset, len));
        return doc.toRange(s, e);
    }
}
