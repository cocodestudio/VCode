package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.css.CssSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.JsSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.ts.TsSyntaxHighlighter;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Syntax highlighter for HTML documents, including embedded CSS and JavaScript.
 */
public class HtmlSyntaxHighlighter extends SyntaxHighlighter {

    private static final int STATE_NORMAL = 0;
    private static final int STATE_COMMENT = 1;
    private static final int STATE_TAG = 2;
    private static final int STATE_STRING_DOUBLE = 3;
    private static final int STATE_STRING_SINGLE = 4;
    private static final int STATE_STYLE_CONTENT = 5;
    private static final int STATE_SCRIPT_CONTENT = 6;
    private static final int STATE_TAG_PENDING_STYLE = 7;
    private static final int STATE_TAG_PENDING_SCRIPT = 8;
    private static final int STATE_STRING_DOUBLE_PENDING_STYLE = 9;
    private static final int STATE_STRING_SINGLE_PENDING_STYLE = 10;
    private static final int STATE_STRING_DOUBLE_PENDING_SCRIPT = 11;
    private static final int STATE_STRING_SINGLE_PENDING_SCRIPT = 12;
    private static final int STATE_STRING_DOUBLE_EVENT = 13;
    private static final int STATE_STRING_SINGLE_EVENT = 14;
    private static final int STATE_TAG_PENDING_EVENT_VALUE = 15;
    private static final int STATE_TAG_PENDING_STYLE_VALUE = 16;
    private static final int STATE_STRING_DOUBLE_STYLE = 17;
    private static final int STATE_STRING_SINGLE_STYLE = 18;
    private static final int STATE_CDATA = 19;
    private static final int STATE_SCRIPT_TS_CONTENT = 20;
    private static final int STATE_TAG_PENDING_SCRIPT_TS = 21;
    private static final int STATE_STRING_DOUBLE_PENDING_SCRIPT_TS = 22;
    private static final int STATE_STRING_SINGLE_PENDING_SCRIPT_TS = 23;
    private final int colorTag;
    private final int colorAttribute;
    private final int colorValue;
    private final int colorBracket;
    private final int colorHtmlComment;
    private final int colorJsIdentifier;
    private final CssSyntaxHighlighter cssHighlighter;
    private final JsSyntaxHighlighter jsHighlighter;
    private final TsSyntaxHighlighter tsHighlighter;

    private final Object stateMetaLock = new Object();
    private final Object stateComputeLock = new Object();
    private int[] lineEndStates = new int[0];
    private Content trackedContent;
    private ContentChangeListener stateListener;
    private long trackedVersion = -1L;
    private int validUpToLine = -1;
    private int previousValidUpToLine = -1;
    private boolean singleLineEdit = false;
    private boolean hasUnresolvedMultiLineEdit = false;
    private int editedEndLine = -1;

    public HtmlSyntaxHighlighter() {
        this(SyntaxColorPalette.Global.get());
    }

    public HtmlSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        colorTag = getColor(SyntaxColorPalette.COLOR_HTML_TAG);
        colorAttribute = getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
        colorValue = getColor(SyntaxColorPalette.COLOR_HTML_VALUE);
        colorBracket = getColor(SyntaxColorPalette.COLOR_HTML_BRACKET);
        colorHtmlComment = getColor(SyntaxColorPalette.COLOR_COMMENT);
        colorJsIdentifier = getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
        cssHighlighter = new CssSyntaxHighlighter(this.palette);
        jsHighlighter = new JsSyntaxHighlighter(this.palette);
        tsHighlighter = new TsSyntaxHighlighter(this.palette);
    }

    protected HtmlSyntaxHighlighter(Void unusedForTest) {
        super((Void) null);
        this.colorTag = 0;
        this.colorAttribute = 0;
        this.colorValue = 0;
        this.colorBracket = 0;
        this.colorHtmlComment = 0;
        this.colorJsIdentifier = 0;
        this.cssHighlighter = CssSyntaxHighlighter.forTest();
        this.jsHighlighter = JsSyntaxHighlighter.forTest();
        this.tsHighlighter = TsSyntaxHighlighter.forTest();
    }

    protected HtmlSyntaxHighlighter(int tag, int attribute, int value, int bracket, int comment) {
        this(tag, attribute, value, bracket, comment, bracket);
    }

    protected HtmlSyntaxHighlighter(int tag, int attribute, int value, int bracket, int comment, int jsIdentifier) {
        super(comment, value, 0, value, 0);
        this.colorTag = tag;
        this.colorAttribute = attribute;
        this.colorValue = value;
        this.colorBracket = bracket;
        this.colorHtmlComment = comment;
        this.colorJsIdentifier = jsIdentifier;
        this.cssHighlighter = CssSyntaxHighlighter.forTestWithColors(comment, tag, attribute, value, tag, bracket);
        this.jsHighlighter = JsSyntaxHighlighter.forTestWithColors(comment, value, tag, value, attribute, tag, bracket);
        this.tsHighlighter = TsSyntaxHighlighter.forTestWithColors(comment, value, tag, value, attribute, tag, bracket);
    }

    public static HtmlSyntaxHighlighter forTest() {
        return new HtmlSyntaxHighlighter((Void) null);
    }

    public static HtmlSyntaxHighlighter forTestWithColors(int tag, int attribute, int value, int bracket, int comment) {
        return new HtmlSyntaxHighlighter(tag, attribute, value, bracket, comment, bracket);
    }

    public static HtmlSyntaxHighlighter forTestWithColors(int tag, int attribute, int value, int bracket, int comment, int jsIdentifier) {
        return new HtmlSyntaxHighlighter(tag, attribute, value, bracket, comment, jsIdentifier);
    }

    private static int outerState(int combined) {
        return combined & 0x1F;
    }

    private static int innerState(int combined) {
        return combined >>> 5;
    }

    private static int pack(int outer, int inner) {
        return (inner << 5) | (outer & 0x1F);
    }

    private static boolean isStyleAttribute(CharSequence s, int start, int end) {
        return (end - start) == 5 && equalsIgnoreCaseSeq(s, start, "style");
    }

    private static boolean equalsIgnoreCaseSeq(CharSequence s, int start, String target) {
        for (int k = 0; k < target.length(); k++) {
            if (Character.toLowerCase(s.charAt(start + k)) != target.charAt(k)) return false;
        }
        return true;
    }

    private int findEmbeddedCloseTag(String lineStr, int from, String needle, boolean isStyle, int startInnerState) {
        int searchFrom = from;
        int len = lineStr.length();
        while (searchFrom < len) {
            int idx = indexOfIgnoreCase(lineStr, needle, searchFrom);
            if (idx == -1) {
                return -1;
            }
            if (isStyle) {
                int endState = cssHighlighter.computeEndState(new ContentLine(lineStr.substring(from, idx)), startInnerState);
                boolean inComment = (endState & 2) != 0;
                boolean inString = (endState & ((1 << 13) | (1 << 14))) != 0;
                if (!inComment && !inString) {
                    return idx;
                }
            } else {
                String prefix = lineStr.substring(from, idx);
                if (!hasActiveLineCommentInJs(prefix, startInnerState)) {
                    int endState = jsHighlighter.computeEndState(new ContentLine(prefix), startInnerState);
                    int mode = JsSyntaxHighlighter.getMode(endState);
                    if (mode != JsSyntaxHighlighter.STATE_BLOCK_COMMENT
                            && mode != JsSyntaxHighlighter.STATE_STRING_DOUBLE
                            && mode != JsSyntaxHighlighter.STATE_STRING_SINGLE
                            && mode != JsSyntaxHighlighter.STATE_TEMPLATE_LITERAL) {
                        return idx;
                    }
                }
            }
            searchFrom = idx + needle.length();
        }
        return -1;
    }

    private boolean hasActiveLineCommentInJs(String s, int startState) {
        int mode = JsSyntaxHighlighter.getMode(startState);
        int len = s.length();
        int i = 0;
        while (i < len) {
            char c = s.charAt(i);
            if (mode == JsSyntaxHighlighter.STATE_BLOCK_COMMENT) {
                int end = s.indexOf("*/", i);
                if (end == -1) return false;
                mode = JsSyntaxHighlighter.STATE_NORMAL;
                i = end + 2;
                continue;
            }
            if (mode == JsSyntaxHighlighter.STATE_STRING_DOUBLE || mode == JsSyntaxHighlighter.STATE_STRING_SINGLE) {
                char q = (mode == JsSyntaxHighlighter.STATE_STRING_DOUBLE) ? '"' : '\'';
                if (c == '\\') { i += 2; continue; }
                if (c == q) mode = JsSyntaxHighlighter.STATE_NORMAL;
                i++;
                continue;
            }
            if (mode == JsSyntaxHighlighter.STATE_TEMPLATE_LITERAL) {
                if (c == '\\') { i += 2; continue; }
                if (c == '`') mode = JsSyntaxHighlighter.STATE_NORMAL;
                i++;
                continue;
            }
            if (c == '/' && i + 1 < len) {
                if (s.charAt(i + 1) == '/') return true;
                if (s.charAt(i + 1) == '*') { mode = JsSyntaxHighlighter.STATE_BLOCK_COMMENT; i += 2; continue; }
            } else if (c == '"') {
                mode = JsSyntaxHighlighter.STATE_STRING_DOUBLE;
            } else if (c == '\'') {
                mode = JsSyntaxHighlighter.STATE_STRING_SINGLE;
            } else if (c == '`') {
                mode = JsSyntaxHighlighter.STATE_TEMPLATE_LITERAL;
            }
            i++;
        }
        return false;
    }

    private void emitEmbeddedAttrTokens(List<HighlightToken> tokens, String lineStr, int lineIndex,
                                        int valStart, int valEnd, boolean isEvent, boolean isStyle) {
        if (valEnd <= valStart) return;
        if (isEvent) {
            List<HighlightToken> jsTokens = jsHighlighter.tokenizeLine(lineStr.substring(valStart, valEnd), lineIndex, 0);
            for (HighlightToken t : jsTokens) {
                t.startCol += valStart;
                t.endCol += valStart;
                tokens.add(t);
            }
        } else if (isStyle) {
            // bracketDepth = 1 (bits 0 and 5) puts CssSyntaxHighlighter in property: value declaration mode.
            List<HighlightToken> cssTokens = cssHighlighter.tokenizeLine(lineStr.substring(valStart, valEnd), lineIndex, 1 | (1 << 5));
            for (HighlightToken t : cssTokens) {
                t.startCol += valStart;
                t.endCol += valStart;
                tokens.add(t);
            }
        } else {
            tokens.add(new HighlightToken(lineIndex, valStart, valEnd, colorValue, false));
        }
    }

    public static boolean isEventAttribute(String name) {
        if (name == null) return false;
        return isEventAttribute(name, 0, name.length());
    }

    public static boolean isEventAttribute(CharSequence s, int start, int end) {
        int len = end - start;
        if (len <= 2) return false;
        char c0 = s.charAt(start);
        char c1 = s.charAt(start + 1);
        if ((c0 == 'o' || c0 == 'O') && (c1 == 'n' || c1 == 'N')) {
            char c2 = s.charAt(start + 2);
            return (c2 >= 'a' && c2 <= 'z') || (c2 >= 'A' && c2 <= 'Z');
        }
        return false;
    }

    private static int stringState(int tagOuter, boolean isDouble) {
        if (tagOuter == STATE_TAG_PENDING_STYLE)
            return isDouble ? STATE_STRING_DOUBLE_PENDING_STYLE : STATE_STRING_SINGLE_PENDING_STYLE;
        if (tagOuter == STATE_TAG_PENDING_SCRIPT)
            return isDouble ? STATE_STRING_DOUBLE_PENDING_SCRIPT : STATE_STRING_SINGLE_PENDING_SCRIPT;
        if (tagOuter == STATE_TAG_PENDING_SCRIPT_TS)
            return isDouble ? STATE_STRING_DOUBLE_PENDING_SCRIPT_TS : STATE_STRING_SINGLE_PENDING_SCRIPT_TS;
        return isDouble ? STATE_STRING_DOUBLE : STATE_STRING_SINGLE;
    }

    private static int tagReturnState(int stringOuter) {
        switch (stringOuter) {
            case STATE_STRING_DOUBLE_PENDING_STYLE:
            case STATE_STRING_SINGLE_PENDING_STYLE:
                return STATE_TAG_PENDING_STYLE;
            case STATE_STRING_DOUBLE_PENDING_SCRIPT:
            case STATE_STRING_SINGLE_PENDING_SCRIPT:
                return STATE_TAG_PENDING_SCRIPT;
            case STATE_STRING_DOUBLE_PENDING_SCRIPT_TS:
            case STATE_STRING_SINGLE_PENDING_SCRIPT_TS:
                return STATE_TAG_PENDING_SCRIPT_TS;
            case STATE_STRING_DOUBLE_EVENT:
            case STATE_STRING_SINGLE_EVENT:
            case STATE_STRING_DOUBLE_STYLE:
            case STATE_STRING_SINGLE_STYLE:
                return STATE_TAG;
            default:
                return STATE_TAG;
        }
    }

    private static boolean isScriptLangOrTypeAttribute(CharSequence s, int start, int end) {
        int len = end - start;
        return len == 4 && (equalsIgnoreCaseSeq(s, start, "lang") || equalsIgnoreCaseSeq(s, start, "type"));
    }

    private static boolean isTsScriptValue(CharSequence s, int start, int end) {
        int len = end - start;
        if (len == 2) return equalsIgnoreCaseSeq(s, start, "ts");
        if (len == 3) return equalsIgnoreCaseSeq(s, start, "tsx");
        if (len == 10) return equalsIgnoreCaseSeq(s, start, "typescript");
        if (len == 15) return equalsIgnoreCaseSeq(s, start, "text/typescript");
        if (len == 22) return equalsIgnoreCaseSeq(s, start, "application/typescript");
        return false;
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int from) {
        int hLen = haystack.length();
        int nLen = needle.length();
        for (int i = Math.max(0, from); i <= hLen - nLen; i++) {
            boolean match = true;
            for (int j = 0; j < nLen; j++) {
                if (Character.toLowerCase(haystack.charAt(i + j)) != needle.charAt(j)) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    private static int indexOfIgnoreCase(ContentLine line, String needle, int from, int len) {
        int nLen = needle.length();
        for (int i = Math.max(0, from); i <= len - nLen; i++) {
            boolean match = true;
            for (int k = 0; k < nLen; k++) {
                if (Character.toLowerCase(line.charAt(i + k)) != needle.charAt(k)) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    private static boolean equalsIgnoreCaseAt(ContentLine line, int start, String word) {
        for (int k = 0; k < word.length(); k++) {
            if (Character.toLowerCase(line.charAt(start + k)) != word.charAt(k)) return false;
        }
        return true;
    }

    @Override
    public void setContent(Content content) {
        super.setContent(content);
        attachStateListener(content);
    }

    @Override
    public void highlightViewport(Content content, int startLine, int endLine) {
        if (content == null) return;
        synchronized (stateComputeLock) {
            attachStateListener(content);

            int lineCount = content.lineCount();
            int safeStart = Math.max(0, startLine);
            int safeEnd = Math.min(lineCount - 1, endLine);
            if (safeStart > safeEnd) return;

            ensureStatesUpTo(content, safeStart - 1, lineCount);
            int state = (safeStart > 0) ? getCachedLineEndState(safeStart - 1) : STATE_NORMAL;

            for (int i = safeStart; i <= safeEnd; i++) {
                ContentLine line = content.getLine(i);
                if (line.getTokens() == null || line.isTokensDirty() || line.getTokenizerStartState() != state) {
                    line.setTokenizerStartState(state);
                    line.setTokens(tokenizeLine(line.toLineString(), i, state));
                    line.setTokenizerEndState(lastLineState);
                }
                state = line.getTokenizerEndState();
                storeLineEndState(content, i, state, lineCount);
            }

            synchronized (stateMetaLock) {
                if (trackedContent == content && validUpToLine >= editedEndLine) {
                    hasUnresolvedMultiLineEdit = false;
                    singleLineEdit = false;
                    editedEndLine = -1;
                    previousValidUpToLine = validUpToLine;
                }
            }
        }
    }

    @Override
    public List<HighlightToken> highlightLines(Content content, int startLine, int endLine) {
        if (content == null) return new ArrayList<>();
        synchronized (stateComputeLock) {
            attachStateListener(content);

            int lineCount = content.lineCount();
            int safeStart = Math.max(0, startLine);
            int safeEnd = Math.min(lineCount - 1, endLine);
            if (safeStart > safeEnd) return new ArrayList<>();

            ensureStatesUpTo(content, safeStart - 1, lineCount);
            int state = (safeStart > 0) ? getCachedLineEndState(safeStart - 1) : STATE_NORMAL;

            List<HighlightToken> allTokens = new ArrayList<>();
            for (int i = safeStart; i <= safeEnd; i++) {
                ContentLine line = content.getLine(i);
                line.setTokenizerStartState(state);
                List<HighlightToken> lineTokens = tokenizeLine(line.toLineString(), i, state);
                allTokens.addAll(lineTokens);
                line.setTokenizerEndState(lastLineState);
                state = lastLineState;
                storeLineEndState(content, i, state, lineCount);
            }

            synchronized (stateMetaLock) {
                if (trackedContent == content && validUpToLine >= editedEndLine) {
                    hasUnresolvedMultiLineEdit = false;
                    singleLineEdit = false;
                    editedEndLine = -1;
                    previousValidUpToLine = validUpToLine;
                }
            }
            return allTokens;
        }
    }

    private static boolean containsNewline(CharSequence cs) {
        if (cs == null) return false;
        int len = cs.length();
        for (int i = 0; i < len; i++) {
            if (cs.charAt(i) == '\n') return true;
        }
        return false;
    }

    private void attachStateListener(Content content) {
        if (content == null) return;
        synchronized (stateMetaLock) {
            long version = content.getVersion();
            if (trackedContent == content) {
                if (version != trackedVersion) {
                    validUpToLine = -1;
                    previousValidUpToLine = -1;
                    singleLineEdit = false;
                    hasUnresolvedMultiLineEdit = false;
                    editedEndLine = -1;
                    trackedVersion = version;
                }
                ensureLineEndStatesCapacityLocked(content.lineCount());
                return;
            }
            if (trackedContent != null && stateListener != null) {
                trackedContent.removeChangeListener(stateListener);
            }
            trackedContent = content;
            trackedVersion = version;
            validUpToLine = -1;
            previousValidUpToLine = -1;
            singleLineEdit = false;
            hasUnresolvedMultiLineEdit = false;
            editedEndLine = -1;
            ensureLineEndStatesCapacityLocked(content.lineCount());
            final WeakReference<HtmlSyntaxHighlighter> weakSelf = new WeakReference<>(this);
            stateListener = new ContentChangeListener() {
                @Override
                public void onInsert(int line, int column, CharSequence inserted) {
                    HtmlSyntaxHighlighter self = weakSelf.get();
                    if (self != null) {
                        boolean singleLine = !containsNewline(inserted);
                        self.onContentMutated(content, line, line, singleLine);
                    }
                }

                @Override
                public void onDelete(int startLine, int startColumn, int endLine, int endColumn) {
                    HtmlSyntaxHighlighter self = weakSelf.get();
                    if (self != null) {
                        boolean singleLine = (startLine == endLine);
                        self.onContentMutated(content, startLine, endLine, singleLine);
                    }
                }
            };
            content.addChangeListener(stateListener);
        }
    }

    private void invalidateStatesFrom(int editedStartLine, int editedEndLineParam, boolean singleLine) {
        if (!singleLine || editedStartLine != editedEndLineParam) {
            hasUnresolvedMultiLineEdit = true;
            singleLineEdit = false;
            validUpToLine = Math.min(validUpToLine, editedStartLine - 1);
            previousValidUpToLine = validUpToLine;
            editedEndLine = -1;
        } else {
            previousValidUpToLine = Math.max(previousValidUpToLine, validUpToLine);
            validUpToLine = Math.min(validUpToLine, editedStartLine - 1);
            editedEndLine = (editedEndLine < 0) ? editedStartLine : Math.max(editedEndLine, editedStartLine);
            singleLineEdit = !hasUnresolvedMultiLineEdit;
        }
    }

    private void onContentMutated(Content content, int startLine, int endLine, boolean singleLine) {
        synchronized (stateMetaLock) {
            if (trackedContent != content) return;
            long version = content.getVersion();
            if (version == trackedVersion + 1 || version == trackedVersion) {
                invalidateStatesFrom(startLine, endLine, singleLine);
            } else {
                validUpToLine = -1;
                previousValidUpToLine = -1;
                singleLineEdit = false;
                hasUnresolvedMultiLineEdit = false;
                editedEndLine = -1;
            }
            trackedVersion = version;
        }
    }

    private void ensureLineEndStatesCapacityLocked(int lineCount) {
        if (lineEndStates.length < lineCount) {
            int newCap = Math.max(lineCount, Math.max(64, lineEndStates.length * 2));
            lineEndStates = Arrays.copyOf(lineEndStates, newCap);
        }
    }

    private int getCachedLineEndState(int line) {
        synchronized (stateMetaLock) {
            if (line < 0 || line >= lineEndStates.length) return STATE_NORMAL;
            return lineEndStates[line];
        }
    }

    private void storeLineEndState(Content content, int line, int endState, int lineCount) {
        synchronized (stateMetaLock) {
            if (trackedContent != content || line < 0) return;
            ensureLineEndStatesCapacityLocked(lineCount);
            lineEndStates[line] = endState;
            if (line == validUpToLine + 1) {
                validUpToLine = line;
            } else if (line <= validUpToLine) {
                // Already within contiguous valid range
            }
        }
    }

    private void ensureStatesUpTo(Content content, int targetLine, int lineCount) {
        if (targetLine < 0) return;
        int startFrom;
        int state;
        int prevValid;
        int editEnd;
        boolean isSingleLine;

        synchronized (stateMetaLock) {
            ensureLineEndStatesCapacityLocked(lineCount);
            if (validUpToLine >= targetLine) {
                return;
            }
            startFrom = Math.max(0, validUpToLine + 1);
            state = (startFrom > 0) ? lineEndStates[startFrom - 1] : STATE_NORMAL;
            prevValid = previousValidUpToLine;
            editEnd = editedEndLine;
            isSingleLine = singleLineEdit;
        }

        for (int i = startFrom; i <= targetLine && i < lineCount; i++) {
            ContentLine line = content.getLine(i);
            line.setTokenizerStartState(state);
            state = computeEndState(line, state);
            line.setTokenizerEndState(state);

            synchronized (stateMetaLock) {
                if (trackedContent != content) return;
                ensureLineEndStatesCapacityLocked(lineCount);
                int oldState = lineEndStates[i];
                lineEndStates[i] = state;
                if (i == validUpToLine + 1) {
                    validUpToLine = i;
                }

                // If this single-line edit did not alter the tokenizer end state at line i
                // (or if state converged back to previous state at or past the edited line),
                // subsequent lines remain valid and untouched. We can skip re-scanning them.
                if (isSingleLine && i >= editEnd && i < prevValid && state == oldState) {
                    validUpToLine = Math.max(validUpToLine, Math.min(prevValid, lineCount - 1));
                    singleLineEdit = false;
                    previousValidUpToLine = validUpToLine;
                    editedEndLine = -1;
                    hasUnresolvedMultiLineEdit = false;
                    if (validUpToLine >= targetLine) {
                        break;
                    }
                    i = validUpToLine;
                    state = lineEndStates[i];
                }
            }
        }

        synchronized (stateMetaLock) {
            if (validUpToLine >= targetLine && validUpToLine >= editedEndLine) {
                hasUnresolvedMultiLineEdit = false;
                singleLineEdit = false;
                editedEndLine = -1;
                previousValidUpToLine = validUpToLine;
            } else if (validUpToLine >= prevValid) {
                singleLineEdit = false;
                previousValidUpToLine = -1;
                editedEndLine = -1;
            }
        }
    }

    @VisibleForTesting
    int getValidUpToLineForTesting() {
        synchronized (stateMetaLock) {
            return validUpToLine;
        }
    }

    @VisibleForTesting
    boolean hasUnresolvedMultiLineEditForTesting() {
        synchronized (stateMetaLock) {
            return hasUnresolvedMultiLineEdit;
        }
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        int outer = outerState(startState);
        int inner = innerState(startState);
        boolean isPendingEventAttr = false;
        boolean isPendingStyleAttr = false;
        boolean isPendingScriptLangAttr = false;
        boolean isPendingEventValue = (outer == STATE_TAG_PENDING_EVENT_VALUE);
        boolean isPendingStyleValue = (outer == STATE_TAG_PENDING_STYLE_VALUE);
        boolean isPendingScriptLangValue = false;
        if (outer == STATE_TAG_PENDING_EVENT_VALUE || outer == STATE_TAG_PENDING_STYLE_VALUE) {
            outer = STATE_TAG;
        }
        int i = 0;
        boolean isFirstWord = false;
        boolean isClosingTag = false;

        while (i < len) {

            if (outer == STATE_STYLE_CONTENT || outer == STATE_SCRIPT_CONTENT || outer == STATE_SCRIPT_TS_CONTENT) {
                boolean isStyle = (outer == STATE_STYLE_CONTENT);
                boolean isTsScript = (outer == STATE_SCRIPT_TS_CONTENT);
                String needle = isStyle ? "</style" : "</script";
                int closeIdx = findEmbeddedCloseTag(lineStr, i, needle, isStyle, inner);
                int contentEnd = (closeIdx == -1) ? len : closeIdx;
                if (contentEnd > i) {
                    SyntaxHighlighter embedded = isStyle ? cssHighlighter : (isTsScript ? tsHighlighter : jsHighlighter);
                    List<HighlightToken> embeddedTokens = embedded.tokenizeLine(lineStr.substring(i, contentEnd), lineIndex, inner);
                    for (HighlightToken t : embeddedTokens) {
                        t.startCol += i;
                        t.endCol += i;
                        tokens.add(t);
                    }
                    inner = embedded.getLastLineState();
                }
                if (closeIdx == -1) {
                    i = len;
                } else {
                    i = closeIdx;
                    outer = STATE_NORMAL;
                    inner = 0;
                }
                continue;
            }

            char c = lineStr.charAt(i);

            if (outer == STATE_CDATA) {
                int cdataEnd = lineStr.indexOf("]]>", i);
                if (cdataEnd != -1) {
                    if (cdataEnd > i) {
                        tokens.add(new HighlightToken(lineIndex, i, cdataEnd, colorValue, false));
                    }
                    tokens.add(new HighlightToken(lineIndex, cdataEnd, cdataEnd + 3, colorBracket, false));
                    i = cdataEnd + 3;
                    outer = STATE_NORMAL;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorValue, false));
                    i = len;
                }
                continue;
            }

            if (outer == STATE_COMMENT) {
                int commentEnd = lineStr.indexOf("-->", i);
                if (commentEnd != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, commentEnd + 3, colorHtmlComment, false));
                    i = commentEnd + 3;
                    outer = STATE_NORMAL;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorHtmlComment, false));
                    i = len;
                }
                continue;
            }

            if (outer == STATE_STRING_DOUBLE || outer == STATE_STRING_SINGLE
                    || outer == STATE_STRING_DOUBLE_PENDING_STYLE || outer == STATE_STRING_SINGLE_PENDING_STYLE
                    || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT || outer == STATE_STRING_SINGLE_PENDING_SCRIPT
                    || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT_TS || outer == STATE_STRING_SINGLE_PENDING_SCRIPT_TS
                    || outer == STATE_STRING_DOUBLE_EVENT || outer == STATE_STRING_SINGLE_EVENT
                    || outer == STATE_STRING_DOUBLE_STYLE || outer == STATE_STRING_SINGLE_STYLE) {
                boolean isDouble = (outer == STATE_STRING_DOUBLE || outer == STATE_STRING_DOUBLE_PENDING_STYLE
                        || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT_TS
                        || outer == STATE_STRING_DOUBLE_EVENT || outer == STATE_STRING_DOUBLE_STYLE);
                boolean isEvent = (outer == STATE_STRING_DOUBLE_EVENT || outer == STATE_STRING_SINGLE_EVENT);
                boolean isStyleAttr = (outer == STATE_STRING_DOUBLE_STYLE || outer == STATE_STRING_SINGLE_STYLE);
                char quote = isDouble ? '"' : '\'';
                int j = i;
                while (j < len) {
                    if (lineStr.charAt(j) == quote) {
                        j++;
                        break;
                    }
                    j++;
                }
                boolean closed = (j > i && lineStr.charAt(j - 1) == quote);
                int bodyEnd = closed ? j - 1 : j;
                if (isEvent) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorJsIdentifier, false));
                    emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, i, bodyEnd, true, false);
                } else if (isStyleAttr) {
                    emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, i, bodyEnd, false, true);
                    if (closed) {
                        tokens.add(new HighlightToken(lineIndex, bodyEnd, j, colorValue, false));
                    }
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorValue, false));
                }
                if (closed) {
                    outer = tagReturnState(outer);
                }
                i = j;
                continue;
            }

            if (outer == STATE_NORMAL) {
                if (c == '<') {
                    if (i + 9 <= len && lineStr.regionMatches(i, "<![CDATA[", 0, 9)) {
                        tokens.add(new HighlightToken(lineIndex, i, i + 9, colorBracket, false));
                        int cdataEnd = lineStr.indexOf("]]>", i + 9);
                        if (cdataEnd != -1) {
                            if (cdataEnd > i + 9) {
                                tokens.add(new HighlightToken(lineIndex, i + 9, cdataEnd, colorValue, false));
                            }
                            tokens.add(new HighlightToken(lineIndex, cdataEnd, cdataEnd + 3, colorBracket, false));
                            i = cdataEnd + 3;
                            outer = STATE_NORMAL;
                        } else {
                            if (len > i + 9) {
                                tokens.add(new HighlightToken(lineIndex, i + 9, len, colorValue, false));
                            }
                            i = len;
                            outer = STATE_CDATA;
                        }
                    } else if (i + 3 < len && lineStr.charAt(i + 1) == '!' && lineStr.charAt(i + 2) == '-' && lineStr.charAt(i + 3) == '-') {
                        outer = STATE_COMMENT;
                        int commentEnd = lineStr.indexOf("-->", i + 4);
                        if (commentEnd != -1) {
                            tokens.add(new HighlightToken(lineIndex, i, commentEnd + 3, colorHtmlComment, false));
                            i = commentEnd + 3;
                            outer = STATE_NORMAL;
                        } else {
                            tokens.add(new HighlightToken(lineIndex, i, len, colorHtmlComment, false));
                            i = len;
                        }
                    } else if (i + 1 < len && lineStr.charAt(i + 1) == '?') {
                        outer = STATE_TAG;
                        isFirstWord = true;
                        isClosingTag = false;
                        tokens.add(new HighlightToken(lineIndex, i, i + 2, colorBracket, false));
                        i += 2;
                    } else {
                        outer = STATE_TAG;
                        isFirstWord = true;
                        if (i + 1 < len && lineStr.charAt(i + 1) == '/') {
                            isClosingTag = true;
                            tokens.add(new HighlightToken(lineIndex, i, i + 2, colorBracket, false));
                            i += 2;
                        } else {
                            isClosingTag = false;
                            tokens.add(new HighlightToken(lineIndex, i, i + 1, colorBracket, false));
                            i++;
                        }
                    }
                } else if (c == '&') {
                    int semi = lineStr.indexOf(';', i + 1);
                    if (semi != -1 && semi - i <= 32 && semi - i >= 2) {
                        boolean validEntity = true;
                        for (int k = i + 1; k < semi; k++) {
                            char ec = lineStr.charAt(k);
                            if (!Character.isLetterOrDigit(ec) && ec != '#') {
                                validEntity = false;
                                break;
                            }
                        }
                        if (validEntity) {
                            tokens.add(new HighlightToken(lineIndex, i, semi + 1, colorValue, false));
                            i = semi + 1;
                            continue;
                        }
                    }
                    i++;
                } else {
                    i++;
                }
                continue;
            }

            boolean inTagBody = (outer == STATE_TAG || outer == STATE_TAG_PENDING_STYLE
                    || outer == STATE_TAG_PENDING_SCRIPT || outer == STATE_TAG_PENDING_SCRIPT_TS);
            if (inTagBody) {
                if (c == '>') {
                    tokens.add(new HighlightToken(lineIndex, i, i + 1, colorBracket, false));
                    if (isClosingTag) {
                        outer = STATE_NORMAL;
                    } else if (outer == STATE_TAG_PENDING_STYLE) {
                        outer = STATE_STYLE_CONTENT;
                        inner = 0;
                    } else if (outer == STATE_TAG_PENDING_SCRIPT) {
                        outer = STATE_SCRIPT_CONTENT;
                        inner = 0;
                    } else if (outer == STATE_TAG_PENDING_SCRIPT_TS) {
                        outer = STATE_SCRIPT_TS_CONTENT;
                        inner = 0;
                    } else {
                        outer = STATE_NORMAL;
                    }
                    isPendingEventAttr = false;
                    isPendingStyleAttr = false;
                    isPendingScriptLangAttr = false;
                    isPendingEventValue = false;
                    isPendingStyleValue = false;
                    isPendingScriptLangValue = false;
                    i++;
                    continue;
                }
                if (c == '?' && i + 1 < len && lineStr.charAt(i + 1) == '>') {
                    tokens.add(new HighlightToken(lineIndex, i, i + 2, colorBracket, false));
                    outer = STATE_NORMAL;
                    isPendingEventAttr = false;
                    isPendingEventValue = false;
                    i += 2;
                    continue;
                }
                if (c == '/' && i + 1 < len && lineStr.charAt(i + 1) == '>') {
                    tokens.add(new HighlightToken(lineIndex, i, i + 2, colorBracket, false));
                    outer = STATE_NORMAL;
                    isPendingEventAttr = false;
                    isPendingEventValue = false;
                    i += 2;
                    continue;
                }
                if (c == '"') {
                    int j = i + 1;
                    while (j < len && lineStr.charAt(j) != '"') j++;
                    boolean closed = (j < len && lineStr.charAt(j) == '"');
                    if (closed) j++;
                    if (isPendingEventValue) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorJsIdentifier, false));
                        int bodyEnd = closed ? j - 1 : j;
                        emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, i + 1, bodyEnd, true, false);
                    } else if (isPendingStyleValue) {
                        tokens.add(new HighlightToken(lineIndex, i, i + 1, colorValue, false));
                        int bodyEnd = closed ? j - 1 : j;
                        emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, i + 1, bodyEnd, false, true);
                        if (closed) {
                            tokens.add(new HighlightToken(lineIndex, bodyEnd, j, colorValue, false));
                        }
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorValue, false));
                        if (isPendingScriptLangValue && outer == STATE_TAG_PENDING_SCRIPT) {
                            int valEnd = closed ? j - 1 : j;
                            if (isTsScriptValue(lineStr, i + 1, valEnd)) {
                                outer = STATE_TAG_PENDING_SCRIPT_TS;
                            }
                        }
                    }
                    if (!closed) {
                        if (isPendingEventValue) outer = STATE_STRING_DOUBLE_EVENT;
                        else if (isPendingStyleValue) outer = STATE_STRING_DOUBLE_STYLE;
                        else outer = stringState(outer, true);
                    }
                    isPendingEventValue = false;
                    isPendingStyleValue = false;
                    isPendingScriptLangValue = false;
                    i = j;
                    continue;
                }
                if (c == '\'') {
                    int j = i + 1;
                    while (j < len && lineStr.charAt(j) != '\'') j++;
                    boolean closed = (j < len && lineStr.charAt(j) == '\'');
                    if (closed) j++;
                    if (isPendingEventValue) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorJsIdentifier, false));
                        int bodyEnd = closed ? j - 1 : j;
                        emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, i + 1, bodyEnd, true, false);
                    } else if (isPendingStyleValue) {
                        tokens.add(new HighlightToken(lineIndex, i, i + 1, colorValue, false));
                        int bodyEnd = closed ? j - 1 : j;
                        emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, i + 1, bodyEnd, false, true);
                        if (closed) {
                            tokens.add(new HighlightToken(lineIndex, bodyEnd, j, colorValue, false));
                        }
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorValue, false));
                        if (isPendingScriptLangValue && outer == STATE_TAG_PENDING_SCRIPT) {
                            int valEnd = closed ? j - 1 : j;
                            if (isTsScriptValue(lineStr, i + 1, valEnd)) {
                                outer = STATE_TAG_PENDING_SCRIPT_TS;
                            }
                        }
                    }
                    if (!closed) {
                        if (isPendingEventValue) outer = STATE_STRING_SINGLE_EVENT;
                        else if (isPendingStyleValue) outer = STATE_STRING_SINGLE_STYLE;
                        else outer = stringState(outer, false);
                    }
                    isPendingEventValue = false;
                    isPendingStyleValue = false;
                    isPendingScriptLangValue = false;
                    i = j;
                    continue;
                }
                if (c == '=') {
                    tokens.add(new HighlightToken(lineIndex, i, i + 1, colorBracket, false));
                    isPendingEventValue = isPendingEventAttr;
                    isPendingStyleValue = isPendingStyleAttr;
                    isPendingScriptLangValue = isPendingScriptLangAttr;
                    isPendingEventAttr = false;
                    isPendingStyleAttr = false;
                    isPendingScriptLangAttr = false;
                    i++;
                    // Check for unquoted attribute value
                    int nextNonWhite = i;
                    while (nextNonWhite < len && Character.isWhitespace(lineStr.charAt(nextNonWhite)))
                        nextNonWhite++;
                    if (nextNonWhite < len) {
                        char nc = lineStr.charAt(nextNonWhite);
                        if (nc != '"' && nc != '\'' && nc != '>' && nc != '/') {
                            int j = nextNonWhite;
                            while (j < len && !Character.isWhitespace(lineStr.charAt(j)) && lineStr.charAt(j) != '>' && lineStr.charAt(j) != '/') {
                                j++;
                            }
                            if (isPendingEventValue) {
                                tokens.add(new HighlightToken(lineIndex, nextNonWhite, j, colorJsIdentifier, false));
                            } else if (isPendingScriptLangValue && outer == STATE_TAG_PENDING_SCRIPT && isTsScriptValue(lineStr, nextNonWhite, j)) {
                                outer = STATE_TAG_PENDING_SCRIPT_TS;
                            }
                            emitEmbeddedAttrTokens(tokens, lineStr, lineIndex, nextNonWhite, j, isPendingEventValue, isPendingStyleValue);
                            isPendingEventValue = false;
                            isPendingStyleValue = false;
                            isPendingScriptLangValue = false;
                            i = j;
                            continue;
                        }
                    }
                    continue;
                }
                if (Character.isLetter(c) || c == '!' || c == '-' || c == '_' || c == ':' || Character.isDigit(c)
                        || c == '@' || c == '.' || c == '[' || c == ']' || c == '#') {
                    int j = i;
                    while (j < len) {
                        char ch = lineStr.charAt(j);
                        if (Character.isLetter(ch) || Character.isDigit(ch) || ch == '-' || ch == '_' || ch == ':' || ch == '!'
                                || ch == '@' || ch == '.' || ch == '[' || ch == ']' || ch == '#') {
                            j++;
                        } else {
                            break;
                        }
                    }
                    if (isFirstWord) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorTag, false));
                        isFirstWord = false;
                        if (!isClosingTag) {
                            String word = lineStr.substring(i, j);
                            if (word.equalsIgnoreCase("style")) outer = STATE_TAG_PENDING_STYLE;
                            else if (word.equalsIgnoreCase("script"))
                                outer = STATE_TAG_PENDING_SCRIPT;
                        }
                        isPendingEventAttr = false;
                        isPendingStyleAttr = false;
                        isPendingEventValue = false;
                        isPendingStyleValue = false;
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorAttribute, false));
                        isPendingEventAttr = isEventAttribute(lineStr, i, j);
                        isPendingStyleAttr = !isPendingEventAttr && isStyleAttribute(lineStr, i, j);
                        isPendingScriptLangAttr = (outer == STATE_TAG_PENDING_SCRIPT) && isScriptLangOrTypeAttribute(lineStr, i, j);
                        isPendingEventValue = false;
                        isPendingStyleValue = false;
                        isPendingScriptLangValue = false;
                    }
                    i = j;
                    continue;
                }

                i++;
            }
        }
        if (outer == STATE_TAG) {
            if (isPendingEventValue) outer = STATE_TAG_PENDING_EVENT_VALUE;
            else if (isPendingStyleValue) outer = STATE_TAG_PENDING_STYLE_VALUE;
        }
        lastLineState = pack(outer, inner);
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        int len = line.length();
        int outer = outerState(startState);
        int inner = innerState(startState);
        boolean isPendingEventAttr = false;
        boolean isPendingStyleAttr = false;
        boolean isPendingScriptLangAttr = false;
        boolean isPendingEventValue = (outer == STATE_TAG_PENDING_EVENT_VALUE);
        boolean isPendingStyleValue = (outer == STATE_TAG_PENDING_STYLE_VALUE);
        boolean isPendingScriptLangValue = false;
        if (outer == STATE_TAG_PENDING_EVENT_VALUE || outer == STATE_TAG_PENDING_STYLE_VALUE) {
            outer = STATE_TAG;
        }
        int i = 0;
        boolean isFirstWord = false;
        boolean isClosingTag = false;

        while (i < len) {

            if (outer == STATE_STYLE_CONTENT || outer == STATE_SCRIPT_CONTENT || outer == STATE_SCRIPT_TS_CONTENT) {
                boolean isStyle = (outer == STATE_STYLE_CONTENT);
                boolean isTsScript = (outer == STATE_SCRIPT_TS_CONTENT);
                String needle = isStyle ? "</style" : "</script";
                int closeIdx = findEmbeddedCloseTag(line.toLineString(), i, needle, isStyle, inner);
                int contentEnd = (closeIdx == -1) ? len : closeIdx;
                if (contentEnd > i) {
                    SyntaxHighlighter embedded = isStyle ? cssHighlighter : (isTsScript ? tsHighlighter : jsHighlighter);
                    int count = contentEnd - i;
                    char[] buf = new char[count];
                    line.getChars(i, contentEnd, buf, 0);
                    ContentLine sub = new ContentLine(new String(buf));
                    inner = embedded.computeEndState(sub, inner);
                }
                if (closeIdx == -1) {
                    i = len;
                } else {
                    i = closeIdx;
                    outer = STATE_NORMAL;
                    inner = 0;
                }
                continue;
            }

            char c = line.charAt(i);

            if (outer == STATE_CDATA) {
                int cdataEnd = -1;
                for (int k = i; k <= len - 3; k++) {
                    if (line.charAt(k) == ']' && line.charAt(k + 1) == ']' && line.charAt(k + 2) == '>') {
                        cdataEnd = k;
                        break;
                    }
                }
                if (cdataEnd != -1) {
                    i = cdataEnd + 3;
                    outer = STATE_NORMAL;
                } else {
                    i = len;
                }
                continue;
            }

            if (outer == STATE_COMMENT) {
                int commentEnd = -1;
                for (int k = i; k <= len - 3; k++) {
                    if (line.charAt(k) == '-' && line.charAt(k + 1) == '-' && line.charAt(k + 2) == '>') {
                        commentEnd = k;
                        break;
                    }
                }
                if (commentEnd != -1) {
                    i = commentEnd + 3;
                    outer = STATE_NORMAL;
                } else {
                    i = len;
                }
                continue;
            }

            if (outer == STATE_STRING_DOUBLE || outer == STATE_STRING_SINGLE
                    || outer == STATE_STRING_DOUBLE_PENDING_STYLE || outer == STATE_STRING_SINGLE_PENDING_STYLE
                    || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT || outer == STATE_STRING_SINGLE_PENDING_SCRIPT
                    || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT_TS || outer == STATE_STRING_SINGLE_PENDING_SCRIPT_TS
                    || outer == STATE_STRING_DOUBLE_EVENT || outer == STATE_STRING_SINGLE_EVENT
                    || outer == STATE_STRING_DOUBLE_STYLE || outer == STATE_STRING_SINGLE_STYLE) {
                boolean isDouble = (outer == STATE_STRING_DOUBLE || outer == STATE_STRING_DOUBLE_PENDING_STYLE
                        || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT || outer == STATE_STRING_DOUBLE_PENDING_SCRIPT_TS
                        || outer == STATE_STRING_DOUBLE_EVENT || outer == STATE_STRING_DOUBLE_STYLE);
                char quote = isDouble ? '"' : '\'';
                int j = i;
                while (j < len) {
                    if (line.charAt(j) == quote) {
                        j++;
                        break;
                    }
                    j++;
                }
                if (j > i && line.charAt(j - 1) == quote) {
                    outer = tagReturnState(outer);
                }
                i = j;
                continue;
            }

            if (outer == STATE_NORMAL) {
                if (c == '<') {
                    if (i + 9 <= len && equalsIgnoreCaseAt(line, i, "<![cdata[")) {
                        int cdataEnd = -1;
                        for (int k = i + 9; k <= len - 3; k++) {
                            if (line.charAt(k) == ']' && line.charAt(k + 1) == ']' && line.charAt(k + 2) == '>') {
                                cdataEnd = k;
                                break;
                            }
                        }
                        if (cdataEnd != -1) {
                            i = cdataEnd + 3;
                            outer = STATE_NORMAL;
                        } else {
                            i = len;
                            outer = STATE_CDATA;
                        }
                        continue;
                    } else if (i + 3 < len && line.charAt(i + 1) == '!' && line.charAt(i + 2) == '-' && line.charAt(i + 3) == '-') {
                        outer = STATE_COMMENT;
                        int commentEnd = -1;
                        for (int k = i + 4; k <= len - 3; k++) {
                            if (line.charAt(k) == '-' && line.charAt(k + 1) == '-' && line.charAt(k + 2) == '>') {
                                commentEnd = k;
                                break;
                            }
                        }
                        if (commentEnd != -1) {
                            i = commentEnd + 3;
                            outer = STATE_NORMAL;
                        } else {
                            i = len;
                        }
                        continue;
                    } else if (i + 1 < len && line.charAt(i + 1) == '?') {
                        outer = STATE_TAG;
                        isFirstWord = true;
                        isClosingTag = false;
                        i += 2;
                        continue;
                    } else {
                        outer = STATE_TAG;
                        isFirstWord = true;
                        if (i + 1 < len && line.charAt(i + 1) == '/') {
                            isClosingTag = true;
                            i += 2;
                        } else {
                            isClosingTag = false;
                            i++;
                        }
                        continue;
                    }
                } else {
                    i++;
                    continue;
                }
            }

            boolean inTagBody = (outer == STATE_TAG || outer == STATE_TAG_PENDING_STYLE
                    || outer == STATE_TAG_PENDING_SCRIPT || outer == STATE_TAG_PENDING_SCRIPT_TS);
            if (inTagBody) {
                if (c == '>') {
                    if (isClosingTag) {
                        outer = STATE_NORMAL;
                    } else if (outer == STATE_TAG_PENDING_STYLE) {
                        outer = STATE_STYLE_CONTENT;
                        inner = 0;
                    } else if (outer == STATE_TAG_PENDING_SCRIPT) {
                        outer = STATE_SCRIPT_CONTENT;
                        inner = 0;
                    } else if (outer == STATE_TAG_PENDING_SCRIPT_TS) {
                        outer = STATE_SCRIPT_TS_CONTENT;
                        inner = 0;
                    } else {
                        outer = STATE_NORMAL;
                    }
                    isPendingEventAttr = false;
                    isPendingStyleAttr = false;
                    isPendingScriptLangAttr = false;
                    isPendingEventValue = false;
                    isPendingStyleValue = false;
                    isPendingScriptLangValue = false;
                    i++;
                    continue;
                }
                if (c == '?' && i + 1 < len && line.charAt(i + 1) == '>') {
                    outer = STATE_NORMAL;
                    isPendingEventAttr = false;
                    isPendingEventValue = false;
                    i += 2;
                    continue;
                }
                if (c == '/' && i + 1 < len && line.charAt(i + 1) == '>') {
                    outer = STATE_NORMAL;
                    isPendingEventAttr = false;
                    isPendingEventValue = false;
                    i += 2;
                    continue;
                }
                if (c == '"') {
                    int j = i + 1;
                    while (j < len && line.charAt(j) != '"') j++;
                    boolean closed = (j < len && line.charAt(j) == '"');
                    if (closed) j++;
                    if (isPendingScriptLangValue && outer == STATE_TAG_PENDING_SCRIPT) {
                        int valEnd = closed ? j - 1 : j;
                        if (isTsScriptValue(line, i + 1, valEnd)) {
                            outer = STATE_TAG_PENDING_SCRIPT_TS;
                        }
                    }
                    if (!closed) {
                        if (isPendingEventValue) outer = STATE_STRING_DOUBLE_EVENT;
                        else if (isPendingStyleValue) outer = STATE_STRING_DOUBLE_STYLE;
                        else outer = stringState(outer, true);
                    }
                    isPendingEventValue = false;
                    isPendingStyleValue = false;
                    isPendingScriptLangValue = false;
                    i = j;
                    continue;
                }
                if (c == '\'') {
                    int j = i + 1;
                    while (j < len && line.charAt(j) != '\'') j++;
                    boolean closed = (j < len && line.charAt(j) == '\'');
                    if (closed) j++;
                    if (isPendingScriptLangValue && outer == STATE_TAG_PENDING_SCRIPT) {
                        int valEnd = closed ? j - 1 : j;
                        if (isTsScriptValue(line, i + 1, valEnd)) {
                            outer = STATE_TAG_PENDING_SCRIPT_TS;
                        }
                    }
                    if (!closed) {
                        if (isPendingEventValue) outer = STATE_STRING_SINGLE_EVENT;
                        else if (isPendingStyleValue) outer = STATE_STRING_SINGLE_STYLE;
                        else outer = stringState(outer, false);
                    }
                    isPendingEventValue = false;
                    isPendingStyleValue = false;
                    isPendingScriptLangValue = false;
                    i = j;
                    continue;
                }
                if (c == '=') {
                    isPendingEventValue = isPendingEventAttr;
                    isPendingStyleValue = isPendingStyleAttr;
                    isPendingScriptLangValue = isPendingScriptLangAttr;
                    isPendingEventAttr = false;
                    isPendingStyleAttr = false;
                    isPendingScriptLangAttr = false;
                    i++;
                    int nextNonWhite = i;
                    while (nextNonWhite < len && Character.isWhitespace(line.charAt(nextNonWhite)))
                        nextNonWhite++;
                    if (nextNonWhite < len) {
                        char nc = line.charAt(nextNonWhite);
                        if (nc != '"' && nc != '\'' && nc != '>' && nc != '/') {
                            int j = nextNonWhite;
                            while (j < len && !Character.isWhitespace(line.charAt(j)) && line.charAt(j) != '>' && line.charAt(j) != '/') {
                                j++;
                            }
                            if (isPendingScriptLangValue && outer == STATE_TAG_PENDING_SCRIPT && isTsScriptValue(line, nextNonWhite, j)) {
                                outer = STATE_TAG_PENDING_SCRIPT_TS;
                            }
                            isPendingEventValue = false;
                            isPendingStyleValue = false;
                            isPendingScriptLangValue = false;
                            i = j;
                            continue;
                        }
                    }
                    continue;
                }
                if (Character.isLetter(c) || c == '!' || c == '-' || c == '_' || c == ':' || Character.isDigit(c)
                        || c == '@' || c == '.' || c == '[' || c == ']' || c == '#') {
                    int j = i;
                    while (j < len) {
                        char ch = line.charAt(j);
                        if (Character.isLetter(ch) || Character.isDigit(ch) || ch == '-' || ch == '_' || ch == ':' || ch == '!'
                                || ch == '@' || ch == '.' || ch == '[' || ch == ']' || ch == '#') {
                            j++;
                        } else {
                            break;
                        }
                    }
                    if (isFirstWord) {
                        isFirstWord = false;
                        int wordLen = j - i;
                        if (!isClosingTag) {
                            if (wordLen == 5 && equalsIgnoreCaseAt(line, i, "style"))
                                outer = STATE_TAG_PENDING_STYLE;
                            else if (wordLen == 6 && equalsIgnoreCaseAt(line, i, "script"))
                                outer = STATE_TAG_PENDING_SCRIPT;
                        }
                        isPendingEventAttr = false;
                        isPendingStyleAttr = false;
                        isPendingEventValue = false;
                        isPendingStyleValue = false;
                    } else {
                        isPendingEventAttr = isEventAttribute(line, i, j);
                        isPendingStyleAttr = !isPendingEventAttr && isStyleAttribute(line, i, j);
                        isPendingScriptLangAttr = (outer == STATE_TAG_PENDING_SCRIPT) && isScriptLangOrTypeAttribute(line, i, j);
                        isPendingEventValue = false;
                        isPendingStyleValue = false;
                        isPendingScriptLangValue = false;
                    }
                    i = j;
                    continue;
                }

                i++;
            }
        }
        if (outer == STATE_TAG) {
            if (isPendingEventValue) outer = STATE_TAG_PENDING_EVENT_VALUE;
            else if (isPendingStyleValue) outer = STATE_TAG_PENDING_STYLE_VALUE;
        }
        return pack(outer, inner);
    }

}
