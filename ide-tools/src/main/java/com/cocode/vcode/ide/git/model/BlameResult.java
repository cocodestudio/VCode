package com.cocode.vcode.ide.git.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Bounded blame result with explicit truncation and binary-file flags.
 */
public final class BlameResult {
    private final List<BlameLine> lines;
    private final boolean truncated;
    private final boolean isBinary;

    public BlameResult(@NonNull List<BlameLine> lines, boolean truncated, boolean isBinary) {
        this.lines = Collections.unmodifiableList(new ArrayList<>(lines));
        this.truncated = truncated;
        this.isBinary = isBinary;
    }

    @NonNull public List<BlameLine> getLines() { return lines; }
    public boolean isTruncated() { return truncated; }
    public boolean isBinary() { return isBinary; }
}
