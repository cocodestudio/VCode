package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable pure-JVM model for {@code data/jsdoc.json} parsed lazily by {@link StaticCompletionLoader}.
 */
public final class JsDocSpec {

    private static final String TAG = "JsDocSpec";

    public static final JsDocSpec EMPTY = new JsDocSpec(
            Collections.emptyList(),
            Collections.emptyList(),
            Collections.emptyMap(),
            Collections.emptyList());

    public static final class TagSpec {
        public final String name;
        public final String detail;
        public final String doc;
        public final int priority;
        public final String jsSnippet;
        public final String tsSnippet;

        public TagSpec(@NonNull String name,
                       @NonNull String detail,
                       @NonNull String doc,
                       int priority,
                       @NonNull String jsSnippet,
                       @NonNull String tsSnippet) {
            this.name = name;
            this.detail = detail;
            this.doc = doc;
            this.priority = priority;
            this.jsSnippet = jsSnippet;
            this.tsSnippet = tsSnippet;
        }
    }

    public static final class InlineTagSpec {
        public final String name;
        public final String detail;
        public final String doc;
        public final String snippet;

        public InlineTagSpec(@NonNull String name,
                             @NonNull String detail,
                             @NonNull String doc,
                             @NonNull String snippet) {
            this.name = name;
            this.detail = detail;
            this.doc = doc;
            this.snippet = snippet;
        }
    }

    public static final class TagValueSpec {
        public final String name;
        public final String doc;

        public TagValueSpec(@NonNull String name, @NonNull String doc) {
            this.name = name;
            this.doc = doc;
        }
    }

    public static final class TypeSpec {
        public final String name;
        public final String snippet;
        public final String category;
        public final String detail;
        public final String doc;

        public TypeSpec(@NonNull String name,
                        @NonNull String snippet,
                        @NonNull String category,
                        @NonNull String detail,
                        @NonNull String doc) {
            this.name = name;
            this.snippet = snippet;
            this.category = category;
            this.detail = detail;
            this.doc = doc;
        }
    }

    @NonNull
    public final List<TagSpec> blockTags;
    @NonNull
    public final List<InlineTagSpec> inlineTags;
    @NonNull
    public final Map<String, List<TagValueSpec>> tagValues;
    @NonNull
    public final List<TypeSpec> types;

    public JsDocSpec(@NonNull List<TagSpec> blockTags,
                     @NonNull List<InlineTagSpec> inlineTags,
                     @NonNull Map<String, List<TagValueSpec>> tagValues,
                     @NonNull List<TypeSpec> types) {
        this.blockTags = Collections.unmodifiableList(blockTags);
        this.inlineTags = Collections.unmodifiableList(inlineTags);
        this.tagValues = Collections.unmodifiableMap(tagValues);
        this.types = Collections.unmodifiableList(types);
    }

    @NonNull
    public static JsDocSpec fromJson(@Nullable String json) {
        if (json == null || json.isEmpty()) {
            return EMPTY;
        }
        try {
            JSONObject root = new JSONObject(json);

            List<TagSpec> blockTags = new ArrayList<>();
            JSONArray blockArr = root.optJSONArray("blockTags");
            if (blockArr != null) {
                for (int i = 0; i < blockArr.length(); i++) {
                    JSONObject obj = blockArr.optJSONObject(i);
                    if (obj == null) continue;
                    String name = obj.optString("name", "");
                    if (name.isEmpty()) continue;
                    String detail = obj.optString("detail", "");
                    String doc = obj.optString("doc", "");
                    int priority = obj.optInt("priority", 50);
                    String jsSnippet = obj.optString("jsSnippet", name);
                    String tsSnippet = obj.optString("tsSnippet", jsSnippet);
                    blockTags.add(new TagSpec(name, detail, doc, priority, jsSnippet, tsSnippet));
                }
            }

            List<InlineTagSpec> inlineTags = new ArrayList<>();
            JSONArray inlineArr = root.optJSONArray("inlineTags");
            if (inlineArr != null) {
                for (int i = 0; i < inlineArr.length(); i++) {
                    JSONObject obj = inlineArr.optJSONObject(i);
                    if (obj == null) continue;
                    String name = obj.optString("name", "");
                    if (name.isEmpty()) continue;
                    String detail = obj.optString("detail", "");
                    String doc = obj.optString("doc", "");
                    String snippet = obj.optString("snippet", name);
                    inlineTags.add(new InlineTagSpec(name, detail, doc, snippet));
                }
            }

            Map<String, List<TagValueSpec>> tagValues = new LinkedHashMap<>();
            JSONObject valuesObj = root.optJSONObject("tagValues");
            if (valuesObj != null) {
                Iterator<String> keys = valuesObj.keys();
                while (keys.hasNext()) {
                    String tagKey = keys.next();
                    JSONArray arr = valuesObj.optJSONArray(tagKey);
                    if (arr == null) continue;
                    List<TagValueSpec> list = new ArrayList<>(arr.length());
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject valObj = arr.optJSONObject(i);
                        if (valObj == null) continue;
                        String name = valObj.optString("name", "");
                        if (name.isEmpty()) continue;
                        list.add(new TagValueSpec(name, valObj.optString("doc", "")));
                    }
                    tagValues.put(tagKey, Collections.unmodifiableList(list));
                }
            }

            List<TypeSpec> types = new ArrayList<>();
            JSONArray typesArr = root.optJSONArray("types");
            if (typesArr != null) {
                for (int i = 0; i < typesArr.length(); i++) {
                    JSONObject obj = typesArr.optJSONObject(i);
                    if (obj == null) continue;
                    String name = obj.optString("name", "");
                    if (name.isEmpty()) continue;
                    String snippet = obj.optString("snippet", name);
                    String category = obj.optString("category", "builtin");
                    String detail = obj.optString("detail", category);
                    String doc = obj.optString("doc", "");
                    types.add(new TypeSpec(name, snippet, category, detail, doc));
                }
            }

            return new JsDocSpec(blockTags, inlineTags, tagValues, types);
        } catch (Throwable t) {
            IdeLogger.Global.get().w(TAG, "Failed to parse data/jsdoc.json", t);
            return EMPTY;
        }
    }
}
