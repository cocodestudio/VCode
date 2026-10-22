package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Language module for gitignore files (.gitignore).
 * Wraps {@link PathAutoCompleteEngine} off the UI thread to provide file and folder
 * path completions without blocking editor rendering.
 */
public final class GitIgnoreLanguageModule implements LanguageModule {

    @NonNull
    @Override
    public String getLanguageId() {
        return "gitignore";
    }

    @NonNull
    @Override
    public List<String> getFileExtensions() {
        return Collections.singletonList("gitignore");
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        registry.registerCompletionProvider(getLanguageId(), (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();

            String fullText = snapshot.getText();
            int flatCursor = snapshot.toOffset(position);
            if (flatCursor <= 0 || flatCursor > fullText.length()) {
                return Collections.emptyList();
            }

            char lastChar = fullText.charAt(flatCursor - 1);
            if (Character.isWhitespace(lastChar)) {
                return Collections.emptyList();
            }

            boolean isPathChar = Character.isLetterOrDigit(lastChar)
                    || lastChar == '/' || lastChar == '.' || lastChar == '_' || lastChar == '-'
                    || lastChar == '!' || lastChar == '*' || lastChar == '$';
            if (!isPathChar) {
                return Collections.emptyList();
            }

            int lineStart = fullText.lastIndexOf('\n', flatCursor - 1);
            lineStart = (lineStart == -1) ? 0 : lineStart + 1;
            String lineBefore = fullText.substring(lineStart, flatCursor);
            if (lineBefore.trim().startsWith("#")) {
                return Collections.emptyList();
            }

            PathAutoCompleteEngine engine = new PathAutoCompleteEngine();
            File currentFile = new File(snapshot.getUri());
            engine.setCurrentFile(currentFile);

            List<com.cocode.vcode.ide.core.model.CompletionItem> items =
                    engine.getSuggestions(fullText, flatCursor);

            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (items == null || items.isEmpty()) return Collections.emptyList();

            List<CompletionItem> out = new ArrayList<>(items.size());
            for (com.cocode.vcode.ide.core.model.CompletionItem ci : items) {
                if (ci == null) continue;
                CompletionItemKind kind = (ci.getType() == com.cocode.vcode.ide.core.model.CompletionItem.Type.FOLDER)
                        ? CompletionItemKind.FOLDER
                        : CompletionItemKind.FILE;

                out.add(new CompletionItem(
                        ci.getLabel(),
                        ci.getEffectiveInsertText(),
                        kind,
                        ci.getDetail()
                ));
            }
            return out;
        });
    }
}
