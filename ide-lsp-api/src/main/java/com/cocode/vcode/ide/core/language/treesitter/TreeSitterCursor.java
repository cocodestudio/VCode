package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.ParseResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lightweight, zero-allocation navigation cursor querying the native Tree-sitter CST.
 * Resolves microsecond-level node lookups at arbitrary byte offsets without
 * instantiating redundant full-AST object graphs in Java memory.
 */
public final class TreeSitterCursor {

    private final long treePtr;

    public TreeSitterCursor(long treePtr) {
        this.treePtr = treePtr;
    }

    public static TreeSitterCursor from(@Nullable ParseResult parseResult) {
        if (parseResult != null && !parseResult.isClosed()) {
            return new TreeSitterCursor(parseResult.getNativeTreeHandle());
        }
        return new TreeSitterCursor(0L);
    }

    @NonNull
    public static TreeSitterCursor fromLease(@Nullable CstLease lease) {
        if (lease != null && !lease.isClosed()) {
            return new TreeSitterCursor(lease.nativeTreePtr());
        }
        return new TreeSitterCursor(0L);
    }

    public boolean isValid() {
        return treePtr != 0L && TreeSitterNativePort.Global.get().isAvailable();
    }

    public long getNativeTreeHandle() {
        return treePtr;
    }

    /**
     * Resolves the smallest CST node containing the specified byte offset.
     *
     * @param byteOffset Zero-based UTF-8 byte offset in source
     * @return Resolved {@link CstNode}, or null if tree handle is invalid or unparsed
     */
    @Nullable
    public CstNode getNodeAt(int byteOffset) {
        if (!isValid()) {
            return null;
        }

        try {
            TreeSitterNativePort port = TreeSitterNativePort.Global.get();
            int[] data = port.getNodeAtOffset(treePtr, byteOffset);
            if (data == null || data.length < 9) {
                return null;
            }

            String[] types = port.getNodeTypesAtOffset(treePtr, byteOffset);
            String type = (types != null && types.length > 0 && types[0] != null) ? types[0] : "unknown";
            String parentType = (types != null && types.length > 1) ? types[1] : null;
            String grandparentType = (types != null && types.length > 2) ? types[2] : null;

            int symbolId = data[0];
            int startByte = data[1];
            int endByte = data[2];
            int startRow = data[3];
            int startCol = data[4];
            int endRow = data[5];
            int endCol = data[6];
            int parentSymbolId = data[7];
            int flags = data[8];

            return new CstNode(
                    type,
                    parentType,
                    grandparentType,
                    symbolId,
                    parentSymbolId,
                    startByte,
                    endByte,
                    startRow,
                    startCol,
                    endRow,
                    endCol,
                    flags
            );
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Extracts source slice text directly from the native UTF-8 buffer for the node.
     */
    @Nullable
    public String getNodeText(@NonNull CstNode node) {
        if (node == null) return null;
        return getNodeText(node.getStartByte(), node.getEndByte());
    }

    /**
     * Extracts source slice text directly from the native UTF-8 buffer.
     */
    @Nullable
    public String getNodeText(int startByte, int endByte) {
        if (!isValid() || startByte < 0 || endByte <= startByte) {
            return null;
        }
        try {
            return TreeSitterNativePort.Global.get().getNodeText(treePtr, startByte, endByte);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Retrieves the hierarchical list of ancestor types starting from self up to grandparent.
     */
    @NonNull
    public List<String> getNodeAncestryTypes(int byteOffset) {
        if (!isValid()) {
            return Collections.emptyList();
        }
        try {
            String[] types = TreeSitterNativePort.Global.get().getNodeTypesAtOffset(treePtr, byteOffset);
            if (types == null || types.length == 0) {
                return Collections.emptyList();
            }
            List<String> result = new ArrayList<>(types.length);
            for (String t : types) {
                if (t != null && !t.isEmpty()) {
                    result.add(t);
                }
            }
            return result;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /**
     * Extracts preceding comment sibling text immediately before the declaration at the byte offset.
     *
     * @param byteOffset Zero-based UTF-8 byte offset in source
     * @return Extracted comment text, or null if no preceding comment exists
     */
    @Nullable
    public String getPrecedingComment(int byteOffset) {
        if (!isValid() || byteOffset < 0) {
            return null;
        }
        try {
            return TreeSitterNativePort.Global.get().getPrecedingComment(treePtr, byteOffset);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Extracts declaration signature line directly from the CST node at the byte offset.
     *
     * @param byteOffset Zero-based UTF-8 byte offset in source
     * @return Formatted declaration signature, or null if not a recognized declaration
     */
    @Nullable
    public String getDeclarationSignature(int byteOffset) {
        if (!isValid() || byteOffset < 0) {
            return null;
        }
        try {
            return TreeSitterNativePort.Global.get().getDeclarationSignature(treePtr, byteOffset);
        } catch (Throwable ignored) {
            return null;
        }
    }
}

