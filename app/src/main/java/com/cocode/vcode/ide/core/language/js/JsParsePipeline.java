package com.cocode.vcode.ide.core.language.js;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.base.ParseModeGate;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import java.io.File;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Background pipeline for parsing JavaScript/TypeScript files.
 * Debounces keystrokes by 250ms, parses the file on the index/diagnostic lane,
 * and commits a ParseResult to the UI thread via LiveData.
 */
public class JsParsePipeline {

    private static final long PARSE_DEBOUNCE_MS = 250L;
    private static final String DEBOUNCE_KEY = "js-parse";

    private static final JsParsePipeline instance = new JsParsePipeline();
    private final DebouncedJob<String> debouncedParse =
            new DebouncedJob<>(IdeScheduler.Lane.INDEX);
    private final AtomicInteger requestId = new AtomicInteger(0);
    private final ConcurrentHashMap<String, FileBufferPool> bufferPools = new ConcurrentHashMap<>();

    private final MutableLiveData<ParseResult> parseResultLiveData = new MutableLiveData<>();

    public static JsParsePipeline getInstance() {
        return instance;
    }

    public LiveData<ParseResult> getParseResultLiveData() {
        return parseResultLiveData;
    }

    /**
     * Debounces and queues a full re-lex and re-parse of the provided source.
     */
    public void onTextChanged(File file, String source, int cursorOffset) {
        final int myRequestId = requestId.incrementAndGet();

        debouncedParse.schedule(DEBOUNCE_KEY, PARSE_DEBOUNCE_MS, token -> {
            if (token.isCancelled() || myRequestId != requestId.get()) return;
            // L.1: the per-language tiering decision is now
            // made by the shared ParseModeGate, not by an
            // inline if-else. The JS-specific threshold of
            // 1000/5000/15000 lines is the default; the gate
            // accepts overrides for languages that need
            // different cutoffs.
            int lineCount = ParseModeGate.countLines(source);
            int mode = ParseModeGate.selectByLineCount(source);

            String poolKey = file != null ? file.getAbsolutePath() : "$scratch$";
            FileBufferPool pool = bufferPools.computeIfAbsent(poolKey, k -> new FileBufferPool());
            FileBufferPool.BufferPair buffers = pool.getInactiveBuffer();

            TokenStream tokens = JsLexer.tokenize(source, buffers.tokens);
            JsSyntaxTree tree = null;
            ScopeTree scopeTree;

            ParseResult cached = null;
            if (file != null) {
                cached = com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().getParseResult(file.getAbsolutePath());
            }

            if (mode == ParseResult.MODE_FULL || mode == ParseResult.MODE_LAZY_SCOPE) {
                tree = JsParser.parseFull(source, tokens, buffers.tree);
            } else if (mode == ParseResult.MODE_TOP_LEVEL) {
                tree = JsParser.parseTopLevel(source, tokens); // Might want to buffer this too later
            } else {
                tree = new JsSyntaxTree(16); // empty tree for fallback
            }

            scopeTree = ScopeTree.build(tree);
            ParseResult result = new ParseResult(file, source, tokens, tree, scopeTree, mode);

            if (file != null) {
                com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().updateParseResult(file.getAbsolutePath(), result);
            }

            // Swap buffers right before publishing, saving the exact references we used
            pool.commitSwap(tokens, tree);

            IdeScheduler.getInstance().runOnUi(() -> {
                if (myRequestId == requestId.get()) {
                    parseResultLiveData.setValue(result);
                }
            });
        });
    }
}
