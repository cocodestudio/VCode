package com.cocode.vcode.ide.ui.editor.viewer;

import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListPopupWindow;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxHighlighter;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.databinding.ViewerApiTesterBinding;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet;
import com.cocode.vcode.ide.utils.CodeFormatter;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.span.HighlightSpanApplier;
import com.cocode.vcode.ide.views.util.SyntaxColorPaletteLoader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Viewer component for testing HTTP API endpoints directly within the editor.
 */
public class ApiTesterViewer implements IFileViewer {

    static final int MAX_CAPTURE_BYTES = 256 * 1024;
    static final int MAX_DRAIN_BYTES = 4 * 1024 * 1024;
    static final int MAX_FORMAT_CHARS = 128 * 1024;
    static final int MAX_HIGHLIGHT_CHARS = 64 * 1024;
    static final int MAX_LINKIFY_CHARS = 16_384;
    static final String TRUNCATION_NOTICE = "\n\n--- Response truncated for display (showing first 256 KB) ---";
    private static final int READ_BUFFER_SIZE = 8192;

    static final class ResponsePayload {
        final String text;
        final long totalBytes;
        final boolean truncated;
        final boolean hitDrainCeiling;

        ResponsePayload(String text, long totalBytes, boolean truncated, boolean hitDrainCeiling) {
            this.text = text;
            this.totalBytes = totalBytes;
            this.truncated = truncated;
            this.hitDrainCeiling = hitDrainCeiling;
        }
    }

    private ViewerApiTesterBinding binding;
    private EditorFile currentFile;
    private EditorViewModel viewModel;
    private Context context;
    private volatile boolean isDestroyed = false;
    private Handler mainHandler;

    private String currentMethod = "GET";
    private boolean isUpdating = false;
    private final TextWatcher stateWatcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }

        @Override
        public void afterTextChanged(Editable s) {
            saveStateToVirtualFile();
        }
    };
    private JSONObject apiHeadersDict;

    @Override
    public View getView(Context context, ViewGroup parent) {
        if (binding == null) {
            this.context = context;
            binding = ViewerApiTesterBinding.inflate(LayoutInflater.from(context), parent, false);
            loadApiHeadersDict();
            setupUI();
        }
        return binding.getRoot();
    }

    private static final String API_HEADERS_ASSET = "data/api_headers.json";

    private void loadApiHeadersDict() {
        try {
            String jsonStr = null;
            if (context != null) {
                try (InputStream is = context.getAssets().open(API_HEADERS_ASSET);
                     BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                    jsonStr = sb.toString();
                }
            }
            apiHeadersDict = (jsonStr != null) ? new JSONObject(jsonStr) : new JSONObject();
        } catch (Exception e) {
            apiHeadersDict = new JSONObject();
        }
    }

    private void setupUI() {
        int radius = UiUtils.dpToPx(context, 10);
        int elevatedColor = ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated);

        UiUtils.setViewRounded(binding.tvMethod, radius, elevatedColor);
        UiUtils.setViewRounded(binding.etUrl, radius, elevatedColor);

        FontManager fontManager = FontManager.getInstance();
        binding.tvMethod.setTypeface(fontManager.getUiSemiBold(context));
        binding.etUrl.setTypeface(fontManager.getUiMedium(context));
        binding.tvTabHeaders.setTypeface(fontManager.getUiSemiBold(context));
        binding.tvTabBody.setTypeface(fontManager.getUiSemiBold(context));
        binding.btnSend.setTypeface(fontManager.getUiSemiBold(context));
        binding.btnAddHeader.setTypeface(fontManager.getUiSemiBold(context));
        binding.btnAddBody.setTypeface(fontManager.getUiSemiBold(context));
        binding.tvResponseLabel.setTypeface(fontManager.getUiSemiBold(context));
        binding.tvResponseStatus.setTypeface(fontManager.getUiSemiBold(context));
        binding.tvResponse.setTypeface(fontManager.getCodeFont(context));
        binding.tvTimeBadge.setTypeface(fontManager.getUiMedium(context));
        binding.tvSizeBadge.setTypeface(fontManager.getUiMedium(context));

        // TextView handles its own selection and isn't editable

        binding.tvMethod.setOnClickListener(v -> showMethodSelector());
        binding.btnSend.setOnClickListener(v -> executeRequest());

        binding.etUrl.addTextChangedListener(stateWatcher);

        binding.tvTabHeaders.setOnClickListener(v -> selectTab(true));
        binding.tvTabBody.setOnClickListener(v -> selectTab(false));

        binding.btnAddHeader.setOnClickListener(v -> {
            addHeaderRow("", "");
            saveStateToVirtualFile();
        });

        binding.btnAddBody.setOnClickListener(v -> {
            addBodyRow("", "");
            saveStateToVirtualFile();
        });
    }

    private void selectTab(boolean headers) {
        if (headers) {
            binding.tvTabHeaders.setTextColor(ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary));
            binding.tvTabBody.setTextColor(ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_text_secondary));
            binding.layoutHeadersContainer.setVisibility(View.VISIBLE);
            binding.layoutBodyContainer.setVisibility(View.GONE);
        } else {
            binding.tvTabBody.setTextColor(ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary));
            binding.tvTabHeaders.setTextColor(ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_text_secondary));
            binding.layoutBodyContainer.setVisibility(View.VISIBLE);
            binding.layoutHeadersContainer.setVisibility(View.GONE);
        }
    }

    private void addHeaderRow(String key, String value) {
        View rowView = LayoutInflater.from(context).inflate(R.layout.item_api_header_row, binding.containerHeadersList, false);
        EditText etKey = rowView.findViewById(R.id.et_header_key);
        EditText etValue = rowView.findViewById(R.id.et_header_value);
        View btnDelete = rowView.findViewById(R.id.btn_delete);

        FontManager fm = FontManager.getInstance();
        etKey.setTypeface(fm.getUiMedium(context));
        etValue.setTypeface(fm.getUiMedium(context));

        int radius = UiUtils.dpToPx(context, 8);
        int elevatedColor = ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated);
        UiUtils.setViewRounded(etKey, radius, elevatedColor);
        UiUtils.setViewRounded(etValue, radius, elevatedColor);

        etKey.setText(key);
        etValue.setText(value);

        etKey.addTextChangedListener(stateWatcher);
        etValue.addTextChangedListener(stateWatcher);

        btnDelete.setOnClickListener(v -> {
            binding.containerHeadersList.removeView(rowView);
            saveStateToVirtualFile();
        });

        binding.containerHeadersList.addView(rowView);

        setupAutocomplete(etKey, etValue, true);
        setupAutocomplete(etValue, etKey, false);
    }

    private void setupAutocomplete(EditText target, EditText related, boolean isKey) {
        ListPopupWindow popup = new ListPopupWindow(context);
        popup.setAnchorView(target);
        popup.setBackgroundDrawable(ContextCompat.getDrawable(
                context, com.cocode.vcode.ide.editor.ui.R.drawable.vcode_bg_popup_surface));
        int height = UiUtils.dpToPx(context, 200);
        popup.setHeight(height);

        target.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (s.length() < 1) {
                    popup.dismiss();
                    return;
                }
                String text = s.toString().toLowerCase(Locale.ROOT);
                List<String> suggestions = new java.util.ArrayList<>();

                if (isKey) {
                    Iterator<String> keys = apiHeadersDict.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        if (k.toLowerCase(Locale.ROOT).contains(text) || k.toLowerCase(Locale.ROOT).startsWith(text)) {
                            suggestions.add(k);
                        }
                    }
                } else {
                    String currentKey = related.getText().toString();
                    if (apiHeadersDict.has(currentKey)) {
                        try {
                            JSONArray arr = apiHeadersDict.getJSONArray(currentKey);
                            for (int i = 0; i < arr.length(); i++) {
                                String val = arr.getString(i);
                                if (val.toLowerCase(Locale.ROOT).contains(text) || val.toLowerCase(Locale.ROOT).startsWith(text)) {
                                    suggestions.add(val);
                                }
                            }
                        } catch (JSONException ignored) {
                        }
                    }
                }

                if (suggestions.isEmpty()) {
                    popup.dismiss();
                } else {
                    ArrayAdapter<String> adapter = new ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, android.R.id.text1, suggestions) {
                        @androidx.annotation.NonNull
                        @Override
                        public android.view.View getView(int position, @androidx.annotation.Nullable android.view.View convertView, @androidx.annotation.NonNull android.view.ViewGroup parent) {
                            View view = super.getView(position, convertView, parent);
                            android.widget.TextView tv = view.findViewById(android.R.id.text1);
                            if (tv != null) {
                                tv.setTextAppearance(com.cocode.vcode.ide.editor.ui.R.style.VCode_TextAppearance_RowTitle);
                                tv.setTypeface(com.cocode.vcode.ide.utils.FontManager.getInstance().getUiMedium(context));
                                tv.setTextColor(androidx.core.content.ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_text_primary));
                            }
                            return view;
                        }
                    };
                    popup.setAdapter(adapter);
                    popup.setBackgroundDrawable(androidx.core.content.ContextCompat.getDrawable(context, com.cocode.vcode.ide.editor.ui.R.drawable.vcode_bg_popup_surface));
                    if (!popup.isShowing()) {
                        popup.show();
                    }
                }
            }
        });

        popup.setOnItemClickListener((parent, view, position, id) -> {
            String selected = (String) parent.getItemAtPosition(position);
            target.setText(selected);
            target.setSelection(selected.length());
            popup.dismiss();
        });
    }

    private void addBodyRow(String key, String value) {
        View rowView = LayoutInflater.from(context).inflate(R.layout.item_api_header_row, binding.containerBodyList, false);
        EditText etKey = rowView.findViewById(R.id.et_header_key);
        EditText etValue = rowView.findViewById(R.id.et_header_value);
        View btnDelete = rowView.findViewById(R.id.btn_delete);

        FontManager fm = FontManager.getInstance();
        etKey.setTypeface(fm.getUiMedium(context));
        etValue.setTypeface(fm.getUiMedium(context));

        int radius = UiUtils.dpToPx(context, 8);
        int elevatedColor = ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_elevated);
        UiUtils.setViewRounded(etKey, radius, elevatedColor);
        UiUtils.setViewRounded(etValue, radius, elevatedColor);

        etKey.setText(key);
        etValue.setText(value);

        etKey.addTextChangedListener(stateWatcher);
        etValue.addTextChangedListener(stateWatcher);

        btnDelete.setOnClickListener(v -> {
            binding.containerBodyList.removeView(rowView);
            saveStateToVirtualFile();
        });

        binding.containerBodyList.addView(rowView);
    }

    private JSONObject getHeadersJson() {
        JSONObject obj = new JSONObject();
        for (int i = 0; i < binding.containerHeadersList.getChildCount(); i++) {
            View row = binding.containerHeadersList.getChildAt(i);
            EditText etKey = row.findViewById(R.id.et_header_key);
            EditText etValue = row.findViewById(R.id.et_header_value);
            String k = etKey.getText().toString().trim();
            String v = etValue.getText().toString().trim();
            if (!k.isEmpty()) {
                try {
                    obj.put(k, v);
                } catch (JSONException ignored) {
                }
            }
        }
        return obj;
    }

    private JSONObject getBodyJson() {
        JSONObject obj = new JSONObject();
        for (int i = 0; i < binding.containerBodyList.getChildCount(); i++) {
            View row = binding.containerBodyList.getChildAt(i);
            EditText etKey = row.findViewById(R.id.et_header_key);
            EditText etValue = row.findViewById(R.id.et_header_value);
            String k = etKey.getText().toString().trim();
            String v = etValue.getText().toString().trim();
            if (!k.isEmpty()) {
                try {
                    obj.put(k, v);
                } catch (JSONException ignored) {
                }
            }
        }
        return obj;
    }

    private void showMethodSelector() {
        FragmentManager fm = findFragmentManager(context);
        if (fm == null) return;
        List<String> methods = Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE");
        String currentSelection = binding.tvMethod.getText().toString();

        UnifiedOptionsBottomSheet.showStringPicker(
                fm,
                "api_tester_method_picker",
                context.getString(R.string.vcode_select_http_method),
                methods,
                currentSelection,
                selected -> {
                    currentMethod = selected;
                    binding.tvMethod.setText(currentMethod);
                    saveStateToVirtualFile();
                }
        );
    }

    private FragmentManager findFragmentManager(Context ctx) {
        Context current = ctx;
        while (current instanceof ContextWrapper) {
            if (current instanceof FragmentActivity) {
                return ((FragmentActivity) current).getSupportFragmentManager();
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }

    private void executeRequest() {
        String urlString = binding.etUrl.getText().toString().trim();
        if (urlString.isEmpty()) {
            Toast.makeText(context, R.string.vcode_url_cannot_be_empty, Toast.LENGTH_SHORT).show();
            return;
        }

        if (!urlString.startsWith("http://") && !urlString.startsWith("https://")) {
            urlString = "http://" + urlString;
            binding.etUrl.setText(urlString);
        }

        String finalUrl = urlString;
        JSONObject headersJson = getHeadersJson();
        JSONObject bodyJson = getBodyJson();
        String bodyText = bodyJson.length() > 0 ? bodyJson.toString() : "";

        binding.tvResponseStatus.setVisibility(View.GONE);
        binding.tvTimeBadge.setVisibility(View.GONE);
        binding.tvSizeBadge.setVisibility(View.GONE);
        binding.tvResponse.setVisibility(View.INVISIBLE);
        binding.pbLoading.setVisibility(View.VISIBLE);

        ExecutorProvider.getInstance().runOnIo(() -> {
            long startTime = System.currentTimeMillis();
            try {
                URL url = new URL(finalUrl);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod(currentMethod);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);

                Iterator<String> keys = headersJson.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    conn.setRequestProperty(key, headersJson.getString(key));
                }

                boolean canHaveBody = currentMethod.equals("POST") || currentMethod.equals("PUT") || currentMethod.equals("PATCH");
                if (canHaveBody && !bodyText.isEmpty()) {
                    conn.setDoOutput(true);
                    try (OutputStream os = conn.getOutputStream()) {
                        byte[] input = bodyText.getBytes(StandardCharsets.UTF_8);
                        os.write(input, 0, input.length);
                    }
                }

                int statusCode = conn.getResponseCode();
                String statusMessage = conn.getResponseMessage();

                InputStream is = (statusCode >= 200 && statusCode < 300) ? conn.getInputStream() : conn.getErrorStream();
                ResponsePayload payload = readStreamBounded(is, MAX_CAPTURE_BYTES, MAX_DRAIN_BYTES);
                conn.disconnect();

                long timeTaken = System.currentTimeMillis() - startTime;
                String sizeStr = formatPayloadSize(payload);
                CharSequence rendered = prepareResponseText(payload.text, payload.truncated, context);

                postResult(rendered, statusCode, statusMessage, timeTaken, sizeStr, statusCode >= 200 && statusCode < 300);

            } catch (Exception e) {
                long timeTaken = System.currentTimeMillis() - startTime;
                postResult("Error: " + e.getMessage(), -1, null, timeTaken, "0 B", false);
            }
        });
    }

    /**
     * Streams at most {@code maxCaptureBytes} into memory while counting total bytes up to
     * {@code maxDrainBytes} so large HTTP responses cannot trigger OOM or UI layout stalls.
     */
    @NonNull
    static ResponsePayload readStreamBounded(InputStream is, int maxCaptureBytes, int maxDrainBytes) throws IOException {
        if (is == null) {
            return new ResponsePayload("", 0L, false, false);
        }
        ByteArrayOutputStream captured = new ByteArrayOutputStream(Math.min(maxCaptureBytes, READ_BUFFER_SIZE));
        byte[] buffer = new byte[READ_BUFFER_SIZE];
        long totalBytes = 0L;
        boolean truncated = false;
        boolean hitDrainCeiling = false;

        try (InputStream stream = is) {
            int read;
            while ((read = stream.read(buffer)) != -1) {
                int remainingCapture = maxCaptureBytes - captured.size();
                if (remainingCapture > 0) {
                    int toCopy = Math.min(read, remainingCapture);
                    captured.write(buffer, 0, toCopy);
                    if (toCopy < read) {
                        truncated = true;
                    }
                } else {
                    truncated = true;
                }
                totalBytes += read;
                if (totalBytes >= maxDrainBytes) {
                    hitDrainCeiling = true;
                    break;
                }
            }
        }
        String body = captured.toString(StandardCharsets.UTF_8.name());
        return new ResponsePayload(body, totalBytes, truncated, hitDrainCeiling);
    }

    static String formatPayloadSize(ResponsePayload payload) {
        if (payload.truncated) {
            if (payload.hitDrainCeiling) {
                return formatByteSize(payload.totalBytes) + "+ (truncated)";
            }
            return formatByteSize(payload.totalBytes) + " (truncated)";
        }
        return formatByteSize(payload.totalBytes);
    }

    static CharSequence prepareResponseText(String rawResponse, boolean truncated, Context ctx) {
        String text = rawResponse != null ? rawResponse : "";
        String formattedResponse = text;
        if (!truncated && text.length() <= MAX_FORMAT_CHARS) {
            try {
                String trimmed = text.trim();
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    formattedResponse = CodeFormatter.format(formattedResponse, FileType.JSON);
                }
            } catch (Exception ignored) {
            }
        }

        CharSequence result = formattedResponse;
        if (formattedResponse.length() <= MAX_HIGHLIGHT_CHARS && ctx != null) {
            try {
                SyntaxColorPaletteLoader.load(ctx);
                JsonSyntaxHighlighter highlighter = new JsonSyntaxHighlighter();
                result = HighlightSpanApplier.highlight(highlighter, formattedResponse);
            } catch (Exception ignored) {
            }
        }

        if (truncated) {
            return result.toString() + TRUNCATION_NOTICE;
        }
        return result;
    }

    static String formatByteSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024f);
        return String.format(Locale.getDefault(), "%.2f MB", bytes / (1024f * 1024f));
    }

    private Handler getMainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            synchronized (this) {
                h = mainHandler;
                if (h == null) {
                    Looper looper = Looper.getMainLooper();
                    if (looper != null) {
                        h = new Handler(looper);
                        mainHandler = h;
                    }
                }
            }
        }
        return h;
    }

    private void postResult(CharSequence result, int statusCode, String statusMessage, long timeTaken, String sizeStr, boolean success) {
        Handler handler = getMainHandler();
        if (handler == null || isDestroyed) return;
        handler.post(() -> {
            if (isDestroyed || binding == null || context == null) return;

            String statusText;
            int radius = UiUtils.dpToPx(context, 10);
            if (statusCode == -1) {
                statusText = "ERROR";
                UiUtils.setViewRounded(binding.tvResponseStatus, radius, ContextCompat.getColor(context, com.cocode.vcode.ide.editor.ui.R.color.vcode_status_error));
            } else {
                statusText = statusCode + " " + (statusMessage != null ? statusMessage : "OK");
                int color = ContextCompat.getColor(context, success ? com.cocode.vcode.ide.editor.ui.R.color.vcode_status_success : com.cocode.vcode.ide.editor.ui.R.color.vcode_status_error);
                UiUtils.setViewRounded(binding.tvResponseStatus, radius, color);
            }

            binding.tvResponseStatus.setTextColor(Color.WHITE);
            binding.tvResponseStatus.setText(statusText);
            binding.tvTimeBadge.setText(timeTaken + "ms");
            binding.tvSizeBadge.setText(sizeStr);

            binding.tvResponseStatus.setVisibility(View.VISIBLE);
            binding.tvTimeBadge.setVisibility(View.VISIBLE);
            binding.tvSizeBadge.setVisibility(View.VISIBLE);
            binding.tvResponse.setVisibility(View.VISIBLE);
            binding.pbLoading.setVisibility(View.GONE);

            binding.tvResponse.setTextIsSelectable(true);
            if (result.length() <= MAX_LINKIFY_CHARS) {
                binding.tvResponse.setMovementMethod(LinkMovementMethod.getInstance());
            } else {
                binding.tvResponse.setMovementMethod(null);
            }
            binding.tvResponse.setText(result);
        });
    }

    private void saveStateToVirtualFile() {
        if (isUpdating || currentFile == null || viewModel == null) return;
        try {
            JSONObject state = new JSONObject();
            state.put("method", currentMethod);
            state.put("url", binding.etUrl.getText().toString());

            state.put("headers_obj", getHeadersJson());
            state.put("body_obj", getBodyJson());

            currentFile.setContent(state.toString());
            currentFile.setDirty(true);
            viewModel.notifyFileDirtyStatusChanged();
            viewModel.triggerAutoSave();
        } catch (JSONException ignored) {
        }
    }

    private void loadStateFromVirtualFile(String content) {
        if (content == null || content.isEmpty()) return;
        try {
            isUpdating = true;
            JSONObject state = new JSONObject(content);
            currentMethod = state.optString("method", "GET");
            binding.tvMethod.setText(currentMethod);
            binding.etUrl.setText(state.optString("url", ""));

            binding.containerHeadersList.removeAllViews();

            if (state.has("headers_obj")) {
                JSONObject hObj = state.getJSONObject("headers_obj");
                Iterator<String> keys = hObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    addHeaderRow(k, hObj.getString(k));
                }
            } else if (state.has("headers")) {
                String oldHeaders = state.getString("headers");
                try {
                    JSONObject hObj = new JSONObject(oldHeaders);
                    Iterator<String> keys = hObj.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        addHeaderRow(k, hObj.getString(k));
                    }
                } catch (Exception ignored) {
                }
            }

            if (binding.containerHeadersList.getChildCount() == 0) {
                addHeaderRow("", "");
            }

            binding.containerBodyList.removeAllViews();

            if (state.has("body_obj")) {
                JSONObject bObj = state.getJSONObject("body_obj");
                Iterator<String> keys = bObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    addBodyRow(k, bObj.getString(k));
                }
            } else if (state.has("body")) {
                String oldBody = state.getString("body");
                try {
                    JSONObject bObj = new JSONObject(oldBody);
                    Iterator<String> keys = bObj.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        addBodyRow(k, bObj.getString(k));
                    }
                } catch (Exception ignored) {
                }
            }

            if (binding.containerBodyList.getChildCount() == 0) {
                addBodyRow("", "");
            }

        } catch (JSONException ignored) {
        } finally {
            isUpdating = false;
        }
    }

    @Override
    public void bindFile(EditorFile file, EditorViewModel viewModel) {
        this.currentFile = file;
        this.viewModel = viewModel;

        binding.containerHeadersList.removeAllViews();
        binding.containerBodyList.removeAllViews();
        loadStateFromVirtualFile(file.getContent());

        if (binding.containerHeadersList.getChildCount() == 0) {
            addHeaderRow("", "");
        }
        if (binding.containerBodyList.getChildCount() == 0) {
            addBodyRow("", "");
        }

        selectTab(true);
    }

    @Override
    public void onResume() {
    }

    @Override
    public void onPause() {
        UiUtils.hideKeyboard((android.app.Activity) context);
    }

    @Override
    public void destroy() {
        isDestroyed = true;
        Handler handler = mainHandler;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        binding = null;
        context = null;
        currentFile = null;
        viewModel = null;
    }

    @Override
    public CodeEditText getCodeEditor() {
        return null;
    }
}
