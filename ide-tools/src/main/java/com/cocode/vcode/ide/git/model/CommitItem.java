package com.cocode.vcode.ide.git.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lightweight commit model for commit history lists and DAG graph layout.
 */
public class CommitItem {
    private final String sha;
    private final String shortSha;
    private final String message;
    private final String author;
    private final String timestamp;
    private final List<String> parentShas;

    public CommitItem(String sha, String shortSha, String message, String author, String timestamp) {
        this(sha, shortSha, message, author, timestamp, Collections.emptyList());
    }

    public CommitItem(String sha,
                      String shortSha,
                      String message,
                      String author,
                      String timestamp,
                      @Nullable List<String> parentShas) {
        this.sha = sha;
        this.shortSha = shortSha;
        this.message = message;
        this.author = author;
        this.timestamp = timestamp;
        this.parentShas = parentShas != null && !parentShas.isEmpty()
                ? Collections.unmodifiableList(new ArrayList<>(parentShas))
                : Collections.emptyList();
    }

    public String getSha() {
        return sha;
    }

    public String getShortSha() {
        return shortSha;
    }

    public String getMessage() {
        return message;
    }

    public String getAuthor() {
        return author;
    }

    public String getTimestamp() {
        return timestamp;
    }

    @NonNull
    public List<String> getParentShas() {
        return parentShas;
    }
}