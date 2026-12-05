package com.cocode.vcode.ide.views.editor;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.views.util.SyntaxColorPaletteLoader;

import java.io.Closeable;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates incremental viewport syntax highlighting, multi-line tokenizer state propagation,
 * rainbow bracket coloring, and highlighter lifecycle off the UI thread.
 */
public final class EditorHighlightController {

    public static final int LARGE_FILE_LINE_THRESHOLD = 10000;
    private static final int VIEWPORT_BUFFER_LINES = 200;

    /**
     * Minimal viewport callbacks required to scope background highlighting to visible rows.
     */
    public interface Host {
        int getViewHeight();
        int getScrollYPx();
        void invalidateView();
        void postInvalidateOnAnimation();
    }

    private final EditorState state;
    private final VisualLayoutEngine layout;
    private final EditorRenderer renderer;
    private final Host host;

    @Nullable
    private volatile SyntaxHighlighter syntaxHighlighter;
    private final Object stateRangeLock = new Object();
    private int stateDirtyFromLine = 0;
    private int stateDirtyConvergeLine = 0;
    private int propagatedUpToLine = -1;
    private long lastHighlightedContentVersion = -1L;

    private final AtomicBoolean highlightScheduled = new AtomicBoolean(false);
    private final AtomicLong highlightRequestSeq = new AtomicLong(0L);
    private final AtomicInteger highlightGeneration = new AtomicInteger(0);
    private final AtomicLong pendingHighlightRange = new AtomicLong(-1L);

    public EditorHighlightController(@NonNull EditorState state,
                                     @NonNull VisualLayoutEngine layout,
                                     @NonNull EditorRenderer renderer,
                                     @NonNull Host host) {
        this.state = state;
        this.layout = layout;
        this.renderer = renderer;
        this.host = host;
    }

    public static int countNewlines(@Nullable CharSequence text) {
        if (text == null) return 0;
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    public void setFileType(@Nullable Context context, @Nullable FileType fileType) {
        state.setFileType(fileType);
        SyntaxHighlighter nextHighlighter = null;
        if (fileType != null) {
            SyntaxColorPalette palette = context != null
                    ? SyntaxColorPaletteLoader.load(context)
                    : SyntaxColorPalette.Global.get();
            LanguageHub.getInstance().setColorPalette(palette);
            nextHighlighter = LanguageHub.getInstance().createHighlighter(palette, fileType);
        }
        applySyntaxHighlighter(nextHighlighter);
    }

    public void applySyntaxHighlighter(@Nullable SyntaxHighlighter nextHighlighter) {
        SyntaxHighlighter oldHighlighter = this.syntaxHighlighter;
        this.syntaxHighlighter = nextHighlighter;
        if (oldHighlighter instanceof Closeable && oldHighlighter != nextHighlighter) {
            final Closeable toClose = (Closeable) oldHighlighter;
            Scheduler.getInstance().runOnCpu(() -> {
                try {
                    toClose.close();
                } catch (Exception ignored) {
                }
            });
        }
        Content content = state.getContent();
        if (nextHighlighter != null) {
            nextHighlighter.setContent(content);
        }
        File currentFile = state.getCurrentFile();
        if (nextHighlighter != null && currentFile != null) {
            nextHighlighter.setDocumentUri(currentFile.getAbsolutePath());
        }
        content.acquireReadLock();
        try {
            int count = content.lineCount();
            for (int i = 0; i < count; i++) {
                ContentLine line = content.getLine(i);
                if (line != null && line.getTokens() != null) {
                    if (nextHighlighter == null) {
                        line.setTokens(null);
                    } else {
                        line.markTokensDirty();
                    }
                }
            }
        } finally {
            content.releaseReadLock();
        }
        resetHighlightState();
        scheduleHighlight();
        host.invalidateView();
    }

    @Nullable
    public SyntaxHighlighter getSyntaxHighlighter() {
        return syntaxHighlighter;
    }

    public void onCurrentFileChanged(@Nullable File file) {
        if (file != null && syntaxHighlighter != null) {
            syntaxHighlighter.setDocumentUri(file.getAbsolutePath());
        }
    }

    public void onContentReloaded() {
        SyntaxHighlighter activeHl = this.syntaxHighlighter;
        if (activeHl != null) {
            activeHl.setContent(state.getContent());
        }
    }

    public void setForceLargeFileHighlighting(boolean force) {
        if (state.getConfig().forceLargeFileHighlighting != force) {
            state.getConfig().forceLargeFileHighlighting = force;
            scheduleHighlight();
            host.invalidateView();
        }
    }

    public void setRainbowBrackets(boolean rainbowBrackets) {
        if (state.getConfig().rainbowBrackets == rainbowBrackets) {
            return;
        }
        state.getConfig().rainbowBrackets = rainbowBrackets;
        Content content = state.getContent();
        content.acquireReadLock();
        try {
            int count = content.lineCount();
            for (int i = 0; i < count; i++) {
                ContentLine line = content.getLine(i);
                if (line != null && line.getTokens() != null) {
                    line.markTokensDirty();
                }
            }
        } finally {
            content.releaseReadLock();
        }
        resetHighlightState();
        scheduleHighlight();
        host.postInvalidateOnAnimation();
    }

    public void markHighlightDirtyFromEdit(int startLine, int affectedEndLine, int lineDelta) {
        int safeStart = Math.max(0, startLine);
        int safeEnd = Math.max(safeStart, affectedEndLine);
        synchronized (stateRangeLock) {
            if (lineDelta != 0 && propagatedUpToLine >= safeStart) {
                propagatedUpToLine = Math.max(safeStart - 1, propagatedUpToLine + lineDelta);
            }
            if (safeStart < stateDirtyFromLine) {
                stateDirtyFromLine = safeStart;
            }
            if (safeEnd > stateDirtyConvergeLine) {
                stateDirtyConvergeLine = safeEnd;
            }
        }
    }

    public void resetHighlightState() {
        synchronized (stateRangeLock) {
            stateDirtyFromLine = 0;
            stateDirtyConvergeLine = 0;
            propagatedUpToLine = -1;
            lastHighlightedContentVersion = -1L;
        }
        highlightGeneration.incrementAndGet();
    }

    public void scheduleHighlight() {
        if (syntaxHighlighter == null) return;
        Content content = state.getContent();
        int lineCount = content.lineCount();
        if (lineCount <= 0) return;
        if (lineCount > LARGE_FILE_LINE_THRESHOLD && !state.getConfig().forceLargeFileHighlighting) {
            return;
        }

        int firstLine = 0;
        int lastLine = Math.min(lineCount - 1, VIEWPORT_BUFFER_LINES);
        int lineHeightPx = layout.getLineHeightPx();
        int viewH = host.getViewHeight();
        if (lineHeightPx > 0 && viewH > 0) {
            int scrollY = host.getScrollYPx();
            int firstVisualRow = scrollY / lineHeightPx;
            int lastVisualRow = (scrollY + viewH) / lineHeightPx + 1;
            firstLine = Math.max(0, layout.visualRowToLogicalLine(firstVisualRow) - 5);
            lastLine = Math.min(lineCount - 1, layout.visualRowToLogicalLine(lastVisualRow) + 10);
        }
        scheduleViewportHighlight(firstLine, lastLine);
    }

    public void scheduleViewportHighlight(int startLine, int endLine) {
        if (syntaxHighlighter == null) return;
        Content content = state.getContent();
        int lineCount = content.lineCount();
        if (lineCount <= 0) return;
        if (lineCount > LARGE_FILE_LINE_THRESHOLD && !state.getConfig().forceLargeFileHighlighting) {
            return;
        }

        int safeStart = Math.max(0, Math.min(startLine, lineCount - 1));
        int safeEnd = Math.max(safeStart, Math.min(endLine, lineCount - 1));
        long packed = (((long) safeStart) << 32) | (safeEnd & 0xFFFFFFFFL);

        pendingHighlightRange.set(packed);
        highlightRequestSeq.incrementAndGet();
        if (!highlightScheduled.compareAndSet(false, true)) {
            return;
        }
        Scheduler.getInstance().runOnCpu(this::runViewportHighlightWorker);
    }

    private void runViewportHighlightWorker() {
        long handledSeq = highlightRequestSeq.get();
        Content content = state.getContent();
        try {
            int abortRetries = 0;
            while (true) {
                handledSeq = highlightRequestSeq.get();
                long packed = pendingHighlightRange.get();
                if (packed < 0L) break;

                int reqStart = (int) (packed >>> 32);
                int reqEnd = (int) packed;
                final SyntaxHighlighter hl = this.syntaxHighlighter;
                final FileType ft = state.getFileType();
                final boolean rb = state.getConfig().rainbowBrackets;
                final int[] rbColors = renderer.getRainbowColors();
                final int gen = highlightGeneration.get();
                if (hl == null) break;

                boolean anyUpdated = false;
                boolean aborted = false;

                content.acquireReadLock();
                try {
                    long ver = content.getVersion();
                    int lineCount = content.lineCount();
                    if (lineCount > 0 && (lineCount <= LARGE_FILE_LINE_THRESHOLD || state.getConfig().forceLargeFileHighlighting)) {
                        int safeStart = Math.max(0, Math.min(reqStart, lineCount - 1));
                        int safeEnd = Math.max(safeStart, Math.min(reqEnd, lineCount - 1));

                        int dirtyStart;
                        int convergeEnd;
                        int maxValid;
                        long lastVer;
                        synchronized (stateRangeLock) {
                            dirtyStart = stateDirtyFromLine;
                            convergeEnd = stateDirtyConvergeLine;
                            maxValid = propagatedUpToLine;
                            lastVer = lastHighlightedContentVersion;
                        }

                        if (dirtyStart <= safeEnd) {
                            aborted = propagateTokenizerState(content, hl, ft, gen, ver, lineCount,
                                    dirtyStart, convergeEnd, maxValid, safeEnd);
                        }

                        if (!aborted && content.getVersion() == ver && highlightGeneration.get() == gen) {
                            boolean needsHl = needsViewportHighlight(content, hl, rb, ver, lastVer, safeStart, safeEnd);
                            if (needsHl) {
                                hl.highlightViewport(content, safeStart, safeEnd);
                                anyUpdated = true;
                                aborted = applyViewportTokens(content, hl, ft, rb, rbColors, gen, ver,
                                        lineCount, safeStart, safeEnd);
                                if (!aborted && content.getVersion() == ver && highlightGeneration.get() == gen) {
                                    synchronized (stateRangeLock) {
                                        if (content.getVersion() == ver && highlightGeneration.get() == gen) {
                                            lastHighlightedContentVersion = ver;
                                        }
                                    }
                                }
                            }
                        } else if (!aborted) {
                            aborted = true;
                        }
                    }
                } finally {
                    content.releaseReadLock();
                }

                if (anyUpdated && !aborted) {
                    host.postInvalidateOnAnimation();
                }
                if (aborted && ++abortRetries < 3) {
                    continue;
                }
                break;
            }
        } finally {
            highlightScheduled.set(false);
            if (highlightRequestSeq.get() != handledSeq
                    && highlightScheduled.compareAndSet(false, true)) {
                Scheduler.getInstance().runOnCpu(this::runViewportHighlightWorker);
            }
        }
    }

    private boolean propagateTokenizerState(@NonNull Content content,
                                            @NonNull SyntaxHighlighter hl,
                                            @Nullable FileType ft,
                                            int gen,
                                            long ver,
                                            int lineCount,
                                            int dirtyStart,
                                            int convergeEnd,
                                            int maxValid,
                                            int safeEnd) {
        int sLine = Math.max(0, dirtyStart);
        int tokState = (sLine > 0) ? content.getLine(sLine - 1).getTokenizerEndState() : 0;
        int depth = (sLine > 0) ? content.getLine(sLine - 1).getBracketEndDepth() : 0;
        int lastProcessed = sLine - 1;
        boolean converged = false;

        for (int li = sLine; li < lineCount; li++) {
            if (content.getVersion() != ver || highlightGeneration.get() != gen) {
                return true;
            }
            ContentLine line = content.getLine(li);
            if (li > convergeEnd && li <= maxValid && li > sLine
                    && line.getTokenizerStartState() == tokState
                    && line.getBracketStartDepth() == depth) {
                converged = true;
                break;
            }
            if (li > safeEnd && li > convergeEnd) {
                break;
            }
            if (line.getTokenizerStartState() != tokState || line.getBracketStartDepth() != depth) {
                line.setTokenizerStartState(tokState);
                line.setBracketStartDepth(depth);
                line.markTokensDirty();
            }
            int newState = hl.computeEndState(line, tokState);
            int newDepth = BracketMatcher.computeBracketDepth(line, depth, tokState, ft);
            if (line.getTokenizerEndState() != newState || line.getBracketEndDepth() != newDepth) {
                line.setTokenizerEndState(newState);
                line.setBracketEndDepth(newDepth);
                if (li + 1 < lineCount) {
                    content.getLine(li + 1).markTokensDirty();
                }
            }
            tokState = newState;
            depth = newDepth;
            lastProcessed = li;
        }

        if (content.getVersion() == ver && highlightGeneration.get() == gen) {
            synchronized (stateRangeLock) {
                if (content.getVersion() == ver && highlightGeneration.get() == gen) {
                    if (converged) {
                        stateDirtyFromLine = Math.max(stateDirtyFromLine, maxValid + 1);
                        stateDirtyConvergeLine = 0;
                    } else if (lastProcessed >= sLine) {
                        stateDirtyFromLine = Math.max(stateDirtyFromLine, Math.min(lineCount, lastProcessed + 1));
                        if (lastProcessed > propagatedUpToLine) {
                            propagatedUpToLine = lastProcessed;
                        }
                        if (lastProcessed >= stateDirtyConvergeLine) {
                            stateDirtyConvergeLine = 0;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean needsViewportHighlight(@NonNull Content content,
                                                  @NonNull SyntaxHighlighter hl,
                                                  boolean rainbowBrackets,
                                                  long ver,
                                                  long lastVer,
                                                  int safeStart,
                                                  int safeEnd) {
        if (hl.requiresViewportRehighlightOnEdit() && lastVer != ver) {
            return true;
        }
        for (int l = safeStart; l <= safeEnd; l++) {
            ContentLine lineObj = content.getLine(l);
            if (lineObj.getTokens() == null
                    || lineObj.isTokensDirty()
                    || (rainbowBrackets && !lineObj.isRainbowApplied())
                    || (!rainbowBrackets && lineObj.isRainbowApplied())) {
                return true;
            }
        }
        return false;
    }

    private static boolean applyViewportTokens(@NonNull Content content,
                                               @NonNull SyntaxHighlighter hl,
                                               @Nullable FileType ft,
                                               boolean rb,
                                               @Nullable int[] rbColors,
                                               int gen,
                                               long ver,
                                               int lineCount,
                                               int safeStart,
                                               int safeEnd) {
        for (int l = safeStart; l <= safeEnd && l < lineCount; l++) {
            if (content.getVersion() != ver) {
                return true;
            }
            ContentLine lineObj = content.getLine(l);
            List<HighlightToken> lineTokens = lineObj.getTokens();
            if (lineTokens == null || lineObj.isTokensDirty()) {
                int lineState = lineObj.getTokenizerStartState();
                List<HighlightToken> fallbackTokens = hl.tokenizeLine(lineObj.toLineString(), l, lineState);
                if (rb && fallbackTokens != null) {
                    List<HighlightToken> rbCopy = new ArrayList<>(fallbackTokens);
                    BracketMatcher.applyRainbowBrackets(
                            rbCopy, lineObj.toLineString(), rbColors,
                            lineObj.getBracketStartDepth(), lineState, l, ft);
                    lineObj.setTokens(rbCopy, true);
                } else {
                    lineObj.setTokens(fallbackTokens, false);
                }
            } else if (rb && !lineObj.isRainbowApplied()) {
                List<HighlightToken> rbCopy = new ArrayList<>(lineTokens);
                BracketMatcher.applyRainbowBrackets(
                        rbCopy, lineObj.toLineString(), rbColors,
                        lineObj.getBracketStartDepth(), lineObj.getTokenizerStartState(), l, ft);
                lineObj.setTokens(rbCopy, true);
            }
        }
        return false;
    }
}
