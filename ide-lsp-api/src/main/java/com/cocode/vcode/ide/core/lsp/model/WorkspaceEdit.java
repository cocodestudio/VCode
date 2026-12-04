package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A workspace edit represents changes to many resources managed in the workspace.
 * Matches LSP 3.17 WorkspaceEdit specification.
 */
public final class WorkspaceEdit {

    /**
     * Map of URI -> list of text edits to apply across files atomically.
     */
    public final Map<String, List<TextEdit>> changes;

    /**
     * Ordered resource operations (create/delete files or folders) to execute alongside text edits.
     */
    public final List<ResourceOperation> resourceOperations;

    public WorkspaceEdit() {
        this.changes = new HashMap<>();
        this.resourceOperations = new ArrayList<>();
    }

    public WorkspaceEdit(Map<String, List<TextEdit>> changes) {
        this(changes, null);
    }

    public WorkspaceEdit(Map<String, List<TextEdit>> changes, List<ResourceOperation> resourceOperations) {
        this.changes = changes != null ? new HashMap<>(changes) : new HashMap<>();
        this.resourceOperations = resourceOperations != null ? new ArrayList<>(resourceOperations) : new ArrayList<>();
    }

    public void addResourceOperation(ResourceOperation operation) {
        if (operation != null) {
            resourceOperations.add(operation);
        }
    }

    public WorkspaceEdit withResourceOperation(ResourceOperation operation) {
        addResourceOperation(operation);
        return this;
    }

    public List<ResourceOperation> getResourceOperations() {
        return Collections.unmodifiableList(resourceOperations);
    }

    public void addEdit(String uri, TextEdit edit) {
        if (uri == null || edit == null) return;
        List<TextEdit> edits = changes.get(uri);
        if (edits == null) {
            edits = new ArrayList<>();
            changes.put(uri, edits);
        }
        edits.add(edit);
    }

    public List<TextEdit> getEditsForUri(String uri) {
        if (uri == null) return Collections.emptyList();
        List<TextEdit> edits = changes.get(uri);
        return edits != null ? Collections.unmodifiableList(edits) : Collections.emptyList();
    }

    public boolean isEmpty() {
        if (!resourceOperations.isEmpty()) return false;
        if (changes.isEmpty()) return true;
        for (List<TextEdit> list : changes.values()) {
            if (list != null && !list.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @NonNull
    @Override
    public String toString() {
        return "WorkspaceEdit{changes=" + changes + ", resourceOperations=" + resourceOperations + '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WorkspaceEdit)) return false;
        WorkspaceEdit that = (WorkspaceEdit) o;
        return Objects.equals(changes, that.changes)
                && Objects.equals(resourceOperations, that.resourceOperations);
    }

    @Override
    public int hashCode() {
        return Objects.hash(changes, resourceOperations);
    }
}
