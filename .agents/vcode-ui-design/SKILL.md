---
name: vcode-ui-design
description: Enforces VCode's unified UI design system across all Compose screens, XML ViewBinding layouts, Activities, Fragments, Dialogs, Bottom Sheets, Popups, forms, buttons, cards, empty states, and banners in both Light and Dark modes.
---

# VCode UI Design System (`:app` & `:ide-editor-ui`)

Use this skill for **every** UI, layout, Compose screen, XML view, Fragment, Activity, Dialog, Bottom Sheet, Popup, form, widget, button, card, empty state, banner, or theme task in VCode.

---

## 1. Foundational Principles & Hard Rules

1. **Stack Preference**:
   - Build new Settings screens, modals, and modern UI in **Jetpack Compose** wrapped in `VCodeTheme`.
   - When modifying existing **XML ViewBinding** screens, strictly use `Theme.VCode` and VCode XML styles/drawables so XML and Compose stay visually indistinguishable. Never use `findViewById`.
2. **Light Mode First-Class Quality**:
   - Always design and verify **Light mode** (`#F0F2F8` / `#FFFFFF` / `#F7F8FC` / `#ECEEF6` + `1dp` `#DDE0EC` borders) alongside **Dark mode** (`#0D0F14` / `#13161E` / `#1C2030` / `#242840` + `1dp` `#1E2235` borders).
   - **Zero hardcoded `#RRGGBB` / `Color(0x...)`** in layouts, drawables, or UI code. Always use `VCodeTheme.colors.*` (Compose) or `@color/vcode_*` / `?attr/color*` (XML). Zero generic AI purple/neon gradients.
3. **Icon Rule**:
   - **NEVER** import `androidx.compose.material.icons.*` (`material-icons-extended` is not a dependency).
   - Always use `painterResource(id = ...)` with existing vector drawables in `:app` (`R.drawable.ic_*`) or `:ide-editor-ui` (`EditorUiR.drawable.ic_*`).
   - **Reuse First:** When adding a new UI feature, menu item, sheet, or button that needs an icon, first check existing `ic_*.xml` drawables across `app/src/main/res/drawable/` and `ide-editor-ui/src/main/res/drawable/` for an exact semantic match (respecting `android.nonTransitiveRClass=true` — use the `EditorUiR` alias when referencing `:ide-editor-ui` drawables from `:app`).
   - **No Semantic Compromises / No Collisions:** Never force an unrelated existing icon (e.g., `ic_code`, `ic_bars`, `ic_globe`, `ic_box`) onto a new concept or assign identical icons to two distinct actions in the same menu or screen just to avoid adding a drawable.
   - **Request Font Awesome Free Icons:** If no existing drawable fits semantically, stop and tell the user the exact **Font Awesome Free — Classic Solid** icon slug(s) to download as `.svg` (or **Brands** for platform/language marks) and place in `fa_icons/` before wiring the UI.
   - **Vector XML Standard:** Convert downloaded SVGs losslessly via script to `android:width="24dp"`, `android:height="24dp"`, square viewport (`640x640`, or `<group>`-centered square viewport if non-square), and monochrome `android:fillColor="#FF000000"`. Delete `fa_icons/` after conversion.
4. **Copywriting Rule**:
   - **Zero hardcoded UI strings** in Kotlin, Java, or XML. Always place strings in `strings.xml` under the matching existing section.
   - Use concise, humanized plain English (4–10 words for descriptions; sentence case without trailing periods on settings subtitles).

---

## 2. Color & Surface Hierarchy (Compose + XML Parity)

All surfaces use `0dp` elevation + `1dp` hairline borders (`divider` / `@color/vcode_outline`).

| Semantic Role | Compose (`VCodeTheme.colors.*`) | XML (`@color/vcode_*`) | Light Hex | Dark Hex |
|---|---|---|---|---|
| App / Window Background | `bgDeep` | `vcode_bg_deep` | `#F0F2F8` | `#0D0F14` |
| Primary Surface / Toolbar / Sheet | `bgSurface` | `vcode_bg_surface` | `#FFFFFF` | `#13161E` |
| Card / Input Container | `bgCard` | `vcode_bg_card` | `#F7F8FC` | `#1C2030` |
| Elevated / Dialog / Badge / Chip | `bgElevated` | `vcode_bg_elevated` | `#ECEEF6` | `#242840` |
| Hairline Border / Divider | `divider` / `outline` | `vcode_divider` / `vcode_outline` | `#DDE0EC` | `#1E2235` |
| Strong Outline / Drag Handle | `outlineVariant` | `vcode_outline_variant` | `#C1C4D0` | `#3A3F5C` |
| Primary Text | `textPrimary` | `vcode_text_primary` | `#0D0F1A` | `#E8EAF2` |
| Secondary / Description Text | `textSecondary` | `vcode_text_secondary` | `#5A6080` | `#868EAC` |
| Hint / Placeholder Text | `textHint` | `vcode_text_hint` | `#6E7696` | `#6E779A` |
| Primary Accent | `accentPrimary` | `vcode_accent_primary` | `#296CE5` | `#5494FD` |
| On Primary | `onPrimary` | `vcode_on_primary` | `#FFFFFF` | `#00327A` |
| Primary Container / On Container | `primaryContainer` / `onPrimaryContainer` | `vcode_primary_container` / `vcode_on_primary_container` | `#D6E4FF` / `#001A41` | `#004799` / `#D6E4FF` |
| Error / On Error | `accentError` / `onError` | `vcode_accent_error` / `vcode_on_error` | `#D43534` / `#FFFFFF` | `#F86461` / `#2B0505` |
| Success | `accentSuccess` | `vcode_accent_success` | `#00834C` | `#3DD68C` |
| Warning | `accentWarning` | `vcode_accent_warning` | `#A26400` | `#F5A623` |
| Popup Surface / Border | `popupBackground` / `popupBorder` | `vcode_bg_popup_surface` | `#FFFFFF` / `#DDE0EC` | `#1E2333` / `#3A3F5C` |

---

## 3. Typography Scale (`Sora` UI + `JetBrains Mono` Code)

- **Strict Prohibition of Raw `.sp` Sizes:**
  - **XML Layouts & Widget Styles:** **NEVER** write raw `android:textSize="...sp"` (or `setTextSize(...)` on standard UI `TextView`s — dynamic user-configurable `CodeEditText`, `LineNumberView`, `TerminalView`, and `FontFileViewer` excluded). Always apply `android:textAppearance="@style/VCode.TextAppearance.*"` paired with an explicit semantic `android:textColor` (`@color/vcode_text_*` or `?attr/colorOnSurface*`).
  - **Jetpack Compose:** **NEVER** write inline `fontSize = XX.sp` inside screens, dialogs, bottom sheets, or components. Always use `VCodeTheme.typography.*` (or `MaterialTheme.typography.*`) `TextStyle` tokens (defined once in `VCodeTypography.kt`).
- **Fonts:** `Sora` (`VCodeTheme.typography.uiFontFamily` / `@font/sora_font_family` in `Theme.VCode`) for UI; `JetBrains Mono` (`VCodeTheme.typography.codeFontFamily` / `@font/jetbrains_mono_font_family`) for code/monospace metadata.

| Role | XML `@style/VCode.TextAppearance.*` | Compose `VCodeTheme.typography.*` | Size / Weight / LineHeight | Color Role |
|---|---|---|---|---|
| Screen Title | `ScreenTitle` | `screenTitle` | `20sp` (`22sp` `sw600dp`) / SemiBold / `28sp` | `textPrimary` |
| Modal / Sheet Title | `ModalTitle` | `modalTitle` | `18sp` / SemiBold / `24sp` | `textPrimary` |
| Dialog Title | `DialogTitle` | `dialogTitle` | `16sp` / SemiBold / `22sp` | `textPrimary` |
| Section Header | `SectionHeader` | `sectionHeader` | `11sp` / SemiBold / `16sp` / **ALL-CAPS** (`0.06` / `0.8sp`) | `textSecondary` |
| Card / Row Title | `RowTitle` | `rowTitle` | `14sp` / Medium / `20sp` | `textPrimary` |
| Field Label | `FieldLabel` | `fieldLabel` | `12sp` / Medium / `16sp` | `textSecondary` |
| Body Text | `Body` | `body` | `14sp` / Regular / `20sp` | `textPrimary` |
| Input Text & Placeholder | `Input` | `input` | `13sp` / Regular / `18sp` | `textPrimary` / `textHint` |
| Description / Subtitle | `Description` | `description` | `12sp` / Regular / `17sp` | `textSecondary` |
| Empty State Description | `EmptyDescription` | `emptyDescription` | `13sp` / Regular / `18sp` | `textSecondary` |
| Button Label (Filled / Tonal / Outlined) | `Button` | `button` | `13sp` / SemiBold / `18sp` / `textAllCaps = false` | Role-based |
| TextButton Label | `TextButton` | `textButton` | `12sp` / SemiBold / `16sp` / `textAllCaps = false` | Role-based |
| Badge / Caption *(Min Floor)* | `Badge` | `badge` | **`11sp`** *(never `<11sp`)* / Medium / `14sp` | Role-based |
| Project Card Language Badge | `LanguageBadge` | — | `9sp` / Medium / `12sp` *(compact card pill exception)* | Role-based |
| Code / Mono | `Code` | `code` | `13sp` / Regular / `18sp` (`JetBrains Mono`) | `textPrimary` |
| Code / Mono Small | `Code.Small` | `codeSmall` | `12sp` / Regular / `16sp` (`JetBrains Mono`) | `textSecondary` |
| Code / Mono Badge | `Code.Badge` | `codeBadge` | `11sp` / Medium / `14sp` (`JetBrains Mono`) | Role-based |

---

## 4. Complete Widget & Component Catalog

### A. Buttons (`Filled`, `Tonal`, `Outlined`, `TextButton`, `Danger`)
- **Spec:** Full pill (`CircleShape` / `999dp`), `40dp` visual height (`48dp` XML touch target via `insetTop="4dp"`, `insetBottom="4dp"`), `24dp` H / `12dp` V padding (`16dp` H / `8dp` V for `TextButton`), `13sp` `Sora` SemiBold (`12sp` `Sora` SemiBold for `TextButton` **and for all buttons inside Bottom Sheets and Dialogs**), `textAllCaps = false`.
- **Sheet & Dialog Button Rule:** **Every** button inside a Bottom Sheet or Dialog (Filled, Tonal, Outlined, Danger, and Text) **must** use `@style/VCode.TextAppearance.TextButton` in XML and `useTextButtonTypography = true` (`typography.textButton`) in Compose.
- **Compose (`app/.../ui/settings/components/VCodeButtons.kt`):**
  - `VCodePrimaryButton`, `VCodeTonalButton`, `VCodeOutlinedButton`, `VCodeTextButton` (`12sp`), `VCodeDangerButton` (pass `useTextButtonTypography = true` inside sheets and dialogs).
- **XML (`app/src/main/res/values/styles.xml` + `themes.xml`):**
  - Wired globally in `Theme.VCode`: `VCode.Widget.Button`, `VCode.Widget.Button.Tonal`, `VCode.Widget.Button.Outlined`, `VCode.Widget.Button.Text` (`12sp`), `VCode.Widget.Button.DialogText` (`12sp`). Set `android:textAppearance="@style/VCode.TextAppearance.TextButton"` on all Filled/Tonal/Outlined buttons in `bottom_sheet_*.xml` and `dialog_*.xml`.

### B. Floating Action Buttons (FABs)
- **Standard FAB:** `56dp` full circle (`VCodeFab` in `VCodeButtons.kt`; `VCode.Widget.FAB` in `styles.xml`).
- **Extended FAB:** Full pill (`999dp`, `VCode.Widget.ExtendedFAB`).

### C. Input Fields & Search Bars
- **Form Inputs:** `48dp` minHeight, `12dp` radius, `bgCard` fill (`bgElevated` inside `bgCard`), `1dp` stateful border (`outline` / `accentPrimary` focused / `accentError` error), `13sp` text.
  - **Field Labels:** Always use **Title Case / Capitalized** (`FieldLabel`: `12sp` Medium, e.g., `"Repository URL"`, `"Project Name"` — **never** ALL-CAPS). Only `SectionHeader` uses ALL-CAPS.
  - **Compose:** `VCodeTextField` (`app/.../ui/settings/components/VCodeInputs.kt`).
  - **Bottom Sheet Uniform Rule:** All single-line text, search, and replace input fields inside bottom sheets **must** use `VCodeTextField` at the uniform `48dp` height (never `SettingsSearchBar` or custom compact heights like `40dp`/`44dp`) so every bottom sheet shares identical input proportions.
  - **XML:** `style="@style/VCode.Widget.EditText"` or `style="@style/VCode.Widget.EditText.Mono"` (`drawable/vcode_bg_input.xml`).
- **Search Bars:** `44dp` height, `12dp` radius, `1dp` focus border (`SettingsSearchBar` in `SettingsComponents.kt`; `drawable/vcode_bg_search_bar.xml` in XML).
- **Compact Editor Inline Inputs (`FindReplaceBar`):** `36dp` height, `8dp` radius (`ide-editor-ui/res/drawable/vcode_bg_find_input.xml`).

### D. Checkboxes, Radio Buttons & Switches
- **Compose (`app/.../ui/settings/components/VCodeControls.kt`):** `VCodeCheckbox`, `VCodeRadioButton`, `VCodeSwitch`.
- **XML (`styles.xml` + `themes.xml`):** `VCode.Widget.CheckBox`, `VCode.Widget.RadioButton`, `VCode.Widget.Switch` (using `color/vcode_control_tint.xml`, `vcode_switch_thumb_tint.xml`, `vcode_switch_track_tint.xml`). Do not override `buttonTint` or `textAppearance` inline.
- **Row Touch Target:** `48dp` minimum row/hit height.

### E. Steppers, Sliders & Inline Code Toggles
- Compact code/search toggles (`Aa`, `W`, `.*` in `view_find_replace.xml` / `bottom_sheet_project_search.xml`) use **`8dp` rounded squares**, **not** pills.
- **Steppers (`SettingsStepperRow` in `SettingsComponents.kt`):** Compact `8dp`-radius `bgElevated` + `1dp` `divider` container (`2dp` padding), `28dp` min-size `-`/`+` buttons (`6dp` radius, **no inner border/outline**, `description` SemiBold), and `codeSmall` (`12sp` JetBrains Mono) value label with `6dp` horizontal padding.
- Sliders use `accentPrimary` active track/thumb and `divider` inactive track.

### F. Tabs & Segmented Controls
- **`TabLayout`:** Globally wired to `VCode.Widget.TabLayout` (`13sp` `Sora` SemiBold, `textAllCaps = false`, `2dp` indicator).
- **Segmented Pill Tracks:** `999dp` `vcode_bg_elevated` track with `1dp` `vcode_outline` border (`drawable/vcode_bg_pill_tab_track.xml`) and `999dp` pill segments.

### G. Chips, Badges & Keycaps
- **Static Badges & Keycaps:** `6dp` radius (`drawable/vcode_bg_badge_*.xml`, `vcode_bg_keycap.xml`), `11sp` minimum floor (`VCode.TextAppearance.Badge`; project card file-extension pills use `VCode.TextAppearance.LanguageBadge` at `9sp`).
- **Interactive Chips:** `999dp` pill (`VCode.Widget.Chip`), `1dp` `vcode_outline` border, `12sp` `Sora` Medium.

### H. Progress Indicators
- Always use Material 3 `CircularProgressIndicator` (`VCode.Widget.ProgressIndicator.Circular`) and `LinearProgressIndicator` (`VCode.Widget.ProgressIndicator.Linear`, `3dp` trackThickness, rounded caps). **Never** use legacy `<ProgressBar>`.

### I. Toolbars, Dividers, Cards & List Rows
- **Toolbars:** `bgSurface` background + `1dp` bottom `divider` (`0dp` harsh elevation).
- **Dividers:** Uniform `1dp` `divider` / `@color/vcode_divider`.
- **Cards:** `16dp` radius for top-level section/group cards (`SettingsSection`), `12dp` radius for nested/item cards — always `0dp` elevation + `1dp` `divider`/`vcode_outline` border.
- **List Rows:** `52dp`–`56dp` comfortable row height (`12dp`–`14dp` vertical padding, `16dp` horizontal padding).

### J. Inline Banners & Info Tip Cards
- **Inline Banners:** `12dp` radius, semantic container/tint + `1dp` tinted border + leading `18dp`–`20dp` icon (`vcode_bg_banner_warning.xml`, `vcode_bg_banner_error.xml`).
- **Info Tip Cards:** `SettingsInfoTipCard` (`16dp` radius, `bgCard`, `1dp` `accentPrimary@25%` border, `32dp` `10dp`-radius icon badge).

---

## 5. Modals, Popups & Edge-to-Edge Rules

- **Modal Selection Rule (Dialog vs. Bottom Sheet):**
  - **Use a `20dp` Dialog** (`UnifiedConfirmDialog` or `VCodeAlertDialog` / `DialogFragment` hosting `ComposeView`) for short confirmations (never use a bottom sheet for a 2-line confirmation!), fixed radio-choice confirmations (`ResetCommitDialog`), and read-only info/copy popups without IME (`SshKeyDialog`).
  - **Use a `24dp` Bottom Sheet** (`UnifiedInputBottomSheet`, `UnifiedOptionsBottomSheet`, or dedicated `BaseBottomSheetDialogFragment` / `ModalBottomSheet`) for IME text input forms, thumb-zone action menus, and scrollable interactive tools (console, problems, project search, wizards).
- **Reusable Unified Modal Components (Reuse Before Creating New):**
  - **`UnifiedInputBottomSheet`** (`ui/sheets/common/UnifiedInputBottomSheet.kt` + `UnifiedInputPresets.kt`): Single/dual-field text, numeric, email, rename, and folder-breadcrumb prompts.
  - **`UnifiedOptionsBottomSheet`** (`ui/sheets/common/UnifiedOptionsBottomSheet.kt`): Config-driven `LIST` and `GRID_3_COL` action/overflow menus.
  - **`UnifiedConfirmDialog`** (`ui/dialogs/UnifiedConfirmDialog.kt`): All destructive and standard confirmation prompts (`showDelete(...)` or `ConfirmDialogConfig`).
- **Dialogs:**
  - `20dp` corners, `bgElevated`, `1dp` `divider`/`vcode_outline` border, `0dp` elevation, `20dp` inner padding (`padding(20.dp)` / `android:padding="20dp"`), capped to `@dimen/dialog_max_width`.
  - **Standard Dialog Header & Spacing:**
    - **Title:** `VCodeTheme.typography.dialogTitle` / `@style/VCode.TextAppearance.DialogTitle` (`16sp` Sora SemiBold, `22sp` line height, `textPrimary`).
    - **Description (optional):** `8dp` top margin (`Spacer(8.dp)` / `layout_marginTop="8dp"`), `VCodeTheme.typography.description` / `@style/VCode.TextAppearance.Description` (`12sp` Sora Regular, `17sp` line height, `textSecondary`).
    - **Bottom Gap:** `16dp` below the description (or below the title when there is no description) before body content or footer buttons.
  - Use `UnifiedConfirmDialog` / `VCodeAlertDialog` (`SettingsComponents.kt`) in Compose or `VCode.AlertDialog` / `20dp` `MaterialCardView` in XML. Never use unstyled `MaterialAlertDialogBuilder` in Compose screens.
  - Add `verticalScroll(rememberScrollState())` + `imePadding()` whenever a dialog contains text inputs.
- **Bottom Sheets:**
  - `24dp` top-left/top-right corners (`drawable/bottom_sheet_background.xml`), `bgSurface`, centered `36dp × 4dp` `outlineVariant` drag handle inside a `48dp` container (`22dp` top / `22dp` bottom padding — `VCode.Widget.BottomSheetDragHandle` in XML, `Modifier.padding(vertical = 22.dp)` in Compose `ModalBottomSheet`).
  - **Standard Header & Spacing (Reference: `UnifiedInputBottomSheet.kt` / `CloneRepoBottomSheet.kt`):**
    - `0dp` extra top margin between the `48dp` drag handle (`22dp` bottom gap) and the sheet title (`20dp` horizontal padding/margin).
    - **Title:** `VCodeTheme.typography.modalTitle` / `@style/VCode.TextAppearance.ModalTitle` (`18sp` Sora SemiBold, `24sp` line height, `textPrimary`).
    - **Description / Subheading (optional):** `2dp` top margin (`layout_marginTop="2dp"`), `VCodeTheme.typography.description` / `@style/VCode.TextAppearance.Description` (`12sp` Sora Regular, `17sp` line height, `textSecondary`).
    - **Bottom Gap:** `12dp` below the description (or below the title when there is no description) before the first body element.
  - `BaseBottomSheetDialogFragment` is the **sole owner** of `navigationBars() | ime()` bottom padding and `SOFT_INPUT_ADJUST_NOTHING` (subclasses hosting Compose text inputs override `expectsSoftInput() = true` and must NOT add `.imePadding()` / `.navigationBarsPadding()`).
  - **Compose Nested Scroll Interop:** Every Compose-backed `BaseBottomSheetDialogFragment` **must** wire `Modifier.nestedScroll(rememberNestedScrollInteropConnection())` on its root content container (and `.verticalScroll(rememberScrollState())` on fixed headers above a `LazyColumn`) so scrolling back up inside lists never dismisses the sheet while dragging the header still dismisses cleanly.
  - Standalone Compose `ModalBottomSheet` (not inside `BaseBottomSheetDialogFragment`) **must** cap `sheetMaxWidth` using `@dimen/bottom_sheet_max_width` on tablets and apply `.navigationBarsPadding().imePadding()`.
- **Popups & Context Menus:**
  - `10dp` corners, `popupBackground`, `1dp` `popupBorder`, `2dp` elevation.
  - Use `CustomPopupMenu` (`ide-editor-ui/.../views/CustomPopupMenu.kt`) — **never** platform `PopupMenu` or unstyled `ListPopupWindow`.

---

## 6. Unified Empty State Pattern

- Centered vertical layout (`32dp` horizontal padding):
  1. **Bare Icon:** `52dp × 52dp` vector icon with **no** background box, fill, or border, tinted `textHint` (`@color/vcode_text_hint` / `VCodeTheme.colors.textHint`, or `accentError` for error states). Never wrap empty-state icons in boxed/badged containers.
  2. **`16dp` vertical gap** between icon and text.
  3. **Flexible Text Hierarchy:**
     - **Heading + optional Description:** Heading (`VCode.TextAppearance.DialogTitle` / `VCodeTheme.typography.dialogTitle`, `textPrimary`, centered) + optional `6dp` gap + Description (`VCode.TextAppearance.EmptyDescription` / `VCodeTheme.typography.emptyDescription`, `textSecondary`, centered), **or**
     - **Description-only:** Sits directly `16dp` below the icon (`EmptyDescription`, `textSecondary`, centered) with no blank spacer above it.
  4. **Optional CTA Button:** `20dp` below text (`VCodePrimaryButton` / `VCode.Widget.Button`).
- **Compose:** `VCodeEmptyState(...)` in `SettingsComponents.kt`.
- **XML:** Bare `52dp` `ImageView` + matching `TextView`s (`VCode.TextAppearance.DialogTitle` / `VCode.TextAppearance.EmptyDescription`).

---

## 7. Corner Radius & Spacing Quick-Reference

| Radius | Where Used |
|---|---|
| `6dp` | Static badges, status pills, keycaps |
| `8dp` | Inline code/search toggles (`Aa`, `.*`), stepper `-`/`+` buttons, `FindReplaceBar` inputs |
| `10dp` | Editor popups (`AutoCompletePopup`, `DocumentationPopup`, `CustomPopupMenu`), icon tiles |
| `12dp` | Form inputs (`VCodeTextField`), search bars, nested/item cards, inline banners |
| `16dp` | Top-level section/group cards (`SettingsSection`), `SettingsInfoTipCard` |
| `20dp` | All Dialogs (XML & Compose) |
| `24dp` | Bottom Sheet top-left / top-right corners |
| `999dp` / `CircleShape` | All Buttons (`Filled`, `Tonal`, `Outlined`, `TextButton`, `Danger`), FABs, Extended FABs, segmented pill tabs, interactive chips |

---

## 8. Mandatory Pre-Commit UI Self-Check

- [ ] Light & Dark modes verified (no invisible `0dp`-border Light cards, no low-contrast hints)
- [ ] `Sora` UI font & `JetBrains Mono` code font applied (no Roboto fallbacks)
- [ ] Zero raw `android:textSize="...sp"` in XML layouts and zero ad-hoc `fontSize = ...sp` in Compose UI files (`VCode.TextAppearance.*` / `VCodeTheme.typography.*` used everywhere)
- [ ] Zero text `< 11sp` anywhere
- [ ] All buttons use unified `40dp` / `13sp` (`12sp` for `TextButton` and all buttons in sheets/dialogs via `VCode.TextAppearance.TextButton` / `useTextButtonTypography = true`) / `24dp` H (`16dp` H for `TextButton`) pill primitives/styles; FABs are `56dp` circles
- [ ] Inputs (`48dp`, `12dp`, `13sp`) use **Title Case** `FieldLabel`s (never ALL-CAPS); search bars (`44dp`, `12dp`), checkboxes, radios, switches, and M3 progress bars use Phase 1 primitives/styles
- [ ] Dialogs are `20dp` (`bgElevated` + `1dp` border, `20dp` padding, `DialogTitle` + `8dp` + `Description` + `16dp`); Bottom Sheets are `24dp` top corners with drag handle, standard header (`20dp` horizontal padding, `ModalTitle` + `2dp` + `Description` + `12dp` bottom gap), tablet max-width, and IME/nav-bar insets
- [ ] Empty states use a bare `52dp` icon (`textHint`), `16dp` gap, `DialogTitle`/`EmptyDescription` text hierarchy, and no boxed badge containers
- [ ] Clickable icon hit targets are `40dp`–`48dp` padded; zero hardcoded `#RRGGBB`, zero hardcoded strings, zero `material.icons.*` imports
