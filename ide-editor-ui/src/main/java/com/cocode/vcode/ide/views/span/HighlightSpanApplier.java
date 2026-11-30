package com.cocode.vcode.ide.views.span;

import android.text.SpannableStringBuilder;
import android.text.Spanned;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;

import java.util.List;

/**
 * Applies {@link HighlightToken} spans produced by {@link SyntaxHighlighter} onto
 * a {@link SpannableStringBuilder} using recycled spans from {@link SpanPool}.
 */
public final class HighlightSpanApplier {

    private HighlightSpanApplier() {
    }

    @NonNull
    public static SpannableStringBuilder highlight(@NonNull SyntaxHighlighter highlighter, @NonNull String code) {
        SpannableStringBuilder ssb = new SpannableStringBuilder(code);
        String[] lines = code.split("\n", -1);
        int state = 0;
        int offset = 0;
        SpanPool spanPool = SpanPool.getInstance();
        for (String lineStr : lines) {
            List<HighlightToken> tokens = highlighter.tokenizeLine(lineStr, 0, state);
            state = highlighter.getLastLineState();
            for (HighlightToken t : tokens) {
                ssb.setSpan(spanPool.obtain(t.color, t.underline),
                        offset + t.startCol, offset + t.endCol, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            offset += lineStr.length() + 1;
        }
        return ssb;
    }
}
