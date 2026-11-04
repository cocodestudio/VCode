package com.cocode.vcode.ide.core.snippet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.snippet.ast.ChoiceNode;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import com.cocode.vcode.ide.core.snippet.ast.PlaceholderNode;
import com.cocode.vcode.ide.core.snippet.ast.SnippetNode;
import com.cocode.vcode.ide.core.snippet.ast.TabstopNode;
import com.cocode.vcode.ide.core.snippet.ast.TextNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Manages an active, interactive snippet expansion session.
 *
 * <p>Tracks primary tabstops, mirror occurrences, placeholder selections, and executes
 * real-time mirror synchronization and boundary-checked delta shifting as text mutations occur.
 */
public class SnippetSession {

    /**
     * Represents a mutable character span within the document buffer.
     */
    public static final class TextRange {
        private int start;
        private int end;

        public TextRange(int start, int end) {
            this.start = start;
            this.end = end;
        }

        public int getStart() {
            return start;
        }

        public int getEnd() {
            return end;
        }

        public int getLength() {
            return Math.max(0, end - start);
        }

        public void setStart(int start) {
            this.start = start;
        }

        public void setEnd(int end) {
            this.end = end;
        }

        public void shift(int delta) {
            this.start += delta;
            this.end += delta;
        }

        public boolean contains(int offset) {
            return offset >= start && offset <= end;
        }

        @NonNull
        @Override
        public String toString() {
            return "[" + start + ", " + end + "]";
        }
    }

    /**
     * Represents an indexed tabstop group containing the primary editable target,
     * optional mirror ranges, default placeholder text, and choices.
     */
    public static final class TabstopGroup {
        private final int index;
        private final TextRange primaryRange;
        private final List<TextRange> mirrorRanges;
        private final String defaultValue;
        private final List<String> choices;

        public TabstopGroup(int index, @NonNull TextRange primaryRange,
                            @NonNull String defaultValue, @Nullable List<String> choices) {
            this.index = index;
            this.primaryRange = Objects.requireNonNull(primaryRange, "primaryRange cannot be null");
            this.defaultValue = Objects.requireNonNull(defaultValue, "defaultValue cannot be null");
            this.choices = choices != null ? Collections.unmodifiableList(new ArrayList<>(choices)) : Collections.emptyList();
            this.mirrorRanges = new ArrayList<>();
        }

        public int getIndex() {
            return index;
        }

        @NonNull
        public TextRange getPrimaryRange() {
            return primaryRange;
        }

        @NonNull
        public List<TextRange> getMirrorRanges() {
            return Collections.unmodifiableList(mirrorRanges);
        }

        public int getMirrorCount() {
            return mirrorRanges.size();
        }

        public TextRange getMirrorRange(int index) {
            return mirrorRanges.get(index);
        }

        public boolean hasMirrors() {
            return !mirrorRanges.isEmpty();
        }

        public void addMirrorRange(@NonNull TextRange range) {
            mirrorRanges.add(Objects.requireNonNull(range, "range cannot be null"));
        }

        @NonNull
        public String getDefaultValue() {
            return defaultValue;
        }

        @NonNull
        public List<String> getChoices() {
            return choices;
        }

        public boolean hasChoices() {
            return !choices.isEmpty();
        }

        public boolean isFinalTabstop() {
            return index == 0;
        }

        @NonNull
        @Override
        public String toString() {
            return "TabstopGroup(index=" + index + ", primary=" + primaryRange + ", mirrors=" + mirrorRanges + ")";
        }
    }

    /**
     * Observer for snippet session lifecycle events.
     */
    public interface SessionListener {
        void onSessionTerminated(boolean cancelled);
        void onMirrorSynchronized();
    }

    private final List<TabstopGroup> groups;
    private final String expandedText;
    private int snippetStart;
    private int snippetEnd;
    private int currentGroupIndex = 0;
    private boolean active = true;
    private boolean isSynchronizingMirrors = false;
    private SessionListener listener;

    public SnippetSession(@NonNull List<TabstopGroup> groups, @NonNull String expandedText,
                          int snippetStart, int snippetEnd) {
        this.groups = new ArrayList<>(Objects.requireNonNull(groups, "groups cannot be null"));
        this.expandedText = Objects.requireNonNull(expandedText, "expandedText cannot be null");
        this.snippetStart = snippetStart;
        this.snippetEnd = snippetEnd;

        // If there are no positive tabstops (only exit $0 or empty), session terminates immediately
        if (groups.isEmpty() || (groups.size() == 1 && groups.get(0).isFinalTabstop())) {
            this.active = false;
        }
    }

    /**
     * Builds and initializes an interactive snippet session for the given parsed AST.
     *
     * @param snippet         The parsed AST template.
     * @param insertionOffset Flat document offset where the snippet starts.
     * @param baseIndent      Indentation prefix for multi-line snippets.
     * @return Initialized SnippetSession instance with pre-computed ranges and expanded text.
     */
    @NonNull
    public static SnippetSession create(@NonNull ParsedSnippet snippet, int insertionOffset,
                                        @Nullable String baseIndent, @Nullable String indentUnit) {
        Objects.requireNonNull(snippet, "snippet cannot be null");

        // 1. Pre-compute default values and choice lists per tabstop index
        Map<Integer, String> defaultValues = new LinkedHashMap<>();
        Map<Integer, List<String>> choicesMap = new LinkedHashMap<>();

        for (int idx : snippet.getOrderedTabstops()) {
            TabstopNode primary = snippet.getPrimaryTabstop(idx);
            if (primary instanceof ChoiceNode) {
                ChoiceNode cn = (ChoiceNode) primary;
                choicesMap.put(idx, cn.getChoices());
                defaultValues.put(idx, !cn.getChoices().isEmpty() ? cn.getChoices().get(0) : "");
            } else if (primary instanceof PlaceholderNode) {
                PlaceholderNode pn = (PlaceholderNode) primary;
                StringBuilder sb = new StringBuilder();
                evaluatePlain(pn.getChildren(), sb);
                defaultValues.put(idx, sb.toString());
            } else {
                // Check if any mirror provides default content
                String mirrorDef = "";
                for (TabstopNode mirror : snippet.getMirrorTabstops(idx)) {
                    if (mirror instanceof ChoiceNode) {
                        choicesMap.put(idx, ((ChoiceNode) mirror).getChoices());
                        mirrorDef = !((ChoiceNode) mirror).getChoices().isEmpty() ? ((ChoiceNode) mirror).getChoices().get(0) : "";
                        break;
                    } else if (mirror instanceof PlaceholderNode) {
                        StringBuilder sb = new StringBuilder();
                        evaluatePlain(((PlaceholderNode) mirror).getChildren(), sb);
                        mirrorDef = sb.toString();
                        break;
                    }
                }
                defaultValues.put(idx, mirrorDef);
            }
        }

        // 2. Expand nodes into flat buffer text while capturing exact TextRange coordinates
        StringBuilder expandedBuffer = new StringBuilder();
        Map<Integer, TextRange> primaryRanges = new LinkedHashMap<>();
        Map<Integer, List<TextRange>> mirrorRanges = new LinkedHashMap<>();

        expandNodeList(snippet.getRootNodes(), expandedBuffer, insertionOffset, baseIndent, indentUnit,
                defaultValues, choicesMap, primaryRanges, mirrorRanges);

        // 3. Assemble ordered TabstopGroup sequence
        List<TabstopGroup> groups = new ArrayList<>();
        for (int idx : snippet.getOrderedTabstops()) {
            TextRange primary = primaryRanges.get(idx);
            if (primary == null) {
                int at = insertionOffset + expandedBuffer.length();
                primary = new TextRange(at, at);
            }
            String defVal = defaultValues.getOrDefault(idx, "");
            List<String> choices = choicesMap.get(idx);
            TabstopGroup group = new TabstopGroup(idx, primary, defVal, choices);

            List<TextRange> mirrors = mirrorRanges.get(idx);
            if (mirrors != null) {
                for (TextRange m : mirrors) {
                    group.addMirrorRange(m);
                }
            }
            groups.add(group);
        }

        String fullExpandedText = expandedBuffer.toString();
        int snippetEnd = insertionOffset + fullExpandedText.length();
        return new SnippetSession(groups, fullExpandedText, insertionOffset, snippetEnd);
    }

    @NonNull
    public static SnippetSession create(@NonNull ParsedSnippet snippet, int insertionOffset,
                                        @Nullable String baseIndent) {
        return create(snippet, insertionOffset, baseIndent, "  ");
    }

    @NonNull
    private static String normalizeSnippetText(@NonNull String rawText,
                                               @Nullable String baseIndent,
                                               @Nullable String indentUnit) {
        if (rawText.isEmpty()) {
            return rawText;
        }
        String text = rawText;
        // If the editor is configured for spaces (or a custom tab unit), convert template '\t'
        if (indentUnit != null && !"\t".equals(indentUnit) && text.contains("\t")) {
            text = text.replace("\t", indentUnit);
        }
        // Align multi-line content with current line base indentation
        if (baseIndent != null && !baseIndent.isEmpty() && text.contains("\n")) {
            text = text.replace("\n", "\n" + baseIndent);
        }
        return text;
    }

    private static void evaluatePlain(@NonNull List<SnippetNode> nodes, @NonNull StringBuilder sb) {
        for (SnippetNode node : nodes) {
            node.toPlainText(sb);
        }
    }

    private static void expandNodeList(@NonNull List<SnippetNode> nodes, @NonNull StringBuilder sb,
                                       int insertionOffset, @Nullable String baseIndent,
                                       @Nullable String indentUnit,
                                       @NonNull Map<Integer, String> defaultValues,
                                       @NonNull Map<Integer, List<String>> choicesMap,
                                       @NonNull Map<Integer, TextRange> primaryRanges,
                                       @NonNull Map<Integer, List<TextRange>> mirrorRanges) {
        for (SnippetNode node : nodes) {
            if (node instanceof TextNode) {
                String text = normalizeSnippetText(((TextNode) node).getText(), baseIndent, indentUnit);
                sb.append(text);
            } else if (node instanceof TabstopNode) {
                TabstopNode tabstop = (TabstopNode) node;
                int idx = tabstop.getIndex();
                int rangeStart = insertionOffset + sb.length();

                if (tabstop instanceof ChoiceNode) {
                    ChoiceNode cn = (ChoiceNode) tabstop;
                    String val = !cn.getChoices().isEmpty() ? cn.getChoices().get(0) : "";
                    val = normalizeSnippetText(val, baseIndent, indentUnit);
                    sb.append(val);
                } else if (tabstop instanceof PlaceholderNode) {
                    PlaceholderNode pn = (PlaceholderNode) tabstop;
                    expandNodeList(pn.getChildren(), sb, insertionOffset, baseIndent, indentUnit,
                            defaultValues, choicesMap, primaryRanges, mirrorRanges);
                } else {
                    // Simple TabstopNode ($1, $0)
                    String def = (idx == 0) ? "" : defaultValues.getOrDefault(idx, "");
                    def = normalizeSnippetText(def, baseIndent, indentUnit);
                    sb.append(def);
                }

                int rangeEnd = insertionOffset + sb.length();
                TextRange range = new TextRange(rangeStart, rangeEnd);
                if (!primaryRanges.containsKey(idx)) {
                    primaryRanges.put(idx, range);
                } else {
                    mirrorRanges.computeIfAbsent(idx, k -> new ArrayList<>()).add(range);
                }
            }
        }
    }

    public void setListener(@Nullable SessionListener listener) {
        this.listener = listener;
    }

    public boolean isActive() {
        return active;
    }

    public int getActiveIndex() {
        return currentGroupIndex;
    }

    @Nullable
    public TabstopGroup getActiveGroup() {
        if (!active || groups.isEmpty() || currentGroupIndex >= groups.size()) {
            return null;
        }
        return groups.get(currentGroupIndex);
    }

    @NonNull
    public List<TabstopGroup> getGroups() {
        return Collections.unmodifiableList(groups);
    }

    @NonNull
    public String getExpandedText() {
        return expandedText;
    }

    public int getSnippetStart() {
        return snippetStart;
    }

    public int getSnippetEnd() {
        return snippetEnd;
    }

    /**
     * Returns the offset where the cursor should be placed upon final exit ($0).
     */
    public int getFinalCursorOffset() {
        if (groups.isEmpty()) {
            return snippetEnd;
        }
        // $0 is always sorted at the end of groups
        TabstopGroup last = groups.get(groups.size() - 1);
        if (last != null && last.isFinalTabstop() && last.getPrimaryRange() != null) {
            return last.getPrimaryRange().getStart();
        }
        return snippetEnd;
    }

    /**
     * Advances to the next tabstop in order (1 -> 2 -> ... -> n -> 0).
     *
     * @return {@code true} if advanced to a positive tabstop, {@code false} if final exit ($0)
     * was reached or session terminated.
     */
    public boolean nextTabstop() {
        if (!active || groups.isEmpty()) {
            return false;
        }

        if (currentGroupIndex + 1 < groups.size()) {
            currentGroupIndex++;
            TabstopGroup nextGroup = groups.get(currentGroupIndex);
            if (nextGroup.isFinalTabstop()) {
                active = false;
                if (listener != null) {
                    listener.onSessionTerminated(false);
                }
                return false;
            }
            return true;
        } else {
            active = false;
            if (listener != null) {
                listener.onSessionTerminated(false);
            }
            return false;
        }
    }

    /**
     * Moves back to the preceding tabstop group.
     *
     * @return {@code true} if retreated, {@code false} if already at the first tabstop.
     */
    public boolean previousTabstop() {
        if (!active || groups.isEmpty()) {
            return false;
        }
        if (currentGroupIndex > 0) {
            currentGroupIndex--;
            return true;
        }
        return false;
    }

    /**
     * Immediately cancels the snippet session.
     */
    public void cancel() {
        if (!active) return;
        active = false;
        if (listener != null) {
            listener.onSessionTerminated(true);
        }
    }

    /**
     * Processes document text edits, maintaining real-time mirror synchronization
     * and adjusting all downstream tabstop coordinates by the edit delta.
     *
     * @param editOffset    Document flat offset where mutation began.
     * @param charsDeleted  Number of characters removed.
     * @param charsInserted Number of characters added.
     * @param content       The document content model.
     */
    public void handleTextChange(int editOffset, int charsDeleted, int charsInserted, @Nullable Content content) {
        if (!active || isSynchronizingMirrors) {
            return;
        }

        // Cancel session if an edit or deletion crosses outside the snippet boundaries
        if (editOffset < snippetStart || editOffset > snippetEnd) {
            cancel();
            return;
        }
        if (charsDeleted > 0 && (editOffset + charsDeleted > snippetEnd)) {
            cancel();
            return;
        }

        int netDelta = charsInserted - charsDeleted;

        TabstopGroup currentGroup = getActiveGroup();
        if (currentGroup == null || currentGroup.isFinalTabstop()) {
            snippetEnd += netDelta;
            shiftDownstream(editOffset, netDelta, null);
            return;
        }

        TextRange primary = currentGroup.getPrimaryRange();
        int pStart = primary.getStart();
        int pEnd = primary.getEnd();

        // Check if edit occurred within the active tabstop primary range
        boolean isInsidePrimary = (editOffset >= pStart && (editOffset + charsDeleted) <= pEnd);

        if (isInsidePrimary) {
            int newPEnd = pEnd + netDelta;
            if (newPEnd < pStart) {
                cancel();
                return;
            }
            primary.setEnd(newPEnd);
            snippetEnd += netDelta;

            // Shift all downstream ranges (excluding primary which was updated above)
            shiftDownstream(editOffset, netDelta, primary);

            // Synchronize mirrors in real-time
            if (content != null && !currentGroup.getMirrorRanges().isEmpty()) {
                synchronizeMirrors(currentGroup, content);
            }
        } else {
            // Edit occurred within snippet boundaries but outside the active primary tabstop
            snippetEnd += netDelta;
            shiftDownstream(editOffset, netDelta, null);
        }
    }

    private void shiftDownstream(int fromOffset, int delta, @Nullable TextRange exclude) {
        if (delta == 0) return;
        for (TabstopGroup g : groups) {
            TextRange p = g.getPrimaryRange();
            if (p != exclude) {
                if (p.getStart() >= fromOffset) {
                    p.shift(delta);
                } else if (p.getEnd() >= fromOffset) {
                    p.setEnd(p.getEnd() + delta);
                }
            }
            for (TextRange m : g.getMirrorRanges()) {
                if (m != exclude) {
                    if (m.getStart() >= fromOffset) {
                        m.shift(delta);
                    } else if (m.getEnd() >= fromOffset) {
                        m.setEnd(m.getEnd() + delta);
                    }
                }
            }
        }
    }

    /**
     * Interface through which SnippetSession routes buffer mutations during mirror synchronization.
     * Allows the hosting editor to record undo/redo entries atomically.
     */
    public interface DocumentEditor {
        /**
         * Replaces the specified buffer character range with new text.
         *
         * @param startOffset Start offset in document buffer (inclusive).
         * @param endOffset   End offset in document buffer (exclusive).
         * @param oldText     The text being replaced.
         * @param newText     The replacement text.
         */
        void replaceText(int startOffset, int endOffset, String oldText, String newText);
    }

    @Nullable
    private DocumentEditor documentEditor;

    public void setDocumentEditor(@Nullable DocumentEditor documentEditor) {
        this.documentEditor = documentEditor;
    }

    @Nullable
    public DocumentEditor getDocumentEditor() {
        return documentEditor;
    }

    public boolean activeGroupHasMirrors() {
        TabstopGroup group = getActiveGroup();
        return group != null && group.hasMirrors();
    }

    private void synchronizeMirrors(@NonNull TabstopGroup group, @NonNull Content content) {
        isSynchronizingMirrors = true;
        try {
            TextRange primary = group.getPrimaryRange();
            String newText = content.getSubstring(primary.getStart(), primary.getEnd());

            int mirrorCount = group.getMirrorCount();
            for (int i = 0; i < mirrorCount; i++) {
                TextRange mirror = group.getMirrorRange(i);
                int mStart = mirror.getStart();
                int mEnd = mirror.getEnd();
                int oldLen = mEnd - mStart;
                int mirrorDelta = newText.length() - oldLen;
                String oldText = content.getSubstring(mStart, mEnd);

                if (documentEditor != null) {
                    documentEditor.replaceText(mStart, mEnd, oldText, newText);
                } else {
                    ContentPosition startPos = content.positionAt(mStart);
                    ContentPosition endPos = content.positionAt(mEnd);
                    content.replace(startPos.line, startPos.column, endPos.line, endPos.column, newText);
                }

                mirror.setEnd(mStart + newText.length());
                snippetEnd += mirrorDelta;

                if (mirrorDelta != 0) {
                    shiftDownstream(mStart + 1, mirrorDelta, mirror);
                }
            }

            if (listener != null) {
                listener.onMirrorSynchronized();
            }
        } finally {
            isSynchronizingMirrors = false;
        }
    }
}

