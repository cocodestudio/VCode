package com.cocode.vcode.ide.ui.sheets;

import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;

import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

/**
 * Base class for bottom sheet dialogs providing consistent tablet width caps,
 * navigation-bar/IME window insets, and soft-input resize handling.
 */
public class BaseBottomSheetDialogFragment extends BottomSheetDialogFragment {

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            BottomSheetDialog bottomSheetDialog = (BottomSheetDialog) dialog;
            View bottomSheet = bottomSheetDialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                int maxWidth = getResources().getDimensionPixelSize(com.cocode.vcode.ide.editor.ui.R.dimen.bottom_sheet_max_width);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(bottomSheet);
                if (maxWidth > 0) {
                    behavior.setMaxWidth(maxWidth);
                    ViewGroup.LayoutParams lp = bottomSheet.getLayoutParams();
                    if (lp instanceof CoordinatorLayout.LayoutParams) {
                        CoordinatorLayout.LayoutParams clp = (CoordinatorLayout.LayoutParams) lp;
                        clp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
                        bottomSheet.setLayoutParams(clp);
                    }
                }

                boolean hasSoftInput = expectsSoftInput() || containsEditText(bottomSheet);
                if (expectsSoftInput()) {
                    behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                    behavior.setSkipCollapsed(true);
                }

                Window window = bottomSheetDialog.getWindow();
                if (window != null && hasSoftInput) {
                    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                }

                final int initialBottomPadding = bottomSheet.getPaddingBottom();
                ViewCompat.setOnApplyWindowInsetsListener(bottomSheet, (v, windowInsets) -> {
                    Insets insets = windowInsets.getInsets(
                            WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.ime());
                    v.setPadding(
                            v.getPaddingLeft(),
                            v.getPaddingTop(),
                            v.getPaddingRight(),
                            initialBottomPadding + insets.bottom);
                    return windowInsets;
                });
                ViewCompat.requestApplyInsets(bottomSheet);
            }
        }
    }

    /**
     * Subclasses hosting Compose text inputs override this to return {@code true} so
     * {@code SOFT_INPUT_ADJUST_RESIZE} and expanded sheet state apply without an {@link EditText}.
     */
    protected boolean expectsSoftInput() {
        return false;
    }

    private static boolean containsEditText(View view) {
        if (view instanceof EditText) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsEditText(group.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }
}
