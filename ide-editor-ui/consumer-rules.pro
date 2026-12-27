# AAPT2 keeps XML-inflated View constructors; preserve standard View constructors on retained views
# while allowing R8 to shrink unused classes, helpers, and Compose popups under ide.views.
-keepclassmembers class com.cocode.vcode.ide.views.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keep class com.cocode.vcode.ide.editor.ui.databinding.* { *; }
