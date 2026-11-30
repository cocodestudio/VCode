package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable value representation of a Concrete Syntax Tree (CST) node.
 * Encapsulates spatial coordinates, grammar symbol identifiers, ancestry,
 * and error flags without holding long-lived native handles.
 */
public final class CstNode {

    public static final int FLAG_NAMED = 1;
    public static final int FLAG_ERROR = 2;
    public static final int FLAG_HAS_ERROR = 4;
    public static final int FLAG_MISSING = 8;

    @NonNull
    private final String type;
    @Nullable
    private final String parentType;
    @Nullable
    private final String grandparentType;
    private final int symbolId;
    private final int parentSymbolId;
    private final int startByte;
    private final int endByte;
    private final int startRow;
    private final int startCol;
    private final int endRow;
    private final int endCol;
    private final int flags;

    public CstNode(@NonNull String type,
                   @Nullable String parentType,
                   @Nullable String grandparentType,
                   int symbolId,
                   int parentSymbolId,
                   int startByte,
                   int endByte,
                   int startRow,
                   int startCol,
                   int endRow,
                   int endCol,
                   int flags) {
        this.type = Objects.requireNonNull(type, "type must not be null");
        this.parentType = parentType;
        this.grandparentType = grandparentType;
        this.symbolId = symbolId;
        this.parentSymbolId = parentSymbolId;
        this.startByte = startByte;
        this.endByte = endByte;
        this.startRow = startRow;
        this.startCol = startCol;
        this.endRow = endRow;
        this.endCol = endCol;
        this.flags = flags;
    }

    @NonNull
    public String getType() {
        return type;
    }

    @Nullable
    public String getParentType() {
        return parentType;
    }

    @Nullable
    public String getGrandparentType() {
        return grandparentType;
    }

    public int getSymbolId() {
        return symbolId;
    }

    public int getParentSymbolId() {
        return parentSymbolId;
    }

    public int getStartByte() {
        return startByte;
    }

    public int getEndByte() {
        return endByte;
    }

    public int getStartRow() {
        return startRow;
    }

    public int getStartCol() {
        return startCol;
    }

    public int getEndRow() {
        return endRow;
    }

    public int getEndCol() {
        return endCol;
    }

    public int getFlags() {
        return flags;
    }

    public int getByteLength() {
        return Math.max(0, endByte - startByte);
    }

    public boolean isNamed() {
        return (flags & FLAG_NAMED) != 0;
    }

    public boolean isError() {
        return (flags & FLAG_ERROR) != 0 || "ERROR".equals(type);
    }

    public boolean hasError() {
        return (flags & FLAG_HAS_ERROR) != 0;
    }

    public boolean isMissing() {
        return (flags & FLAG_MISSING) != 0;
    }

    public boolean isIdentifier() {
        return "identifier".equals(type)
                || "property_identifier".equals(type)
                || "type_identifier".equals(type)
                || "shorthand_property_identifier".equals(type);
    }

    public boolean isMemberAccess() {
        return "member_expression".equals(type)
                || "member_expression".equals(parentType)
                || "subscript_expression".equals(type)
                || "subscript_expression".equals(parentType);
    }

    public boolean isStringOrComment() {
        return type.contains("comment")
                || type.contains("string")
                || "regex".equals(type);
    }

    public boolean containsOffset(int byteOffset) {
        return byteOffset >= startByte && byteOffset <= endByte;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CstNode)) return false;
        CstNode cstNode = (CstNode) o;
        return symbolId == cstNode.symbolId
                && startByte == cstNode.startByte
                && endByte == cstNode.endByte
                && startRow == cstNode.startRow
                && startCol == cstNode.startCol
                && endRow == cstNode.endRow
                && endCol == cstNode.endCol
                && flags == cstNode.flags
                && type.equals(cstNode.type)
                && Objects.equals(parentType, cstNode.parentType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, parentType, startByte, endByte, startRow, startCol, endRow, endCol);
    }

    @NonNull
    @Override
    public String toString() {
        return "CstNode{"
                + "type='" + type + '\''
                + ", parentType='" + parentType + '\''
                + ", range=[" + startByte + ".." + endByte + "]"
                + ", pos=[" + startRow + ":" + startCol + " - " + endRow + ":" + endCol + "]"
                + ", error=" + isError()
                + '}';
    }
}

