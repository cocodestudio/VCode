package com.cocode.vcode.ide.core.snippet.ast;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.snippet.SnippetVariableResolver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Encapsulates a parsed TextMate snippet template, indexing primary tabstops,
 * mirror occurrences, and providing plain-text conversion.
 */
public class ParsedSnippet {

    private final List<SnippetNode> rootNodes;
    private final List<Integer> orderedTabstops;
    private final Map<Integer, TabstopNode> primaryTabstops;
    private final Map<Integer, List<TabstopNode>> mirrorTabstops;

    public ParsedSnippet(@NonNull List<SnippetNode> nodes) {
        this.rootNodes = new ArrayList<>(Objects.requireNonNull(nodes, "nodes cannot be null"));
        this.primaryTabstops = new LinkedHashMap<>();
        this.mirrorTabstops = new LinkedHashMap<>();
        this.orderedTabstops = new ArrayList<>();

        indexMarkers();
    }

    /**
     * Traverses the AST to index tabstops, designate primary targets, link mirrors,
     * and ensure a final cursor exit marker ($0) exists.
     */
    private void indexMarkers() {
        boolean hasFinalTabstop = false;
        List<TabstopNode> allTabstops = new ArrayList<>();
        collectTabstops(rootNodes, allTabstops);

        for (TabstopNode tabstop : allTabstops) {
            int idx = tabstop.getIndex();
            if (idx == 0) {
                hasFinalTabstop = true;
            }

            if (!primaryTabstops.containsKey(idx)) {
                primaryTabstops.put(idx, tabstop);
            } else {
                mirrorTabstops.computeIfAbsent(idx, k -> new ArrayList<>()).add(tabstop);
            }
        }

        // VS Code specification: if no explicit $0 exists, append an implicit exit point at the end
        if (!hasFinalTabstop) {
            TabstopNode implicitFinal = new TabstopNode(0);
            rootNodes.add(implicitFinal);
            primaryTabstops.put(0, implicitFinal);
        }

        // Sort tabstops: positive integers in ascending order (1, 2, ..., n), followed by 0 at the end
        List<Integer> positives = new ArrayList<>();
        for (Integer idx : primaryTabstops.keySet()) {
            if (idx > 0) {
                positives.add(idx);
            }
        }
        Collections.sort(positives);
        orderedTabstops.addAll(positives);
        orderedTabstops.add(0);
    }

    private void collectTabstops(@NonNull List<SnippetNode> nodes, @NonNull List<TabstopNode> result) {
        for (SnippetNode node : nodes) {
            if (node instanceof TabstopNode) {
                result.add((TabstopNode) node);
            }
            if (node instanceof PlaceholderNode) {
                collectTabstops(((PlaceholderNode) node).getChildren(), result);
            } else if (node instanceof VariableNode) {
                collectTabstops(((VariableNode) node).getChildren(), result);
            }
        }
    }

    @NonNull
    public List<SnippetNode> getRootNodes() {
        return Collections.unmodifiableList(rootNodes);
    }

    /**
     * Returns the ordered sequence of tabstops to visit: 1, 2, ..., n, ending with 0.
     */
    @NonNull
    public List<Integer> getOrderedTabstops() {
        return Collections.unmodifiableList(orderedTabstops);
    }

    /**
     * Returns the primary (first-encountered) node for the given tabstop index.
     */
    @Nullable
    public TabstopNode getPrimaryTabstop(int index) {
        return primaryTabstops.get(index);
    }

    /**
     * Returns all mirror nodes associated with the given tabstop index.
     */
    @NonNull
    public List<TabstopNode> getMirrorTabstops(int index) {
        List<TabstopNode> mirrors = mirrorTabstops.get(index);
        return mirrors != null ? Collections.unmodifiableList(mirrors) : Collections.emptyList();
    }

    /**
     * Returns all nodes (primary + mirrors) matching the given tabstop index.
     */
    @NonNull
    public List<TabstopNode> getAllTabstops(int index) {
        List<TabstopNode> all = new ArrayList<>();
        TabstopNode primary = primaryTabstops.get(index);
        if (primary != null) {
            all.add(primary);
        }
        List<TabstopNode> mirrors = mirrorTabstops.get(index);
        if (mirrors != null) {
            all.addAll(mirrors);
        }
        return all;
    }

    /**
     * Whether this snippet contains navigable tabstops before the final exit point.
     */
    public boolean hasPlaceholders() {
        return orderedTabstops.size() > 1;
    }

    /**
     * Resolves all {@link VariableNode} elements using the supplied resolver,
     * returning a newly instantiated and indexed {@link ParsedSnippet}.
     */
    @NonNull
    public ParsedSnippet resolveVariables(@Nullable SnippetVariableResolver resolver) {
        List<SnippetNode> resolvedNodes = resolveNodeList(rootNodes, resolver);
        return new ParsedSnippet(resolvedNodes);
    }

    @NonNull
    private List<SnippetNode> resolveNodeList(@NonNull List<SnippetNode> nodes, @Nullable SnippetVariableResolver resolver) {
        List<SnippetNode> result = new ArrayList<>();
        for (SnippetNode node : nodes) {
            if (node instanceof VariableNode) {
                VariableNode var = (VariableNode) node;
                String value = resolver != null ? resolver.resolve(var.getName()) : null;
                if (value != null) {
                    result.add(new TextNode(value));
                } else if (var.hasChildren()) {
                    result.addAll(resolveNodeList(var.getChildren(), resolver));
                }
            } else if (node instanceof PlaceholderNode) {
                PlaceholderNode p = (PlaceholderNode) node;
                List<SnippetNode> resolvedChildren = resolveNodeList(p.getChildren(), resolver);
                result.add(new PlaceholderNode(p.getIndex(), resolvedChildren));
            } else {
                result.add(node);
            }
        }
        return result;
    }

    /**
     * Produces plain unformatted text, suitable for editor completion popup previews.
     */
    @NonNull
    public String toPlainText() {
        StringBuilder sb = new StringBuilder();
        for (SnippetNode node : rootNodes) {
            node.toPlainText(sb);
        }
        return sb.toString();
    }

    /**
     * Reconstructs the canonical snippet representation.
     */
    @NonNull
    public String toSnippetString() {
        StringBuilder sb = new StringBuilder();
        for (SnippetNode node : rootNodes) {
            node.toSnippetString(sb);
        }
        return sb.toString();
    }

    @NonNull
    @Override
    public String toString() {
        return "ParsedSnippet(tabstops=" + orderedTabstops + ", roots=" + rootNodes + ")";
    }
}

