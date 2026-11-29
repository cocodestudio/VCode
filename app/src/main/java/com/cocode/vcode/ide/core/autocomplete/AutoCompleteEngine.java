package com.cocode.vcode.ide.core.autocomplete;

import android.content.Context;

import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Base engine for context-aware code completion.
 * Houses text tracking utilities, fuzzy matching with score-based ranking,
 * token extraction helpers, and asset loading.
 *
 * <p>Fuzzy matching scoring strategy:
 * <ul>
 *   <li>Exact full match → highest score</li>
 *   <li>Prefix match → high score with bonus for start-of-word</li>
 *   <li>Consecutive character run → proportional run-length bonus</li>
 *   <li>CamelCase / word-boundary alignment → bonus per boundary hit</li>
 *   <li>Contains (non-consecutive) → low base score</li>
 * </ul>
 */
public abstract class AutoCompleteEngine {

    /**
     * Maximum number of suggestions shown in the popup.
     */
    protected static final int MAX_SUGGESTIONS = CompletionRanker.DEFAULT_MAX_SUGGESTIONS;

    protected final Context context;
    protected File currentFile;

    public AutoCompleteEngine(Context context) {
        // Guard against memory leaks by capturing the application-wide context reference
        this.context = context != null ? context.getApplicationContext() : null;
    }

    private static boolean isHtmlTagClose(String text, int gtPos) {
        if (gtPos <= 0 || gtPos >= text.length()) return false;
        char prev = text.charAt(gtPos - 1);
        if (prev == ']' || prev == '}' || prev == ')' || prev == '*' || prev == '+' || prev == '^' || prev == '>') {
            return false;
        }
        int i = gtPos - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        if (i < 0) return false;

        if (text.charAt(i) == '/') i--;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        if (i < 0) return false;

        while (i >= 0) {
            char ch = text.charAt(i);
            if (ch == '>') {
                return false;
            }
            if (ch == '<') {
                return true;
            }
            if (ch == '"' || ch == '\'') {
                char quote = ch;
                i--;
                while (i >= 0 && text.charAt(i) != quote) {
                    if (text.charAt(i) == '\n') return false;
                    i--;
                }
                if (i < 0) return false;
                i--;
                continue;
            }
            if (ch == '\n') {
                return false;
            }
            i--;
        }
        return false;
    }

    public void setCurrentFile(File file) {
        this.currentFile = file;
    }

    /**
     * Returns the canonical language identifier used when querying Tree-sitter
     * for CST-backed context checks. Subclasses should override this directly.
     */
    @NonNull
    protected String getLanguageId() {
        if (currentFile != null) {
            FileType ft = FileType.fromFile(currentFile);
            if (ft != null) {
                switch (ft) {
                    case JAVASCRIPT: return "javascript";
                    case TYPESCRIPT: return "typescript";
                    case HTML: return "html";
                    case CSS: return "css";
                    case JSON: return "json";
                    case MARKDOWN: return "markdown";
                    default: break;
                }
            }
        }
        return "plaintext";
    }

    @Nullable
    protected CstLease acquireActiveCstLease(@NonNull String fullText, @NonNull String languageId) {
        if (!NativeTreeSitterBridge.isAvailable()) {
            return null;
        }
        try {
            String uri = (currentFile != null) ? currentFile.getAbsolutePath() : ("virtual://buffer/" + languageId);
            TextSnapshot snapshot = LanguageServiceFacade.getInstance().resolveSnapshot(uri);
            if (snapshot == null || !fullText.equals(snapshot.getText())) {
                snapshot = new TextSnapshot(
                        uri,
                        snapshot != null ? snapshot.getVersion() + 1 : 1,
                        languageId,
                        fullText
                );
            }
            return LanguageServiceFacade.getInstance().acquireCstLease(uri, snapshot, null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    protected ParseResult getActiveParseResult(@NonNull String fullText, @NonNull String languageId) {
        if (!NativeTreeSitterBridge.isAvailable()) {
            return null;
        }
        try {
            String uri = (currentFile != null) ? currentFile.getAbsolutePath() : ("virtual://buffer/" + languageId);
            com.cocode.vcode.ide.core.service.TextSnapshot snapshot =
                    LanguageServiceFacade.getInstance().resolveSnapshot(uri);
            if (snapshot == null || !fullText.equals(snapshot.getText().toString())) {
                snapshot = new com.cocode.vcode.ide.core.service.TextSnapshot(
                        uri,
                        snapshot != null ? snapshot.getVersion() + 1 : 1,
                        languageId,
                        fullText
                );
            }
            return LanguageServiceFacade.getInstance().getOrComputeParseResult(
                    uri,
                    snapshot,
                    null
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    // Text extraction helpers

    /**
     * Returns characters that trigger autocomplete in this language/engine,
     * in addition to standard identifier characters.
     */
    public String getTriggerCharacters() {
        return ".";
    }

    /**
     * Central fallback mapping of trigger characters per file type.
     */
    public static String getTriggerCharacters(FileType fileType) {
        if (fileType == null) return ".";
        LanguageHub hub = LanguageHub.getInstance();
        return hub.getTriggerCharacters(hub.resolveLanguageId(fileType));
    }

    /**
     * Scans the editor text at the specified cursor pointer to compute valid choices.
     * Implemented individually by language-specific engines.
     */
    public abstract List<CompletionItem> getSuggestions(String fullText, int cursorPos);

    /**
     * Traces backward from the current cursor location to extract the current word fragment being typed.
     * Word characters: letters, digits, underscore, hyphen (for CSS), dollar sign (JS).
     *
     * <p>If the character directly before the cursor is not a word character (e.g. '.', ':', '(',
     * '"', ' '), this returns an empty string to enable trigger-character-based completion.
     */
    protected String getWordBeforeCursor(String text, int pos) {
        if (text == null || pos <= 0 || pos > text.length()) return "";

        // If the char directly before cursor is not a word char, there is no typed word fragment.
        // This is what enables trigger characters like '.' and ':' to work correctly.
        if (!isWordChar(text.charAt(pos - 1))) return "";

        int start = pos - 1;
        while (start > 0 && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        return text.substring(start, pos);
    }

    /**
     * Extracts an Emmet abbreviation — alphanumeric characters plus Emmet operator symbols.
     * Handles nested braces/brackets by tracking depth so that text content like {Click me}
     * is properly included.
     */
    protected String getEmmetAbbreviationBeforeCursor(String text, int pos) {
        if (text == null || pos <= 0 || pos > text.length()) return "";
        int start = pos - 1;
        int braceDepth = 0;  // {} depth
        int bracketDepth = 0; // [] depth
        int parenDepth = 0;  // () depth

        // Walk backward, tracking brace/bracket/paren depth
        while (start >= 0) {
            char c = text.charAt(start);

            // Inside braces/brackets/parens, allow any character
            if (braceDepth > 0 || bracketDepth > 0 || parenDepth > 0) {
                if (c == '}') braceDepth++;
                else if (c == '{') {
                    braceDepth--;
                    if (braceDepth < 0) break;
                } else if (c == ']') bracketDepth++;
                else if (c == '[') {
                    bracketDepth--;
                    if (bracketDepth < 0) break;
                } else if (c == ')') parenDepth++;
                else if (c == '(') {
                    parenDepth--;
                    if (parenDepth < 0) break;
                }
                start--;
                continue;
            }

            // Opening delimiters (walking backward, these are "closing" from our perspective)
            if (c == '}') {
                braceDepth++;
                start--;
                continue;
            }
            if (c == ']') {
                bracketDepth++;
                start--;
                continue;
            }
            if (c == ')') {
                parenDepth++;
                start--;
                continue;
            }

            // Standard Emmet characters
            if (c == '>') {
                // Distinguish Emmet child operator '>' from HTML tag closing '>'.
                if (isHtmlTagClose(text, start)) {
                    break;
                }
                // It's an Emmet child operator — include it.
                start--;
            } else if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$'
                    || c == '#' || c == '.' || c == '*' || c == '+'
                    || c == '^' || c == '!' || c == ':') {
                start--;
            } else {
                break;
            }
        }
        return text.substring(start + 1, pos);
    }

    /**
     * Isolates the current text fragment running from the last newline up to the current pointer position.
     */
    protected String getLineBeforeCursor(String text, int pos) {
        if (text == null || pos <= 0 || pos > text.length()) return "";

        int start = pos - 1;
        while (start > 0 && text.charAt(start - 1) != '\n') {
            start--;
        }
        return text.substring(start, pos);
    }

    /**
     * Grabs the nearest non-blank text string directly preceding the current pointer location,
     * skipping through intermediate trailing whitespaces.
     */
    protected String getNonWhitespaceBeforeCursor(String text, int pos) {
        if (text == null || pos <= 0) return "";

        int i = pos - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        if (i < 0) return "";

        int end = i + 1;
        int start = i;
        while (start > 0 && !Character.isWhitespace(text.charAt(start - 1))) start--;
        return text.substring(start, end);
    }

    // Fuzzy filtering and scoring

    private static final int LEX_NORMAL = 0;
    private static final int LEX_SINGLE_QUOTE = 1;
    private static final int LEX_DOUBLE_QUOTE = 2;
    private static final int LEX_BACKTICK = 3;
    private static final int LEX_TEMPLATE_EXPR = 4;

    private static final int COMMENT_NONE = 0;
    private static final int COMMENT_LINE = 1;
    private static final int COMMENT_BLOCK = 2;
    private static final int COMMENT_HTML = 3;

    private static final int FLAG_IN_STRING = 1;
    private static final int FLAG_IN_COMMENT = 2;

    /**
     * Checks if the cursor is inside a string or template literal segment.
     * Queries Tree-sitter first so incomplete or multiline template interpolations
     * ({@code `${|}`}) exit string context accurately while nested strings ({@code `${"|"}`}) stay suppressed.
     */
    protected boolean isInsideStringLiteral(String fullText, int cursorPos) {
        if (fullText == null || cursorPos <= 0) return false;
        int limit = Math.min(cursorPos, fullText.length());

        String langId = getLanguageId();
        if (!"plaintext".equals(langId) && !"markdown".equals(langId)) {
            try (CstLease lease = acquireActiveCstLease(fullText, langId)) {
                Boolean cstResult = CstContextResolver.isInsideStringLiteralFromLease(lease, fullText, limit);
                if (cstResult != null) {
                    return cstResult;
                }
            }
        }

        return (computeLexicalStateFlags(fullText, limit, langId) & FLAG_IN_STRING) != 0;
    }

    /**
     * Checks if the cursor is inside a line comment, block comment, or HTML comment.
     * Prefers Tree-sitter CST node checks when available, falling back to a comment- and
     * template-aware lexical scan across the enclosing window.
     */
    protected boolean isInsideComment(String fullText, int cursorPos) {
        if (fullText == null || cursorPos <= 0) return false;
        int limit = Math.min(cursorPos, fullText.length());

        String langId = getLanguageId();
        if (!"plaintext".equals(langId) && !"markdown".equals(langId)) {
            try (CstLease lease = acquireActiveCstLease(fullText, langId)) {
                Boolean cstResult = CstContextResolver.isInsideCommentFromLease(lease, fullText, limit);
                if (cstResult != null) {
                    return cstResult;
                }
            }
        }

        return (computeLexicalStateFlags(fullText, limit, langId) & FLAG_IN_COMMENT) != 0;
    }

    /**
     * Unified bounded lexical scanner shared by string and comment boundary fallback checks.
     * Keeps comment tracking orthogonal to the quote/template stack so apostrophes inside
     * comments never taint code lines and nested quotes inside {@code ${...}} remain strings.
     */
    private static int computeLexicalStateFlags(@NonNull String text, int limit, @NonNull String langId) {
        int scanStart = Math.max(0, limit - 50000);
        if (scanStart > 0) {
            int nextNl = text.indexOf('\n', scanStart);
            if (nextNl != -1 && nextNl + 1 < limit) {
                scanStart = nextNl + 1;
            }
        }

        boolean isHtml = "html".equals(langId);
        boolean checkSlashComments = !isHtml;
        boolean checkHtmlComments = isHtml || "plaintext".equals(langId);
        boolean inHtmlTag = false;

        int capacity = 32;
        int[] stack = new int[capacity];
        int[] braceDepth = new int[capacity];
        int sp = 0; // stack size; empty => top is LEX_NORMAL
        int comment = COMMENT_NONE;

        for (int i = scanStart; i < limit; i++) {
            char c = text.charAt(i);

            if (comment == COMMENT_LINE) {
                if (c == '\n') {
                    comment = COMMENT_NONE;
                }
                continue;
            }
            if (comment == COMMENT_BLOCK) {
                if (c == '*' && i + 1 < limit && text.charAt(i + 1) == '/') {
                    comment = COMMENT_NONE;
                    i++;
                }
                continue;
            }
            if (comment == COMMENT_HTML) {
                if (c == '-' && i + 2 < limit && text.charAt(i + 1) == '-' && text.charAt(i + 2) == '>') {
                    comment = COMMENT_NONE;
                    i += 2;
                }
                continue;
            }

            int top = sp > 0 ? stack[sp - 1] : LEX_NORMAL;

            if (top == LEX_SINGLE_QUOTE || top == LEX_DOUBLE_QUOTE) {
                if (c == '\\' && i + 1 < limit) {
                    i++;
                    continue;
                }
                if (c == '\n' && !isHtml) {
                    // Unescaped single/double quotes terminate at EOL in JS-family languages so one broken quote doesn't poison subsequent lines.
                    sp--;
                    continue;
                }
                if ((top == LEX_SINGLE_QUOTE && c == '\'') || (top == LEX_DOUBLE_QUOTE && c == '"')) {
                    sp--;
                }
                continue;
            }

            if (top == LEX_BACKTICK) {
                if (c == '\\' && i + 1 < limit) {
                    i++;
                    continue;
                }
                if (c == '`') {
                    sp--;
                    continue;
                }
                if (c == '$' && i + 1 < limit && text.charAt(i + 1) == '{') {
                    if (sp == stack.length) {
                        int[] ns = new int[stack.length * 2];
                        int[] nb = new int[braceDepth.length * 2];
                        System.arraycopy(stack, 0, ns, 0, sp);
                        System.arraycopy(braceDepth, 0, nb, 0, sp);
                        stack = ns;
                        braceDepth = nb;
                    }
                    stack[sp] = LEX_TEMPLATE_EXPR;
                    braceDepth[sp] = 1;
                    sp++;
                    i++;
                }
                continue;
            }

            // Code state: either LEX_NORMAL or LEX_TEMPLATE_EXPR
            if (checkHtmlComments && c == '<' && i + 3 < limit
                    && text.charAt(i + 1) == '!' && text.charAt(i + 2) == '-' && text.charAt(i + 3) == '-') {
                comment = COMMENT_HTML;
                i += 3;
                continue;
            }
            if (isHtml) {
                if (c == '<') {
                    inHtmlTag = true;
                    continue;
                }
                if (c == '>') {
                    inHtmlTag = false;
                    continue;
                }
                if (!inHtmlTag) {
                    continue;
                }
            }
            if (checkSlashComments && c == '/' && i + 1 < limit) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    comment = COMMENT_LINE;
                    i++;
                    continue;
                }
                if (next == '*') {
                    comment = COMMENT_BLOCK;
                    i++;
                    continue;
                }
            }

            if (c == '\'' || c == '"' || c == '`') {
                if (sp == stack.length) {
                    int[] ns = new int[stack.length * 2];
                    int[] nb = new int[braceDepth.length * 2];
                    System.arraycopy(stack, 0, ns, 0, sp);
                    System.arraycopy(braceDepth, 0, nb, 0, sp);
                    stack = ns;
                    braceDepth = nb;
                }
                stack[sp] = (c == '\'') ? LEX_SINGLE_QUOTE : (c == '"' ? LEX_DOUBLE_QUOTE : LEX_BACKTICK);
                braceDepth[sp] = 0;
                sp++;
                continue;
            }

            if (top == LEX_TEMPLATE_EXPR) {
                if (c == '{') {
                    braceDepth[sp - 1]++;
                } else if (c == '}') {
                    braceDepth[sp - 1]--;
                    if (braceDepth[sp - 1] == 0) {
                        sp--;
                    }
                }
            }
        }

        if (comment != COMMENT_NONE) {
            return FLAG_IN_COMMENT;
        }
        int finalTop = sp > 0 ? stack[sp - 1] : LEX_NORMAL;
        if (finalTop == LEX_SINGLE_QUOTE || finalTop == LEX_DOUBLE_QUOTE || finalTop == LEX_BACKTICK) {
            return FLAG_IN_STRING;
        }
        return 0;
    }

    protected List<CompletionItem> fuzzyFilter(List<CompletionItem> all, String prefix) {
        return CompletionRanker.filterAndRank(all, prefix, MAX_SUGGESTIONS);
    }

    public static int computeFuzzyScore(String label, String lowerQuery) {
        return CompletionRanker.computeFuzzyScore(label, lowerQuery);
    }

    // Asset loading helpers

    /**
     * Standard utility to extract and parse string configuration data out of local JSON asset documents.
     */
    protected String loadAssetJson(String assetPath) {
        String data = com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader.readAsset(assetPath);
        if (data != null && !data.isEmpty()) {
            return data;
        }
        if (context != null) {
            try (java.io.InputStream is = context.getAssets().open(assetPath);
                 java.io.BufferedReader reader = new java.io.BufferedReader(
                         new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
                return sb.toString();
            } catch (Exception ignored) {
            }
        }
        // JVM Unit test fallback: read directly from assets directory on disk
        java.io.File file = new java.io.File("app/src/main/assets/" + assetPath);
        if (!file.exists()) {
            file = new java.io.File("src/main/assets/" + assetPath);
        }
        if (file.exists()) {
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(file), java.nio.charset.StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
                return sb.toString();
            } catch (Exception ignored) {
            }
        }
        return "[]";
    }

    /**
     * Standard utility to extract raw text data out of local asset documents, preserving newlines.
     */
    protected String loadAssetText(String assetPath) {
        try (java.io.InputStream is = context.getAssets().open(assetPath);
             java.io.BufferedReader reader = new java.io.BufferedReader(
                     new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    // Character classification

    /**
     * Validates whether a character qualifies as a standard part of code keywords,
     * inclusive of special developer variables like underscore, hyphens (CSS), or $ (JS).
     */
    protected boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$';
    }
}