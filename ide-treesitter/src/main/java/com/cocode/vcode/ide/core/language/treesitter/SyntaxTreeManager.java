package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.Utf8EditRecord;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single authoritative Tree-sitter CST manager per open document.
 *
 * <p>Enforces one incremental parse per document mutation using thread-local {@code TSParser*}
 * handles and reference-counted {@link CstHandle} / {@link CstLease} guards. When an active reader
 * holds a lease ({@code refCount > 1}), edits clone the underlying tree via
 * {@link NativeTreeSitterBridge#nativeCopyTree(long)} before {@code ts_tree_edit} runs so readers
 * always traverse a 100% immutable snapshot.
 */
public final class SyntaxTreeManager implements SyntaxTreePort {

    private static final class DocumentTreeSlot {
        final String canonicalUri;
        final Object writeLock = new Object();
        @Nullable
        volatile CstHandle currentHandle;

        DocumentTreeSlot(@NonNull String canonicalUri) {
            this.canonicalUri = canonicalUri;
        }
    }

    private static volatile SyntaxTreeManager instance;

    private final ConcurrentHashMap<String, DocumentTreeSlot> slots = new ConcurrentHashMap<>();
    private final ThreadLocal<Map<Integer, Long>> threadLocalParsers = ThreadLocal.withInitial(HashMap::new);
    private final Set<Long> trackedParsers = ConcurrentHashMap.newKeySet();

    private final AtomicLong totalParseCount = new AtomicLong(0L);
    private final AtomicLong incrementalParseCount = new AtomicLong(0L);
    private volatile boolean shutDown = false;

    public SyntaxTreeManager() {
        NativeTreeSitterBridge.registerGlobalPort();
        if (instance == null) {
            instance = this;
        }
    }

    @NonNull
    public static SyntaxTreeManager getInstance() {
        SyntaxTreeManager current = instance;
        if (current == null) {
            synchronized (SyntaxTreeManager.class) {
                current = instance;
                if (current == null) {
                    current = new SyntaxTreeManager();
                    instance = current;
                }
            }
        }
        SyntaxTreePort.Global.set(current);
        return current;
    }

    public static void installInstance(@NonNull SyntaxTreeManager manager) {
        SyntaxTreeManager prev = instance;
        instance = Objects.requireNonNull(manager, "manager must not be null");
        SyntaxTreePort.Global.set(instance);
        if (prev != null && prev != manager) {
            prev.shutdown();
        }
    }

    @VisibleForTesting
    public static void resetForTest() {
        SyntaxTreeManager prev = instance;
        instance = null;
        SyntaxTreePort.Global.set(null);
        if (prev != null) {
            prev.shutdown();
        }
        CstHandle.resetActiveHandleCountForTest();
    }

    public long getTotalParseCount() {
        return totalParseCount.get();
    }

    public long getIncrementalParseCount() {
        return incrementalParseCount.get();
    }

    @VisibleForTesting
    public void resetMetricsForTest() {
        totalParseCount.set(0L);
        incrementalParseCount.set(0L);
    }

    @Nullable
    public CstLease onDocumentOpened(@NonNull String uri, @NonNull TextSnapshot snapshot) {
        if (shutDown) {
            return null;
        }
        String key = canonicalKey(uri);
        DocumentTreeSlot slot = slots.computeIfAbsent(key, DocumentTreeSlot::new);
        synchronized (slot.writeLock) {
            if (shutDown) {
                return null;
            }
            CstHandle existing = slot.currentHandle;
            if (existing != null && existing.matchesSnapshot(snapshot)) {
                return existing.acquire();
            }
            CstHandle fresh = parseHandleLocked(slot, key, snapshot, null, null);
            return swapSlotHandleLocked(slot, fresh);
        }
    }

    @Nullable
    public CstLease onDocumentChanged(@NonNull String uri,
                                      @NonNull TextSnapshot snapshot,
                                      @Nullable List<Utf8EditRecord> edits) {
        return onDocumentChanged(uri, snapshot, edits, null);
    }

    @Nullable
    public CstLease onDocumentChanged(@NonNull String uri,
                                      @NonNull TextSnapshot snapshot,
                                      @Nullable List<Utf8EditRecord> edits,
                                      @Nullable CancellationToken token) {
        if (shutDown) {
            return null;
        }
        String key = canonicalKey(uri);
        DocumentTreeSlot slot = slots.computeIfAbsent(key, DocumentTreeSlot::new);
        synchronized (slot.writeLock) {
            if (shutDown) {
                return null;
            }
            CstHandle existing = slot.currentHandle;
            if (existing != null && existing.matchesSnapshot(snapshot)) {
                return existing.acquire();
            }
            CstHandle next = parseHandleLocked(slot, key, snapshot, edits, token);
            if (token != null && token.isCancelled() && next == null) {
                return existing != null ? existing.acquire() : null;
            }
            return swapSlotHandleLocked(slot, next);
        }
    }

    @Nullable
    @Override
    public CstLease onDocumentChanged(@NonNull String uri,
                                      @NonNull TextSnapshot snapshot,
                                      @Nullable DocumentStore.EditDiff diff) {
        return onDocumentChanged(uri, snapshot, diff, null);
    }

    @Nullable
    @Override
    public CstLease onDocumentChanged(@NonNull String uri,
                                      @NonNull TextSnapshot snapshot,
                                      @Nullable DocumentStore.EditDiff diff,
                                      @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return acquireLatest(uri);
        }
        List<Utf8EditRecord> edits = null;
        if (diff != null && snapshot != null) {
            Utf8EditRecord record = toUtf8EditRecord(snapshot, diff);
            if (record != null) {
                edits = Collections.singletonList(record);
            }
        }
        return onDocumentChanged(uri, snapshot, edits, token);
    }

    public void onDocumentClosed(@NonNull String uri) {
        String key = canonicalKey(uri);
        String embeddedPrefix = key + "#embedded#";
        DocumentTreeSlot hostSlot = slots.remove(key);
        if (hostSlot != null) {
            releaseSlotHandle(hostSlot);
        }
        for (String candidateKey : new ArrayList<>(slots.keySet())) {
            if (candidateKey.startsWith(embeddedPrefix)) {
                DocumentTreeSlot subSlot = slots.remove(candidateKey);
                if (subSlot != null) {
                    releaseSlotHandle(subSlot);
                }
            }
        }
    }

    private void releaseSlotHandle(@NonNull DocumentTreeSlot slot) {
        CstHandle oldHandle;
        synchronized (slot.writeLock) {
            oldHandle = slot.currentHandle;
            slot.currentHandle = null;
        }
        if (oldHandle != null) {
            oldHandle.release();
        }
    }

    public boolean isHandleActive(@NonNull String uri, long handleId) {
        if (shutDown || handleId <= 0L) {
            return false;
        }
        DocumentTreeSlot slot = slots.get(canonicalKey(uri));
        if (slot == null) {
            return false;
        }
        CstHandle current = slot.currentHandle;
        return current != null && !current.isDisposed() && current.getHandleId() == handleId;
    }

    @Nullable
    public CstLease acquireLatest(@NonNull String uri) {
        if (shutDown) {
            return null;
        }
        DocumentTreeSlot slot = slots.get(canonicalKey(uri));
        if (slot == null) {
            return null;
        }
        CstHandle handle = slot.currentHandle;
        return handle != null ? handle.acquire() : null;
    }

    @Nullable
    public CstLease acquireOrParse(@NonNull String uri,
                                   @NonNull TextSnapshot snapshot,
                                   @Nullable CancellationToken token) {
        return acquireOrParse(uri, snapshot, null, token);
    }

    @Nullable
    public CstLease acquireOrParse(@NonNull String uri,
                                   @NonNull TextSnapshot snapshot,
                                   @Nullable DocumentStore.EditDiff pendingDiff,
                                   @Nullable CancellationToken token) {
        if (shutDown) {
            return null;
        }
        String key = resolveEffectiveSlotKey(canonicalKey(uri), snapshot.getLanguageId());
        DocumentTreeSlot slot = slots.get(key);
        if (slot != null) {
            CstHandle current = slot.currentHandle;
            if (current != null && current.matchesSnapshot(snapshot)) {
                CstLease lease = current.acquire();
                if (lease != null) {
                    return lease;
                }
            }
        }
        if (token != null && token.isCancelled()) {
            return slot != null && slot.currentHandle != null ? slot.currentHandle.acquire() : null;
        }

        slot = slots.computeIfAbsent(key, DocumentTreeSlot::new);
        synchronized (slot.writeLock) {
            if (shutDown) {
                return null;
            }
            CstHandle current = slot.currentHandle;
            if (current != null && current.matchesSnapshot(snapshot)) {
                CstLease lease = current.acquire();
                if (lease != null) {
                    return lease;
                }
            }
            List<Utf8EditRecord> edits = null;
            if (pendingDiff != null) {
                Utf8EditRecord rec = toUtf8EditRecord(snapshot, pendingDiff);
                if (rec != null) {
                    edits = Collections.singletonList(rec);
                }
            }
            CstHandle fresh = parseHandleLocked(slot, key, snapshot, edits, token);
            return swapSlotHandleLocked(slot, fresh);
        }
    }

    /**
     * Prevents virtual embedded CSS/JS projections from overwriting a host HTML/Markdown slot
     * that shares the same document URI.
     */
    @NonNull
    private String resolveEffectiveSlotKey(@NonNull String canonicalUri, @Nullable String requestedLangId) {
        if (requestedLangId == null || requestedLangId.isEmpty()) {
            return canonicalUri;
        }
        DocumentTreeSlot hostSlot = slots.get(canonicalUri);
        if (hostSlot != null) {
            CstHandle host = hostSlot.currentHandle;
            if (host != null && !host.isDisposed() && !host.getLanguageId().equalsIgnoreCase(requestedLangId)) {
                return canonicalUri + "#embedded#" + requestedLangId.toLowerCase(Locale.ROOT);
            }
        }
        return canonicalUri;
    }

    /**
     * Acquires a lease matching {@code content.getVersion()} for viewport highlighting, reusing an
     * up-to-date slot handle when available or updating incrementally from queued UTF-8 edits.
     */
    @Nullable
    public CstLease acquireForContent(@NonNull String uri,
                                      @NonNull String languageId,
                                      @NonNull Content content,
                                      @Nullable List<Utf8EditRecord> pendingEdits) {
        if (shutDown) {
            return null;
        }
        String key = canonicalKey(uri);
        long targetVersion = content.getVersion();
        int charLen = content.length();

        DocumentTreeSlot slot = slots.get(key);
        if (slot != null) {
            CstHandle current = slot.currentHandle;
            if (current != null && current.getDocumentVersion() == targetVersion && current.getTextLength() == charLen) {
                CstLease lease = current.acquire();
                if (lease != null) {
                    return lease;
                }
            }
        }

        slot = slots.computeIfAbsent(key, DocumentTreeSlot::new);
        synchronized (slot.writeLock) {
            if (shutDown) {
                return null;
            }
            CstHandle current = slot.currentHandle;
            if (current != null && current.getDocumentVersion() == targetVersion && current.getTextLength() == charLen) {
                CstLease lease = current.acquire();
                if (lease != null) {
                    return lease;
                }
            }

            Content.ContentSnapshot contentSnap = content.snapshot();
            String resolvedText = contentSnap.toText();
            long actualVersion = contentSnap.getVersion();
            TextSnapshot snapshot = new TextSnapshot(key, (int) Math.min(Integer.MAX_VALUE, actualVersion), languageId, resolvedText);

            List<Utf8EditRecord> editsToApply = null;
            if (current != null
                    && pendingEdits != null
                    && !pendingEdits.isEmpty()
                    && pendingEdits.get(0).fromVersion == current.getDocumentVersion()
                    && pendingEdits.get(pendingEdits.size() - 1).toVersion == actualVersion) {
                editsToApply = pendingEdits;
            }

            CstHandle next = parseHandleLocked(slot, key, snapshot, actualVersion, resolvedText, editsToApply, null);
            return swapSlotHandleLocked(slot, next);
        }
    }

    public boolean hasDocument(@NonNull String uri) {
        DocumentTreeSlot slot = slots.get(canonicalKey(uri));
        return slot != null && slot.currentHandle != null && !slot.currentHandle.isDisposed();
    }

    public void shutdown() {
        shutDown = true;
        List<DocumentTreeSlot> allSlots = new ArrayList<>(slots.values());
        slots.clear();
        for (int i = 0; i < allSlots.size(); i++) {
            DocumentTreeSlot slot = allSlots.get(i);
            CstHandle oldHandle;
            synchronized (slot.writeLock) {
                oldHandle = slot.currentHandle;
                slot.currentHandle = null;
            }
            if (oldHandle != null) {
                oldHandle.release();
            }
        }
        if (NativeTreeSitterBridge.isAvailable()) {
            for (Long parserPtr : trackedParsers) {
                if (parserPtr != null && parserPtr != 0L) {
                    try {
                        NativeTreeSitterBridge.nativeDeleteParser(parserPtr);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        trackedParsers.clear();
        threadLocalParsers.remove();
    }

    @Nullable
    private CstLease swapSlotHandleLocked(@NonNull DocumentTreeSlot slot, @Nullable CstHandle next) {
        if (next == null) {
            return slot.currentHandle != null ? slot.currentHandle.acquire() : null;
        }
        CstHandle previous = slot.currentHandle;
        slot.currentHandle = next;
        CstLease lease = next.acquire();
        if (previous != null) {
            previous.release();
        }
        return lease;
    }

    @Nullable
    private CstHandle parseHandleLocked(@NonNull DocumentTreeSlot slot,
                                        @NonNull String canonicalUri,
                                        @NonNull TextSnapshot snapshot,
                                        @Nullable List<Utf8EditRecord> edits,
                                        @Nullable CancellationToken token) {
        String text = snapshot.getText();
        return parseHandleLocked(slot, canonicalUri, snapshot, snapshot.getVersion(), text, edits, token);
    }

    @Nullable
    private CstHandle parseHandleLocked(@NonNull DocumentTreeSlot slot,
                                        @NonNull String canonicalUri,
                                        @NonNull TextSnapshot snapshot,
                                        long version,
                                        @NonNull String text,
                                        @Nullable List<Utf8EditRecord> edits,
                                        @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return null;
        }

        String languageId = snapshot.getLanguageId();
        int grammarId = NativeTreeSitterBridge.resolveGrammarId(languageId);
        int textLength = text.length();
        int textHash = text.hashCode();

        if (grammarId == NativeTreeSitterBridge.LANG_NONE || !NativeTreeSitterBridge.ensureNativeLoaded()) {
            totalParseCount.incrementAndGet();
            return new CstHandle(0L, version, canonicalUri, languageId, snapshot, textLength, textHash, null);
        }

        long parserPtr = acquireParserForThread(grammarId);
        if (parserPtr == 0L) {
            totalParseCount.incrementAndGet();
            return new CstHandle(0L, version, canonicalUri, languageId, snapshot, textLength, textHash, null);
        }

        long cancelFlag = 0L;
        final AtomicBoolean flagActive = new AtomicBoolean(true);
        Runnable cancelListener = null;
        if (token != null) {
            try {
                cancelFlag = NativeTreeSitterBridge.nativeCreateCancellationFlag();
                final long flagRef = cancelFlag;
                cancelListener = () -> {
                    if (flagActive.get()) {
                        try {
                            NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                token.onCancelled(cancelListener);
                if (token.isCancelled()) {
                    NativeTreeSitterBridge.nativeSetCancellationFlag(flagRef, true);
                }
            } catch (Throwable ignored) {
                cancelFlag = 0L;
            }
        }

        long newTreePtr = 0L;
        boolean incrementalUsed = false;
        long clonedEditTreePtr = 0L;

        try {
            CstHandle previous = slot.currentHandle;
            byte[] utf8Bytes = text.getBytes(StandardCharsets.UTF_8);
            TextSource source = TextSource.from(text);

            // Reuse the prior TSTree incrementally ONLY for a single contiguous edit whose
            // version and text-length delta match the cached handle; multi-edit bursts or full
            // snapshot reloads fall back to a clean full parse so reused subtrees never drift.
            boolean canIncremental = previous != null
                    && !previous.isDisposed()
                    && previous.getNativeTreePtr() != 0L
                    && edits != null
                    && edits.size() == 1
                    && previous.getLanguageId().equalsIgnoreCase(languageId)
                    && (previous.getDocumentVersion() <= 0 || version <= 0
                        || (edits.get(0).fromVersion == previous.getDocumentVersion()
                            && edits.get(0).toVersion == version));

            if (canIncremental) {
                long baseTreePtr = previous.getNativeTreePtr();
                // Copy before ts_tree_edit whenever readers hold active leases on the prior handle
                if (previous.refCount() > 1) {
                    long copyPtr = NativeTreeSitterBridge.nativeCopyTree(baseTreePtr);
                    if (copyPtr != 0L) {
                        clonedEditTreePtr = copyPtr;
                        baseTreePtr = copyPtr;
                    }
                }
                for (int i = 0; i < edits.size(); i++) {
                    Utf8EditRecord e = edits.get(i);
                    NativeTreeSitterBridge.nativeEditTree(
                            baseTreePtr,
                            e.startByte, e.oldEndByte, e.newEndByte,
                            e.startRow, e.startColByte,
                            e.oldEndRow, e.oldEndColByte,
                            e.newEndRow, e.newEndColByte,
                            null);
                }
                newTreePtr = NativeTreeSitterBridge.nativeParse(parserPtr, source, utf8Bytes, baseTreePtr, cancelFlag);
                incrementalUsed = newTreePtr != 0L;
            }

            if (newTreePtr == 0L && (token == null || !token.isCancelled())) {
                newTreePtr = NativeTreeSitterBridge.nativeParse(parserPtr, source, utf8Bytes, 0L, cancelFlag);
            }

            if (token != null && token.isCancelled()) {
                if (newTreePtr != 0L) {
                    NativeTreeSitterBridge.nativeDeleteTree(newTreePtr);
                }
                return null;
            }

            totalParseCount.incrementAndGet();
            if (incrementalUsed) {
                incrementalParseCount.incrementAndGet();
            }

            List<EmbeddedSubTree> embeddedTrees = (newTreePtr != 0L)
                    ? buildEmbeddedSubTrees(newTreePtr, languageId, text, utf8Bytes)
                    : null;

            return new CstHandle(newTreePtr, version, canonicalUri, languageId, snapshot,
                    textLength, textHash, incrementalUsed, embeddedTrees);
        } finally {
            flagActive.set(false);
            if (token != null && cancelListener != null) {
                token.removeListener(cancelListener);
            }
            if (cancelFlag != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteCancellationFlag(cancelFlag);
                } catch (Throwable ignored) {
                }
            }
            if (clonedEditTreePtr != 0L) {
                try {
                    NativeTreeSitterBridge.nativeDeleteTree(clonedEditTreePtr);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Nullable
    private List<EmbeddedSubTree> buildEmbeddedSubTrees(long hostTreePtr,
                                                        @NonNull String languageId,
                                                        @NonNull String text,
                                                        @NonNull byte[] hostUtf8) {
        if ("html".equalsIgnoreCase(languageId) || "htm".equalsIgnoreCase(languageId)) {
            return buildHtmlEmbeddedTrees(text);
        }
        if ("markdown".equalsIgnoreCase(languageId) || "md".equalsIgnoreCase(languageId)) {
            return extractNativeInjectionsAsSubTrees(hostTreePtr, text);
        }
        return null;
    }

    @Nullable
    private List<EmbeddedSubTree> buildHtmlEmbeddedTrees(@NonNull String html) {
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        if (regions.isEmpty()) {
            return null;
        }

        List<HtmlEmbeddedProjector.EmbeddedRegion> classicScripts = new ArrayList<>();
        List<HtmlEmbeddedProjector.EmbeddedRegion> moduleScripts = new ArrayList<>();
        List<HtmlEmbeddedProjector.EmbeddedRegion> styleBlocks = new ArrayList<>();
        for (int i = 0; i < regions.size(); i++) {
            HtmlEmbeddedProjector.EmbeddedRegion r = regions.get(i);
            if (r.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                if (r.isModule) {
                    moduleScripts.add(r);
                } else {
                    classicScripts.add(r);
                }
            } else if (r.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                styleBlocks.add(r);
            }
        }

        List<EmbeddedSubTree> out = new ArrayList<>();

        // Classic multi-script projection inserts ';' boundaries outside each </script> to block ASI bleed
        if (!classicScripts.isEmpty()) {
            String virtualJs = HtmlEmbeddedProjector.projectVirtualText(html, classicScripts, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS);
            if (virtualJs != null) {
                long jsParser = acquireParserForThread(NativeTreeSitterBridge.LANG_JAVASCRIPT);
                if (jsParser != 0L) {
                    byte[] jsBytes = virtualJs.getBytes(StandardCharsets.UTF_8);
                    long jsTreePtr = NativeTreeSitterBridge.nativeParse(
                            jsParser, TextSource.from(virtualJs), jsBytes, 0L, 0L);
                    if (jsTreePtr != 0L) {
                        int firstOffset = classicScripts.get(0).startOffset;
                        int lastOffset = classicScripts.get(classicScripts.size() - 1).endOffset;
                        out.add(new EmbeddedSubTree(
                                "javascript", jsTreePtr,
                                firstOffset, lastOffset,
                                0, jsBytes.length,
                                0, 0, 0, 0, false));
                    }
                }
            }
        }

        if (!styleBlocks.isEmpty()) {
            String virtualCss = HtmlEmbeddedProjector.projectVirtualText(html, styleBlocks, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS);
            if (virtualCss != null) {
                long cssParser = acquireParserForThread(NativeTreeSitterBridge.LANG_CSS);
                if (cssParser != 0L) {
                    byte[] cssBytes = virtualCss.getBytes(StandardCharsets.UTF_8);
                    long cssTreePtr = NativeTreeSitterBridge.nativeParse(
                            cssParser, TextSource.from(virtualCss), cssBytes, 0L, 0L);
                    if (cssTreePtr != 0L) {
                        int firstOffset = styleBlocks.get(0).startOffset;
                        int lastOffset = styleBlocks.get(styleBlocks.size() - 1).endOffset;
                        out.add(new EmbeddedSubTree(
                                "css", cssTreePtr,
                                firstOffset, lastOffset,
                                0, cssBytes.length,
                                0, 0, 0, 0, false));
                    }
                }
            }
        }

        for (int i = 0; i < moduleScripts.size(); i++) {
            HtmlEmbeddedProjector.EmbeddedRegion r = moduleScripts.get(i);
            String virtualMod = HtmlEmbeddedProjector.projectVirtualText(html, r);
            if (virtualMod != null) {
                long jsParser = acquireParserForThread(NativeTreeSitterBridge.LANG_JAVASCRIPT);
                if (jsParser != 0L) {
                    byte[] modBytes = virtualMod.getBytes(StandardCharsets.UTF_8);
                    long modTreePtr = NativeTreeSitterBridge.nativeParse(
                            jsParser, TextSource.from(virtualMod), modBytes, 0L, 0L);
                    if (modTreePtr != 0L) {
                        out.add(new EmbeddedSubTree(
                                "javascript", modTreePtr,
                                r.startOffset, r.endOffset,
                                0, modBytes.length,
                                0, 0, 0, 0, true));
                    }
                }
            }
        }

        return out.isEmpty() ? null : out;
    }

    @Nullable
    private List<EmbeddedSubTree> extractNativeInjectionsAsSubTrees(long hostTreePtr, @NonNull String text) {
        try {
            EmbeddedTreeDescriptor[] descriptors = NativeTreeSitterBridge.nativeExtractInjections(hostTreePtr);
            if (descriptors == null || descriptors.length == 0) {
                return null;
            }
            List<EmbeddedSubTree> subTrees = new ArrayList<>(descriptors.length);
            for (int i = 0; i < descriptors.length; i++) {
                EmbeddedTreeDescriptor d = descriptors[i];
                if (d == null) {
                    continue;
                }
                if (d.getNativeTreeHandle() != 0L) {
                    subTrees.add(new EmbeddedSubTree(
                            d.getLanguageId(),
                            d.getNativeTreeHandle(),
                            Math.min(text.length(), Math.max(0, d.getStartByte())),
                            Math.min(text.length(), Math.max(0, d.getEndByte())),
                            d.getStartByte(),
                            d.getEndByte(),
                            d.getStartRow(),
                            d.getStartCol(),
                            d.getEndRow(),
                            d.getEndCol(),
                            false));
                }
            }
            return subTrees.isEmpty() ? null : subTrees;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @VisibleForTesting
    public int getTrackedParserCountForTest() {
        return trackedParsers.size();
    }

    private long acquireParserForThread(int grammarId) {
        if (shutDown || !NativeTreeSitterBridge.ensureNativeLoaded()) {
            return 0L;
        }
        Map<Integer, Long> perThread = threadLocalParsers.get();
        Long existing = perThread.get(grammarId);
        if (existing != null && existing != 0L && trackedParsers.contains(existing)) {
            return existing;
        }
        long ptr = NativeTreeSitterBridge.nativeNewParser(grammarId);
        if (ptr != 0L) {
            trackedParsers.add(ptr);
            if (shutDown) {
                trackedParsers.remove(ptr);
                try {
                    NativeTreeSitterBridge.nativeDeleteParser(ptr);
                } catch (Throwable ignored) {
                }
                return 0L;
            }
            perThread.put(grammarId, ptr);
        }
        return ptr;
    }

    @Nullable
    private static Utf8EditRecord toUtf8EditRecord(@NonNull TextSnapshot snapshot,
                                                                         @NonNull DocumentStore.EditDiff diff) {
        try {
            // Snapshot-only replacements omit deleted/inserted payloads and must trigger a full parse
            if (diff.oldLength > 0 && (diff.deletedText == null || diff.deletedText.isEmpty())) {
                return null;
            }
            if (diff.newLength > 0 && (diff.text == null || diff.text.isEmpty())) {
                return null;
            }
            String text = snapshot.getText();
            int startCharOffset = Math.max(0, Math.min(text.length(), diff.startOffset));
            int startRow = diff.startLine;
            int startCol = diff.startCol;
            int oldEndRow = diff.oldEndLine;
            int oldEndCol = diff.oldEndCol;
            if (startRow == 0 && startCol == 0 && oldEndRow == 0 && oldEndCol == 0 && diff.oldLength > 0) {
                OffsetIndexCache cache = snapshot.getOffsetIndexCache();
                if (cache != null) {
                    LspPosition sPos = cache.toPosition(startCharOffset);
                    LspPosition ePos = cache.toPosition(startCharOffset + diff.oldLength);
                    startRow = sPos.line;
                    startCol = sPos.character;
                    oldEndRow = ePos.line;
                    oldEndCol = ePos.character;
                }
            }
            int startByte = TreeSitterNativePort.getUtf8ByteOffset(text, startCharOffset);
            int startColByte = computeLineUtf8ByteCol(text, startRow, startCol);
            int oldDeletedBytes = diff.deletedText != null ? TreeSitterNativePort.countUtf8Bytes(diff.deletedText) : 0;
            int oldEndByte = startByte + oldDeletedBytes;
            int oldEndColByte = computeEndColByte(startColByte, diff.deletedText, oldEndCol);

            String inserted = diff.text != null ? diff.text : "";
            int insertedBytes = TreeSitterNativePort.countUtf8Bytes(inserted);
            int newEndByte = startByte + insertedBytes;
            int newEndRow = startRow;
            int newEndColByte = startColByte;
            int len = inserted.length();
            for (int i = 0; i < len; i++) {
                char c = inserted.charAt(i);
                if (c == '\n') {
                    newEndRow++;
                    newEndColByte = 0;
                } else if (c <= 0x7F) {
                    newEndColByte++;
                } else if (c <= 0x7FF) {
                    newEndColByte += 2;
                } else if (Character.isHighSurrogate(c)) {
                    newEndColByte += 4;
                    if (i + 1 < len && Character.isLowSurrogate(inserted.charAt(i + 1))) {
                        i++;
                    }
                } else {
                    newEndColByte += 3;
                }
            }

            long toVer = snapshot.getVersion();
            long fromVer = Math.max(0L, toVer - 1L);
            return new Utf8EditRecord(
                    fromVer, toVer,
                    startByte, oldEndByte, newEndByte,
                    startRow, startColByte,
                    oldEndRow, oldEndColByte,
                    newEndRow, newEndColByte);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int computeLineUtf8ByteCol(@NonNull String text, int row, int utf16Col) {
        if (utf16Col <= 0) {
            return 0;
        }
        int len = text.length();
        int lineStart = 0;
        int curRow = 0;
        while (lineStart < len && curRow < row) {
            if (text.charAt(lineStart) == '\n') {
                curRow++;
            }
            lineStart++;
        }
        int limit = Math.min(len, lineStart + utf16Col);
        int byteCol = 0;
        for (int i = lineStart; i < limit; i++) {
            char c = text.charAt(i);
            if (c <= 0x7F) {
                byteCol++;
            } else if (c <= 0x7FF) {
                byteCol += 2;
            } else if (Character.isHighSurrogate(c)) {
                byteCol += 4;
                if (i + 1 < limit && Character.isLowSurrogate(text.charAt(i + 1))) {
                    i++;
                }
            } else {
                byteCol += 3;
            }
        }
        return byteCol;
    }

    private static int computeEndColByte(int startColByte, @Nullable String deletedText, int fallbackCol) {
        if (deletedText == null || deletedText.isEmpty()) {
            return startColByte;
        }
        int lastNl = deletedText.lastIndexOf('\n');
        String tail = lastNl < 0 ? deletedText : deletedText.substring(lastNl + 1);
        int bytes = TreeSitterNativePort.countUtf8Bytes(tail);
        return lastNl < 0 ? (startColByte + bytes) : bytes;
    }

    @NonNull
    private static String canonicalKey(@NonNull String uri) {
        String normalized = DocumentStore.canonicalize(uri);
        return normalized != null ? normalized : uri;
    }
}
