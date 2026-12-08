# Contributing to VCode

Thanks for contributing to VCode. This guide covers how the repository is structured, the architectural boundaries we enforce, and how to submit changes.

---

## Table of Contents

- [Repository Layout & Module Boundaries](#repository-layout--module-boundaries)
- [Development Setup](#development-setup)
- [Engineering & Coding Standards](#engineering--coding-standards)
- [Workflow & Pull Requests](#workflow--pull-requests)
- [Reporting Bugs & Requesting Features](#reporting-bugs--requesting-features)

---

## Repository Layout & Module Boundaries

VCode is organized into 11 Gradle modules. Respecting dependency direction is critical—pure-JVM modules must never take on Android framework dependencies (`android.*`, `androidx.*`).

| Module | Type | Purpose |
|---|---|---|
| `:ide-platform` | `java-library` | Pure-Java platform port interfaces, `IdeScheduler`, `DebouncedJob`, `IdeEventBus` |
| `:ide-text` | `java-library` | `Content`, `ContentLine`, `UndoStack`, `TextTransaction`, `DocumentStore`, `FileType` |
| `:ide-vfs` | `java-library` | `VirtualFile`, `IVirtualFileSystem`, `DefaultVirtualFileSystem` |
| `:ide-lsp-api` | `java-library` | `LanguageHub`, `LanguageServiceFacade`, `LspEditorBridge`, diagnostics, quick fixes, snippets |
| `:ide-index` | `java-library` | `WorkspaceIndexService`, `CrossFileUsageGraph`, `LiveOverlayIndex`, `SegmentedDiskIndex` |
| `:ide-lang-web` | `java-library` | JS/TS/HTML/CSS/JSON/Markdown language servers, analyzers, quick-fixes, completion engines |
| `:ide-tools` | `java-library` | JGit engine, `LocalWebServer`, `SettingsService`, `KeybindingManager`, `TerminalSession` |
| `:ide-pty` | Android library | JNI PTY bridge (`libvcode-pty.so`) |
| `:ide-treesitter` | Android library | Tree-sitter CST manager & JNI bridge (`libvcode-treesitter.so`) |
| `:ide-editor-ui` | Android library | `CodeEditText` + Canvas editor controllers, XML views, and Jetpack Compose overlays/toolbars |
| `:app` | Android app | `IdeAppGraph` DI root, `Android*` platform adapters, Activities, Fragments, ViewModels |

If you are adding core logic (parsing, indexing, LSP, Git, file/server utilities), place it in the appropriate `ide-*` module and access Android capabilities through `:ide-platform` ports rather than importing `Context` or `Handler` directly.

---

## Development Setup

### Prerequisites
- Android Studio with AGP 9.1+ support
- JDK 11+
- Android SDK with API 36
- Android NDK `28.2.13676358` & CMake (needed for `:ide-pty` and `:ide-treesitter` native builds)

### Common Commands

```bash
# Verify Java compilation quickly
./gradlew compileDebugJavaWithJavac

# Run unit tests (pure-JVM + Robolectric)
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Install directly on a connected device/emulator
./gradlew installDebug
```

---

## Engineering & Coding Standards

### 1. Java & Kotlin (with Jetpack Compose)
- **Where Kotlin & Compose belong**: Kotlin and Jetpack Compose are used for modern UI components (such as overlays, popups, and toolbars in `:ide-editor-ui` and `:app`) as well as newer language/index components in `:ide-lsp-api`, `:ide-index`, and `:ide-lang-web`.
- **Keep pure-Java modules clean**: `:ide-platform`, `:ide-text`, and `:ide-vfs` are pure Java—keep them that way unless there is an explicit migration effort. Avoid unnecessary mixed-language churn in existing Java files.
- **Java compatibility**: All modules target Java 11 source/target compatibility (`coreLibraryDesugaring` is enabled in Android modules).

### 2. UI: Jetpack Compose & ViewBinding
- **No `findViewById`**: Use Jetpack Compose for Compose-based components and ViewBinding for XML-based Activities, Fragments, and Views.
- **Fragment view lifecycle**: Inflate binding in `onCreateView()` and clear `binding = null` in `onDestroyView()`.
- **Canvas & custom views**: Never allocate objects (`Paint`, `Rect`, `Path`, etc.) inside `onDraw()`, `onMeasure()`, or `onLayout()` in `CodeEditText` or other custom views. Pre-allocate in constructors or `init`.

### 3. Architecture & Dependency Injection
- **MVVM + Manual DI**: Wire dependencies explicitly via constructors or `IdeAppGraph` (`IdeAppGraph.createAndroid(context)` in production, `IdeAppGraph.createForTest(rootDir)` in pure-JVM tests).
- Do not introduce Dagger, Hilt, Koin, or reflection-based DI.
- Never retain `Activity`, `Fragment`, `View`, or UI `Context` references inside ViewModels, repositories, or static caches. Use `ApplicationContext` or `:ide-platform` ports when needed.
- **No speculative abstractions**: Don't add interfaces, manager wrappers, or factories for a single implementation.

### 4. Lean Dependencies
Keep the dependency footprint small:

| Avoid | Use Instead |
|---|---|
| Retrofit | `HttpURLConnection` |
| Gson / Moshi | `org.json` |
| Room | File-based or direct storage |
| RxJava | `IdeScheduler` / `DebouncedJob` / `LiveData` |
| Hilt / Dagger / Koin | Manual constructor DI (`IdeAppGraph`) |

### 5. Threading & Concurrency
VCode edits large files and runs background indexing, LSP, and Git operations. **Never** run disk I/O, parsing, regex scans, network calls, or Git commands on the main thread.

- **Use `IdeScheduler` and `DebouncedJob`** (`com.cocode.vcode.ide.core.platform.concurrency`) for background work across its 5 daemon lanes (`UI`, `COMPUTE`, `IO`, `INDEX`, `NETWORK`).
- Note that `ExecutorProvider` in `:app` is a `@Deprecated` forwarder to `IdeScheduler`—use `IdeScheduler` directly in all new code.
- Always capture an immutable text snapshot (`TextSnapshot` or `String`) before dispatching editor buffer work to a background lane.
- Guard `CodeEditText` / `TextWatcher` mutations with existing state flags (e.g., `isApplyingHighlight`, `isAutoClosing`, `isSettingText`) to prevent recursive edit loops.

### 6. Resources & Naming
- **No hardcoded strings or colors** in Java, Kotlin, or XML. Route user-facing strings through `res/values/strings.xml` and colors through `res/values/colors.xml` (or existing Material/theme tokens in Compose).
- Check existing sections and tokens in `strings.xml`, `colors.xml`, `dimens.xml`, and `styles.xml` before adding new entries.
- New app resources (strings, colors, drawables) should follow the `vcode_` naming prefix (layout filenames excluded).
- Avoid wildcard imports (`import java.util.*;`) and clean up unused imports or dead code adjacent to your changes.

---

## Workflow & Pull Requests

1. **Fork & branch** from the latest `master`:
   ```bash
   git checkout -b feat/short-description
   # or
   git checkout -b fix/short-description
   ```
2. **Follow Conventional Commits**:
   ```text
   feat(editor): add sticky scroll header for nested blocks
   fix(lsp): guard against stale document version on hover
   refactor(index): extract disk segment reader
   docs: update module map in README
   ```
3. **Verify before opening a PR**:
   - `./gradlew compileDebugJavaWithJavac` passes cleanly.
   - `./gradlew testDebugUnitTest` passes for affected modules.
   - PRs are focused on a single feature or fix, with a clear description of **what** changed, **why**, and **how** it was tested.

---

## Reporting Bugs & Requesting Features

Search [existing issues](https://github.com/cocodestudio/VCode/issues) before opening a new one.

- **Bug reports** should include device model, Android version, steps to reproduce, expected vs. actual behavior, and `Logcat` output (filtered by `VCode`) if available.
- **Feature requests** should describe the concrete use case and problem being solved before proposing an implementation.

Thanks for helping build VCode.
