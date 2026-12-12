package com.cocode.vcode.ide.ui.settings;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.OneShotPreDrawListener;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.databinding.ActivitySettingsBinding;
import com.cocode.vcode.ide.di.IdeAppGraph;
import com.cocode.vcode.ide.ui.base.BaseActivity;
import com.cocode.vcode.ide.ui.util.UiUtils;

/**
 * SettingsActivity hosts the application settings experience using a two-level navigation model.
 * The primary screen presents high-level category cards (Editor, Appearance, Git, General),
 * which navigate into dedicated sub-screens managed via Fragment backstack.
 * A single shared SettingsViewModel is hosted here and shared across all child fragments.
 */
public class SettingsActivity extends BaseActivity {

    public static final String EXTRA_INITIAL_CATEGORY = "extra_initial_category";
    public static final String CATEGORY_QUICK_SYMBOLS = "quick_symbols";

    private ActivitySettingsBinding binding;
    private SettingsViewModel viewModel;

    /**
     * Builds an Intent that opens SettingsActivity directly to the Quick Symbols editor.
     */
    @NonNull
    public static Intent createQuickSymbolsIntent(@NonNull Context context) {
        return new Intent(context, SettingsActivity.class)
                .putExtra(EXTRA_INITIAL_CATEGORY, CATEGORY_QUICK_SYMBOLS);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivitySettingsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        // Apply standard edge-to-edge system bar padding
        UiUtils.applySystemBarInsets(binding.getRoot());

        // Initialize single activity-scoped ViewModel
        viewModel = new ViewModelProvider(this, new SettingsViewModel.Factory(this)).get(SettingsViewModel.class);

        if (savedInstanceState == null) {
            String initialCategory = getIntent().getStringExtra(EXTRA_INITIAL_CATEGORY);
            Fragment rootFragment = CATEGORY_QUICK_SYMBOLS.equals(initialCategory)
                    ? QuickSymbolsSettingsFragment.newInstance()
                    : SettingsHomeFragment.newInstance();
            getSupportFragmentManager()
                    .beginTransaction()
                    .replace(R.id.settings_fragment_container, rootFragment)
                    .commit();
        }
        OneShotPreDrawListener.add(binding.getRoot(), () ->
                binding.getRoot().post(() -> IdeAppGraph.getInstance().schedulePostFirstFrameWarmUp()));
    }

    /**
     * Navigates into a settings category sub-screen with animation and back stack support.
     *
     * @param fragment The target category Fragment to display.
     */
    public void navigateToCategory(Fragment fragment) {
        getSupportFragmentManager()
                .beginTransaction()
                .setReorderingAllowed(true)
                .setCustomAnimations(
                        R.anim.vcode_settings_anim_enter,
                        R.anim.vcode_settings_anim_exit,
                        R.anim.vcode_settings_anim_pop_enter,
                        R.anim.vcode_settings_anim_pop_exit
                )
                .replace(R.id.settings_fragment_container, fragment)
                .addToBackStack(null)
                .commit();
    }
}