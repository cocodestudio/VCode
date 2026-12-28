package com.cocode.vcode.ide.views;

import android.content.Context;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;


import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.util.ViewDisplayUtils;

import com.cocode.vcode.ide.data.model.AppSettings;

import com.cocode.vcode.ide.core.command.CommandItem;
import com.cocode.vcode.ide.core.command.CommandRegistry;
import com.cocode.vcode.ide.core.events.Disposable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Keyboard accessory toolbar for inserting programming symbols.
 */
public class QuickSymbolBar extends LinearLayout {

    private List<String> currentSymbols = new ArrayList<>(AppSettings.DEFAULT_QUICK_SYMBOLS);
    private final List<View> customChipViews = new ArrayList<>();

    private LinearLayout layoutKeysContainer;
    @Nullable
    private View tabKeyView;
    private WeakReference<CodeEditText> activeEditorRef;

    public QuickSymbolBar(@NonNull Context context) {
        this(context, null);
    }

    public QuickSymbolBar(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public QuickSymbolBar(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setOrientation(HORIZONTAL);
        LayoutInflater.from(context).inflate(R.layout.view_quick_symbol_bar, this, true);

        layoutKeysContainer = findViewById(R.id.layout_keys_container);

        populateSymbolKeys(context);
    }

    private void populateSymbolKeys(Context context) {
        layoutKeysContainer.removeAllViews();
        tabKeyView = null;
        FontManager fm = FontManager.getInstance();

        int heightPx = ViewDisplayUtils.dpToPx(context, 28);
        int marginPx = ViewDisplayUtils.dpToPx(context, 2);
        int textColor = ContextCompat.getColor(context, R.color.vcode_text_primary);

        for (String sym : currentSymbols) {
            TextView keyView = new TextView(context);
            keyView.setText(sym);
            keyView.setGravity(Gravity.CENTER);
            boolean isTextLabel = sym.equals("Tab");
            keyView.setTextAppearance(isTextLabel
                    ? R.style.VCode_TextAppearance_Badge
                    : R.style.VCode_TextAppearance_Code);
            keyView.setTextColor(textColor);
            keyView.setTypeface(isTextLabel ? fm.getUiMedium(context) : fm.getCodeFont(context));
            keyView.setBackgroundResource(R.drawable.vcode_bg_symbol_key_interactive);
            keyView.setClickable(true);
            keyView.setFocusable(true);

            int minWidth = isTextLabel ? ViewDisplayUtils.dpToPx(context, 42) : ViewDisplayUtils.dpToPx(context, 32);
            keyView.setMinWidth(minWidth);
            keyView.setPadding(ViewDisplayUtils.dpToPx(context, 4), 0, ViewDisplayUtils.dpToPx(context, 4), 0);

            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, heightPx);
            lp.setMargins(marginPx, 0, marginPx, 0);
            keyView.setLayoutParams(lp);

            keyView.setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                onSymbolClicked(sym);
            });
            if (isTextLabel && tabKeyView == null) {
                tabKeyView = keyView;
            }
            layoutKeysContainer.addView(keyView);
        }

        for (View customChip : customChipViews) {
            if (customChip.getParent() == null) {
                layoutKeysContainer.addView(customChip);
            }
        }
    }

    /**
     * Adds a custom action chip dynamically to the symbol bar (e.g. contributed by an extension).
     *
     * @param label  Text label displayed on the chip
     * @param action Action executed when the chip is tapped
     * @return Disposable token to remove the chip when deactivated
     */
    @NonNull
    public Disposable addCustomActionChip(@NonNull String label, @NonNull Runnable action) {
        Context context = getContext();
        FontManager fm = FontManager.getInstance();

        int heightPx = ViewDisplayUtils.dpToPx(context, 28);
        int marginPx = ViewDisplayUtils.dpToPx(context, 2);
        int textColor = ContextCompat.getColor(context, R.color.vcode_text_primary);

        TextView chipView = new TextView(context);
        chipView.setText(label);
        chipView.setGravity(Gravity.CENTER);
        chipView.setTextAppearance(R.style.VCode_TextAppearance_Badge);
        chipView.setTextColor(textColor);
        chipView.setTypeface(fm.getUiMedium(context));
        chipView.setBackgroundResource(R.drawable.vcode_bg_symbol_key_interactive);
        chipView.setClickable(true);
        chipView.setFocusable(true);

        int minWidth = ViewDisplayUtils.dpToPx(context, 42);
        chipView.setMinWidth(minWidth);
        chipView.setPadding(ViewDisplayUtils.dpToPx(context, 6), 0, ViewDisplayUtils.dpToPx(context, 6), 0);

        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, heightPx);
        lp.setMargins(marginPx, 0, marginPx, 0);
        chipView.setLayoutParams(lp);

        chipView.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            if (action != null) {
                action.run();
            }
        });

        customChipViews.add(chipView);
        layoutKeysContainer.addView(chipView);

        return () -> {
            customChipViews.remove(chipView);
            layoutKeysContainer.removeView(chipView);
        };
    }

    /**
     * Queries {@link CommandRegistry} for commands categorized as "QuickSymbol" or "SymbolBar"
     * and adds them as dynamic action chips.
     */
    @NonNull
    public Disposable loadExtensionActionChips() {
        List<Disposable> disposables = new ArrayList<>();
        List<CommandItem> commands = CommandRegistry.getInstance().getAllCommands();
        for (CommandItem cmd : commands) {
            if ("QuickSymbol".equalsIgnoreCase(cmd.getCategory()) || "SymbolBar".equalsIgnoreCase(cmd.getCategory())) {
                Disposable d = addCustomActionChip(cmd.getTitle(), () -> {
                    CodeEditText editor = activeEditorRef != null ? activeEditorRef.get() : null;
                    cmd.execute(editor);
                });
                disposables.add(d);
            }
        }
        return () -> {
            for (Disposable d : disposables) {
                d.dispose();
            }
        };
    }

    /**
     * Returns the default list of quick symbol keys.
     */
    public static List<String> getDefaultSymbols() {
        return AppSettings.DEFAULT_QUICK_SYMBOLS;
    }

    /**
     * Updates the active symbols displayed in this bar and re-populates keycaps.
     */
    public void setSymbols(@Nullable List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            this.currentSymbols = new ArrayList<>(AppSettings.DEFAULT_QUICK_SYMBOLS);
        } else {
            this.currentSymbols = new ArrayList<>(symbols);
        }
        populateSymbolKeys(getContext());
    }

    /**
     * Returns the current list of symbols displayed in this bar.
     */
    public List<String> getSymbols() {
        return new ArrayList<>(currentSymbols);
    }

    /**
     * Returns the rendered {@code Tab} keycap view when present in the current symbol list.
     */
    @Nullable
    public View getTabKeyView() {
        return tabKeyView;
    }

    /**
     * Binds an active CodeEditText instance to this bar for symbol insertion and extension chips.
     */
    public void bindEditor(@Nullable CodeEditText editor) {
        activeEditorRef = editor != null ? new WeakReference<>(editor) : null;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        bindEditor(null);
    }

    private void onSymbolClicked(String sym) {
        CodeEditText editor = activeEditorRef != null ? activeEditorRef.get() : null;
        if (editor == null || editor.isReadOnly()) return;

        switch (sym) {
            case "Tab":
                if (editor.hasActiveSnippetSession()) {
                    editor.advanceSnippetTabstop();
                } else {
                    editor.insertText(editor.getIndentUnit());
                }
                break;
            case "{":
                editor.wrapSelection("{", "}");
                break;
            case "}":
                editor.insertText("}");
                break;
            case "(":
                editor.wrapSelection("(", ")");
                break;
            case ")":
                editor.insertText(")");
                break;
            case "[":
                editor.wrapSelection("[", "]");
                break;
            case "]":
                editor.insertText("]");
                break;
            case "\"":
                editor.wrapSelection("\"", "\"");
                break;
            case "'":
                editor.wrapSelection("'", "'");
                break;
            case "`":
                editor.wrapSelection("`", "`");
                break;
            case "->":
                editor.insertText("->");
                break;
            case "=>":
                editor.insertText("=>");
                break;
            default:
                editor.insertText(sym);
                break;
        }
    }
}
