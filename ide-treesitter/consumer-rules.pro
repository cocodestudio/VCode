-keepclasseswithmembers class com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge {
    native <methods>;
}
-keep class com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge { *; }
-keep class com.cocode.vcode.ide.core.language.treesitter.SyntaxTreeManager { *; }
-keep class com.cocode.vcode.ide.core.language.treesitter.SymbolCollector { *; }
-keepclassmembers class * implements com.cocode.vcode.ide.core.language.treesitter.SymbolCollector {
    void onSymbols(int[], java.lang.String[]);
}
-keep class com.cocode.vcode.ide.core.language.treesitter.EmbeddedTreeDescriptor { *; }
-keep class com.cocode.vcode.ide.core.language.TextSource { *; }
