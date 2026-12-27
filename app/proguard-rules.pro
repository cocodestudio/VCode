# JGit reflection-safe rules (replaces blanket keep so unused JGit subsystems shrink)
-keep class * extends org.eclipse.jgit.nls.TranslationBundle {
    public <init>();
    public java.lang.String *;
    public static *** get();
}

-keepclassmembers enum org.eclipse.jgit.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Preserve serialization naming strategies within underlying compression layers
-keepclassmembers class org.eclipse.jgit.lib.CoreConfig { *; }

# Keep JGit ServiceLoader SPI and Config SectionParser implementations
-keep class * extends org.eclipse.jgit.transport.SshSessionFactory {
    public <init>();
}
-keep class org.eclipse.jgit.transport.ssh.jsch.JschConfigSessionFactory {
    public <init>();
}
-keepclassmembers class * implements org.eclipse.jgit.lib.Config$SectionParser {
    public <init>();
}
-dontwarn org.eclipse.jgit.**

# SLF4J 2.x ServiceLoader binding (slf4j-nop)
-keep class org.slf4j.nop.NOPServiceProvider {
    public <init>();
}
-keep class * implements org.slf4j.spi.SLF4JServiceProvider {
    public <init>();
}
-dontwarn org.slf4j.**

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

