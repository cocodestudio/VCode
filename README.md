<div align="center">

<img src="previews/banner.jpg" alt="VCode Banner" width="100%"/>

# VCode

**An Android IDE for web development, built around a custom text engine, Tree-sitter, LSP, and a pure-JVM core.**

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-brightgreen.svg)](https://android.com)
[![Min SDK](https://img.shields.io/badge/Min_SDK-24%20(Android%207.0)-orange.svg)]()
[![Java & Kotlin](https://img.shields.io/badge/Language-Java%20%7C%20Kotlin%20%7C%20Compose-red.svg)]()
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](CONTRIBUTING.md)
[![Telegram Community](https://img.shields.io/badge/Telegram-Community-26A5E4.svg?logo=telegram)](https://t.me/vcode_ide_community)

[**Download on Google Play**](https://play.google.com/store/apps/details?id=com.cocode.vcode.ide) · [**Join Telegram Community**](https://t.me/vcode_ide_community) · [**Latest GitHub Releases**](https://github.com/cocodestudio/VCode/releases)

</div>

---

## Overview

VCode is a native Android IDE focused on HTML, CSS, JavaScript, TypeScript, JSON, and Markdown workflows. Rather than wrapping a WebView editor, it separates a pure-JVM IDE core (text buffer, VFS, workspace indexing, language servers, Git, and dev server) from an Android UI layer built with a custom Canvas editor (`CodeEditText`) and Jetpack Compose overlays.

### Why VCode?
- **Native speed, not a WebView:** Custom Canvas rendering with viewport culling stays fast even on large files.
- **Desktop-class intelligence on-device:** Native Tree-sitter parsing plus cross-file autocomplete, signature help, hover docs, diagnostics, and one-tap quick fixes.
- **Complete local-first workflow:** Built-in JGit (visual diffs + 3-way merge conflict resolver), rootless Linux PTY terminal, and local web preview with live console.
- **100% Open Source & Zero Ads:** Licensed under Apache-2.0 with no ads, no tracking bloat, and no paywalled editor basics.

## Screenshots

<div align="center">
<table>
  <tr>
    <td align="center"><img src="previews/projects_screen.jpg" width="180"/><br/><sub>Projects</sub></td>
    <td align="center"><img src="previews/editor_screen.jpg" width="180"/><br/><sub>Code Editor</sub></td>
    <td align="center"><img src="previews/file-explorer.jpg" width="180"/><br/><sub>File Explorer</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="previews/context-menu-on-file-or-folder.jpg" width="180"/><br/><sub>File Context Menu</sub></td>
    <td align="center"><img src="previews/find-and-replace-floating-dialog.jpg" width="180"/><br/><sub>Find &amp; Replace</sub></td>
    <td align="center"><img src="previews/quick-fix-popup-menu.jpg" width="180"/><br/><sub>Quick Fix Menu</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="previews/problems-bottom-sheet.jpg" width="180"/><br/><sub>Problems Panel</sub></td>
    <td align="center"><img src="previews/terminal-tab.jpg" width="180"/><br/><sub>Integrated Terminal</sub></td>
    <td align="center"><img src="previews/settings-main-menu.jpg" width="180"/><br/><sub>Settings</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="previews/git_changes_screen.jpg" width="180"/><br/><sub>Git Changes</sub></td>
    <td align="center"><img src="previews/git_history_screen.jpg" width="180"/><br/><sub>Commit History</sub></td>
    <td align="center"><img src="previews/git_branches_screen.jpg" width="180"/><br/><sub>Branch Manager</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="previews/git_stash_screen.jpg" width="180"/><br/><sub>Stash Manager</sub></td>
    <td align="center"><img src="previews/git_remote_screen.jpg" width="180"/><br/><sub>Git Remote</sub></td>
    <td align="center"><img src="previews/github-linked-account.jpg" width="180"/><br/><sub>GitHub Account</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="previews/settings-code-formatter.jpg" width="180"/><br/><sub>Code Formatter</sub></td>
    <td align="center"><img src="previews/settings-keyboard-shortcuts.jpg" width="180"/><br/><sub>Keyboard Shortcuts</sub></td>
  </tr>
</table>
</div>

## Capabilities

### Code Editor & Language Intelligence
- **Custom text engine**: Viewport-culled Canvas rendering (`CodeEditText`), line-indexed text buffer (`Content` / `ContentLine`), transactional edits (`TextTransaction`), and undo/redo history.
- **Tree-sitter & incremental highlighting**: Native Tree-sitter CST management (`:ide-treesitter`) alongside syntax highlighting for HTML, CSS, JavaScript, TypeScript, JSON, and Markdown.
- **LSP & cross-file indexing**: Embedded language services via `LanguageServiceFacade` and `WorkspaceIndexService` for context-aware autocomplete (including CSS/JS inside HTML), hover docs, signature help, go-to-definition, symbol rename, diagnostics, and quick fixes.
- **Editing ergonomics**: Emmet expansion, bracket/quote/tag auto-closing, rainbow brackets, code formatting, regex Find & Replace, Go to Line, snippets, and a customizable quick-symbol bar.

### Previews, Terminal & Tooling
- **Local loopback dev server**: Embedded HTTP/1.1 server (`LocalWebServer`) with `importmap` resolution, CommonJS-to-ESM wrapping, and live web preview.
- **File viewers**: Built-in previews for Markdown, SVG, CSV, JSON, and images.
- **Integrated terminal**: PTY-backed terminal (`:ide-pty`) with a custom terminal view and key bar.

### Git & Workspace Management
- **Local Git & GitHub**: Pure-Java JGit + JSch workflow supporting init, stage/unstage, commit, diff viewing, commit history, branches, stashes, merge conflict resolution, and remote push/pull/fetch/clone.
- **File tree & SAF support**: Copy/cut/paste, background folder imports, project templates, and Storage Access Framework (SAF) integration.

---

## Architecture & Module Structure

VCode is split into **11 Gradle modules** (`settings.gradle`) to keep core IDE logic testable on the JVM without Android framework dependencies:

```text
Pure-JVM Modules (java-library, zero Android dependencies)
├── :ide-platform     Platform ports (storage, assets, secrets, SAF, logging), IdeScheduler (5 lanes), IdeEventBus
├── :ide-text         Text buffer (Content, UndoStack, TextTransaction), DocumentStore, TextSnapshot, FileType
├── :ide-vfs          Virtual file system abstraction (VirtualFile, DefaultVirtualFileSystem)
├── :ide-lsp-api      LanguageHub, LanguageServiceFacade, LspEditorBridge, Diagnostics, QuickFix, Snippets (Java + Kotlin)
├── :ide-index        Cross-file workspace index, live overlays, segmented disk index, dependency types (Java + Kotlin)
├── :ide-lang-web     JS/TS/HTML/CSS/JSON/Markdown language servers, analyzers, quick-fixes, completion (Java + Kotlin)
└── :ide-tools        JGit engine, LocalWebServer, SettingsService, KeybindingManager, TerminalSession

Android & Native Modules
├── :ide-pty          Android library + CMake JNI bridge (libvcode-pty.so)
├── :ide-treesitter   Android library + CMake JNI bridge for Tree-sitter (libvcode-treesitter.so)
├── :ide-editor-ui    Custom Canvas editor views + Jetpack Compose popups/toolbars (Java + Kotlin)
└── :app              Application shell, IdeAppGraph manual DI root, Android* ports, Activities/Fragments/ViewModels
```

### Technical Stack

| Concern | Choice |
|---|---|
| Languages | Java 11 (with core library desugaring) & Kotlin 2.2 |
| UI | Jetpack Compose (Material 3) + Android Views with ViewBinding |
| Architecture | MVVM with manual constructor DI (`IdeAppGraph`) — no Dagger/Hilt/Koin |
| Concurrency | `IdeScheduler` (5 daemon lanes: `UI`, `COMPUTE`, `IO`, `INDEX`, `NETWORK`) & `DebouncedJob` |
| Parsing & LSP | Native Tree-sitter + `org.eclipse.lsp4j` |
| Git & SSH | `org.eclipse.jgit` + `jsch` |
| Networking & JSON | `HttpURLConnection` & `org.json` (no Retrofit, Gson, or Moshi) |
| Persistence | File-based / direct storage (no Room) |
| SDK & NDK | `minSdk 24` · `targetSdk 36` · `compileSdk 36` · NDK `28.2.13676358` |

---

## Building from Source

### Prerequisites
- Android Studio (with AGP 9.1+ support)
- JDK 11+ (for Gradle toolchain / desugaring)
- Android SDK Platform 36
- Android NDK `28.2.13676358` and CMake (required to build `:ide-pty` and `:ide-treesitter`)

### Build & Test

```bash
git clone https://github.com/cocodestudio/VCode.git
cd VCode

# Build debug APK
./gradlew assembleDebug

# Run fast pure-JVM compile check
./gradlew compileDebugJavaWithJavac

# Run unit tests
./gradlew testDebugUnitTest
```

The debug APK is output to `app/build/outputs/apk/debug/app-debug.apk`.

---

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for the development setup, module boundaries, Java/Kotlin/Compose conventions, and pull request process. UI and layout changes should also follow the [VCode UI Design System](.agents/vcode-ui-design/SKILL.md).

## License

Distributed under the **Apache License 2.0**. See [LICENSE](LICENSE) for details.

## Contact

- **Telegram Community**: [Join VCode IDE Community](https://t.me/vcode_ide_community)
- **Bug Reports & Feature Requests**: [GitHub Issues](https://github.com/cocodestudio/VCode/issues)
- **Google Play**: [VCode on Play Store](https://play.google.com/store/apps/details?id=com.cocode.vcode.ide)
