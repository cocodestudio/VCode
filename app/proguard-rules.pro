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

