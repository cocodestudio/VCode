package com.cocode.vcode.ide.core.snippet;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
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
import java.util.Comparator;
import java.util.IdentityHashMap;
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
        private int creationOrder;

        public TextRange(int start, int end) {
            this(start, end, 0);
        }

        public TextRange(int start, int end, int creationOrder) {
            this.start = start;
            this.end = end;
            this.creationOrder = creationOrder;
        }

        public int getStart() {
            return start;
        }

        public int getEnd() {
            return end;
        }

        public int getCreationOrder() {
            return creationOrder;
        }

        public void setCreationOrder(int creationOrder) {
            this.creationOrder = creationOrder;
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
            return "[" + start + ", " + end + " (order=" + creationOrder + ")]";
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
        private boolean consumed = false;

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

        /**
         * Returns {@code true} if an edit to an enclosing placeholder deleted across this
         * inner tabstop's range, invalidating it for subsequent Tab navigation.
         */
        public boolean isConsumed() {
            return consumed;
        }

        public void markConsumed() {
            this.consumed = true;
        }

        @NonNull
        @Override
        public String toString() {
            return "TabstopGroup(index=" + index + ", primary=" + primaryRange + ", mirrors=" + mirrorRanges
                    + (consumed ? ", consumed" : "") + ")";
        }
    }

    /**
     * Observer for snippet session lifecycle events.
     */
    public interface SessionListener {
        void onSessionTerminated(boolean cancelled);
        default void onMirrorSynchronized() {}
        default void onMirrorSynchronized(int cursorShiftDelta) {
            onMirrorSynchronized();
        }
    }

    private final List<TabstopGroup> groups;
    private final IdentityHashMap<TextRange, TextRange> parentRangeMap;
    private final String expandedText;
    private int snippetStart;
    private int snippetEnd;
    private int currentGroupIndex = 0;
    private boolean active = true;
    private boolean isSynchronizingMirrors = false;
    private SessionListener listener;

    public SnippetSession(@NonNull List<TabstopGroup> groups, @NonNull String expandedText,
                          int snippetStart, int snippetEnd) {
        this(groups, expandedText, snippetStart, snippetEnd, null);
    }

    SnippetSession(@NonNull List<TabstopGroup> groups, @NonNull String expandedText,
                   int snippetStart, int snippetEnd,
                   @Nullable Map<TextRange, TextRange> astParentMap) {
        this.groups = new ArrayList<>(Objects.requireNonNull(groups, "groups cannot be null"));
        this.expandedText = Objects.requireNonNull(expandedText, "expandedText cannot be null");
        this.snippetStart = snippetStart;
        this.snippetEnd = snippetEnd;
        this.parentRangeMap = new IdentityHashMap<>();
        if (astParentMap != null) {
            this.parentRangeMap.putAll(astParentMap);
        } else {
            inferGeometricParentMap(this.groups, this.parentRangeMap);
        }

        // Ensure every TextRange has a non-zero, monotonic creationOrder
        int maxOrder = 0;
        for (TabstopGroup group : this.groups) {
            maxOrder = Math.max(maxOrder, group.getPrimaryRange().getCreationOrder());
            for (TextRange mirror : group.getMirrorRanges()) {
                maxOrder = Math.max(maxOrder, mirror.getCreationOrder());
            }
        }
        int nextOrder = maxOrder + 1;
        for (TabstopGroup group : this.groups) {
            if (group.getPrimaryRange().getCreationOrder() <= 0) {
                group.getPrimaryRange().setCreationOrder(nextOrder++);
            }
            for (TextRange mirror : group.getMirrorRanges()) {
                if (mirror.getCreationOrder() <= 0) {
                    mirror.setCreationOrder(nextOrder++);
                }
            }
        }

        // Advance to the first active positive tabstop, or terminate immediately if none exist
        int firstNavigable = findNextNavigableIndex(-1);
        if (firstNavigable < 0) {
            this.active = false;
        } else {
            this.currentGroupIndex = firstNavigable;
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
        Map<TextRange, TextRange> astParentMap = new IdentityHashMap<>();
        int[] orderCounter = new int[]{1};

        expandNodeList(snippet.getRootNodes(), expandedBuffer, insertionOffset, baseIndent, indentUnit,
                defaultValues, choicesMap, primaryRanges, mirrorRanges, null, astParentMap, orderCounter);

        // 3. Assemble ordered TabstopGroup sequence
        List<TabstopGroup> groups = new ArrayList<>();
        for (int idx : snippet.getOrderedTabstops()) {
            TextRange primary = primaryRanges.get(idx);
            if (primary == null) {
                int at = insertionOffset + expandedBuffer.length();
                primary = new TextRange(at, at, orderCounter[0]++);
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
        return new SnippetSession(groups, fullExpandedText, insertionOffset, snippetEnd, astParentMap);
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
                                       @NonNull Map<Integer, List<TextRange>> mirrorRanges,
                                       @Nullable TextRange enclosingRange,
                                       @NonNull Map<TextRange, TextRange> astParentMap,
                                       @NonNull int[] orderCounter) {
        for (SnippetNode node : nodes) {
            if (node instanceof TextNode) {
                String text = normalizeSnippetText(((TextNode) node).getText(), baseIndent, indentUnit);
                sb.append(text);
            } else if (node instanceof TabstopNode) {
                TabstopNode tabstop = (TabstopNode) node;
                int idx = tabstop.getIndex();
                int rangeStart = insertionOffset + sb.length();
                TextRange range = new TextRange(rangeStart, rangeStart, orderCounter[0]++);
                if (enclosingRange != null) {
                    astParentMap.put(range, enclosingRange);
                }

                if (tabstop instanceof ChoiceNode) {
                    ChoiceNode cn = (ChoiceNode) tabstop;
                    String val = !cn.getChoices().isEmpty() ? cn.getChoices().get(0) : "";
                    val = normalizeSnippetText(val, baseIndent, indentUnit);
                    sb.append(val);
                } else if (tabstop instanceof PlaceholderNode) {
                    PlaceholderNode pn = (PlaceholderNode) tabstop;
                    expandNodeList(pn.getChildren(), sb, insertionOffset, baseIndent, indentUnit,
                            defaultValues, choicesMap, primaryRanges, mirrorRanges, range, astParentMap, orderCounter);
                } else {
                    // Simple TabstopNode ($1, $0)
                    String def = (idx == 0) ? "" : defaultValues.getOrDefault(idx, "");
                    def = normalizeSnippetText(def, baseIndent, indentUnit);
                    sb.append(def);
                }

                range.setEnd(insertionOffset + sb.length());
                if (!primaryRanges.containsKey(idx)) {
                    primaryRanges.put(idx, range);
                } else {
                    mirrorRanges.computeIfAbsent(idx, k -> new ArrayList<>()).add(range);
                }
            }
        }
    }

    /**
     * Infers parent-child containment for manually constructed sessions that did not pass
     * through {@link #create(ParsedSnippet, int, String, String)}.
     */
    private static void inferGeometricParentMap(@NonNull List<TabstopGroup> groups,
                                                @NonNull Map<TextRange, TextRange> parentMap) {
        List<TextRange> allRanges = new ArrayList<>();
        List<TextRange> candidateParents = new ArrayList<>();
        for (TabstopGroup group : groups) {
            allRanges.add(group.getPrimaryRange());
            allRanges.addAll(group.getMirrorRanges());
            if (!group.isFinalTabstop() && group.getPrimaryRange().getLength() > 0) {
                candidateParents.add(group.getPrimaryRange());
            }
            for (TextRange mirror : group.getMirrorRanges()) {
                if (!group.isFinalTabstop() && mirror.getLength() > 0) {
                    candidateParents.add(mirror);
                }
            }
        }

        for (TextRange child : allRanges) {
            TextRange bestParent = null;
            int bestLength = Integer.MAX_VALUE;
            for (TextRange parent : candidateParents) {
                if (parent == child) continue;
                int pStart = parent.getStart();
                int pEnd = parent.getEnd();
                int cStart = child.getStart();
                int cEnd = child.getEnd();
                if (cStart < pStart || cEnd > pEnd) continue;
                // Avoid misclassifying zero-length siblings sitting right on a boundary
                if (child.getLength() == 0 && (cStart == pStart || cEnd == pEnd)) continue;
                int pLen = parent.getLength();
                if (pLen < bestLength) {
                    bestLength = pLen;
                    bestParent = parent;
                }
            }
            if (bestParent != null) {
                parentMap.put(child, bestParent);
            }
        }
    }

    private boolean isNestedIn(@NonNull TextRange child, @NonNull TextRange ancestor) {
        TextRange current = parentRangeMap.get(child);
        while (current != null) {
            if (current == ancestor) {
                return true;
            }
            current = parentRangeMap.get(current);
        }
        return false;
    }

    public void setListener(@Nullable SessionListener listener) {
        this.listener = listener;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isSynchronizingMirrors() {
        return isSynchronizingMirrors;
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

    private int findNextNavigableIndex(int fromIndex) {
        for (int i = fromIndex + 1; i < groups.size(); i++) {
            TabstopGroup candidate = groups.get(i);
            if (!candidate.isFinalTabstop() && !candidate.isConsumed()) {
                return i;
            }
        }
        return -1;
    }

    private int findPreviousNavigableIndex(int fromIndex) {
        for (int i = fromIndex - 1; i >= 0; i--) {
            TabstopGroup candidate = groups.get(i);
            if (!candidate.isFinalTabstop() && !candidate.isConsumed()) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Advances to the next active tabstop in order (1 -> 2 -> ... -> n -> 0), skipping any
     * inner placeholders whose ranges were consumed by an edit to their enclosing placeholder.
     *
     * @return {@code true} if advanced to a positive tabstop, {@code false} if final exit ($0)
     * was reached or session terminated.
     */
    public boolean nextTabstop() {
        if (!active || groups.isEmpty()) {
            return false;
        }

        int nextIndex = findNextNavigableIndex(currentGroupIndex);
        if (nextIndex >= 0) {
            currentGroupIndex = nextIndex;
            return true;
        }

        active = false;
        if (listener != null) {
            listener.onSessionTerminated(false);
        }
        return false;
    }

    /**
     * Moves back to the preceding active tabstop group, skipping any consumed inner placeholders.
     *
     * @return {@code true} if retreated, {@code false} if already at the first active tabstop.
     */
    public boolean previousTabstop() {
        if (!active || groups.isEmpty()) {
            return false;
        }
        int prevIndex = findPreviousNavigableIndex(currentGroupIndex);
        if (prevIndex >= 0) {
            currentGroupIndex = prevIndex;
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
     * Processes document text edits, maintaining real-time mirror synchronization,
     * tracking consumed nested placeholders, and adjusting all tabstop coordinates.
     *
     * @param editOffset    Document flat offset where mutation began.
     * @param charsDeleted  Number of characters removed.
     * @param charsInserted Number of characters added.
     * @param content       The document content model.
     * @return Accumulated caret compensation delta for mirrors preceding the active primary tabstop,
     *         or {@code 0} if no preceding mirrors changed length or session is inactive.
     */
    public int handleTextChange(int editOffset, int charsDeleted, int charsInserted, @Nullable Content content) {
        return handleTextChange(editOffset, charsDeleted, charsInserted, content, false);
    }

    /**
     * Processes document text edits with explicit awareness of whether the edit originates from
     * an undo/redo stack replay.
     *
     * @param editOffset    Document flat offset where mutation began.
     * @param charsDeleted  Number of characters removed.
     * @param charsInserted Number of characters added.
     * @param content       The document content model.
     * @param isUndoRedo    True if this text mutation is replayed by {@code UndoStack}, in which case
     *                      mirrors are already replayed and must not be double-synchronized.
     * @return Accumulated caret compensation delta for mirrors preceding the active primary tabstop,
     *         or {@code 0} if no preceding mirrors changed length or session is inactive.
     */
    public int handleTextChange(int editOffset, int charsDeleted, int charsInserted, @Nullable Content content, boolean isUndoRedo) {
        if (!active || isSynchronizingMirrors) {
            return 0;
        }

        int netDelta = charsInserted - charsDeleted;
        TabstopGroup currentGroup = getActiveGroup();

        // Cleanly terminate session if the entire snippet span was deleted (e.g. undoing initial snippet expansion
        // or mass-deleting across the snippet). Do not cancel if the edit is simply an edit wholly inside activePrimary.
        if (charsDeleted > 0 && editOffset <= snippetStart && (editOffset + charsDeleted) >= snippetEnd) {
            boolean isEditWhollyInsidePrimary = currentGroup != null
                    && !currentGroup.isFinalTabstop()
                    && editOffset >= currentGroup.getPrimaryRange().getStart()
                    && (editOffset + charsDeleted) <= currentGroup.getPrimaryRange().getEnd();
            if (!isEditWhollyInsidePrimary) {
                cancel();
                return 0;
            }
        }

        if (isUndoRedo) {
            // UndoStack is already replaying each individual edit in the atomic group.
            // Do NOT call synchronizeMirrors. Locate target range, update its end, snippetEnd, and downstream ranges.
            TextRange targetRange = null;
            if (currentGroup != null) {
                TextRange primary = currentGroup.getPrimaryRange();
                if (editOffset >= primary.getStart() && (editOffset + charsDeleted) <= primary.getEnd()) {
                    targetRange = primary;
                }
            }
            if (targetRange == null) {
                int minLength = Integer.MAX_VALUE;
                for (TabstopGroup group : groups) {
                    TextRange pr = group.getPrimaryRange();
                    if (editOffset >= pr.getStart() && (editOffset + charsDeleted) <= pr.getEnd()) {
                        if (pr.getLength() < minLength) {
                            minLength = pr.getLength();
                            targetRange = pr;
                        }
                    }
                    for (TextRange mr : group.getMirrorRanges()) {
                        if (editOffset >= mr.getStart() && (editOffset + charsDeleted) <= mr.getEnd()) {
                            if (mr.getLength() < minLength) {
                                minLength = mr.getLength();
                                targetRange = mr;
                            }
                        }
                    }
                }
            }

            if (targetRange != null) {
                int oldTargetEnd = targetRange.getEnd();
                targetRange.setEnd(oldTargetEnd + netDelta);
                TextRange ancestor = parentRangeMap.get(targetRange);
                while (ancestor != null) {
                    ancestor.setEnd(Math.max(ancestor.getStart(), ancestor.getEnd() + netDelta));
                    ancestor = parentRangeMap.get(ancestor);
                }
                snippetEnd = Math.max(snippetStart, snippetEnd + netDelta);
                for (TabstopGroup group : groups) {
                    TextRange pr = group.getPrimaryRange();
                    if (pr != targetRange && isDownstream(pr, targetRange, oldTargetEnd)) {
                        pr.shift(netDelta);
                    }
                    for (TextRange mr : group.getMirrorRanges()) {
                        if (mr != targetRange && isDownstream(mr, targetRange, oldTargetEnd)) {
                            mr.shift(netDelta);
                        }
                    }
                }
            } else {
                snippetEnd = Math.max(snippetStart, snippetEnd + netDelta);
                adjustRangesAfterGeneralEdit(currentGroup, editOffset, charsDeleted, charsInserted, netDelta);
            }
            return 0;
        }

        if (currentGroup != null && !currentGroup.isFinalTabstop()) {
            TextRange primary = currentGroup.getPrimaryRange();
            int oldPrimaryStart = primary.getStart();
            int oldPrimaryEnd = primary.getEnd();

            // Relaxed primary check: allow any edit fully contained within [primary.start, primary.end]
            boolean isInsidePrimary = editOffset >= oldPrimaryStart
                    && (editOffset + charsDeleted) <= oldPrimaryEnd;

            if (isInsidePrimary) {
                int newPrimaryEnd = oldPrimaryEnd + netDelta;
                if (newPrimaryEnd < oldPrimaryStart) {
                    cancel();
                    return 0;
                }

                // 1. Update active primary range and dynamic snippetEnd first
                primary.setEnd(newPrimaryEnd);
                snippetEnd = Math.max(snippetStart, Math.max(snippetEnd + netDelta, newPrimaryEnd));

                // 2. Shift/adjust every other tabstop and mirror range relative to the primary edit
                adjustRangesAfterPrimaryEdit(primary, editOffset, charsDeleted, charsInserted, oldPrimaryEnd, netDelta);

                // 3. Synchronize mirrors sorted by start offset ascending
                int prePrimaryDelta = 0;
                if (content != null && currentGroup.hasMirrors()) {
                    prePrimaryDelta = synchronizeMirrors(currentGroup, content);
                }
                return prePrimaryDelta;
            } else {
                // Cancel if edit partially straddles activePrimary boundaries
                int editEnd = editOffset + charsDeleted;
                if (editOffset < oldPrimaryEnd && editEnd > oldPrimaryStart) {
                    cancel();
                    return 0;
                }
            }
        }

        // Edits outside the active primary range: validate against current snippet bounds first
        int previousSnippetEnd = snippetEnd;
        int updatedSnippetEnd = snippetEnd + netDelta;
        if (editOffset < snippetStart
                || editOffset > previousSnippetEnd
                || (charsDeleted > 0 && (editOffset + charsDeleted) > previousSnippetEnd)
                || updatedSnippetEnd < snippetStart) {
            cancel();
            return 0;
        }

        snippetEnd = updatedSnippetEnd;
        adjustRangesAfterGeneralEdit(currentGroup, editOffset, charsDeleted, charsInserted, netDelta);
        return 0;
    }

    private void adjustRangesAfterPrimaryEdit(@NonNull TextRange primary,
                                              int editOffset,
                                              int charsDeleted,
                                              int charsInserted,
                                              int oldPrimaryEnd,
                                              int netDelta) {
        int editEnd = editOffset + charsDeleted;
        int postEditOffset = editOffset + charsInserted;

        for (TabstopGroup group : groups) {
            TextRange groupPrimary = group.getPrimaryRange();
            if (groupPrimary != primary) {
                adjustSingleRangeAfterPrimaryEdit(
                        group, groupPrimary, true, primary,
                        editOffset, editEnd, postEditOffset, charsDeleted, oldPrimaryEnd, netDelta);
            }
            for (TextRange mirror : group.getMirrorRanges()) {
                if (mirror != primary) {
                    adjustSingleRangeAfterPrimaryEdit(
                            group, mirror, false, primary,
                            editOffset, editEnd, postEditOffset, charsDeleted, oldPrimaryEnd, netDelta);
                }
            }
        }
    }

    private void adjustSingleRangeAfterPrimaryEdit(@NonNull TabstopGroup ownerGroup,
                                                    @NonNull TextRange target,
                                                    boolean isGroupPrimary,
                                                    @NonNull TextRange activePrimary,
                                                    int editOffset,
                                                    int editEnd,
                                                    int postEditOffset,
                                                    int charsDeleted,
                                                    int oldPrimaryEnd,
                                                    int netDelta) {
        if (isNestedIn(activePrimary, target)) {
            // Active primary is nested inside an outer placeholder: expand/contract outer end
            target.setEnd(Math.max(target.getStart(), target.getEnd() + netDelta));
            return;
        }

        if (isNestedIn(target, activePrimary)) {
            int tStart = target.getStart();
            int tEnd = target.getEnd();

            // Check if deletion spanned across this inner placeholder range
            boolean spansInner = charsDeleted > 0
                    && tStart >= editOffset
                    && tEnd <= editEnd
                    && (tEnd > tStart || (tStart > editOffset && tEnd < editEnd));

            if (spansInner) {
                if (isGroupPrimary && !ownerGroup.isFinalTabstop()) {
                    ownerGroup.markConsumed();
                }
                target.setStart(postEditOffset);
                target.setEnd(postEditOffset);
            } else if (tStart >= editEnd) {
                target.shift(netDelta);
            } else if (tEnd <= editOffset) {
                // Edit happened strictly after this inner range
            } else if (editOffset >= tStart && editEnd <= tEnd) {
                target.setEnd(Math.max(tStart, tEnd + netDelta));
            } else if (editOffset < tStart && editEnd > tStart && editEnd < tEnd) {
                int remaining = tEnd - editEnd;
                target.setStart(postEditOffset);
                target.setEnd(postEditOffset + remaining);
            } else if (editOffset >= tStart && editOffset < tEnd && editEnd > tEnd) {
                target.setEnd(editOffset);
            }
            return;
        }

        if (isDownstream(target, activePrimary, oldPrimaryEnd)) {
            target.shift(netDelta);
        }
    }

    private void adjustRangesAfterGeneralEdit(@Nullable TabstopGroup currentGroup,
                                              int editOffset,
                                              int charsDeleted,
                                              int charsInserted,
                                              int netDelta) {
        int editEnd = editOffset + charsDeleted;
        int postEditOffset = editOffset + charsInserted;

        for (TabstopGroup group : groups) {
            TextRange primary = group.getPrimaryRange();
            boolean primaryDestroyed = adjustSingleRangeAfterGeneralEdit(
                    group, primary, true, editOffset, editEnd, postEditOffset, charsDeleted, netDelta);
            if (primaryDestroyed && group == currentGroup) {
                cancel();
                return;
            }
            for (TextRange mirror : group.getMirrorRanges()) {
                adjustSingleRangeAfterGeneralEdit(
                        group, mirror, false, editOffset, editEnd, postEditOffset, charsDeleted, netDelta);
            }
        }
    }

    private boolean adjustSingleRangeAfterGeneralEdit(@NonNull TabstopGroup ownerGroup,
                                                      @NonNull TextRange target,
                                                      boolean isGroupPrimary,
                                                      int editOffset,
                                                      int editEnd,
                                                      int postEditOffset,
                                                      int charsDeleted,
                                                      int netDelta) {
        int tStart = target.getStart();
        int tEnd = target.getEnd();

        if (tStart >= editEnd) {
            target.shift(netDelta);
            return false;
        }
        if (tEnd <= editOffset) {
            return false;
        }

        boolean spansRange = charsDeleted > 0
                && tStart >= editOffset
                && tEnd <= editEnd
                && (tEnd > tStart || (tStart > editOffset && tEnd < editEnd));
        if (spansRange) {
            if (isGroupPrimary && !ownerGroup.isFinalTabstop()) {
                ownerGroup.markConsumed();
            }
            target.setStart(postEditOffset);
            target.setEnd(postEditOffset);
            return isGroupPrimary && !ownerGroup.isFinalTabstop();
        }

        if (editOffset >= tStart && editEnd <= tEnd) {
            target.setEnd(Math.max(tStart, tEnd + netDelta));
        } else if (editOffset < tStart && editEnd > tStart && editEnd < tEnd) {
            int remaining = tEnd - editEnd;
            target.setStart(postEditOffset);
            target.setEnd(postEditOffset + remaining);
        } else if (editOffset >= tStart && editOffset < tEnd && editEnd > tEnd) {
            target.setEnd(editOffset);
        }
        return false;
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

    private int synchronizeMirrors(@NonNull TabstopGroup group, @NonNull Content content) {
        isSynchronizingMirrors = true;
        int prePrimaryDelta = 0;
        try {
            TextRange primary = group.getPrimaryRange();
            int docLen = content.totalLength();
            if (primary.getStart() < 0 || primary.getEnd() < primary.getStart() || primary.getEnd() > docLen) {
                cancel();
                return 0;
            }
            String newText = content.getSubstring(primary.getStart(), primary.getEnd());

            // Sort mirrors by start offset ascending, tie-breaking by creation order so incremental shifts propagate monotonically
            List<TextRange> sortedMirrors = new ArrayList<>(group.getMirrorRanges());
            sortedMirrors.sort((m1, m2) -> {
                int cmp = Integer.compare(m1.getStart(), m2.getStart());
                if (cmp != 0) return cmp;
                return Integer.compare(m1.getCreationOrder(), m2.getCreationOrder());
            });

            for (TextRange mirror : sortedMirrors) {
                int mStart = mirror.getStart();
                int oldMirrorEnd = mirror.getEnd();
                int currentDocLen = content.totalLength();
                if (mStart < 0 || oldMirrorEnd < mStart || oldMirrorEnd > currentDocLen) {
                    cancel();
                    return 0;
                }

                int mirrorDelta = newText.length() - (oldMirrorEnd - mStart);
                String oldText = content.getSubstring(mStart, oldMirrorEnd);

                boolean isPreceding = (oldMirrorEnd < primary.getStart())
                        || (oldMirrorEnd == primary.getStart() && isDownstream(primary, mirror, oldMirrorEnd));
                if (isPreceding) {
                    prePrimaryDelta += mirrorDelta;
                }

                if (documentEditor != null) {
                    documentEditor.replaceText(mStart, oldMirrorEnd, oldText, newText);
                } else {
                    ContentPosition startPos = content.positionAt(mStart);
                    ContentPosition endPos = content.positionAt(oldMirrorEnd);
                    content.replace(startPos.line, startPos.column, endPos.line, endPos.column, newText);
                }

                mirror.setEnd(mStart + newText.length());
                snippetEnd = Math.max(snippetStart, snippetEnd + mirrorDelta);

                if (mirrorDelta != 0) {
                    shiftAllRangesAfterMirror(mirror, oldMirrorEnd, mirrorDelta);
                }
            }

            if (listener != null) {
                listener.onMirrorSynchronized(prePrimaryDelta);
            }
            return prePrimaryDelta;
        } finally {
            isSynchronizingMirrors = false;
        }
    }

    private void shiftAllRangesAfterMirror(@NonNull TextRange updatedMirror, int oldMirrorEnd, int mirrorDelta) {
        for (TabstopGroup group : groups) {
            TextRange primary = group.getPrimaryRange();
            if (primary != updatedMirror) {
                if (isNestedIn(updatedMirror, primary)) {
                    primary.setEnd(Math.max(primary.getStart(), primary.getEnd() + mirrorDelta));
                } else if (isDownstream(primary, updatedMirror, oldMirrorEnd)) {
                    primary.shift(mirrorDelta);
                }
            }
            for (TextRange targetMirror : group.getMirrorRanges()) {
                if (targetMirror != updatedMirror) {
                    if (isNestedIn(updatedMirror, targetMirror)) {
                        targetMirror.setEnd(Math.max(targetMirror.getStart(), targetMirror.getEnd() + mirrorDelta));
                    } else if (isDownstream(targetMirror, updatedMirror, oldMirrorEnd)) {
                        targetMirror.shift(mirrorDelta);
                    }
                }
            }
        }
    }

    /**
     * Determines whether candidate range {@code b} lies downstream of source range {@code a} whose
     * previous end coordinate was {@code oldAEnd}.
     *
     * <p>For identical boundary offsets (e.g. adjacent zero-width ranges where {@code b.start == oldAEnd}),
     * range {@code b} is only considered downstream if its monotonic creation order index is greater
     * than {@code a}'s.
     */
    static boolean isDownstream(@NonNull TextRange b, @NonNull TextRange a, int oldAEnd) {
        int bStart = b.getStart();
        if (bStart > oldAEnd) {
            return true;
        }
        if (bStart == oldAEnd) {
            return b.getCreationOrder() > a.getCreationOrder();
        }
        return false;
    }
}

