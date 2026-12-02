package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.lsp.bridge.CompletionTriggerController;
import com.cocode.vcode.ide.core.lsp.bridge.DiagnosticLaneCoordinator;
import com.cocode.vcode.ide.core.lsp.bridge.EditorIntelligenceController;
import com.cocode.vcode.ide.core.lsp.bridge.HoverAndSignatureController;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Compatibility facade preserving the public {@link LspEditorBridge} API while delegating
 * document lifecycle, completion triggering, dual-lane diagnostics, and hover/signature queries
 * to {@link EditorIntelligenceController} and its focused collaborators under {@code core.lsp.bridge}.
 */
public class LspEditorBridge {

    final AtomicInteger docVersion = new AtomicInteger(0);
    private final EditorIntelligenceController intelligenceController =
            new EditorIntelligenceController(this, docVersion);

    public static void resetProjectSession() {
        EditorIntelligenceController.resetProjectSession();
    }

    public static boolean isTriggerChar(char c) {
        return CompletionTriggerController.isTriggerChar(c);
    }

    public static boolean isTriggerSequence(char lastChar, char prevChar) {
        return CompletionTriggerController.isTriggerSequence(lastChar, prevChar);
    }

    public static boolean isPrefixContinuationChar(char c, @Nullable String languageId) {
        return CompletionTriggerController.isPrefixContinuationChar(c, languageId);
    }

    public static boolean isIdentifierChar(char c) {
        return CompletionTriggerController.isIdentifierChar(c);
    }

    public static boolean isIdentifierChar(char c, @Nullable String languageId) {
        return CompletionTriggerController.isIdentifierChar(c, languageId);
    }

    public static List<CodeAction> getCodeActionsForProblem(Problem problem, EditorHost editor) {
        return DiagnosticLaneCoordinator.getCodeActionsForProblem(problem, editor);
    }

    public static boolean hasCodeActionsForProblem(Problem problem, EditorHost editor) {
        return DiagnosticLaneCoordinator.hasCodeActionsForProblem(problem, editor);
    }

    public EditorIntelligenceController getIntelligenceController() {
        return intelligenceController;
    }

    public void scheduleCompletion() {
        intelligenceController.getCompletionController().scheduleCompletion();
    }

    public void scheduleCompletion(long customDebounceMs) {
        intelligenceController.getCompletionController().scheduleCompletion(customDebounceMs);
    }

    public void cancelPendingCompletion() {
        intelligenceController.getCompletionController().cancelPendingCompletion();
    }

    public void setEditorCallback(EditorBridgeCallback callback) {
        intelligenceController.setEditorCallback(callback);
    }

    public boolean isLspActive() {
        return intelligenceController.isLspActive();
    }

    public void attach(EditorHost codeEditor) {
        intelligenceController.attach(codeEditor);
    }

    public void setDiagnosticsEnabled(boolean enabled) {
        intelligenceController.getDiagnosticCoordinator().setDiagnosticsEnabled(enabled);
    }

    public void setFile(File file) {
        intelligenceController.setFile(file);
    }

    public void clearContentSyncPending() {
        intelligenceController.clearContentSyncPending();
    }

    public void onExternalContentReloaded() {
        intelligenceController.onExternalContentReloaded();
    }

    public void onExternalFileDeleted() {
        intelligenceController.onExternalFileDeleted();
    }

    public void flushPendingChangesSync() {
        intelligenceController.flushPendingChangesSync();
    }

    public void requestCompletion(LspCallback<List<CompletionItem>> callback) {
        intelligenceController.getCompletionController().requestCompletion(callback);
    }

    public void performCompletion() {
        intelligenceController.getCompletionController().performCompletion();
    }

    public void requestCompletion(int cursorLine, int cursorCol) {
        intelligenceController.getCompletionController().requestCompletion(cursorLine, cursorCol);
    }

    public void performDefinitionJump(LspCallback<LspLocation> callback) {
        intelligenceController.getHoverAndSignatureController().requestDefinition(callback);
    }

    public void requestDefinition(LspCallback<LspLocation> callback) {
        intelligenceController.getHoverAndSignatureController().requestDefinition(callback);
    }

    public void requestReferences(LspCallback<List<LspLocation>> callback) {
        intelligenceController.getHoverAndSignatureController().requestReferences(callback);
    }

    public void requestRename(LspCallback<List<LspLocation>> callback) {
        intelligenceController.getHoverAndSignatureController().requestRename(callback);
    }

    public void performHover(LspCallback<Hover> callback) {
        intelligenceController.getHoverAndSignatureController().requestHover(callback);
    }

    public void requestHover(LspCallback<Hover> callback) {
        intelligenceController.getHoverAndSignatureController().requestHover(callback);
    }

    public void requestSignatureHelp(LspCallback<SignatureHelp> callback) {
        intelligenceController.getHoverAndSignatureController().requestSignatureHelp(callback);
    }

    public void requestFormatting(LspCallback<List<TextEdit>> callback) {
        intelligenceController.getHoverAndSignatureController().requestFormatting(callback);
    }

    public void requestRangeFormatting(LspRange range,
                                       LspCallback<List<TextEdit>> callback) {
        intelligenceController.getHoverAndSignatureController().requestRangeFormatting(range, callback);
    }

    public void detach() {
        intelligenceController.detach();
    }

    public void reset() {
        intelligenceController.reset();
    }

    public void notifyFileSaved(File savedFile) {
        intelligenceController.notifyFileSaved(savedFile);
    }

    public File getCurrentFile() {
        return intelligenceController.getCurrentFile();
    }

    CancellationToken getActiveCompletionToken() {
        return intelligenceController.getCompletionController().getActiveCompletionToken();
    }

    TextSnapshot buildSnapshot() {
        return intelligenceController.buildSnapshot();
    }

    TextSnapshot getCachedSnapshotDoc() {
        return intelligenceController.getCachedSnapshotDoc();
    }

    int getLastSnapshotVersion() {
        return intelligenceController.getLastSnapshotVersion();
    }
}
