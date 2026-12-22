package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable request-scoped context for code completion queries.
 *
 * Encapsulates per-request document identification, document version stamps,
 * script execution mode (classic vs. module), and embedded HTML scope symbols.
 * Passing this explicitly into completion engines avoids mutating shared instance
 * state on engine singletons across concurrent worker requests.
 */
public final class CompletionRequestContext {

    private final String normalizedUri;
    private final int docVersion;
    private final File currentFile;
    private final boolean classicScriptMode;
    private final List<CompletionItem> scopedHtmlSymbols;
    private final List<CompletionItem> scopedHtmlIds;
    private final List<CompletionItem> scopedHtmlClasses;
    private final boolean embeddedRegion;
    private final List<LinkedScriptSource> linkedScripts;
    private final int linkedScriptsFingerprint;

    private CompletionRequestContext(@Nullable String normalizedUri,
                                     int docVersion,
                                     @Nullable File currentFile,
                                     boolean classicScriptMode,
                                     @Nullable List<CompletionItem> scopedHtmlSymbols,
                                     @Nullable List<CompletionItem> scopedHtmlIds,
                                     @Nullable List<CompletionItem> scopedHtmlClasses,
                                     boolean embeddedRegion,
                                     @Nullable List<LinkedScriptSource> linkedScripts,
                                     int linkedScriptsFingerprint) {
        this.normalizedUri = normalizedUri;
        this.docVersion = docVersion;
        this.currentFile = currentFile;
        this.classicScriptMode = classicScriptMode;
        this.scopedHtmlSymbols = scopedHtmlSymbols != null
                ? Collections.unmodifiableList(new ArrayList<>(scopedHtmlSymbols))
                : Collections.emptyList();
        this.scopedHtmlIds = scopedHtmlIds != null
                ? Collections.unmodifiableList(new ArrayList<>(scopedHtmlIds))
                : Collections.emptyList();
        this.scopedHtmlClasses = scopedHtmlClasses != null
                ? Collections.unmodifiableList(new ArrayList<>(scopedHtmlClasses))
                : Collections.emptyList();
        this.embeddedRegion = embeddedRegion;
        this.linkedScripts = linkedScripts != null && !linkedScripts.isEmpty()
                ? Collections.unmodifiableList(new ArrayList<>(linkedScripts))
                : Collections.emptyList();
        this.linkedScriptsFingerprint = linkedScriptsFingerprint != 0
                ? linkedScriptsFingerprint
                : LinkedScriptSource.computeFingerprint(this.linkedScripts);
    }

    @Nullable
    public String getNormalizedUri() {
        return normalizedUri;
    }

    public int getDocVersion() {
        return docVersion;
    }

    @Nullable
    public File getCurrentFile() {
        return currentFile;
    }

    public boolean isClassicScriptMode() {
        return classicScriptMode;
    }

    @NonNull
    public List<CompletionItem> getScopedHtmlSymbols() {
        return scopedHtmlSymbols;
    }

    @NonNull
    public List<CompletionItem> getScopedHtmlIds() {
        return scopedHtmlIds;
    }

    @NonNull
    public List<CompletionItem> getScopedHtmlClasses() {
        return scopedHtmlClasses;
    }

    public boolean isEmbeddedRegion() {
        return embeddedRegion;
    }

    @NonNull
    public List<LinkedScriptSource> getLinkedScripts() {
        return linkedScripts;
    }

    public int getLinkedScriptsFingerprint() {
        return linkedScriptsFingerprint;
    }

    public static final class Builder {
        private String normalizedUri;
        private int docVersion = -1;
        private File currentFile;
        private boolean classicScriptMode = false;
        private List<CompletionItem> scopedHtmlSymbols;
        private List<CompletionItem> scopedHtmlIds;
        private List<CompletionItem> scopedHtmlClasses;
        private boolean embeddedRegion = false;
        private List<LinkedScriptSource> linkedScripts;
        private int linkedScriptsFingerprint = 0;

        public Builder() {
        }

        public Builder(@NonNull CompletionRequestContext prototype) {
            this.normalizedUri = prototype.normalizedUri;
            this.docVersion = prototype.docVersion;
            this.currentFile = prototype.currentFile;
            this.classicScriptMode = prototype.classicScriptMode;
            this.scopedHtmlSymbols = prototype.scopedHtmlSymbols;
            this.scopedHtmlIds = prototype.scopedHtmlIds;
            this.scopedHtmlClasses = prototype.scopedHtmlClasses;
            this.embeddedRegion = prototype.embeddedRegion;
            this.linkedScripts = prototype.linkedScripts;
            this.linkedScriptsFingerprint = prototype.linkedScriptsFingerprint;
        }

        public Builder setNormalizedUri(@Nullable String normalizedUri) {
            this.normalizedUri = normalizedUri;
            return this;
        }

        public Builder normalizedUri(@Nullable String normalizedUri) {
            this.normalizedUri = normalizedUri;
            return this;
        }

        public Builder setDocVersion(int docVersion) {
            this.docVersion = docVersion;
            return this;
        }

        public Builder docVersion(int docVersion) {
            this.docVersion = docVersion;
            return this;
        }

        public Builder setCurrentFile(@Nullable File currentFile) {
            this.currentFile = currentFile;
            return this;
        }

        public Builder currentFile(@Nullable File currentFile) {
            this.currentFile = currentFile;
            return this;
        }

        public Builder setClassicScriptMode(boolean classicScriptMode) {
            this.classicScriptMode = classicScriptMode;
            return this;
        }

        public Builder classicScriptMode(boolean classicScriptMode) {
            this.classicScriptMode = classicScriptMode;
            return this;
        }

        public Builder setScopedHtmlSymbols(@Nullable List<CompletionItem> scopedHtmlSymbols) {
            this.scopedHtmlSymbols = scopedHtmlSymbols;
            return this;
        }

        public Builder scopedHtmlSymbols(@Nullable List<CompletionItem> scopedHtmlSymbols) {
            this.scopedHtmlSymbols = scopedHtmlSymbols;
            return this;
        }

        public Builder setScopedHtmlIds(@Nullable List<CompletionItem> scopedHtmlIds) {
            this.scopedHtmlIds = scopedHtmlIds;
            return this;
        }

        public Builder scopedHtmlIds(@Nullable List<CompletionItem> scopedHtmlIds) {
            this.scopedHtmlIds = scopedHtmlIds;
            return this;
        }

        public Builder setScopedHtmlClasses(@Nullable List<CompletionItem> scopedHtmlClasses) {
            this.scopedHtmlClasses = scopedHtmlClasses;
            return this;
        }

        public Builder scopedHtmlClasses(@Nullable List<CompletionItem> scopedHtmlClasses) {
            this.scopedHtmlClasses = scopedHtmlClasses;
            return this;
        }

        public Builder embeddedRegion(boolean embeddedRegion) {
            this.embeddedRegion = embeddedRegion;
            return this;
        }

        public Builder linkedScripts(@Nullable List<LinkedScriptSource> linkedScripts) {
            this.linkedScripts = linkedScripts;
            return this;
        }

        public Builder linkedScriptsFingerprint(int linkedScriptsFingerprint) {
            this.linkedScriptsFingerprint = linkedScriptsFingerprint;
            return this;
        }

        @NonNull
        public CompletionRequestContext build() {
            return new CompletionRequestContext(
                    normalizedUri,
                    docVersion,
                    currentFile,
                    classicScriptMode,
                    scopedHtmlSymbols,
                    scopedHtmlIds,
                    scopedHtmlClasses,
                    embeddedRegion,
                    linkedScripts,
                    linkedScriptsFingerprint
            );
        }
    }
}

