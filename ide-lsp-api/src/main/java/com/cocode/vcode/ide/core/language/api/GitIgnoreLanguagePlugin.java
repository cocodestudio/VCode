package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * Language plugin for {@code .gitignore} files providing repository path completions
 * via {@link PathAutoCompleteEngine}.
 */
public final class GitIgnoreLanguagePlugin implements LanguagePlugin {

    private static final LanguageDescriptor DESCRIPTOR = LanguageDescriptor.builder("gitignore")
            .displayName("Git Ignore")
            .addExtension("gitignore")
            .addExactFileName(".gitignore")
            .lineComment("#")
            .triggerCharacters("/\\.")
            .fileType(FileType.GITIGNORE)
            .build();

    @NonNull
    @Override
    public LanguageDescriptor getDescriptor() {
        return DESCRIPTOR;
    }

    @NonNull
    @Override
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return new GitPatternSyntaxHighlighter(palette, false);
    }

    @Nullable
    @Override
    public CompletionProvider createCompletionProvider() {
        return (snapshot, position, token) -> {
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
            engine.setCurrentFile(new File(snapshot.getUri()));
            List<CompletionItem> items = engine.getSuggestions(fullText, flatCursor);

            if ((token != null && token.isCancelled()) || items == null) {
                return Collections.emptyList();
            }
            return items;
        };
    }
}
