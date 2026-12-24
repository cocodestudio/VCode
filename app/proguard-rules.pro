# JGit Core Reflection Handling Protections
-keep class org.eclipse.jgit.** { *; }
-keep interface org.eclipse.jgit.** { *; }
-dontwarn org.eclipse.jgit.**

# Preserve serialization naming strategies within underlying compression layers
-keepclassmembers class org.eclipse.jgit.lib.CoreConfig { *; }
-keep enum org.eclipse.jgit.** { *; }

# Slf4j Logging Bridge Diagnostics Mappings Protections
-keep class org.slf4j.** { *; }
-dontwarn org.slf4j.**

# Prevent obfuscation of JGit internal message bundle localization keys
-keepclassmembers class * extends org.eclipse.jgit.nls.TranslationBundle {
    public static *** get();
}

# JSch (com.github.mwiede:jsch) loads crypto algorithms and auth handlers reflectively by name
-keep class com.jcraft.jsch.jce.** { *; }
-keep class com.jcraft.jsch.jbcrypt.** { *; }
-keep class com.jcraft.jsch.UserAuth* { *; }
-keep class com.jcraft.jsch.DHG* { *; }
-keep class com.jcraft.jsch.KeyExchange { *; }
-keep class com.jcraft.jsch.Signature* { *; }
-keep class com.jcraft.jsch.KeyPair* { *; }
-keep class com.jcraft.jsch.HostKey* { *; }
-dontwarn org.ietf.jgss.**
-dontwarn com.jcraft.jsch.**

# Terminal Viewer & Session ART Monitor Verification Protections (Android 15/16 API 35/36)
-keepclassmembers class com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer {
    public void bindFile(com.cocode.vcode.ide.data.model.EditorFile, com.cocode.vcode.ide.ui.editor.EditorViewModel);
    private void loadStateFromVirtualFile(java.lang.String);
    private void saveStateToVirtualFile();
}

-keepclassmembers class com.cocode.vcode.ide.core.terminal.TerminalSession {
    public synchronized *;
}

-keepclassmembers class com.cocode.vcode.ide.core.terminal.TerminalEmulator {
    public synchronized *;
}

# ServiceLoader SPI implementations across extracted architecture modules
-keep class com.cocode.vcode.ide.core.language.web.WebLanguagePack { *; }
-keep class com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexServiceProvider { *; }
-keep class com.cocode.vcode.ide.core.language.treesitter.SyntaxTreeManager { *; }
-keep class * implements com.cocode.vcode.ide.core.language.api.LanguagePackRegistrar { *; }
-keep class * implements com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex$WorkspaceIndexProvider { *; }
-keep class * implements com.cocode.vcode.ide.core.language.treesitter.SyntaxTreePort { *; }

# Tree-sitter C-to-Java nativeFlattenToSyntaxTree JNI callback targets (reset + 7-arg addNode)
-keep class com.cocode.vcode.ide.core.language.js.JsSyntaxTree {
    public void reset();
    public int addNode(int, int, int, int, java.lang.String, java.lang.String, int);
}
-keep class com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser { *; }

