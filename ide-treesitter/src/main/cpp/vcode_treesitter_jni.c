#include <jni.h>
#include <string.h>
#include <stdlib.h>
#include <stdbool.h>
#include <stdint.h>
#include <pthread.h>
#include <android/log.h>

#include "tree_sitter/api.h"

#define TAG "VCodeTreeSitter"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

// External grammar entry points
extern const TSLanguage *tree_sitter_javascript(void);
extern const TSLanguage *tree_sitter_typescript(void);
extern const TSLanguage *tree_sitter_html(void);
extern const TSLanguage *tree_sitter_css(void);
extern const TSLanguage *tree_sitter_markdown(void);
extern const TSLanguage *tree_sitter_markdown_inline(void);
extern const TSLanguage *tree_sitter_json(void);

// JsSyntaxTree node constants matching JsSyntaxTree.java
#define N_NONE 0
#define N_IMPORT 1
#define N_FUNC_DECL 2
#define N_ARROW_FUNC 3
#define N_CLASS_DECL 4
#define N_METHOD 5
#define N_GETTER 6
#define N_SETTER 7
#define N_VAR_DECL 8
#define N_PARAM 9
#define N_BLOCK 10
#define N_EXPORT 11
#define N_CALL_EXPR 12
#define N_MEMBER_EXPR 13
#define N_IDENTIFIER 14
#define N_DESTRUCTURE 15
#define N_STATEMENT 16
#define N_FOR_STMT 17
#define N_CATCH_CLAUSE 18
#define N_IF_STMT 19
#define N_WHILE_STMT 20
#define N_DO_STMT 21
#define N_WITH_STMT 22
#define N_SWITCH_STMT 23
#define N_CASE_CLAUSE 24
#define N_TRY_STMT 25
#define N_FINALLY_CLAUSE 26
#define N_ERROR 27
#define N_INTERFACE 28
#define N_TYPE_ALIAS 29
#define N_ENUM 30
#define N_OBJECT_LITERAL 31
#define N_PROPERTY 32
#define N_TYPE_REF 33

#define FLAG_NONE 0
#define FLAG_VAR 1
#define FLAG_LET 2
#define FLAG_CONST 3
#define FLAG_REST 4
#define FLAG_PARAM_PROP 8
#define FLAG_DEFAULT 16
#define FLAG_STATIC 32
#define FLAG_ASYNC 64

typedef struct {
    TSTree *tree;
    TSTree *working_tree;
    uint8_t *utf8_copy;
    uint32_t utf8_len;
    uint8_t *working_utf8_copy;
    uint32_t working_utf8_len;
    bool working_utf8_valid;
    bool working_edit_failed;
    int ref_count;
    bool marked_for_deletion;
} VCodeTree;

// Thread-safe active tree registry with reference-counted lease tracking
#define MAX_ACTIVE_TREES 4096
static VCodeTree *s_active_trees[MAX_ACTIVE_TREES];
static pthread_mutex_t s_tree_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t s_parser_mutex = PTHREAD_MUTEX_INITIALIZER;

static void register_tree(VCodeTree *tree) {
    if (!tree) return;
    pthread_mutex_lock(&s_tree_mutex);
    tree->ref_count = 1;
    tree->marked_for_deletion = false;
    for (int i = 0; i < MAX_ACTIVE_TREES; i++) {
        if (s_active_trees[i] == NULL) {
            s_active_trees[i] = tree;
            break;
        }
    }
    pthread_mutex_unlock(&s_tree_mutex);
}

static VCodeTree *acquire_tree(jlong treePtr) {
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = (VCodeTree *)(intptr_t)treePtr;
    pthread_mutex_lock(&s_tree_mutex);
    bool valid = false;
    for (int i = 0; i < MAX_ACTIVE_TREES; i++) {
        if (s_active_trees[i] == vtree && !vtree->marked_for_deletion) {
            vtree->ref_count++;
            valid = true;
            break;
        }
    }
    pthread_mutex_unlock(&s_tree_mutex);
    return valid ? vtree : NULL;
}

static void release_tree(VCodeTree *vtree) {
    if (!vtree) return;
    bool should_free = false;
    pthread_mutex_lock(&s_tree_mutex);
    vtree->ref_count--;
    if (vtree->ref_count <= 0) {
        for (int i = 0; i < MAX_ACTIVE_TREES; i++) {
            if (s_active_trees[i] == vtree) {
                s_active_trees[i] = NULL;
                break;
            }
        }
        should_free = true;
    }
    pthread_mutex_unlock(&s_tree_mutex);

    if (should_free) {
        if (vtree->working_tree) {
            ts_tree_delete(vtree->working_tree);
            vtree->working_tree = NULL;
        }
        if (vtree->tree) {
            ts_tree_delete(vtree->tree);
            vtree->tree = NULL;
        }
        if (vtree->utf8_copy) {
            free(vtree->utf8_copy);
            vtree->utf8_copy = NULL;
        }
        if (vtree->working_utf8_copy) {
            free(vtree->working_utf8_copy);
            vtree->working_utf8_copy = NULL;
        }
        free(vtree);
    }
}

// Unified grammar resolver matching NativeTreeSitterBridge.GRAMMAR_ID_TABLE (1..7)
static const TSLanguage *get_language_by_id(int langId) {
    switch (langId) {
        case 1: return tree_sitter_javascript();
        case 2: return tree_sitter_typescript();
        case 3: return tree_sitter_html();
        case 4: return tree_sitter_css();
        case 5: return tree_sitter_markdown();
        case 6: return tree_sitter_json();
        case 7: return tree_sitter_markdown_inline();
        default: return NULL;
    }
}

// Streaming reader context pulling 4 KB chunks on-demand from TextSource
typedef struct {
    JNIEnv *env;
    jobject textSource;
    jmethodID midGetChars;
    jcharArray charBuffer;
    char utf8Chunk[4096];
    int textLengthChars;
    uint32_t utf8ChunkByteStart;
    uint32_t utf8ChunkByteLen;
    int currentCharIndex;
    uint32_t currentByteOffset;
} StreamContext;

static const char *vcode_stream_read(void *payload, uint32_t byte_index, TSPoint position, uint32_t *bytes_read) {
    (void)position;
    StreamContext *ctx = (StreamContext *)payload;
    if (!ctx || !ctx->env || !ctx->textSource || !ctx->midGetChars) {
        *bytes_read = 0;
        return NULL;
    }

    // Cache hit inside current chunk
    if (ctx->utf8ChunkByteLen > 0 &&
        byte_index >= ctx->utf8ChunkByteStart &&
        byte_index < ctx->utf8ChunkByteStart + ctx->utf8ChunkByteLen) {
        uint32_t offset = byte_index - ctx->utf8ChunkByteStart;
        *bytes_read = ctx->utf8ChunkByteLen - offset;
        return ctx->utf8Chunk + offset;
    }

    // Backwards seek: reset to beginning
    if (byte_index < ctx->currentByteOffset) {
        ctx->currentCharIndex = 0;
        ctx->currentByteOffset = 0;
        ctx->utf8ChunkByteStart = 0;
        ctx->utf8ChunkByteLen = 0;
    }

    jchar rawChars[1024];
    while (ctx->currentCharIndex < ctx->textLengthChars) {
        int charsRemaining = ctx->textLengthChars - ctx->currentCharIndex;
        int charsToRead = (charsRemaining > 1024) ? 1024 : charsRemaining;

        (*ctx->env)->CallVoidMethod(ctx->env, ctx->textSource, ctx->midGetChars,
                                    ctx->currentCharIndex, ctx->currentCharIndex + charsToRead,
                                    ctx->charBuffer, 0);
        if ((*ctx->env)->ExceptionCheck(ctx->env)) {
            (*ctx->env)->ExceptionClear(ctx->env);
            *bytes_read = 0;
            return NULL;
        }

        (*ctx->env)->GetCharArrayRegion(ctx->env, ctx->charBuffer, 0, charsToRead, rawChars);

        uint32_t chunkStartByte = ctx->currentByteOffset;
        uint32_t chunkBytes = 0;
        int cIdx = 0;
        while (cIdx < charsToRead && chunkBytes + 4 <= sizeof(ctx->utf8Chunk)) {
            jchar c = rawChars[cIdx++];
            if (c < 0x80) {
                ctx->utf8Chunk[chunkBytes++] = (char)c;
            } else if (c < 0x800) {
                ctx->utf8Chunk[chunkBytes++] = (char)(0xC0 | (c >> 6));
                ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | (c & 0x3F));
            } else if (c >= 0xD800 && c <= 0xDBFF) {
                jchar c2 = 0;
                bool has_c2 = false;
                if (cIdx < charsToRead) {
                    c2 = rawChars[cIdx++];
                    has_c2 = true;
                } else if (ctx->currentCharIndex + charsToRead < ctx->textLengthChars) {
                    jchar tempChar[1];
                    (*ctx->env)->CallVoidMethod(ctx->env, ctx->textSource, ctx->midGetChars,
                                                ctx->currentCharIndex + charsToRead,
                                                ctx->currentCharIndex + charsToRead + 1,
                                                ctx->charBuffer, 0);
                    if (!(*ctx->env)->ExceptionCheck(ctx->env)) {
                        (*ctx->env)->GetCharArrayRegion(ctx->env, ctx->charBuffer, 0, 1, tempChar);
                        c2 = tempChar[0];
                        if (c2 >= 0xDC00 && c2 <= 0xDFFF) {
                            has_c2 = true;
                            ctx->currentCharIndex += 1;
                        }
                    } else {
                        (*ctx->env)->ExceptionClear(ctx->env);
                    }
                }
                if (has_c2 && c2 >= 0xDC00 && c2 <= 0xDFFF) {
                    uint32_t cp = 0x10000 + (((uint32_t)(c - 0xD800) << 10) | (uint32_t)(c2 - 0xDC00));
                    ctx->utf8Chunk[chunkBytes++] = (char)(0xF0 | (cp >> 18));
                    ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | ((cp >> 12) & 0x3F));
                    ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | ((cp >> 6) & 0x3F));
                    ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | (cp & 0x3F));
                } else {
                    ctx->utf8Chunk[chunkBytes++] = (char)(0xE0 | (c >> 12));
                    ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | ((c >> 6) & 0x3F));
                    ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | (c & 0x3F));
                }
            } else {
                ctx->utf8Chunk[chunkBytes++] = (char)(0xE0 | (c >> 12));
                ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | ((c >> 6) & 0x3F));
                ctx->utf8Chunk[chunkBytes++] = (char)(0x80 | (c & 0x3F));
            }
        }

        ctx->currentCharIndex += cIdx;
        ctx->currentByteOffset += chunkBytes;
        ctx->utf8ChunkByteStart = chunkStartByte;
        ctx->utf8ChunkByteLen = chunkBytes;

        if (byte_index >= chunkStartByte && byte_index < chunkStartByte + chunkBytes) {
            uint32_t offset = byte_index - chunkStartByte;
            *bytes_read = chunkBytes - offset;
            return ctx->utf8Chunk + offset;
        }
    }

    *bytes_read = 0;
    return NULL;
}

static int *build_utf8_to_utf16_map(const uint8_t *utf8, uint32_t len, bool *out_is_ascii) {
    bool is_ascii = true;
    for (uint32_t i = 0; i < len; i++) {
        if (utf8[i] >= 0x80) {
            is_ascii = false;
            break;
        }
    }
    *out_is_ascii = is_ascii;
    if (is_ascii || len == 0) return NULL;

    int *map = (int *)malloc((len + 1) * sizeof(int));
    if (!map) return NULL;

    uint32_t u8 = 0;
    int u16 = 0;
    while (u8 < len) {
        map[u8] = u16;
        uint8_t c = utf8[u8];
        if (c < 0x80) {
            u8 += 1;
            u16 += 1;
        } else if ((c & 0xE0) == 0xC0) {
            if (u8 + 1 < len) map[u8 + 1] = u16;
            u8 += 2;
            u16 += 1;
        } else if ((c & 0xF0) == 0xE0) {
            if (u8 + 1 < len) map[u8 + 1] = u16;
            if (u8 + 2 < len) map[u8 + 2] = u16;
            u8 += 3;
            u16 += 1;
        } else if ((c & 0xF8) == 0xF0) {
            if (u8 + 1 < len) map[u8 + 1] = u16;
            if (u8 + 2 < len) map[u8 + 2] = u16 + 1;
            if (u8 + 3 < len) map[u8 + 3] = u16 + 1;
            u8 += 4;
            u16 += 2;
        } else {
            u8 += 1;
            u16 += 1;
        }
    }
    map[len] = u16;
    return map;
}

static inline int utf8_to_utf16(int byte_offset, const int *map, bool is_ascii, uint32_t max_byte) {
    if (byte_offset < 0) return 0;
    if ((uint32_t)byte_offset > max_byte) byte_offset = (int)max_byte;
    if (is_ascii || !map) return byte_offset;
    return map[byte_offset];
}

static jstring extract_node_string(JNIEnv *env, const uint8_t *source, uint32_t max_len, TSNode node) {
    if (!source) return NULL;
    uint32_t sb = ts_node_start_byte(node);
    uint32_t eb = ts_node_end_byte(node);
    if (sb >= max_len || eb <= sb) return NULL;
    if (eb > max_len) eb = max_len;

    uint32_t slen = eb - sb;
    char stack_buf[256];
    char *buf = (slen < 255) ? stack_buf : (char *)malloc(slen + 1);
    if (!buf) return NULL;

    memcpy(buf, source + sb, slen);
    buf[slen] = '\0';

    jstring res = (*env)->NewStringUTF(env, buf);
    if (buf != stack_buf) free(buf);
    return res;
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeNewParser(
        JNIEnv *env, jclass clazz, jint langId) {
    (void)env;
    (void)clazz;
    TSParser *parser = ts_parser_new();
    if (!parser) return 0;

    const TSLanguage *lang = get_language_by_id(langId);
    if (!lang || !ts_parser_set_language(parser, lang)) {
        ts_parser_delete(parser);
        return 0;
    }
    return (jlong)(intptr_t)parser;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeDeleteParser(
        JNIEnv *env, jclass clazz, jlong parserPtr) {
    (void)env;
    (void)clazz;
    if (parserPtr != 0) {
        TSParser *parser = (TSParser *)(intptr_t)parserPtr;
        pthread_mutex_lock(&s_parser_mutex);
        ts_parser_delete(parser);
        pthread_mutex_unlock(&s_parser_mutex);
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeDeleteTree(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)env;
    (void)clazz;
    if (treePtr != 0) {
        VCodeTree *vtree = (VCodeTree *)(intptr_t)treePtr;
        pthread_mutex_lock(&s_tree_mutex);
        bool found = false;
        for (int i = 0; i < MAX_ACTIVE_TREES; i++) {
            if (s_active_trees[i] == vtree && !vtree->marked_for_deletion) {
                vtree->marked_for_deletion = true;
                found = true;
                break;
            }
        }
        pthread_mutex_unlock(&s_tree_mutex);

        if (found) {
            release_tree(vtree);
        }
    }
}

JNIEXPORT jint JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetActiveTreeCount(
        JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    int count = 0;
    pthread_mutex_lock(&s_tree_mutex);
    for (int i = 0; i < MAX_ACTIVE_TREES; i++) {
        if (s_active_trees[i] != NULL && !s_active_trees[i]->marked_for_deletion) {
            count++;
        }
    }
    pthread_mutex_unlock(&s_tree_mutex);
    return count;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeEditTree(
        JNIEnv *env, jclass clazz, jlong treeHandle,
        jint startByte, jint oldEndByte, jint newEndByte,
        jint startRow, jint startColByte,
        jint oldEndRow, jint oldEndColByte,
        jint newEndRow, jint newEndColByte,
        jbyteArray newBytes) {
    (void)clazz;
    if (treeHandle == 0) return;
    VCodeTree *vtree = acquire_tree(treeHandle);
    if (!vtree) return;
    if (!vtree->tree) {
        release_tree(vtree);
        return;
    }

    TSInputEdit edit;
    edit.start_byte = (startByte < 0) ? 0 : (uint32_t)startByte;
    edit.old_end_byte = (oldEndByte < 0) ? 0 : (uint32_t)oldEndByte;
    edit.new_end_byte = (newEndByte < 0) ? 0 : (uint32_t)newEndByte;
    edit.start_point.row = (startRow < 0) ? 0 : (uint32_t)startRow;
    edit.start_point.column = (startColByte < 0) ? 0 : (uint32_t)startColByte;
    edit.old_end_point.row = (oldEndRow < 0) ? 0 : (uint32_t)oldEndRow;
    edit.old_end_point.column = (oldEndColByte < 0) ? 0 : (uint32_t)oldEndColByte;
    edit.new_end_point.row = (newEndRow < 0) ? 0 : (uint32_t)newEndRow;
    edit.new_end_point.column = (newEndColByte < 0) ? 0 : (uint32_t)newEndColByte;

    pthread_mutex_lock(&s_tree_mutex);
    uint32_t current_len = vtree->working_utf8_valid ? vtree->working_utf8_len : vtree->utf8_len;
    if (edit.start_byte <= edit.old_end_byte && edit.old_end_byte <= current_len) {
        if (!vtree->working_tree) {
            vtree->working_tree = ts_tree_copy(vtree->tree);
        }
        if (vtree->working_tree) {
            ts_tree_edit(vtree->working_tree, &edit);
        }
    } else {
        // Range mismatch or out of bounds: avoid corrupting or reusing the stale base tree
        if (vtree->working_tree) {
            ts_tree_delete(vtree->working_tree);
            vtree->working_tree = NULL;
        }
        vtree->working_utf8_valid = false;
        vtree->working_edit_failed = true;
    }

    // Keep vtree->utf8_copy and vtree->utf8_len 100% immutable for the entire lifetime of vtree
    // so active leased queries never experience use-after-free or buffer tearing.
    // All incremental slice edits mutate working_utf8_copy exclusively.
    if (vtree->working_utf8_valid) {
        if (!newBytes) {
            if (vtree->working_utf8_copy) {
                free(vtree->working_utf8_copy);
                vtree->working_utf8_copy = NULL;
            }
            vtree->working_utf8_len = 0;
            vtree->working_utf8_valid = false;
        } else {
            // Lazily clone the immutable source buffer on the first edit in this edit cycle
            if (!vtree->working_utf8_copy) {
                if (vtree->utf8_copy) {
                    vtree->working_utf8_copy = (uint8_t *)malloc(vtree->utf8_len + 1);
                    if (vtree->working_utf8_copy) {
                        if (vtree->utf8_len > 0) {
                            memcpy(vtree->working_utf8_copy, vtree->utf8_copy, vtree->utf8_len);
                        }
                        vtree->working_utf8_copy[vtree->utf8_len] = 0;
                        vtree->working_utf8_len = vtree->utf8_len;
                    } else {
                        vtree->working_utf8_len = 0;
                        vtree->working_utf8_valid = false;
                    }
                } else {
                    vtree->working_utf8_valid = false;
                }
            }

            if (vtree->working_utf8_valid && vtree->working_utf8_copy) {
                uint32_t sb = edit.start_byte;
                uint32_t oeb = edit.old_end_byte;
                uint32_t neb = edit.new_end_byte;
                uint32_t current_len = vtree->working_utf8_len;

                if (sb <= oeb && oeb <= current_len) {
                    uint32_t old_deleted_len = oeb - sb;
                    uint32_t new_slice_len = (neb >= sb) ? (neb - sb) : 0;
                    jsize byte_arr_len = (*env)->GetArrayLength(env, newBytes);
                    if (new_slice_len == (uint32_t)byte_arr_len) {
                        uint32_t new_total_len = current_len - old_deleted_len + new_slice_len;
                        uint8_t *patched = (uint8_t *)realloc(vtree->working_utf8_copy, new_total_len + 1);
                        if (patched) {
                            vtree->working_utf8_copy = patched;
                            if (current_len > oeb) {
                                memmove(vtree->working_utf8_copy + neb,
                                        vtree->working_utf8_copy + oeb,
                                        current_len - oeb);
                            }
                            if (new_slice_len > 0) {
                                (*env)->GetByteArrayRegion(env, newBytes, 0, (jsize)new_slice_len,
                                                           (jbyte *)(vtree->working_utf8_copy + sb));
                            }
                            vtree->working_utf8_copy[new_total_len] = 0;
                            vtree->working_utf8_len = new_total_len;
                        } else {
                            free(vtree->working_utf8_copy);
                            vtree->working_utf8_copy = NULL;
                            vtree->working_utf8_len = 0;
                            vtree->working_utf8_valid = false;
                        }
                    } else {
                        free(vtree->working_utf8_copy);
                        vtree->working_utf8_copy = NULL;
                        vtree->working_utf8_len = 0;
                        vtree->working_utf8_valid = false;
                    }
                } else {
                    free(vtree->working_utf8_copy);
                    vtree->working_utf8_copy = NULL;
                    vtree->working_utf8_len = 0;
                    vtree->working_utf8_valid = false;
                }
            }
        }
    }
    pthread_mutex_unlock(&s_tree_mutex);
    release_tree(vtree);
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeEditTree__JIIIIIIIII_3B(
        JNIEnv *env, jclass clazz, jlong treeHandle,
        jint startByte, jint oldEndByte, jint newEndByte,
        jint startRow, jint startColByte,
        jint oldEndRow, jint oldEndColByte,
        jint newEndRow, jint newEndColByte,
        jbyteArray newBytes) {
    Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeEditTree(
            env, clazz, treeHandle, startByte, oldEndByte, newEndByte,
            startRow, startColByte, oldEndRow, oldEndColByte,
            newEndRow, newEndColByte, newBytes);
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeCopyTree(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)env;
    (void)clazz;
    if (treePtr == 0) return 0;
    VCodeTree *src = acquire_tree(treePtr);
    if (!src || !src->tree) {
        if (src) release_tree(src);
        return 0;
    }

    TSTree *copied_ts = NULL;
    uint8_t *copied_utf8 = NULL;
    uint32_t copied_len = 0;

    pthread_mutex_lock(&s_tree_mutex);
    if (src->tree) {
        copied_ts = ts_tree_copy(src->tree);
    }
    if (copied_ts && src->utf8_copy) {
        copied_len = src->utf8_len;
        copied_utf8 = (uint8_t *)malloc(copied_len + 1);
        if (copied_utf8) {
            if (copied_len > 0) {
                memcpy(copied_utf8, src->utf8_copy, copied_len);
            }
            copied_utf8[copied_len] = 0;
        }
    }
    pthread_mutex_unlock(&s_tree_mutex);
    release_tree(src);

    if (!copied_ts) {
        if (copied_utf8) free(copied_utf8);
        return 0;
    }

    VCodeTree *clone = (VCodeTree *)calloc(1, sizeof(VCodeTree));
    if (!clone) {
        if (copied_utf8) free(copied_utf8);
        ts_tree_delete(copied_ts);
        return 0;
    }
    clone->tree = copied_ts;
    clone->utf8_copy = copied_utf8;
    clone->utf8_len = copied_len;
    clone->working_utf8_valid = true;
    register_tree(clone);
    return (jlong)(intptr_t)clone;
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeParseWithIncludedRange(
        JNIEnv *env, jclass clazz, jlong parserPtr, jbyteArray utf8Bytes,
        jint startByte, jint endByte,
        jint startRow, jint startColByte,
        jint endRow, jint endColByte) {
    (void)clazz;
    if (parserPtr == 0 || !utf8Bytes) return 0;
    TSParser *parser = (TSParser *)(intptr_t)parserPtr;

    jsize len = (*env)->GetArrayLength(env, utf8Bytes);
    if (len < 0) len = 0;
    uint32_t utf8_len = (uint32_t)len;

    uint32_t sb = (startByte < 0) ? 0 : (uint32_t)startByte;
    uint32_t eb = (endByte < 0) ? 0 : (uint32_t)endByte;
    if (sb > utf8_len) sb = utf8_len;
    if (eb > utf8_len) eb = utf8_len;
    if (eb <= sb) return 0;

    uint8_t *utf8_copy = (uint8_t *)malloc(utf8_len + 1);
    if (!utf8_copy) return 0;
    if (utf8_len > 0) {
        (*env)->GetByteArrayRegion(env, utf8Bytes, 0, len, (jbyte *)utf8_copy);
    }
    utf8_copy[utf8_len] = 0;

    TSRange range;
    range.start_byte = sb;
    range.end_byte = eb;
    range.start_point.row = (startRow < 0) ? 0 : (uint32_t)startRow;
    range.start_point.column = (startColByte < 0) ? 0 : (uint32_t)startColByte;
    range.end_point.row = (endRow < 0) ? 0 : (uint32_t)endRow;
    range.end_point.column = (endColByte < 0) ? 0 : (uint32_t)endColByte;

    ts_parser_set_cancellation_flag(parser, NULL);
    ts_parser_set_included_ranges(parser, &range, 1);
    TSTree *new_ts_tree = ts_parser_parse_string_encoding(
            parser, NULL, (const char *)utf8_copy, utf8_len, TSInputEncodingUTF8);
    ts_parser_set_included_ranges(parser, NULL, 0);
    ts_parser_set_cancellation_flag(parser, NULL);

    if (!new_ts_tree) {
        free(utf8_copy);
        return 0;
    }

    VCodeTree *vtree = (VCodeTree *)calloc(1, sizeof(VCodeTree));
    if (!vtree) {
        free(utf8_copy);
        ts_tree_delete(new_ts_tree);
        return 0;
    }
    vtree->tree = new_ts_tree;
    vtree->utf8_copy = utf8_copy;
    vtree->utf8_len = utf8_len;
    vtree->working_utf8_valid = true;
    register_tree(vtree);
    return (jlong)(intptr_t)vtree;
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeParse(
        JNIEnv *env, jclass clazz, jlong parserPtr, jobject source, jbyteArray utf8Bytes,
        jlong oldTreePtr, jlong cancellationFlagPtr) {
    (void)clazz;
    if (parserPtr == 0 || !source) return 0;
    TSParser *parser = (TSParser *)(intptr_t)parserPtr;

    TSTree *old_ts_tree = NULL;
    TSTree *detached_working = NULL;
    VCodeTree *old_vtree = NULL;
    if (oldTreePtr != 0) {
        old_vtree = acquire_tree(oldTreePtr);
        if (old_vtree) {
            pthread_mutex_lock(&s_tree_mutex);
            if (old_vtree->working_tree) {
                old_ts_tree = ts_tree_copy(old_vtree->working_tree);
                detached_working = old_vtree->working_tree;
                old_vtree->working_tree = NULL;
            } else if (old_vtree->tree && !old_vtree->working_edit_failed) {
                old_ts_tree = ts_tree_copy(old_vtree->tree);
            }
            pthread_mutex_unlock(&s_tree_mutex);
        }
    }

    if (cancellationFlagPtr != 0) {
        ts_parser_set_cancellation_flag(parser, (const size_t *)(intptr_t)cancellationFlagPtr);
    } else {
        ts_parser_set_cancellation_flag(parser, NULL);
    }

    uint8_t *utf8_copy = NULL;
    uint32_t utf8_len = 0;
    if (utf8Bytes) {
        jsize len = (*env)->GetArrayLength(env, utf8Bytes);
        if (len > 0) {
            utf8_copy = (uint8_t *)malloc(len + 1);
            if (utf8_copy) {
                (*env)->GetByteArrayRegion(env, utf8Bytes, 0, len, (jbyte *)utf8_copy);
                utf8_copy[len] = 0;
                utf8_len = (uint32_t)len;
            }
        } else {
            utf8_copy = (uint8_t *)malloc(1);
            if (utf8_copy) {
                utf8_copy[0] = 0;
                utf8_len = 0;
            }
        }
    } else if (old_vtree) {
        pthread_mutex_lock(&s_tree_mutex);
        if (old_vtree->working_utf8_valid) {
            if (old_vtree->working_utf8_copy != NULL) {
                // Transfer ownership of working_utf8_copy with zero extra allocation or copying
                utf8_copy = old_vtree->working_utf8_copy;
                utf8_len = old_vtree->working_utf8_len;
                old_vtree->working_utf8_copy = NULL;
                old_vtree->working_utf8_len = 0;
                old_vtree->working_utf8_valid = false;
                old_vtree->working_tree = NULL;
            } else if (old_vtree->utf8_copy != NULL) {
                // No edits occurred: duplicate old_vtree->utf8_copy
                utf8_copy = (uint8_t *)malloc(old_vtree->utf8_len + 1);
                if (utf8_copy) {
                    if (old_vtree->utf8_len > 0) {
                        memcpy(utf8_copy, old_vtree->utf8_copy, old_vtree->utf8_len);
                    }
                    utf8_copy[old_vtree->utf8_len] = 0;
                    utf8_len = old_vtree->utf8_len;
                }
            }
        }
        pthread_mutex_unlock(&s_tree_mutex);
    }

    TSTree *new_ts_tree = NULL;
    if (utf8_copy) {
        new_ts_tree = ts_parser_parse_string(
                parser, old_ts_tree, (const char *)utf8_copy, utf8_len);
    } else {
        jclass textSourceClass = (*env)->GetObjectClass(env, source);
        jmethodID midLength = textSourceClass ? (*env)->GetMethodID(env, textSourceClass, "length", "()I") : NULL;
        jmethodID midGetChars = textSourceClass ? (*env)->GetMethodID(env, textSourceClass, "getChars", "(II[CI)V") : NULL;
        if (midLength && midGetChars) {
            int textLen = (*env)->CallIntMethod(env, source, midLength);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                textLen = 0;
            } else {
                if (textLen < 0) textLen = 0;
                jcharArray charBuf = (*env)->NewCharArray(env, 1024);
                if (charBuf) {
                    StreamContext ctx;
                    memset(&ctx, 0, sizeof(ctx));
                    ctx.env = env;
                    ctx.textSource = source;
                    ctx.midGetChars = midGetChars;
                    ctx.charBuffer = charBuf;
                    ctx.textLengthChars = textLen;

                    TSInput input;
                    input.payload = &ctx;
                    input.read = vcode_stream_read;
                    input.encoding = TSInputEncodingUTF8;

                    new_ts_tree = ts_parser_parse(parser, old_ts_tree, input);
                    (*env)->DeleteLocalRef(env, charBuf);
                }
            }
        }
    }

    // Always clear cancellation flag before returning parser to caller/thread-local pool
    ts_parser_set_cancellation_flag(parser, NULL);

    if (old_ts_tree) {
        ts_tree_delete(old_ts_tree);
    }
    if (detached_working) {
        ts_tree_delete(detached_working);
    }
    if (old_vtree) {
        release_tree(old_vtree);
    }

    if (!new_ts_tree) {
        if (utf8_copy) {
            free(utf8_copy);
        }
        return 0;
    }

    VCodeTree *vtree = (VCodeTree *)calloc(1, sizeof(VCodeTree));
    if (!vtree) {
        if (utf8_copy) free(utf8_copy);
        ts_tree_delete(new_ts_tree);
        return 0;
    }

    vtree->tree = new_ts_tree;
    vtree->working_tree = NULL;
    vtree->utf8_copy = utf8_copy;
    vtree->utf8_len = utf8_len;
    vtree->working_utf8_copy = NULL;
    vtree->working_utf8_len = 0;
    vtree->working_utf8_valid = true;

    register_tree(vtree);
    return (jlong)(intptr_t)vtree;
}

#define MAX_ACTIVE_FLAGS 2048
static size_t *s_active_flags[MAX_ACTIVE_FLAGS];
static pthread_mutex_t s_flag_mutex = PTHREAD_MUTEX_INITIALIZER;

static void register_flag(size_t *flag) {
    if (!flag) return;
    pthread_mutex_lock(&s_flag_mutex);
    for (int i = 0; i < MAX_ACTIVE_FLAGS; i++) {
        if (s_active_flags[i] == NULL) {
            s_active_flags[i] = flag;
            break;
        }
    }
    pthread_mutex_unlock(&s_flag_mutex);
}

static bool unregister_flag(size_t *flag) {
    if (!flag) return false;
    pthread_mutex_lock(&s_flag_mutex);
    for (int i = 0; i < MAX_ACTIVE_FLAGS; i++) {
        if (s_active_flags[i] == flag) {
            s_active_flags[i] = NULL;
            pthread_mutex_unlock(&s_flag_mutex);
            return true;
        }
    }
    pthread_mutex_unlock(&s_flag_mutex);
    return false;
}

static bool is_flag_active(size_t *flag) {
    if (!flag) return false;
    pthread_mutex_lock(&s_flag_mutex);
    for (int i = 0; i < MAX_ACTIVE_FLAGS; i++) {
        if (s_active_flags[i] == flag) {
            pthread_mutex_unlock(&s_flag_mutex);
            return true;
        }
    }
    pthread_mutex_unlock(&s_flag_mutex);
    return false;
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeCreateCancellationFlag(
        JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    size_t *flag = (size_t *)calloc(1, sizeof(size_t));
    if (flag) {
        register_flag(flag);
    }
    return (jlong)(intptr_t)flag;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeSetCancellationFlag(
        JNIEnv *env, jclass clazz, jlong flagPtr, jboolean cancelled) {
    (void)env;
    (void)clazz;
    if (flagPtr != 0) {
        size_t *flag = (size_t *)(intptr_t)flagPtr;
        if (is_flag_active(flag)) {
            __atomic_store_n(flag, cancelled ? 1 : 0, __ATOMIC_RELEASE);
        }
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeDeleteCancellationFlag(
        JNIEnv *env, jclass clazz, jlong flagPtr) {
    (void)env;
    (void)clazz;
    if (flagPtr != 0) {
        size_t *flag = (size_t *)(intptr_t)flagPtr;
        if (unregister_flag(flag)) {
            free(flag);
        }
    }
}

static bool ci_equal(const char *a, const char *b) {
    while (*a && *b) {
        char ca = (*a >= 'A' && *a <= 'Z') ? (char)(*a + ('a' - 'A')) : *a;
        char cb = (*b >= 'A' && *b <= 'Z') ? (char)(*b + ('a' - 'A')) : *b;
        if (ca != cb) return false;
        a++;
        b++;
    }
    return (*a == '\0' && *b == '\0');
}

// Global compiled queries cache and mutex
static TSQuery *s_fold_query_js = NULL;
static TSQuery *s_fold_query_ts = NULL;
static TSQuery *s_fold_query_html = NULL;
static TSQuery *s_fold_query_css = NULL;
static TSQuery *s_fold_query_md = NULL;
static TSQuery *s_fold_query_json = NULL;

static TSQuery *s_sym_query_js = NULL;
static TSQuery *s_sym_query_ts = NULL;
static TSQuery *s_sym_query_html = NULL;
static TSQuery *s_sym_query_css = NULL;
static TSQuery *s_sym_query_md = NULL;
static TSQuery *s_sym_query_json = NULL;

static TSQuery *s_sem_query_js = NULL;
static TSQuery *s_sem_query_ts = NULL;
static TSQuery *s_inj_query_html = NULL;
static TSQuery *s_inj_query_md = NULL;

static TSQuery *s_high_query_js = NULL;
static TSQuery *s_high_query_ts = NULL;
static TSQuery *s_high_query_html = NULL;
static TSQuery *s_high_query_css = NULL;
static TSQuery *s_high_query_json = NULL;
static TSQuery *s_high_query_md = NULL;

static pthread_mutex_t s_query_mutex = PTHREAD_MUTEX_INITIALIZER;

static TSQuery *get_or_create_query(TSQuery **slot, const TSLanguage *lang, const char *source) {
    pthread_mutex_lock(&s_query_mutex);
    if (!*slot && lang && source) {
        uint32_t err_offset = 0;
        TSQueryError err_type = TSQueryErrorNone;
        *slot = ts_query_new(lang, source, (uint32_t)strlen(source), &err_offset, &err_type);
        if (!*slot) {
            LOGE("Failed to compile TSQuery: type %d at offset %u", err_type, err_offset);
        }
    }
    TSQuery *res = *slot;
    pthread_mutex_unlock(&s_query_mutex);
    return res;
}

#define FOLD_KIND_BLOCK 0
#define FOLD_KIND_COMMENT 1
#define FOLD_KIND_IMPORTS 2
#define FOLD_KIND_REGION 3

static jintArray get_folding_ranges_impl(JNIEnv *env, jlong treePtr, bool tagged) {
    if (treePtr == 0) return (*env)->NewIntArray(env, 0);
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return (*env)->NewIntArray(env, 0);
    if (!vtree->tree) {
        release_tree(vtree);
        return (*env)->NewIntArray(env, 0);
    }

    jintArray res = NULL;
    const TSLanguage *lang = ts_tree_language(vtree->tree);
    if (!lang) goto cleanup;

    TSQuery *query = NULL;
    if (lang == tree_sitter_javascript()) {
        const char *src =
                "[ (statement_block) (class_body) (object) (array) (switch_body) "
                "  (template_string) (named_imports) (arguments) (formal_parameters) ] @fold.block\n"
                "(comment) @fold.comment";
        query = get_or_create_query(&s_fold_query_js, lang, src);
    } else if (lang == tree_sitter_typescript()) {
        const char *src =
                "[ (statement_block) (class_body) (object) (array) (switch_body) "
                "  (template_string) (named_imports) (arguments) (formal_parameters) "
                "  (interface_body) (object_type) (enum_body) (internal_module) (module) ] @fold.block\n"
                "(comment) @fold.comment";
        query = get_or_create_query(&s_fold_query_ts, lang, src);
    } else if (lang == tree_sitter_html()) {
        const char *src =
                "(element) @fold.block\n"
                "(comment) @fold.comment";
        query = get_or_create_query(&s_fold_query_html, lang, src);
    } else if (lang == tree_sitter_css()) {
        const char *src =
                "(block) @fold.block\n"
                "(comment) @fold.comment";
        query = get_or_create_query(&s_fold_query_css, lang, src);
    } else if (lang == tree_sitter_markdown()) {
        const char *src =
                "(fenced_code_block) @fold.block\n"
                "[ (section) (block_quote) (list) ] @fold.region";
        query = get_or_create_query(&s_fold_query_md, lang, src);
    } else if (lang == tree_sitter_json()) {
        const char *src =
                "[ (object) (array) ] @fold.block\n"
                "(comment) @fold.comment";
        query = get_or_create_query(&s_fold_query_json, lang, src);
    }

    if (!query) goto cleanup;

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    TSQueryCursor *cursor = ts_query_cursor_new();
    if (!cursor) goto cleanup;

    ts_query_cursor_exec(cursor, query, root);

    int stride = tagged ? 3 : 2;
    int capacity = 192;
    int count = 0;
    int *buf = (int *)malloc(capacity * sizeof(int));
    if (!buf) {
        ts_query_cursor_delete(cursor);
        goto cleanup;
    }

    TSQueryMatch match;
    bool oom = false;
    while (!oom && ts_query_cursor_next_match(cursor, &match)) {
        for (uint16_t c = 0; c < match.capture_count; c++) {
            TSNode node = match.captures[c].node;
            TSPoint sp = ts_node_start_point(node);
            TSPoint ep = ts_node_end_point(node);
            if (ep.row <= sp.row) continue;

            // Tree-sitter points ending at column 0 sit right after the previous line's newline.
            bool ends_at_col0 = (ep.column == 0);
            uint32_t last_row = ends_at_col0 ? (ep.row - 1) : ep.row;
            if (last_row <= sp.row) continue;

            uint32_t cap_len = 0;
            const char *cap_name = ts_query_capture_name_for_id(query, match.captures[c].index, &cap_len);
            uint32_t end_row = last_row;
            int kind_code = FOLD_KIND_BLOCK;

            if (cap_name && cap_len == 10 && memcmp(cap_name, "fold.block", 10) == 0) {
                end_row = last_row - 1;
                kind_code = FOLD_KIND_BLOCK;
            } else if (cap_name && cap_len == 12 && memcmp(cap_name, "fold.comment", 12) == 0) {
                kind_code = FOLD_KIND_COMMENT;
                bool has_trailing_code = false;
                if (!ends_at_col0 && vtree->utf8_copy != NULL) {
                    uint32_t eb = ts_node_end_byte(node);
                    for (uint32_t p = eb; p < vtree->utf8_len; p++) {
                        uint8_t ch = vtree->utf8_copy[p];
                        if (ch == '\n') break;
                        if (ch != ' ' && ch != '\t' && ch != '\r') {
                            has_trailing_code = true;
                            break;
                        }
                    }
                }
                if (has_trailing_code) {
                    end_row = last_row - 1;
                }
            } else if (cap_name && cap_len == 12 && memcmp(cap_name, "fold.imports", 12) == 0) {
                kind_code = FOLD_KIND_IMPORTS;
            } else if (cap_name && cap_len == 11 && memcmp(cap_name, "fold.region", 11) == 0) {
                kind_code = FOLD_KIND_REGION;
            }

            if (end_row > sp.row) {
                if (count + stride > capacity) {
                    capacity *= 2;
                    int *new_buf = (int *)realloc(buf, capacity * sizeof(int));
                    if (!new_buf) {
                        oom = true;
                        break;
                    }
                    buf = new_buf;
                }
                buf[count++] = (int)sp.row;
                buf[count++] = (int)end_row;
                if (tagged) {
                    buf[count++] = kind_code;
                }
            }
        }
    }
    ts_query_cursor_delete(cursor);

    res = (*env)->NewIntArray(env, count);
    if (res && count > 0) {
        (*env)->SetIntArrayRegion(env, res, 0, count, (const jint *)buf);
    }
    free(buf);

cleanup:
    release_tree(vtree);
    return res ? res : (*env)->NewIntArray(env, 0);
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetFoldingRanges(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)clazz;
    return get_folding_ranges_impl(env, treePtr, false);
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetFoldingRangesTagged(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)clazz;
    return get_folding_ranges_impl(env, treePtr, true);
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeExtractSymbols(
        JNIEnv *env, jclass clazz, jlong treePtr, jobject collector) {
    (void)clazz;
    if (treePtr == 0 || !collector) return;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return;
    if (!vtree->tree) {
        release_tree(vtree);
        return;
    }

    jclass collClass = (*env)->GetObjectClass(env, collector);
    jmethodID midOnSymbols = (*env)->GetMethodID(env, collClass, "onSymbols", "([I[Ljava/lang/String;)V");
    if (!midOnSymbols) goto cleanup;

    const TSLanguage *lang = ts_tree_language(vtree->tree);
    if (!lang) goto cleanup;

    TSQuery *query = NULL;
    if (lang == tree_sitter_javascript()) {
        const char *src =
                "(function_declaration name: (identifier) @name) @function\n"
                "(generator_function_declaration name: (identifier) @name) @function\n"
                "(class_declaration name: (identifier) @name) @class\n"
                "(method_definition name: (property_identifier) @name) @method\n"
                "(variable_declarator name: (identifier) @name) @variable";
        query = get_or_create_query(&s_sym_query_js, lang, src);
    } else if (lang == tree_sitter_typescript()) {
        const char *src =
                "(function_declaration name: (identifier) @name) @function\n"
                "(generator_function_declaration name: (identifier) @name) @function\n"
                "(class_declaration name: (type_identifier) @name) @class\n"
                "(method_definition name: (property_identifier) @name) @method\n"
                "(interface_declaration name: (type_identifier) @name) @interface\n"
                "(enum_declaration name: (identifier) @name) @enum\n"
                "(type_alias_declaration name: (type_identifier) @name) @type_alias\n"
                "(variable_declarator name: (identifier) @name) @variable";
        query = get_or_create_query(&s_sym_query_ts, lang, src);
    } else if (lang == tree_sitter_html()) {
        const char *src =
                "(element (start_tag (tag_name) @name)) @element\n"
                "(script_element (start_tag (tag_name) @name)) @element\n"
                "(style_element (start_tag (tag_name) @name)) @element\n"
                "(element (self_closing_tag (tag_name) @name)) @element";
        query = get_or_create_query(&s_sym_query_html, lang, src);
    } else if (lang == tree_sitter_css()) {
        const char *src =
                "(rule_set (selectors) @name) @rule\n"
                "(media_statement) @media";
        query = get_or_create_query(&s_sym_query_css, lang, src);
    } else if (lang == tree_sitter_markdown()) {
        const char *src =
                "(atx_heading heading_content: (inline) @name) @heading\n"
                "(atx_heading) @heading\n"
                "(fenced_code_block) @code_block";
        query = get_or_create_query(&s_sym_query_md, lang, src);
    } else if (lang == tree_sitter_json()) {
        const char *src = "(pair key: (string) @name) @property";
        query = get_or_create_query(&s_sym_query_json, lang, src);
    }

    if (!query) goto cleanup;

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    TSQueryCursor *cursor = ts_query_cursor_new();
    if (!cursor) goto cleanup;

    ts_query_cursor_exec(cursor, query, root);

    jclass strClass = (*env)->FindClass(env, "java/lang/String");
    if (!strClass) {
        ts_query_cursor_delete(cursor);
        goto cleanup;
    }

    int capacity = 64;
    int symbolCount = 0;
    int *descriptors = (int *)malloc(capacity * 8 * sizeof(int));
    jobjectArray nameStrings = descriptors ? (*env)->NewObjectArray(env, capacity, strClass, NULL) : NULL;
    if (!descriptors || !nameStrings) {
        if (descriptors) free(descriptors);
        if (nameStrings) (*env)->DeleteLocalRef(env, nameStrings);
        ts_query_cursor_delete(cursor);
        goto cleanup;
    }

    TSQueryMatch match;
    while (ts_query_cursor_next_match(cursor, &match)) {
        TSNode declNode = match.captures[0].node;
        TSNode nameNode = {0};
        bool hasName = false;
        int kind = 12; // SymbolKind.FUNCTION default

        for (uint16_t c = 0; c < match.capture_count; c++) {
            uint32_t cap_len = 0;
            const char *cap_name = ts_query_capture_name_for_id(query, match.captures[c].index, &cap_len);
            if (strcmp(cap_name, "name") == 0) {
                nameNode = match.captures[c].node;
                hasName = true;
            } else if (strcmp(cap_name, "function") == 0) {
                kind = 12; // FUNCTION
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "class") == 0) {
                kind = 5; // CLASS
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "method") == 0) {
                kind = 6; // METHOD
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "interface") == 0) {
                kind = 11; // INTERFACE
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "enum") == 0) {
                kind = 10; // ENUM
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "variable") == 0) {
                kind = 13; // VARIABLE
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "type_alias") == 0) {
                kind = 23; // STRUCT
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "element") == 0) {
                kind = 7; // PROPERTY / Tag
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "property") == 0) {
                kind = 7; // PROPERTY
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "rule") == 0 || strcmp(cap_name, "media") == 0) {
                kind = 14; // CONSTANT / Rule
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "heading") == 0) {
                kind = 15; // STRING / Heading
                declNode = match.captures[c].node;
            } else if (strcmp(cap_name, "code_block") == 0) {
                kind = 16; // NUMBER / Code block
                declNode = match.captures[c].node;
            }
        }

        if (symbolCount >= capacity) {
            int new_capacity = capacity * 2;
            int *new_desc = (int *)realloc(descriptors, new_capacity * 8 * sizeof(int));
            if (!new_desc) break;
            descriptors = new_desc;

            jobjectArray newNames = (*env)->NewObjectArray(env, new_capacity, (*env)->FindClass(env, "java/lang/String"), NULL);
            for (int k = 0; k < symbolCount; k++) {
                jobject o = (*env)->GetObjectArrayElement(env, nameStrings, k);
                (*env)->SetObjectArrayElement(env, newNames, k, o);
                if (o) (*env)->DeleteLocalRef(env, o);
            }
            (*env)->DeleteLocalRef(env, nameStrings);
            nameStrings = newNames;
            capacity = new_capacity;
        }

        TSPoint sp = ts_node_start_point(declNode);
        TSPoint ep = ts_node_end_point(declNode);
        uint32_t nameStart = hasName ? ts_node_start_byte(nameNode) : ts_node_start_byte(declNode);
        uint32_t nameEnd = hasName ? ts_node_end_byte(nameNode) : ts_node_end_byte(declNode);
        uint32_t nameLen = (nameEnd > nameStart) ? (nameEnd - nameStart) : 0;

        int base = symbolCount * 8;
        descriptors[base + 0] = kind;
        descriptors[base + 1] = (int)sp.row;
        descriptors[base + 2] = (int)sp.column;
        descriptors[base + 3] = (int)ep.row;
        descriptors[base + 4] = (int)ep.column;
        descriptors[base + 5] = (int)nameStart;
        descriptors[base + 6] = (int)nameLen;
        descriptors[base + 7] = 0; // Depth will be resolved in Java

        jstring nameVal = NULL;
        if (vtree->utf8_copy) {
            nameVal = extract_node_string(env, vtree->utf8_copy, vtree->utf8_len, hasName ? nameNode : declNode);
        }
        if (!nameVal) {
            const char *nodeType = ts_node_type(declNode);
            nameVal = (*env)->NewStringUTF(env, nodeType ? nodeType : "symbol");
        }
        (*env)->SetObjectArrayElement(env, nameStrings, symbolCount, nameVal);
        if (nameVal) (*env)->DeleteLocalRef(env, nameVal);

        symbolCount++;
    }
    ts_query_cursor_delete(cursor);

    jintArray descArray = (*env)->NewIntArray(env, symbolCount * 8);
    if (descArray && symbolCount > 0) {
        (*env)->SetIntArrayRegion(env, descArray, 0, symbolCount * 8, (const jint *)descriptors);
    }
    free(descriptors);

    jobjectArray trimmedNames = (*env)->NewObjectArray(env, symbolCount, strClass, NULL);
    if (trimmedNames) {
        for (int k = 0; k < symbolCount; k++) {
            jobject o = (*env)->GetObjectArrayElement(env, nameStrings, k);
            (*env)->SetObjectArrayElement(env, trimmedNames, k, o);
            if (o) (*env)->DeleteLocalRef(env, o);
        }
    }
    (*env)->DeleteLocalRef(env, nameStrings);

    if (descArray && trimmedNames) {
        (*env)->CallVoidMethod(env, collector, midOnSymbols, descArray, trimmedNames);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
        }
    }
    if (descArray) (*env)->DeleteLocalRef(env, descArray);
    if (trimmedNames) (*env)->DeleteLocalRef(env, trimmedNames);

cleanup:
    release_tree(vtree);
}

// Comparison helper for qsort on semantic token rows/cols
static int compare_token_records(const void *a, const void *b) {
    const int *recA = (const int *)a;
    const int *recB = (const int *)b;
    if (recA[0] != recB[0]) return recA[0] - recB[0]; // Sort by row
    return recA[1] - recB[1];                         // Sort by col
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetSemanticTokens(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)clazz;
    if (treePtr == 0) return (*env)->NewIntArray(env, 0);
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return (*env)->NewIntArray(env, 0);
    if (!vtree->tree) {
        release_tree(vtree);
        return (*env)->NewIntArray(env, 0);
    }

    jintArray result = NULL;
    const TSLanguage *lang = ts_tree_language(vtree->tree);
    if (!lang) goto cleanup;

    TSQuery *query = NULL;
    if (lang == tree_sitter_javascript()) {
        const char *src =
                "(property_identifier) @property\n"
                "(identifier) @variable";
        query = get_or_create_query(&s_sem_query_js, lang, src);
    } else if (lang == tree_sitter_typescript()) {
        const char *src =
                "(type_identifier) @type\n"
                "(predefined_type) @type\n"
                "(property_identifier) @property\n"
                "(identifier) @variable";
        query = get_or_create_query(&s_sem_query_ts, lang, src);
    }
    if (!query) goto cleanup;

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    TSQueryCursor *cursor = ts_query_cursor_new();
    if (!cursor) goto cleanup;

    ts_query_cursor_exec(cursor, query, root);

    int capacity = 128;
    int tokenCount = 0;
    int *tokens = (int *)malloc(capacity * 5 * sizeof(int));
    if (!tokens) {
        ts_query_cursor_delete(cursor);
        goto cleanup;
    }

    TSQueryMatch match;
    while (ts_query_cursor_next_match(cursor, &match)) {
        for (uint16_t c = 0; c < match.capture_count; c++) {
            TSNode node = match.captures[c].node;
            uint32_t cap_len = 0;
            const char *cap_name = ts_query_capture_name_for_id(query, match.captures[c].index, &cap_len);

            int tokenType = 7; // variable default
            if (strcmp(cap_name, "type") == 0) tokenType = 0;
            else if (strcmp(cap_name, "property") == 0) tokenType = 8;
            else if (strcmp(cap_name, "variable") == 0) tokenType = 7;

            TSPoint sp = ts_node_start_point(node);
            TSPoint ep = ts_node_end_point(node);
            int len = (int)(ep.column - sp.column);
            if (len <= 0) len = 1;

            if (tokenCount >= capacity) {
                capacity *= 2;
                int *new_tokens = (int *)realloc(tokens, capacity * 5 * sizeof(int));
                if (!new_tokens) break;
                tokens = new_tokens;
            }

            int base = tokenCount * 5;
            tokens[base + 0] = (int)sp.row;
            tokens[base + 1] = (int)sp.column;
            tokens[base + 2] = len;
            tokens[base + 3] = tokenType;
            tokens[base + 4] = 0; // tokenModifiers
            tokenCount++;
        }
    }
    ts_query_cursor_delete(cursor);

    // Sort tokens strictly ascending by row, then startCol
    if (tokenCount > 1) {
        qsort(tokens, tokenCount, 5 * sizeof(int), compare_token_records);
    }

    // Compute LSP 3.17 delta-encoding in-place
    int prevLine = 0;
    int prevChar = 0;
    for (int i = 0; i < tokenCount; i++) {
        int line = tokens[i * 5 + 0];
        int startChar = tokens[i * 5 + 1];
        int deltaLine = line - prevLine;
        int deltaStartChar = (deltaLine == 0) ? (startChar - prevChar) : startChar;

        tokens[i * 5 + 0] = deltaLine;
        tokens[i * 5 + 1] = deltaStartChar;
        prevLine = line;
        prevChar = startChar;
    }

    result = (*env)->NewIntArray(env, tokenCount * 5);
    if (result && tokenCount > 0) {
        (*env)->SetIntArrayRegion(env, result, 0, tokenCount * 5, (const jint *)tokens);
    }
    free(tokens);

cleanup:
    release_tree(vtree);
    return result ? result : (*env)->NewIntArray(env, 0);
}

JNIEXPORT jobjectArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeExtractInjections(
        JNIEnv *env, jclass clazz, jlong hostTreePtr) {
    (void)clazz;
    jclass descClass = (*env)->FindClass(env, "com/cocode/vcode/ide/core/language/treesitter/EmbeddedTreeDescriptor");
    if (!descClass) return NULL;
    jmethodID descCtor = (*env)->GetMethodID(env, descClass, "<init>", "(Ljava/lang/String;JIIIIII)V");
    if (!descCtor) return NULL;

    if (hostTreePtr == 0) {
        return (*env)->NewObjectArray(env, 0, descClass, NULL);
    }

    VCodeTree *hostTree = acquire_tree(hostTreePtr);
    if (!hostTree) {
        return (*env)->NewObjectArray(env, 0, descClass, NULL);
    }
    if (!hostTree->tree) {
        release_tree(hostTree);
        return (*env)->NewObjectArray(env, 0, descClass, NULL);
    }

    jobjectArray trimmed = NULL;
    const TSLanguage *hostLang = ts_tree_language(hostTree->tree);
    if (!hostLang) goto cleanup;

    TSQuery *query = NULL;
    bool isMarkdown = false;
    if (hostLang == tree_sitter_html()) {
        const char *inj_query_src =
                "(script_element (raw_text) @injection.content)\n"
                "(style_element (raw_text) @injection.content)";
        query = get_or_create_query(&s_inj_query_html, hostLang, inj_query_src);
    } else if (hostLang == tree_sitter_markdown()) {
        isMarkdown = true;
        const char *inj_query_src =
                "(fenced_code_block (info_string (language) @lang) (code_fence_content) @injection.content)";
        query = get_or_create_query(&s_inj_query_md, hostLang, inj_query_src);
    }

    if (!query) goto cleanup;

    TSNode root = ts_tree_root_node(hostTree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    TSQueryCursor *cursor = ts_query_cursor_new();
    if (!cursor) goto cleanup;

    ts_query_cursor_exec(cursor, query, root);

    int capacity = 16;
    int injCount = 0;
    jobjectArray result = (*env)->NewObjectArray(env, capacity, descClass, NULL);
    if (!result) {
        ts_query_cursor_delete(cursor);
        goto cleanup;
    }

    TSQueryMatch match;
    while (ts_query_cursor_next_match(cursor, &match)) {
        if (match.capture_count == 0) continue;
        TSNode contentNode = {0};
        TSNode langNode = {0};
        bool hasContent = false;
        bool hasLang = false;

        for (uint16_t c = 0; c < match.capture_count; c++) {
            uint32_t cap_len = 0;
            const char *cap_name = ts_query_capture_name_for_id(query, match.captures[c].index, &cap_len);
            if (strcmp(cap_name, "injection.content") == 0) {
                contentNode = match.captures[c].node;
                hasContent = true;
            } else if (strcmp(cap_name, "lang") == 0) {
                langNode = match.captures[c].node;
                hasLang = true;
            }
        }

        if (!hasContent || ts_node_is_null(contentNode)) continue;

        const char *subLangId = NULL;
        const TSLanguage *subLang = NULL;

        if (!isMarkdown) {
            TSNode parent = ts_node_parent(contentNode);
            if (ts_node_is_null(parent)) continue;
            const char *parentType = ts_node_type(parent);
            bool isScript = (strcmp(parentType, "script_element") == 0);
            subLangId = isScript ? "javascript" : "css";
            subLang = isScript ? tree_sitter_javascript() : tree_sitter_css();
        } else {
            if (!hasLang || ts_node_is_null(langNode) || !hostTree->utf8_copy) continue;
            uint32_t lStart = ts_node_start_byte(langNode);
            uint32_t lEnd = ts_node_end_byte(langNode);
            if (lEnd <= lStart || lEnd > hostTree->utf8_len) continue;
            uint32_t len = lEnd - lStart;
            char langBuf[32];
            if (len >= sizeof(langBuf)) len = sizeof(langBuf) - 1;
            memcpy(langBuf, hostTree->utf8_copy + lStart, len);
            langBuf[len] = '\0';

            char *p = langBuf;
            while (*p == ' ' || *p == '\t') p++;
            char *end = p + strlen(p) - 1;
            while (end >= p && (*end == ' ' || *end == '\t' || *end == '\r' || *end == '\n')) {
                *end = '\0';
                end--;
            }

            if (ci_equal(p, "js") || ci_equal(p, "javascript")) {
                subLangId = "javascript";
                subLang = tree_sitter_javascript();
            } else if (ci_equal(p, "ts") || ci_equal(p, "typescript")) {
                subLangId = "typescript";
                subLang = tree_sitter_typescript();
            } else if (ci_equal(p, "html") || ci_equal(p, "htm")) {
                subLangId = "html";
                subLang = tree_sitter_html();
            } else if (ci_equal(p, "css")) {
                subLangId = "css";
                subLang = tree_sitter_css();
            } else if (ci_equal(p, "json") || ci_equal(p, "jsonc")) {
                subLangId = "json";
                subLang = tree_sitter_json();
            } else if (ci_equal(p, "md") || ci_equal(p, "markdown")) {
                subLangId = "markdown";
                subLang = tree_sitter_markdown();
            }
        }

        if (!subLang || !subLangId) continue;

        TSRange range;
        range.start_point = ts_node_start_point(contentNode);
        range.end_point = ts_node_end_point(contentNode);
        range.start_byte = ts_node_start_byte(contentNode);
        range.end_byte = ts_node_end_byte(contentNode);

        if (range.end_byte <= range.start_byte) continue;

        TSParser *subParser = ts_parser_new();
        if (!subParser) continue;
        ts_parser_set_language(subParser, subLang);
        ts_parser_set_included_ranges(subParser, &range, 1);

        TSTree *childTree = NULL;
        if (hostTree->utf8_copy) {
            childTree = ts_parser_parse_string_encoding(
                    subParser, NULL, (const char *)hostTree->utf8_copy, hostTree->utf8_len, TSInputEncodingUTF8);
        }
        ts_parser_delete(subParser);

        if (!childTree) continue;

        VCodeTree *childVTree = (VCodeTree *)calloc(1, sizeof(VCodeTree));
        if (!childVTree) {
            ts_tree_delete(childTree);
            continue;
        }
        childVTree->tree = childTree;
        childVTree->working_utf8_valid = true;
        if (hostTree->utf8_copy && hostTree->utf8_len > 0) {
            childVTree->utf8_copy = (uint8_t *)malloc(hostTree->utf8_len + 1);
            if (childVTree->utf8_copy) {
                memcpy(childVTree->utf8_copy, hostTree->utf8_copy, hostTree->utf8_len);
                childVTree->utf8_copy[hostTree->utf8_len] = 0;
                childVTree->utf8_len = hostTree->utf8_len;
            }
        }
        register_tree(childVTree);

        if (injCount >= capacity) {
            int newCap = capacity * 2;
            jobjectArray newArr = (*env)->NewObjectArray(env, newCap, descClass, NULL);
            for (int k = 0; k < injCount; k++) {
                jobject o = (*env)->GetObjectArrayElement(env, result, k);
                (*env)->SetObjectArrayElement(env, newArr, k, o);
                if (o) (*env)->DeleteLocalRef(env, o);
            }
            (*env)->DeleteLocalRef(env, result);
            result = newArr;
            capacity = newCap;
        }

        jstring jLang = (*env)->NewStringUTF(env, subLangId);
        jobject desc = (*env)->NewObject(env, descClass, descCtor,
                                         jLang, (jlong)(intptr_t)childVTree,
                                         (jint)range.start_byte, (jint)range.end_byte,
                                         (jint)range.start_point.row, (jint)range.start_point.column,
                                         (jint)range.end_point.row, (jint)range.end_point.column);
        (*env)->SetObjectArrayElement(env, result, injCount++, desc);
        if (jLang) (*env)->DeleteLocalRef(env, jLang);
        if (desc) (*env)->DeleteLocalRef(env, desc);
    }
    ts_query_cursor_delete(cursor);

    trimmed = (*env)->NewObjectArray(env, injCount, descClass, NULL);
    for (int k = 0; k < injCount; k++) {
        jobject o = (*env)->GetObjectArrayElement(env, result, k);
        (*env)->SetObjectArrayElement(env, trimmed, k, o);
        if (o) (*env)->DeleteLocalRef(env, o);
    }
    (*env)->DeleteLocalRef(env, result);

cleanup:
    release_tree(hostTree);
    return trimmed ? trimmed : (*env)->NewObjectArray(env, 0, descClass, NULL);
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetNodeAtOffset(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return NULL;
    if (!vtree->tree) {
        release_tree(vtree);
        return NULL;
    }

    jintArray res = NULL;
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) {
        offset = vtree->utf8_len;
    }

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node)) {
        node = root;
    }

    TSNode parent = ts_node_parent(node);

    jint data[9];
    data[0] = (jint)ts_node_symbol(node);
    data[1] = (jint)ts_node_start_byte(node);
    data[2] = (jint)ts_node_end_byte(node);
    TSPoint sp = ts_node_start_point(node);
    TSPoint ep = ts_node_end_point(node);
    data[3] = (jint)sp.row;
    data[4] = (jint)sp.column;
    data[5] = (jint)ep.row;
    data[6] = (jint)ep.column;
    data[7] = !ts_node_is_null(parent) ? (jint)ts_node_symbol(parent) : -1;

    jint flags = 0;
    if (ts_node_is_named(node)) flags |= 1;
    if (ts_node_is_error(node)) flags |= 2;
    if (ts_node_has_error(node)) flags |= 4;
    if (ts_node_is_missing(node)) flags |= 8;
    data[8] = flags;

    res = (*env)->NewIntArray(env, 9);
    if (res) {
        (*env)->SetIntArrayRegion(env, res, 0, 9, data);
    }

cleanup:
    release_tree(vtree);
    return res;
}

static bool is_unescaped_byte(const uint8_t *buf, uint32_t idx, uint32_t floor_idx) {
    if (!buf || idx <= floor_idx) return true;
    uint32_t slashes = 0;
    uint32_t i = idx;
    while (i > floor_idx && buf[i - 1] == '\\') {
        slashes++;
        i--;
    }
    return (slashes % 2) == 0;
}

/*
 * Check whether the cursor sits right at the closing byte of a completed
 * string literal, template literal, or block/line comment (e.g. "abc"|).
 */
static bool is_cursor_past_closed_trivia_end(const VCodeTree *vtree, TSNode node, uint32_t offset) {
    if (!vtree || !vtree->utf8_copy || offset == 0 || offset > vtree->utf8_len) return false;
    uint32_t sb = ts_node_start_byte(node);
    uint32_t eb = ts_node_end_byte(node);
    if (eb != offset || eb <= sb) return false;

    const char *type = ts_node_type(node);
    if (!type) return false;

    if (strcmp(type, "string") == 0) {
        if (eb - sb >= 2) {
            uint8_t open = vtree->utf8_copy[sb];
            uint8_t close = vtree->utf8_copy[eb - 1];
            if ((open == '"' || open == '\'') && open == close && is_unescaped_byte(vtree->utf8_copy, eb - 1, sb)) {
                return true;
            }
        }
    } else if (strcmp(type, "template_string") == 0) {
        if (eb - sb >= 2 && vtree->utf8_copy[sb] == '`' && vtree->utf8_copy[eb - 1] == '`'
                && is_unescaped_byte(vtree->utf8_copy, eb - 1, sb)) {
            return true;
        }
    } else if (strstr(type, "comment") != NULL) {
        if (eb - sb >= 4 && vtree->utf8_copy[sb] == '/' && vtree->utf8_copy[sb + 1] == '*'
                && vtree->utf8_copy[eb - 2] == '*' && vtree->utf8_copy[eb - 1] == '/') {
            return true;
        }
        if (eb - sb >= 7 && memcmp(vtree->utf8_copy + sb, "<!--", 4) == 0
                && memcmp(vtree->utf8_copy + eb - 3, "-->", 3) == 0) {
            return true;
        }
        if (vtree->utf8_copy[eb - 1] == '\n' || vtree->utf8_copy[eb - 1] == '\r') {
            return true;
        }
    } else if (strcmp(type, "string_fragment") == 0 || strcmp(type, "template_chars") == 0
            || strcmp(type, "\"") == 0 || strcmp(type, "'") == 0 || strcmp(type, "`") == 0) {
        TSNode parent = ts_node_parent(node);
        if (!ts_node_is_null(parent)) {
            return is_cursor_past_closed_trivia_end(vtree, parent, offset);
        }
    }
    return false;
}

JNIEXPORT jobjectArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetNodeTypesAtOffset(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return NULL;
    if (!vtree->tree) {
        release_tree(vtree);
        return NULL;
    }

    jobjectArray res = NULL;
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) {
        offset = vtree->utf8_len;
    }

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node) && offset > 0) {
        node = ts_node_descendant_for_byte_range(root, offset - 1, offset - 1);
    }
    if (ts_node_is_null(node)) {
        node = root;
    }

    const int MAX_ANCESTORS = 32;
    const char *ancestors[32];
    int count = 0;
    TSNode curr = node;
    while (!ts_node_is_null(curr) && count < MAX_ANCESTORS) {
        if (is_cursor_past_closed_trivia_end(vtree, curr, offset)) {
            curr = ts_node_parent(curr);
            continue;
        }
        const char *t = ts_node_type(curr);
        if (t != NULL) {
            ancestors[count++] = t;
        }
        curr = ts_node_parent(curr);
    }

    jclass strClass = (*env)->FindClass(env, "java/lang/String");
    if (!strClass) goto cleanup;

    if (count == 0) {
        ancestors[count++] = ts_node_type(root);
    }

    res = (*env)->NewObjectArray(env, count, strClass, NULL);
    if (!res) goto cleanup;

    for (int i = 0; i < count; i++) {
        if (ancestors[i]) {
            jstring s = (*env)->NewStringUTF(env, ancestors[i]);
            if (s) {
                (*env)->SetObjectArrayElement(env, res, i, s);
                (*env)->DeleteLocalRef(env, s);
            }
        }
    }

cleanup:
    release_tree(vtree);
    return res;
}

JNIEXPORT jstring JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetNodeText(
        JNIEnv *env, jclass clazz, jlong treePtr, jint startByte, jint endByte) {
    (void)clazz;
    if (treePtr == 0 || startByte < 0 || endByte <= startByte) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jstring res = NULL;
    uint32_t sb = (uint32_t)startByte;
    uint32_t eb = (uint32_t)endByte;
    if (sb >= vtree->utf8_len) goto cleanup;
    if (eb > vtree->utf8_len) eb = vtree->utf8_len;
    uint32_t len = eb - sb;
    if (len == 0) goto cleanup;

    char stack_buf[256];
    char *buf = (len < 255) ? stack_buf : (char *)malloc(len + 1);
    if (!buf) goto cleanup;

    memcpy(buf, vtree->utf8_copy + sb, len);
    buf[len] = '\0';

    res = (*env)->NewStringUTF(env, buf);
    if (buf != stack_buf) free(buf);

cleanup:
    release_tree(vtree);
    return res;
}

static jstring extract_utf8_node_text(JNIEnv *env, VCodeTree *vtree, TSNode node) {
    if (ts_node_is_null(node) || !vtree || !vtree->utf8_copy) return NULL;
    uint32_t s = ts_node_start_byte(node);
    uint32_t e = ts_node_end_byte(node);
    if (e <= s || s >= vtree->utf8_len) return NULL;
    if (e > vtree->utf8_len) e = vtree->utf8_len;
    uint32_t len = e - s;
    if (len == 0) return NULL;
    char stack_buf[256];
    char *buf = (len < 255) ? stack_buf : (char *)malloc(len + 1);
    if (!buf) return NULL;
    memcpy(buf, vtree->utf8_copy + s, len);
    buf[len] = '\0';
    jstring res = (*env)->NewStringUTF(env, buf);
    if (buf != stack_buf) free(buf);
    return res;
}

static jstring extract_unquoted_string(JNIEnv *env, VCodeTree *vtree, TSNode node) {
    if (ts_node_is_null(node) || !vtree || !vtree->utf8_copy) return NULL;
    uint32_t s = ts_node_start_byte(node);
    uint32_t e = ts_node_end_byte(node);
    if (e <= s || s >= vtree->utf8_len) return NULL;
    if (e > vtree->utf8_len) e = vtree->utf8_len;
    if (e - s >= 2 && vtree->utf8_copy[s] == '"' && vtree->utf8_copy[e - 1] == '"') {
        s++;
        e--;
    }
    uint32_t len = e - s;
    char stack_buf[256];
    char *buf = (len < 255) ? stack_buf : (char *)malloc(len + 1);
    if (!buf) return NULL;
    if (len > 0) {
        memcpy(buf, vtree->utf8_copy + s, len);
    }
    buf[len] = '\0';
    jstring res = (*env)->NewStringUTF(env, buf);
    if (buf != stack_buf) free(buf);
    return res;
}

static bool is_js_ident_byte(uint8_t c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
            || (c >= '0' && c <= '9') || c == '_' || c == '$' || c >= 0x80;
}

static bool is_ws_byte(uint8_t c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\v';
}

static uint32_t skip_ws_backward(const uint8_t *buf, uint32_t pos) {
    while (pos > 0 && is_ws_byte(buf[pos - 1])) {
        pos--;
    }
    return pos;
}

static uint32_t skip_quoted_backward(const uint8_t *buf, uint32_t close_idx) {
    uint8_t quote = buf[close_idx];
    uint32_t i = close_idx;
    while (i > 0) {
        i--;
        if (buf[i] == quote && is_unescaped_byte(buf, i, 0)) {
            return i;
        }
    }
    return close_idx;
}

static bool is_js_prefix_keyword_before_delimiter(const uint8_t *buf, uint32_t word_end) {
    if (!buf || word_end == 0) return false;
    uint32_t start = word_end;
    while (start > 0 && is_js_ident_byte(buf[start - 1])) {
        start--;
    }
    uint32_t wlen = word_end - start;
    if (wlen == 0 || wlen > 12) return false;
    // Member access like `obj.return()` or `obj.delete()` is a method call, not a statement keyword.
    uint32_t pre = skip_ws_backward(buf, start);
    if (pre > 0 && buf[pre - 1] == '.') return false;

    const char *w = (const char *)(buf + start);
    return (wlen == 2 && (memcmp(w, "if", 2) == 0 || memcmp(w, "in", 2) == 0 || memcmp(w, "of", 2) == 0))
            || (wlen == 3 && (memcmp(w, "for", 3) == 0 || memcmp(w, "new", 3) == 0))
            || (wlen == 4 && (memcmp(w, "void", 4) == 0 || memcmp(w, "case", 4) == 0 || memcmp(w, "else", 4) == 0))
            || (wlen == 5 && (memcmp(w, "await", 5) == 0 || memcmp(w, "while", 5) == 0
                    || memcmp(w, "catch", 5) == 0 || memcmp(w, "throw", 5) == 0 || memcmp(w, "yield", 5) == 0))
            || (wlen == 6 && (memcmp(w, "return", 6) == 0 || memcmp(w, "typeof", 6) == 0
                    || memcmp(w, "delete", 6) == 0 || memcmp(w, "switch", 6) == 0))
            || (wlen == 7 && memcmp(w, "default", 7) == 0)
            || (wlen == 10 && memcmp(w, "instanceof", 10) == 0);
}

static bool is_offset_in_unclosed_template_expr(const uint8_t *buf, uint32_t tpl_start, uint32_t offset) {
    if (!buf || offset <= tpl_start + 1) return false;
    uint32_t p = tpl_start + 1;
    // Track nested interpolation brace depths; max nesting depth 64 covers realistic code cleanly.
    int brace_stack[64];
    int sub_top = 0;
    while (p < offset) {
        if (sub_top == 0) {
            if (buf[p] == '\\') {
                p += (p + 2 <= offset) ? 2 : 1;
                continue;
            }
            if (buf[p] == '$' && p + 1 < offset && buf[p + 1] == '{') {
                if (sub_top < 64) brace_stack[sub_top++] = 1;
                p += 2;
                continue;
            }
            if (buf[p] == '`') {
                // Closed template literal before offset
                return false;
            }
            p++;
        } else {
            uint8_t ch = buf[p];
            if (ch == '\'' || ch == '"') {
                uint8_t q = ch;
                p++;
                while (p < offset) {
                    if (buf[p] == '\\') {
                        p += (p + 2 <= offset) ? 2 : 1;
                    } else if (buf[p] == q) {
                        p++;
                        break;
                    } else {
                        p++;
                    }
                }
                continue;
            }
            if (ch == '`') {
                // Nested template literal inside `${...}`
                p++;
                while (p < offset && buf[p] != '`') {
                    if (buf[p] == '\\') {
                        p += (p + 2 <= offset) ? 2 : 1;
                    } else if (buf[p] == '$' && p + 1 < offset && buf[p + 1] == '{') {
                        if (sub_top < 64) brace_stack[sub_top++] = 1;
                        p += 2;
                        break;
                    } else {
                        p++;
                    }
                }
                if (p < offset && buf[p] == '`' && sub_top > 0) {
                    p++;
                }
                continue;
            }
            if (ch == '{') {
                brace_stack[sub_top - 1]++;
            } else if (ch == '}') {
                brace_stack[sub_top - 1]--;
                if (brace_stack[sub_top - 1] == 0) {
                    sub_top--;
                }
            }
            p++;
        }
    }
    return sub_top > 0;
}

static uint32_t skip_balanced_backward(const uint8_t *buf, uint32_t close_idx, char open_ch, char close_ch) {
    int depth = 1;
    uint32_t i = close_idx;
    while (i > 0 && depth > 0) {
        i--;
        uint8_t ch = buf[i];
        if (ch == '\'' || ch == '"' || ch == '`') {
            i = skip_quoted_backward(buf, i);
        } else if ((char)ch == close_ch) {
            depth++;
        } else if ((char)ch == open_ch) {
            depth--;
            if (depth == 0) return i;
        }
    }
    return close_idx;
}

/*
 * Fallback backward receiver scanner over UTF-8 source bytes up to offset.
 * Handles incomplete chains Tree-sitter wraps in ERROR nodes:
 * chained calls `arr.filter(x => x > 1).`, index access `items[0].`,
 * parenthesized expressions `(a || b).`, optional chaining `?.`, and `await`.
 */
static jstring scan_js_receiver_backward(JNIEnv *env, const uint8_t *buf, uint32_t len, uint32_t offset) {
    if (!buf || offset == 0 || offset > len) return NULL;

    uint32_t p = offset;
    // Skip trailing partial identifier being typed after '.'
    while (p > 0 && is_js_ident_byte(buf[p - 1])) {
        p--;
    }
    p = skip_ws_backward(buf, p);
    if (p == 0 || buf[p - 1] != '.') return NULL;

    uint32_t dot_idx = p - 1;
    // Guard against spread operator '...'
    if (dot_idx >= 2 && buf[dot_idx - 1] == '.' && buf[dot_idx - 2] == '.') {
        return NULL;
    }

    uint32_t recv_end = dot_idx;
    bool is_optional = false;
    if (recv_end > 0 && buf[recv_end - 1] == '?') {
        recv_end--;
        is_optional = true;
    }
    recv_end = skip_ws_backward(buf, recv_end);
    if (recv_end == 0) return NULL;

    // Guard against bare numeric float like 123. (allow grouped (123). and 5..)
    uint8_t last_ch = buf[recv_end - 1];
    if (!is_optional && last_ch >= '0' && last_ch <= '9') {
        uint32_t num_start = recv_end;
        while (num_start > 0 && buf[num_start - 1] >= '0' && buf[num_start - 1] <= '9') {
            num_start--;
        }
        if (num_start == 0 || (!is_js_ident_byte(buf[num_start - 1]) && buf[num_start - 1] != '.')) {
            return NULL;
        }
    }

    uint32_t cur = recv_end;
    while (cur > 0) {
        cur = skip_ws_backward(buf, cur);
        if (cur == 0) break;
        uint8_t ch = buf[cur - 1];

        if (ch == ')') {
            uint32_t open_p = skip_balanced_backward(buf, cur - 1, '(', ')');
            if (open_p == cur - 1) break;
            uint32_t before_open_ws = skip_ws_backward(buf, open_p);
            if (before_open_ws == 0) {
                cur = open_p;
                break;
            }
            if (buf[before_open_ws - 1] == '>') {
                uint32_t open_a = skip_balanced_backward(buf, before_open_ws - 1, '<', '>');
                if (open_a < before_open_ws - 1) {
                    uint32_t before_angle = skip_ws_backward(buf, open_a);
                    if (before_angle > 0 && is_js_ident_byte(buf[before_angle - 1])) {
                        before_open_ws = before_angle;
                    }
                }
            }
            uint8_t before_p = buf[before_open_ws - 1];
            if ((!is_js_ident_byte(before_p) || is_js_prefix_keyword_before_delimiter(buf, before_open_ws))
                    && before_p != ')' && before_p != ']') {
                cur = open_p;
                break;
            }
            cur = before_open_ws;
            continue;
        } else if (ch == ']') {
            uint32_t open_b = skip_balanced_backward(buf, cur - 1, '[', ']');
            if (open_b == cur - 1) break;
            uint32_t before_open_ws = skip_ws_backward(buf, open_b);
            if (before_open_ws == 0) {
                cur = open_b;
                break;
            }
            uint8_t before_b = buf[before_open_ws - 1];
            if ((!is_js_ident_byte(before_b) || is_js_prefix_keyword_before_delimiter(buf, before_open_ws))
                    && before_b != ')' && before_b != ']') {
                cur = open_b;
                break;
            }
            cur = before_open_ws;
            continue;
        } else if (ch == '}') {
            uint32_t open_c = skip_balanced_backward(buf, cur - 1, '{', '}');
            if (open_c == cur - 1) break;
            cur = open_c;
            break;
        } else if (ch == '\'' || ch == '"' || ch == '`') {
            uint32_t open_q = skip_quoted_backward(buf, cur - 1);
            if (open_q == cur - 1) break;
            cur = open_q;
            break;
        } else if (is_js_ident_byte(ch)) {
            uint32_t ident_end = cur;
            while (cur > 0 && is_js_ident_byte(buf[cur - 1])) {
                cur--;
            }
            // Recognize regex literal with flags directly before '.' (e.g. /abc/gi.)
            if (cur > 0 && buf[cur - 1] == '/') {
                bool valid_flags = true;
                for (uint32_t fi = cur; fi < ident_end; fi++) {
                    uint8_t fc = buf[fi];
                    if (fc != 'g' && fc != 'i' && fc != 'm' && fc != 's'
                            && fc != 'u' && fc != 'y' && fc != 'd' && fc != 'v') {
                        valid_flags = false;
                        break;
                    }
                }
                if (valid_flags && cur >= 2) {
                    uint32_t rk = cur - 1;
                    while (rk > 0) {
                        rk--;
                        if (buf[rk] == '\n' || buf[rk] == '\r') break;
                        if (buf[rk] == '/' && is_unescaped_byte(buf, rk, 0)) {
                            cur = rk;
                            break;
                        }
                    }
                    if (buf[cur] == '/' && valid_flags) {
                        break;
                    }
                }
            }
            uint32_t pre_ws = skip_ws_backward(buf, cur);
            // Check for `new ClassName(...)`
            if (pre_ws >= 3 && memcmp(buf + pre_ws - 3, "new", 3) == 0) {
                uint32_t new_pos = pre_ws - 3;
                if (new_pos == 0 || !is_js_ident_byte(buf[new_pos - 1])) {
                    cur = new_pos;
                    break;
                }
            }
            if (pre_ws > 0 && buf[pre_ws - 1] == '.') {
                uint32_t prev_dot = pre_ws - 1;
                if (prev_dot >= 2 && buf[prev_dot - 1] == '.' && buf[prev_dot - 2] == '.') {
                    break;
                }
                cur = prev_dot;
                if (cur > 0 && buf[cur - 1] == '?') cur--;
                continue;
            }
            break;
        } else if (ch == '/') {
            // Unflagged regex literal directly before '.' (e.g. /abc/.)
            uint32_t rk = cur - 1;
            bool found_open = false;
            while (rk > 0) {
                rk--;
                if (buf[rk] == '\n' || buf[rk] == '\r') break;
                if (buf[rk] == '/' && is_unescaped_byte(buf, rk, 0)) {
                    cur = rk;
                    found_open = true;
                    break;
                }
            }
            if (found_open) break;
            break;
        } else {
            break;
        }
    }

    if (cur >= recv_end) return NULL;

    // Include leading `await ` when preceding the receiver expression directly
    uint32_t pre_ws = skip_ws_backward(buf, cur);
    if (pre_ws >= 5 && memcmp(buf + pre_ws - 5, "await", 5) == 0) {
        uint32_t await_pos = pre_ws - 5;
        if (await_pos == 0 || !is_js_ident_byte(buf[await_pos - 1])) {
            cur = await_pos;
        }
    }

    while (cur < recv_end && is_ws_byte(buf[cur])) cur++;
    if (cur >= recv_end) return NULL;

    uint32_t slice_len = recv_end - cur;
    char stack_buf[512];
    char *out = (slice_len < 511) ? stack_buf : (char *)malloc(slice_len + 1);
    if (!out) return NULL;
    memcpy(out, buf + cur, slice_len);
    out[slice_len] = '\0';
    jstring jres = (*env)->NewStringUTF(env, out);
    if (out != stack_buf) free(out);
    return jres;
}

static bool has_await_prefix_before_node(const uint8_t *buf, uint32_t len, TSNode parent, TSNode obj, uint32_t *out_start) {
    if (!buf || ts_node_is_null(parent) || ts_node_is_null(obj)) return false;
    if (strcmp(ts_node_type(parent), "await_expression") != 0) return false;
    uint32_t p_sb = ts_node_start_byte(parent);
    uint32_t o_sb = ts_node_start_byte(obj);
    if (p_sb >= o_sb || o_sb > len) return false;
    uint32_t p = p_sb;
    while (p < o_sb && is_ws_byte(buf[p])) p++;
    if (p + 5 <= o_sb && memcmp(buf + p, "await", 5) == 0 && (p + 5 == o_sb || is_ws_byte(buf[p + 5]))) {
        *out_start = p;
        return true;
    }
    return false;
}

JNIEXPORT jstring JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetJsReceiver(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->tree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jstring res = NULL;
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) offset = vtree->utf8_len;

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node) && offset > 0) {
        node = ts_node_descendant_for_byte_range(root, offset - 1, offset - 1);
    }
    if (ts_node_is_null(node)) goto cleanup;

    // Never resolve dot receivers while inside a string literal or comment
    TSNode trivia_check = node;
    while (!ts_node_is_null(trivia_check)) {
        if (is_cursor_past_closed_trivia_end(vtree, trivia_check, offset)) {
            trivia_check = ts_node_parent(trivia_check);
            continue;
        }
        const char *tt = ts_node_type(trivia_check);
        if (strcmp(tt, "template_substitution") == 0) {
            break;
        }
        if (strcmp(tt, "template_string") == 0
                && is_offset_in_unclosed_template_expr((const uint8_t *)vtree->utf8_copy,
                        ts_node_start_byte(trivia_check), offset)) {
            break;
        }
        if (strstr(tt, "comment") != NULL || strcmp(tt, "string") == 0
                || strcmp(tt, "template_string") == 0) {
            goto cleanup;
        }
        if (strcmp(tt, "regex") == 0 && offset <= ts_node_end_byte(trivia_check)) {
            goto cleanup;
        }
        trivia_check = ts_node_parent(trivia_check);
    }

    TSNode curr = node;
    while (!ts_node_is_null(curr)) {
        const char *t = ts_node_type(curr);
        if (strcmp(t, "member_expression") == 0) {
            TSNode obj = ts_node_child_by_field_name(curr, "object", 6);
            if (ts_node_is_null(obj) && ts_node_child_count(curr) > 0) {
                obj = ts_node_child(curr, 0);
            }
            if (!ts_node_is_null(obj)) {
                uint32_t obj_eb = ts_node_end_byte(obj);
                if (obj_eb <= offset && offset <= ts_node_end_byte(curr) + 1) {
                    uint32_t await_start = 0;
                    TSNode p = ts_node_parent(curr);
                    if (has_await_prefix_before_node(vtree->utf8_copy, vtree->utf8_len, p, obj, &await_start)
                            && obj_eb > await_start && obj_eb <= vtree->utf8_len) {
                        uint32_t slice_len = obj_eb - await_start;
                        char *tmp = (char *)malloc(slice_len + 1);
                        if (tmp) {
                            memcpy(tmp, vtree->utf8_copy + await_start, slice_len);
                            tmp[slice_len] = '\0';
                            res = (*env)->NewStringUTF(env, tmp);
                            free(tmp);
                        }
                    } else {
                        res = extract_utf8_node_text(env, vtree, obj);
                    }
                    break;
                }
            }
        } else if (strcmp(t, "ERROR") == 0) {
            res = scan_js_receiver_backward(env, vtree->utf8_copy, vtree->utf8_len, offset);
            if (res != NULL) break;
        }
        curr = ts_node_parent(curr);
    }

    if (res == NULL) {
        res = scan_js_receiver_backward(env, vtree->utf8_copy, vtree->utf8_len, offset);
    }

cleanup:
    release_tree(vtree);
    return res;
}


static TSNode find_declaration_node_at_offset(VCodeTree *vtree, uint32_t offset) {
    if (!vtree || !vtree->tree) return (TSNode){0};
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) return (TSNode){0};

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node) && offset > 0) {
        node = ts_node_descendant_for_byte_range(root, offset - 1, offset - 1);
    }
    if (ts_node_is_null(node)) return (TSNode){0};

    TSNode declNode = (TSNode){0};
    TSNode curr = node;
    while (!ts_node_is_null(curr)) {
        const char *t = ts_node_type(curr);
        if (strcmp(t, "variable_declarator") == 0) {
            TSNode valNode = ts_node_child_by_field_name(curr, "value", 5);
            if (!ts_node_is_null(valNode) && offset >= ts_node_start_byte(valNode)) {
                // Cursor is on the initializer expression (e.g. a callee on the RHS), not the LHS name.
                break;
            }
            declNode = curr;
            break;
        }
        if (strcmp(t, "lexical_declaration") == 0 || strcmp(t, "variable_declaration") == 0) {
            // Only treat as declaration hover if cursor is before/on the declarator name, not inside RHS.
            uint32_t ccount = ts_node_child_count(curr);
            bool inside_rhs = false;
            for (uint32_t c = 0; c < ccount; c++) {
                TSNode ch = ts_node_child(curr, c);
                if (strcmp(ts_node_type(ch), "variable_declarator") == 0) {
                    TSNode valNode = ts_node_child_by_field_name(ch, "value", 5);
                    if (!ts_node_is_null(valNode) && offset >= ts_node_start_byte(valNode)) {
                        inside_rhs = true;
                        break;
                    }
                }
            }
            if (inside_rhs) break;
            declNode = curr;
            break;
        }
        if (strcmp(t, "function_declaration") == 0 ||
            strcmp(t, "function_signature") == 0 ||
            strcmp(t, "method_definition") == 0 ||
            strcmp(t, "class_declaration") == 0) {
            TSNode bodyNode = ts_node_child_by_field_name(curr, "body", 4);
            if (!ts_node_is_null(bodyNode) && offset >= ts_node_start_byte(bodyNode)) {
                // Inside body statements/calls: let symbol lookup resolve the identifier under cursor.
                break;
            }
            declNode = curr;
            break;
        }
        if (strcmp(t, "interface_declaration") == 0 ||
            strcmp(t, "type_alias_declaration") == 0 ||
            strcmp(t, "enum_declaration") == 0) {
            declNode = curr;
            break;
        }
        if (strcmp(t, "statement_block") == 0 || strcmp(t, "program") == 0) {
            break;
        }
        curr = ts_node_parent(curr);
    }

    return declNode;
}

static void copy_node_text(VCodeTree *vtree, TSNode node, char *out, size_t max_len) {
    if (!out || max_len == 0) return;
    out[0] = '\0';
    if (ts_node_is_null(node) || !vtree || !vtree->utf8_copy) return;
    uint32_t s = ts_node_start_byte(node);
    uint32_t e = ts_node_end_byte(node);
    if (e <= s || s >= vtree->utf8_len) return;
    if (e > vtree->utf8_len) e = vtree->utf8_len;
    uint32_t len = e - s;
    if (len >= max_len) len = (uint32_t)(max_len - 1);
    memcpy(out, vtree->utf8_copy + s, len);
    out[len] = '\0';
}

JNIEXPORT jstring JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetPrecedingComment(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->tree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jstring res = NULL;
    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) offset = vtree->utf8_len;

    TSNode declNode = find_declaration_node_at_offset(vtree, offset);
    if (ts_node_is_null(declNode)) goto cleanup;

    if (strcmp(ts_node_type(declNode), "variable_declarator") == 0) {
        TSNode p = ts_node_parent(declNode);
        if (!ts_node_is_null(p)) {
            const char *pt = ts_node_type(p);
            if (strcmp(pt, "lexical_declaration") == 0 || strcmp(pt, "variable_declaration") == 0) {
                declNode = p;
            }
        }
    }

    TSNode pExport = ts_node_parent(declNode);
    if (!ts_node_is_null(pExport) && strcmp(ts_node_type(pExport), "export_statement") == 0) {
        declNode = pExport;
    }

    TSNode prev = ts_node_prev_sibling(declNode);
    if (ts_node_is_null(prev)) {
        TSNode p = ts_node_parent(declNode);
        if (!ts_node_is_null(p) && strcmp(ts_node_type(p), "export_statement") == 0) {
            prev = ts_node_prev_sibling(p);
        }
    }

    if (ts_node_is_null(prev) || strcmp(ts_node_type(prev), "comment") != 0) {
        goto cleanup;
    }

    TSNode lastComment = prev;
    TSNode firstComment = prev;
    TSNode scan = ts_node_prev_sibling(prev);
    while (!ts_node_is_null(scan) && strcmp(ts_node_type(scan), "comment") == 0) {
        firstComment = scan;
        scan = ts_node_prev_sibling(scan);
    }

    uint32_t startByte = ts_node_start_byte(firstComment);
    uint32_t endByte = ts_node_end_byte(lastComment);
    if (endByte <= startByte || startByte >= vtree->utf8_len) goto cleanup;
    if (endByte > vtree->utf8_len) endByte = vtree->utf8_len;

    uint32_t declStart = ts_node_start_byte(declNode);
    if (declStart > endByte && declStart <= vtree->utf8_len) {
        bool isLineComment = (startByte + 1 < vtree->utf8_len &&
                              vtree->utf8_copy[startByte] == '/' &&
                              vtree->utf8_copy[startByte + 1] == '/');
        if (isLineComment) {
            int newlineCount = 0;
            for (uint32_t b = endByte; b < declStart; b++) {
                if (vtree->utf8_copy[b] == '\n') newlineCount++;
            }
            if (newlineCount > 1) {
                goto cleanup;
            }
        }
    }

    uint32_t len = endByte - startByte;
    if (len == 0) goto cleanup;

    char stack_buf[512];
    char *buf = (len < 511) ? stack_buf : (char *)malloc(len + 1);
    if (!buf) goto cleanup;

    memcpy(buf, vtree->utf8_copy + startByte, len);
    buf[len] = '\0';

    res = (*env)->NewStringUTF(env, buf);
    if (buf != stack_buf) free(buf);

cleanup:
    release_tree(vtree);
    return res;
}

JNIEXPORT jstring JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetDeclarationSignature(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->tree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jstring res = NULL;
    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) offset = vtree->utf8_len;

    TSNode declNode = find_declaration_node_at_offset(vtree, offset);
    if (ts_node_is_null(declNode)) goto cleanup;

    const char *t = ts_node_type(declNode);
    char name_buf[128] = {0};
    char params_buf[256] = {0};
    char ret_buf[128] = {0};
    char sig_buf[512] = {0};

    if (strcmp(t, "function_declaration") == 0 || strcmp(t, "function_signature") == 0) {
        TSNode nameNode = ts_node_child_by_field_name(declNode, "name", 4);
        TSNode paramNode = ts_node_child_by_field_name(declNode, "parameters", 10);
        TSNode retNode = ts_node_child_by_field_name(declNode, "return_type", 11);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        copy_node_text(vtree, paramNode, params_buf, sizeof(params_buf));
        copy_node_text(vtree, retNode, ret_buf, sizeof(ret_buf));
        if (params_buf[0] == '\0') snprintf(params_buf, sizeof(params_buf), "()");
        if (ret_buf[0] != '\0') {
            snprintf(sig_buf, sizeof(sig_buf), "function %s%s: %s", name_buf, params_buf, ret_buf);
        } else {
            snprintf(sig_buf, sizeof(sig_buf), "function %s%s", name_buf, params_buf);
        }
    } else if (strcmp(t, "method_definition") == 0) {
        TSNode nameNode = ts_node_child_by_field_name(declNode, "name", 4);
        TSNode paramNode = ts_node_child_by_field_name(declNode, "parameters", 10);
        TSNode retNode = ts_node_child_by_field_name(declNode, "return_type", 11);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        copy_node_text(vtree, paramNode, params_buf, sizeof(params_buf));
        copy_node_text(vtree, retNode, ret_buf, sizeof(ret_buf));
        if (params_buf[0] == '\0') snprintf(params_buf, sizeof(params_buf), "()");
        if (ret_buf[0] != '\0') {
            snprintf(sig_buf, sizeof(sig_buf), "(method) %s%s: %s", name_buf, params_buf, ret_buf);
        } else {
            snprintf(sig_buf, sizeof(sig_buf), "(method) %s%s", name_buf, params_buf);
        }
    } else if (strcmp(t, "class_declaration") == 0) {
        TSNode nameNode = ts_node_child_by_field_name(declNode, "name", 4);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        snprintf(sig_buf, sizeof(sig_buf), "class %s", name_buf);
    } else if (strcmp(t, "interface_declaration") == 0) {
        TSNode nameNode = ts_node_child_by_field_name(declNode, "name", 4);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        snprintf(sig_buf, sizeof(sig_buf), "interface %s", name_buf);
    } else if (strcmp(t, "type_alias_declaration") == 0) {
        TSNode nameNode = ts_node_child_by_field_name(declNode, "name", 4);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        snprintf(sig_buf, sizeof(sig_buf), "type %s", name_buf);
    } else if (strcmp(t, "enum_declaration") == 0) {
        TSNode nameNode = ts_node_child_by_field_name(declNode, "name", 4);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        snprintf(sig_buf, sizeof(sig_buf), "enum %s", name_buf);
    } else if (strcmp(t, "variable_declarator") == 0 || strcmp(t, "lexical_declaration") == 0 || strcmp(t, "variable_declaration") == 0) {
        TSNode targetDecl = declNode;
        if (strcmp(t, "lexical_declaration") == 0 || strcmp(t, "variable_declaration") == 0) {
            uint32_t ccount = ts_node_child_count(declNode);
            for (uint32_t c = 0; c < ccount; c++) {
                TSNode ch = ts_node_child(declNode, c);
                if (strcmp(ts_node_type(ch), "variable_declarator") == 0) {
                    targetDecl = ch;
                    break;
                }
            }
        }
        TSNode nameNode = ts_node_child_by_field_name(targetDecl, "name", 4);
        TSNode valNode = ts_node_child_by_field_name(targetDecl, "value", 5);
        copy_node_text(vtree, nameNode, name_buf, sizeof(name_buf));
        if (!ts_node_is_null(valNode) && (strcmp(ts_node_type(valNode), "arrow_function") == 0 || strcmp(ts_node_type(valNode), "function") == 0)) {
            TSNode paramNode = ts_node_child_by_field_name(valNode, "parameters", 10);
            TSNode retNode = ts_node_child_by_field_name(valNode, "return_type", 11);
            copy_node_text(vtree, paramNode, params_buf, sizeof(params_buf));
            copy_node_text(vtree, retNode, ret_buf, sizeof(ret_buf));
            if (params_buf[0] == '\0') snprintf(params_buf, sizeof(params_buf), "()");
            if (ret_buf[0] != '\0') {
                snprintf(sig_buf, sizeof(sig_buf), "const %s%s: %s", name_buf, params_buf, ret_buf);
            } else {
                snprintf(sig_buf, sizeof(sig_buf), "const %s%s", name_buf, params_buf);
            }
        } else {
            snprintf(sig_buf, sizeof(sig_buf), "const %s", name_buf);
        }
    } else {
        goto cleanup;
    }

    if (sig_buf[0] != '\0') {
        res = (*env)->NewStringUTF(env, sig_buf);
    }

cleanup:
    release_tree(vtree);
    return res;
}

JNIEXPORT jobjectArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetJsonContext(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->tree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jobjectArray res = NULL;
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) offset = vtree->utf8_len;

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node) && offset > 0) {
        node = ts_node_descendant_for_byte_range(root, offset - 1, offset - 1);
    }
    if (ts_node_is_null(node)) goto cleanup;

    jclass strClass = (*env)->FindClass(env, "java/lang/String");
    if (!strClass) goto cleanup;

    // 1. Comment check
    TSNode curr = node;
    while (!ts_node_is_null(curr)) {
        if (strcmp(ts_node_type(curr), "comment") == 0) {
            res = (*env)->NewObjectArray(env, 2, strClass, NULL);
            if (res) {
                jstring s0 = (*env)->NewStringUTF(env, "COMMENT");
                jstring s1 = (*env)->NewStringUTF(env, "");
                (*env)->SetObjectArrayElement(env, res, 0, s0);
                (*env)->SetObjectArrayElement(env, res, 1, s1);
                if (s0) (*env)->DeleteLocalRef(env, s0);
                if (s1) (*env)->DeleteLocalRef(env, s1);
            }
            goto cleanup;
        }
        curr = ts_node_parent(curr);
    }

    // 2. Find closest pair, object, or array
    TSNode pairNode = (TSNode){0};
    TSNode containerNode = (TSNode){0};
    bool isValuePos = false;
    bool isKeyPos = false;
    bool isArrayPos = false;

    curr = node;
    while (!ts_node_is_null(curr)) {
        const char *t = ts_node_type(curr);
        if (strcmp(t, "pair") == 0 && ts_node_is_null(pairNode)) {
            pairNode = curr;
            TSNode keyNode = ts_node_child_by_field_name(pairNode, "key", 3);
            TSNode valNode = ts_node_child_by_field_name(pairNode, "value", 5);
            if (!ts_node_is_null(keyNode) && offset <= ts_node_end_byte(keyNode)) {
                isKeyPos = true;
            } else if (!ts_node_is_null(valNode) && offset >= ts_node_start_byte(valNode)) {
                isValuePos = true;
            } else {
                isValuePos = true;
            }
        } else if (strcmp(t, "array") == 0 && ts_node_is_null(containerNode) && !isValuePos) {
            containerNode = curr;
            isArrayPos = true;
        } else if (strcmp(t, "object") == 0 && ts_node_is_null(containerNode) && !isValuePos) {
            containerNode = curr;
            isKeyPos = true;
        }
        curr = ts_node_parent(curr);
    }

    const char *ctxType = "NONE";
    if (isValuePos) ctxType = "VALUE";
    else if (isArrayPos) ctxType = "ARRAY";
    else if (isKeyPos) ctxType = "KEY";

    jstring activeKeyStr = NULL;
    if (!ts_node_is_null(pairNode)) {
        TSNode kn = ts_node_child_by_field_name(pairNode, "key", 3);
        if (!ts_node_is_null(kn)) {
            activeKeyStr = extract_unquoted_string(env, vtree, kn);
        }
    }
    if (!activeKeyStr) {
        activeKeyStr = (*env)->NewStringUTF(env, "");
    }

    TSNode pathNodes[32];
    int pathCount = 0;
    TSNode walk = !ts_node_is_null(pairNode) ? ts_node_parent(pairNode) : node;
    while (!ts_node_is_null(walk) && pathCount < 32) {
        if (strcmp(ts_node_type(walk), "pair") == 0) {
            TSNode pKey = ts_node_child_by_field_name(walk, "key", 3);
            if (!ts_node_is_null(pKey)) {
                pathNodes[pathCount++] = pKey;
            }
        }
        walk = ts_node_parent(walk);
    }

    int totalLen = 2 + pathCount;
    res = (*env)->NewObjectArray(env, totalLen, strClass, NULL);
    if (res) {
        jstring jType = (*env)->NewStringUTF(env, ctxType);
        (*env)->SetObjectArrayElement(env, res, 0, jType);
        (*env)->SetObjectArrayElement(env, res, 1, activeKeyStr);
        if (jType) (*env)->DeleteLocalRef(env, jType);
        if (activeKeyStr) (*env)->DeleteLocalRef(env, activeKeyStr);

        for (int k = 0; k < pathCount; k++) {
            TSNode pk = pathNodes[pathCount - 1 - k];
            jstring seg = extract_unquoted_string(env, vtree, pk);
            if (seg) {
                (*env)->SetObjectArrayElement(env, res, 2 + k, seg);
                (*env)->DeleteLocalRef(env, seg);
            }
        }
    } else if (activeKeyStr) {
        (*env)->DeleteLocalRef(env, activeKeyStr);
    }

cleanup:
    release_tree(vtree);
    return res;
}

JNIEXPORT jobjectArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetHtmlContext(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->tree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jobjectArray res = NULL;
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) offset = vtree->utf8_len;

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node) && offset > 0) {
        node = ts_node_descendant_for_byte_range(root, offset - 1, offset - 1);
    }
    if (ts_node_is_null(node)) goto cleanup;

    jclass strClass = (*env)->FindClass(env, "java/lang/String");
    if (!strClass) goto cleanup;

    // 1. Comment check
    TSNode curr = node;
    while (!ts_node_is_null(curr)) {
        if (strcmp(ts_node_type(curr), "comment") == 0) {
            res = (*env)->NewObjectArray(env, 3, strClass, NULL);
            if (res) {
                jstring s0 = (*env)->NewStringUTF(env, "COMMENT");
                jstring sEmpty = (*env)->NewStringUTF(env, "");
                (*env)->SetObjectArrayElement(env, res, 0, s0);
                (*env)->SetObjectArrayElement(env, res, 1, sEmpty);
                (*env)->SetObjectArrayElement(env, res, 2, sEmpty);
                if (s0) (*env)->DeleteLocalRef(env, s0);
                if (sEmpty) (*env)->DeleteLocalRef(env, sEmpty);
            }
            goto cleanup;
        }
        curr = ts_node_parent(curr);
    }

    const char *ctxType = "TEXT";
    jstring tagNameStr = NULL;
    jstring attrNameStr = NULL;

    curr = node;
    while (!ts_node_is_null(curr)) {
        const char *t = ts_node_type(curr);
        if (strcmp(t, "quoted_attribute_value") == 0 || strcmp(t, "attribute_value") == 0) {
            ctxType = "ATTR_VALUE";
            TSNode attrParent = ts_node_parent(curr);
            if (!ts_node_is_null(attrParent) && strcmp(ts_node_type(attrParent), "attribute") == 0) {
                TSNode an = ts_node_child_by_field_name(attrParent, "name", 4);
                if (ts_node_is_null(an)) an = ts_node_child(attrParent, 0);
                if (!ts_node_is_null(an)) {
                    attrNameStr = extract_utf8_node_text(env, vtree, an);
                }
            }
        } else if (strcmp(t, "attribute_name") == 0) {
            if (strcmp(ctxType, "TEXT") == 0) ctxType = "ATTR_NAME";
        } else if (strcmp(t, "attribute") == 0) {
            if (strcmp(ctxType, "TEXT") == 0) ctxType = "ATTR_NAME";
        } else if (strcmp(t, "start_tag") == 0 || strcmp(t, "self_closing_tag") == 0) {
            if (strcmp(ctxType, "TEXT") == 0) ctxType = "ATTR_NAME";
            TSNode tn = ts_node_child_by_field_name(curr, "name", 4);
            if (ts_node_is_null(tn)) {
                for (uint32_t c = 0; c < ts_node_child_count(curr); c++) {
                    TSNode ch = ts_node_child(curr, c);
                    if (strcmp(ts_node_type(ch), "tag_name") == 0) {
                        tn = ch;
                        break;
                    }
                }
            }
            if (!ts_node_is_null(tn) && !tagNameStr) {
                tagNameStr = extract_utf8_node_text(env, vtree, tn);
            }
        } else if (strcmp(t, "tag_name") == 0) {
            ctxType = "TAG";
            if (!tagNameStr) {
                tagNameStr = extract_utf8_node_text(env, vtree, curr);
            }
        }
        curr = ts_node_parent(curr);
    }

    if (!tagNameStr) tagNameStr = (*env)->NewStringUTF(env, "");
    if (!attrNameStr) attrNameStr = (*env)->NewStringUTF(env, "");

    res = (*env)->NewObjectArray(env, 3, strClass, NULL);
    if (res) {
        jstring jType = (*env)->NewStringUTF(env, ctxType);
        (*env)->SetObjectArrayElement(env, res, 0, jType);
        (*env)->SetObjectArrayElement(env, res, 1, tagNameStr);
        (*env)->SetObjectArrayElement(env, res, 2, attrNameStr);
        if (jType) (*env)->DeleteLocalRef(env, jType);
        if (tagNameStr) (*env)->DeleteLocalRef(env, tagNameStr);
        if (attrNameStr) (*env)->DeleteLocalRef(env, attrNameStr);
    }

cleanup:
    release_tree(vtree);
    return res;
}

JNIEXPORT jobjectArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetCssContext(
        JNIEnv *env, jclass clazz, jlong treePtr, jint byteOffset) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree || !vtree->tree || !vtree->utf8_copy) {
        if (vtree) release_tree(vtree);
        return NULL;
    }

    jobjectArray res = NULL;
    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    uint32_t offset = (byteOffset < 0) ? 0 : (uint32_t)byteOffset;
    if (vtree->utf8_len > 0 && offset > vtree->utf8_len) offset = vtree->utf8_len;

    TSNode node = ts_node_descendant_for_byte_range(root, offset, offset);
    if (ts_node_is_null(node) && offset > 0) {
        node = ts_node_descendant_for_byte_range(root, offset - 1, offset - 1);
    }
    if (ts_node_is_null(node)) goto cleanup;

    jclass strClass = (*env)->FindClass(env, "java/lang/String");
    if (!strClass) goto cleanup;

    // 1. Comment check
    TSNode curr = node;
    while (!ts_node_is_null(curr)) {
        if (strcmp(ts_node_type(curr), "comment") == 0) {
            res = (*env)->NewObjectArray(env, 2, strClass, NULL);
            if (res) {
                jstring s0 = (*env)->NewStringUTF(env, "COMMENT");
                jstring sEmpty = (*env)->NewStringUTF(env, "");
                (*env)->SetObjectArrayElement(env, res, 0, s0);
                (*env)->SetObjectArrayElement(env, res, 1, sEmpty);
                if (s0) (*env)->DeleteLocalRef(env, s0);
                if (sEmpty) (*env)->DeleteLocalRef(env, sEmpty);
            }
            goto cleanup;
        }
        curr = ts_node_parent(curr);
    }

    const char *ctxType = "SELECTOR";
    jstring propNameStr = NULL;

    curr = node;
    while (!ts_node_is_null(curr)) {
        const char *t = ts_node_type(curr);
        if (strcmp(t, "declaration") == 0) {
            TSNode pn = ts_node_child_by_field_name(curr, "name", 4);
            if (ts_node_is_null(pn)) {
                for (uint32_t c = 0; c < ts_node_child_count(curr); c++) {
                    TSNode ch = ts_node_child(curr, c);
                    if (strcmp(ts_node_type(ch), "property_name") == 0) {
                        pn = ch;
                        break;
                    }
                }
            }
            if (!ts_node_is_null(pn)) {
                propNameStr = extract_utf8_node_text(env, vtree, pn);
                if (offset > ts_node_end_byte(pn)) {
                    ctxType = "PROPERTY_VALUE";
                } else {
                    ctxType = "PROPERTY_NAME";
                }
            }
            break;
        } else if (strcmp(t, "block") == 0) {
            TSNode bParent = ts_node_parent(curr);
            const char *bParentType = !ts_node_is_null(bParent) ? ts_node_type(bParent) : "";
            if (strcmp(bParentType, "media_statement") == 0
                    || strcmp(bParentType, "supports_statement") == 0
                    || strcmp(bParentType, "keyframes_statement") == 0
                    || strcmp(bParentType, "at_rule") == 0) {
                ctxType = "SELECTOR";
            } else {
                ctxType = "PROPERTY_NAME";
            }
            break;
        } else if (strcmp(t, "rule_set") == 0) {
            break;
        } else if (strcmp(t, "media_statement") == 0 || strcmp(t, "supports_statement") == 0) {
            ctxType = "MEDIA";
            break;
        }
        curr = ts_node_parent(curr);
    }

    if (!propNameStr) propNameStr = (*env)->NewStringUTF(env, "");

    res = (*env)->NewObjectArray(env, 2, strClass, NULL);
    if (res) {
        jstring jType = (*env)->NewStringUTF(env, ctxType);
        (*env)->SetObjectArrayElement(env, res, 0, jType);
        (*env)->SetObjectArrayElement(env, res, 1, propNameStr);
        if (jType) (*env)->DeleteLocalRef(env, jType);
        if (propNameStr) (*env)->DeleteLocalRef(env, propNameStr);
    }

cleanup:
    release_tree(vtree);
    return res;
}

static const char *s_high_query_js_src =
        "(comment) @comment\n"
        "(string) @string\n"
        "(template_string \"`\" @string)\n"
        "(template_string (string_fragment) @string)\n"
        "(template_substitution [\"${\" \"}\"] @operator)\n"
        "(regex) @string\n"
        "(number) @number\n"
        "(true) @boolean\n"
        "(false) @boolean\n"
        "(null) @boolean\n"
        "(undefined) @boolean\n"
        "[ \"as\" \"async\" \"await\" \"break\" \"case\" \"catch\" \"class\" \"const\" \"continue\" "
        "\"debugger\" \"default\" \"delete\" \"do\" \"else\" \"export\" \"extends\" \"finally\" "
        "\"for\" \"from\" \"function\" \"get\" \"if\" \"import\" \"in\" \"instanceof\" \"let\" "
        "\"new\" \"of\" \"return\" \"set\" \"static\" \"switch\" \"throw\" "
        "\"try\" \"typeof\" \"var\" \"void\" \"while\" \"with\" \"yield\" ] @keyword\n"
        "(this) @keyword\n"
        "(super) @keyword\n"
        "(decorator) @keyword\n"
        "(function_declaration name: (identifier) @function)\n"
        "(method_definition name: (property_identifier) @function)\n"
        "(call_expression function: (identifier) @function)\n"
        "(call_expression function: (member_expression property: (property_identifier) @function))\n"
        "(property_identifier) @property\n"
        "(private_property_identifier) @property\n"
        "(jsx_opening_element (identifier) @tag)\n"
        "(jsx_closing_element (identifier) @tag)\n"
        "(jsx_self_closing_element (identifier) @tag)\n"
        "(jsx_attribute (property_identifier) @attribute)\n"
        "(jsx_expression [\"{\" \"}\"] @operator)\n"
        "(jsx_opening_element [\"<\" \">\"] @operator)\n"
        "(jsx_closing_element [\"</\" \">\"] @operator)\n"
        "(jsx_self_closing_element [\"<\" \"/>\"] @operator)\n"
        "(optional_chain) @operator\n"
        "[ \"+\" \"-\" \"*\" \"/\" \"%\" \"**\" \"=\" \"==\" \"===\" \"!=\" \"!==\" "
        "\"<\" \">\" \"<=\" \">=\" \"&&\" \"||\" \"??\" \"!\" \"&\" \"|\" \"^\" \"~\" "
        "\"<<\" \">>\" \">>>\" \"+=\" \"-=\" \"*=\" \"/=\" \"%=\" \"**=\" \"&=\" \"|=\" \"^=\" "
        "\"<<=\" \">>=\" \">>>=\" \"&&=\" \"||=\" \"?\\?=\" \"++\" \"--\" \"...\" \"?\" \":\" \"=>\" ] @operator";

static const char *s_high_query_ts_src =
        "(comment) @comment\n"
        "(string) @string\n"
        "(template_string \"`\" @string)\n"
        "(template_string (string_fragment) @string)\n"
        "(template_substitution [\"${\" \"}\"] @operator)\n"
        "(regex) @string\n"
        "(number) @number\n"
        "(true) @boolean\n"
        "(false) @boolean\n"
        "(null) @boolean\n"
        "(undefined) @boolean\n"
        "[ \"async\" \"await\" \"break\" \"case\" \"catch\" \"class\" \"const\" \"continue\" "
        "\"debugger\" \"default\" \"delete\" \"do\" \"else\" \"export\" \"extends\" \"finally\" "
        "\"for\" \"from\" \"function\" \"get\" \"if\" \"import\" \"in\" \"instanceof\" \"let\" "
        "\"new\" \"of\" \"return\" \"set\" \"static\" \"switch\" \"throw\" "
        "\"try\" \"typeof\" \"var\" \"void\" \"while\" \"with\" \"yield\" "
        "\"interface\" \"type\" \"enum\" \"implements\" \"declare\" \"namespace\" \"as\" "
        "\"abstract\" \"readonly\" \"keyof\" \"infer\" \"is\" \"asserts\" \"satisfies\" "
        "\"override\" \"public\" \"private\" \"protected\" \"module\" \"using\" \"accessor\" ] @keyword\n"
        "(this) @keyword\n"
        "(super) @keyword\n"
        "(decorator) @keyword\n"
        "(function_declaration name: (identifier) @function)\n"
        "(method_definition name: (property_identifier) @function)\n"
        "(call_expression function: (identifier) @function)\n"
        "(call_expression function: (member_expression property: (property_identifier) @function))\n"
        "(type_identifier) @type\n"
        "(predefined_type) @type\n"
        "(property_identifier) @property\n"
        "(private_property_identifier) @property\n"
        "[ \"+\" \"-\" \"*\" \"/\" \"%\" \"**\" \"=\" \"==\" \"===\" \"!=\" \"!==\" "
        "\"<\" \">\" \"<=\" \">=\" \"&&\" \"||\" \"??\" \"?.\" \"!\" \"&\" \"|\" \"^\" \"~\" "
        "\"<<\" \">>\" \">>>\" \"+=\" \"-=\" \"*=\" \"/=\" \"%=\" \"**=\" \"&=\" \"|=\" \"^=\" "
        "\"<<=\" \">>=\" \">>>=\" \"&&=\" \"||=\" \"?\\?=\" \"++\" \"--\" \"...\" \"?\" \":\" \"=>\" ] @operator";

static const char *s_high_query_html_src =
        "(comment) @comment\n"
        "(doctype) @keyword\n"
        "(tag_name) @tag\n"
        "(attribute_name) @attribute\n"
        "(attribute_value) @string\n"
        "(quoted_attribute_value) @string\n"
        "[ \"<\" \">\" \"</\" \"/>\" \"<!\" ] @operator";

static const char *s_high_query_css_src =
        "(comment) @comment\n"
        "(tag_name) @tag\n"
        "(class_name) @tag\n"
        "(id_name) @tag\n"
        "(pseudo_class_selector) @tag\n"
        "(pseudo_element_selector) @tag\n"
        "(attribute_selector (attribute_name) @attribute)\n"
        "(property_name) @property\n"
        "(call_expression (function_name) @function)\n"
        "(plain_value) @string\n"
        "(unit) @number\n"
        "(color_value) @number\n"
        "(integer_value) @number\n"
        "(float_value) @number\n"
        "(string_value) @string\n"
        "(at_keyword) @keyword\n"
        "(important) @keyword\n"
        "(universal_selector) @operator\n"
        "(nesting_selector) @operator\n"
        "[ \"{\" \"}\" \":\" \";\" \">\" \"+\" \"~\" ] @operator";

static const char *s_high_query_json_src =
        "(comment) @comment\n"
        "(pair key: (string) @property)\n"
        "(string) @string\n"
        "(number) @number\n"
        "(true) @boolean\n"
        "(false) @boolean\n"
        "(null) @keyword\n"
        "[ \"{\" \"}\" \"[\" \"]\" ] @operator\n"
        "\":\" @colon\n"
        "\",\" @comma";

static const char *s_high_query_md_src =
        "(atx_heading) @keyword\n"
        "(setext_heading) @keyword\n"
        "(fenced_code_block) @string\n"
        "(indented_code_block) @string";

typedef struct {
    uint32_t row;
    uint32_t line_byte_len;
    int *map;
    bool occupied;
    bool is_ascii;
} ViewportRowMapEntry;

typedef struct {
    ViewportRowMapEntry *entries;
    uint32_t capacity;
    uint32_t count;
} ViewportRowMapCache;

static void viewport_row_cache_init(ViewportRowMapCache *cache, uint32_t initial_cap) {
    cache->capacity = initial_cap;
    cache->count = 0;
    cache->entries = (ViewportRowMapEntry *)calloc(initial_cap, sizeof(ViewportRowMapEntry));
}

static void viewport_row_cache_free(ViewportRowMapCache *cache) {
    if (!cache || !cache->entries) return;
    for (uint32_t i = 0; i < cache->capacity; i++) {
        if (cache->entries[i].occupied && cache->entries[i].map) {
            free(cache->entries[i].map);
            cache->entries[i].map = NULL;
        }
    }
    free(cache->entries);
    cache->entries = NULL;
    cache->capacity = 0;
    cache->count = 0;
}

static bool viewport_row_cache_rehash(ViewportRowMapCache *cache) {
    uint32_t new_cap = cache->capacity * 2;
    ViewportRowMapEntry *new_entries = (ViewportRowMapEntry *)calloc(new_cap, sizeof(ViewportRowMapEntry));
    if (!new_entries) return false;

    uint32_t mask = new_cap - 1;
    for (uint32_t i = 0; i < cache->capacity; i++) {
        if (!cache->entries[i].occupied) continue;
        uint32_t idx = (cache->entries[i].row * 2654435761u) & mask;
        while (new_entries[idx].occupied) {
            idx = (idx + 1) & mask;
        }
        new_entries[idx] = cache->entries[i];
    }
    free(cache->entries);
    cache->entries = new_entries;
    cache->capacity = new_cap;
    return true;
}

static int viewport_row_col_to_utf16(
        ViewportRowMapCache *cache,
        const uint8_t *source,
        uint32_t source_len,
        uint32_t row,
        uint32_t node_byte,
        uint32_t col_byte) {
    if (!source || source_len == 0 || !cache || !cache->entries) {
        return (int)col_byte;
    }
    if (col_byte > node_byte || node_byte > source_len) {
        return (int)col_byte;
    }

    uint32_t mask = cache->capacity - 1;
    uint32_t idx = (row * 2654435761u) & mask;
    while (cache->entries[idx].occupied) {
        if (cache->entries[idx].row == row) {
            const ViewportRowMapEntry *entry = &cache->entries[idx];
            if (entry->is_ascii || !entry->map) {
                return (int)col_byte;
            }
            uint32_t safe_col = (col_byte > entry->line_byte_len) ? entry->line_byte_len : col_byte;
            return entry->map[safe_col];
        }
        idx = (idx + 1) & mask;
    }

    if ((cache->count + 1) * 2 >= cache->capacity) {
        if (!viewport_row_cache_rehash(cache)) {
            return (int)col_byte;
        }
        mask = cache->capacity - 1;
        idx = (row * 2654435761u) & mask;
        while (cache->entries[idx].occupied) {
            idx = (idx + 1) & mask;
        }
    }

    uint32_t row_start = node_byte - col_byte;
    const uint8_t *line_ptr = source + row_start;
    const uint8_t *nl = (const uint8_t *)memchr(line_ptr, '\n', (size_t)(source_len - row_start));
    uint32_t line_byte_len = nl ? (uint32_t)(nl - line_ptr) : (source_len - row_start);

    bool line_is_ascii = false;
    int *line_map = build_utf8_to_utf16_map(line_ptr, line_byte_len, &line_is_ascii);

    ViewportRowMapEntry *slot = &cache->entries[idx];
    slot->row = row;
    slot->line_byte_len = line_byte_len;
    slot->map = line_map;
    slot->is_ascii = (line_is_ascii || line_map == NULL);
    slot->occupied = true;
    cache->count++;

    if (slot->is_ascii) {
        return (int)col_byte;
    }
    uint32_t safe_col = (col_byte > line_byte_len) ? line_byte_len : col_byte;
    return line_map[safe_col];
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetViewportHighlightTokens(
        JNIEnv *env, jclass clazz, jlong treePtr, jint startByte, jint endByte) {
    (void)clazz;
    if (treePtr == 0) return NULL;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return NULL;
    if (!vtree->tree) {
        release_tree(vtree);
        return NULL;
    }

    jintArray res = NULL;
    ViewportRowMapCache row_cache = {0};
    const TSLanguage *lang = ts_tree_language(vtree->tree);
    if (!lang) goto cleanup;

    TSQuery *query = NULL;
    if (lang == tree_sitter_javascript()) {
        query = get_or_create_query(&s_high_query_js, lang, s_high_query_js_src);
    } else if (lang == tree_sitter_typescript()) {
        query = get_or_create_query(&s_high_query_ts, lang, s_high_query_ts_src);
    } else if (lang == tree_sitter_html()) {
        query = get_or_create_query(&s_high_query_html, lang, s_high_query_html_src);
    } else if (lang == tree_sitter_css()) {
        query = get_or_create_query(&s_high_query_css, lang, s_high_query_css_src);
    } else if (lang == tree_sitter_json()) {
        query = get_or_create_query(&s_high_query_json, lang, s_high_query_json_src);
    } else if (lang == tree_sitter_markdown()) {
        query = get_or_create_query(&s_high_query_md, lang, s_high_query_md_src);
    }

    if (!query) goto cleanup;

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) goto cleanup;

    const uint8_t *source = vtree->utf8_copy;
    uint32_t source_len = vtree->utf8_len;
    uint32_t sb = (startByte < 0) ? 0 : (uint32_t)startByte;
    if (sb > source_len) sb = source_len;
    if (endByte >= 0 && (uint32_t)endByte <= sb) {
        res = (*env)->NewIntArray(env, 0);
        goto cleanup;
    }
    uint32_t eb = (endByte < 0 || (uint32_t)endByte > source_len) ? source_len : (uint32_t)endByte;

    TSQueryCursor *cursor = ts_query_cursor_new();
    if (!cursor) goto cleanup;

    if (eb > sb) {
        ts_query_cursor_set_byte_range(cursor, sb, eb);
    }
    ts_query_cursor_exec(cursor, query, root);

    // Restrict UTF-8 -> UTF-16 column conversion strictly to the rows touching [sb, eb].
    uint32_t vp_first_line_start = sb;
    uint32_t vp_last_line_end = eb;
    if (source && source_len > 0) {
        while (vp_first_line_start > 0 && source[vp_first_line_start - 1] != '\n') {
            vp_first_line_start--;
        }
        const uint8_t *vp_nl = (vp_last_line_end < source_len)
                ? (const uint8_t *)memchr(source + vp_last_line_end, '\n', (size_t)(source_len - vp_last_line_end))
                : NULL;
        vp_last_line_end = vp_nl ? (uint32_t)(vp_nl - source) : source_len;
        viewport_row_cache_init(&row_cache, 256);
    }

    int capacity = 256;
    int tokenCount = 0;
    int *buf = (int *)malloc(capacity * 7 * sizeof(int));
    if (!buf) {
        ts_query_cursor_delete(cursor);
        goto cleanup;
    }

    TSQueryMatch match;
    while (ts_query_cursor_next_match(cursor, &match)) {
        for (uint16_t c = 0; c < match.capture_count; c++) {
            TSNode node = match.captures[c].node;
            uint32_t cap_len = 0;
            const char *cap_name = ts_query_capture_name_for_id(query, match.captures[c].index, &cap_len);

            int tokenType = 0;
            if (strcmp(cap_name, "comment") == 0) tokenType = 7;
            else if (strcmp(cap_name, "string") == 0) tokenType = 2;
            else if (strcmp(cap_name, "keyword") == 0) tokenType = 1;
            else if (strcmp(cap_name, "number") == 0) tokenType = 3;
            else if (strcmp(cap_name, "function") == 0) tokenType = 4;
            else if (strcmp(cap_name, "type") == 0) tokenType = 5;
            else if (strcmp(cap_name, "variable") == 0) tokenType = 6;
            else if (strcmp(cap_name, "tag") == 0) tokenType = 8;
            else if (strcmp(cap_name, "attribute") == 0) tokenType = 9;
            else if (strcmp(cap_name, "operator") == 0) tokenType = 10;
            else if (strcmp(cap_name, "property") == 0) tokenType = 11;
            else if (strcmp(cap_name, "boolean") == 0) tokenType = 12;
            else if (strcmp(cap_name, "colon") == 0) tokenType = 13;
            else if (strcmp(cap_name, "comma") == 0) tokenType = 14;

            uint32_t n_sb = ts_node_start_byte(node);
            uint32_t n_eb = ts_node_end_byte(node);
            TSPoint sp = ts_node_start_point(node);
            TSPoint ep = ts_node_end_point(node);

            int start_col_u16 = (int)sp.column;
            if (source && n_sb >= vp_first_line_start && n_sb <= vp_last_line_end) {
                start_col_u16 = viewport_row_col_to_utf16(
                        &row_cache, source, source_len, sp.row, n_sb, sp.column);
            }

            int end_col_u16 = (int)ep.column;
            if (source && n_eb >= vp_first_line_start && n_eb <= vp_last_line_end) {
                end_col_u16 = viewport_row_col_to_utf16(
                        &row_cache, source, source_len, ep.row, n_eb, ep.column);
            }

            if (tokenCount >= capacity) {
                capacity *= 2;
                int *new_buf = (int *)realloc(buf, capacity * 7 * sizeof(int));
                if (!new_buf) break;
                buf = new_buf;
            }

            int base = tokenCount * 7;
            buf[base + 0] = (int)n_sb;
            buf[base + 1] = (int)n_eb;
            buf[base + 2] = (int)sp.row;
            buf[base + 3] = start_col_u16;
            buf[base + 4] = (int)ep.row;
            buf[base + 5] = end_col_u16;
            buf[base + 6] = tokenType;
            tokenCount++;
        }
    }

    ts_query_cursor_delete(cursor);

    res = (*env)->NewIntArray(env, tokenCount * 7);
    if (res && tokenCount > 0) {
        (*env)->SetIntArrayRegion(env, res, 0, tokenCount * 7, (const jint *)buf);
    }
    free(buf);

cleanup:
    viewport_row_cache_free(&row_cache);
    release_tree(vtree);
    return res;
}

// Stack element for iterative depth-first traversal of TSTree (retained for backward compatibility)
typedef struct {
    TSNode node;
    int parent_java_id;
    int inherited_flag;
} TraversalFrame;

static const char *infer_literal_type_hint_cstr(TSNode val_node) {
    if (ts_node_is_null(val_node)) return NULL;
    const char *vt = ts_node_type(val_node);
    if (!vt) return NULL;
    if (strcmp(vt, "string") == 0 || strcmp(vt, "template_string") == 0) return "@STRING";
    if (strcmp(vt, "number") == 0) return "@NUMBER";
    if (strcmp(vt, "true") == 0 || strcmp(vt, "false") == 0) return "@BOOLEAN";
    if (strcmp(vt, "regex") == 0) return "@REGEXP";
    if (strcmp(vt, "array") == 0) {
        uint32_t cc = ts_node_named_child_count(val_node);
        if (cc > 0) {
            const char *et = ts_node_type(ts_node_named_child(val_node, 0));
            if (et) {
                if (strcmp(et, "string") == 0 || strcmp(et, "template_string") == 0) return "@ARRAY_OF_STRING";
                if (strcmp(et, "number") == 0) return "@ARRAY_OF_NUMBER";
                if (strcmp(et, "true") == 0 || strcmp(et, "false") == 0) return "@ARRAY_OF_BOOLEAN";
            }
        }
        return "@ARRAY";
    }
    return NULL;
}

static jstring infer_js_value_type_hint(JNIEnv *env, const uint8_t *source, uint32_t source_len, TSNode val_node) {
    if (ts_node_is_null(val_node)) return NULL;
    const char *vt = ts_node_type(val_node);
    if (!vt) return NULL;
    if (strcmp(vt, "array") == 0 && source) {
        uint32_t cc = ts_node_named_child_count(val_node);
        if (cc > 0) {
            TSNode firstElem = ts_node_named_child(val_node, 0);
            const char *et = ts_node_type(firstElem);
            if (et && strcmp(et, "object") == 0) {
                char shapeBuf[512];
                memcpy(shapeBuf, "@ARRAY_OF_INLINE_SHAPE:", 23);
                size_t pos = 23;
                uint32_t occ = ts_node_named_child_count(firstElem);
                bool hasKey = false;
                for (uint32_t i = 0; i < occ && i < 24; i++) {
                    TSNode prop = ts_node_named_child(firstElem, i);
                    const char *pt = ts_node_type(prop);
                    if (!pt) continue;
                    TSNode keyNode = prop;
                    if (strcmp(pt, "pair") == 0) {
                        keyNode = ts_node_child_by_field_name(prop, "key", 3);
                    } else if (strcmp(pt, "shorthand_property_identifier") != 0
                            && strcmp(pt, "method_definition") != 0) {
                        continue;
                    } else if (strcmp(pt, "method_definition") == 0) {
                        keyNode = ts_node_child_by_field_name(prop, "name", 4);
                    }
                    if (ts_node_is_null(keyNode)) continue;
                    uint32_t ksb = ts_node_start_byte(keyNode);
                    uint32_t keb = ts_node_end_byte(keyNode);
                    if (keb >= ksb + 2 && keb <= source_len &&
                            (source[ksb] == '\'' || source[ksb] == '"' || source[ksb] == '`')) {
                        ksb++;
                        keb--;
                    }
                    if (ksb < keb && keb <= source_len) {
                        uint32_t klen = keb - ksb;
                        if (klen > 0 && pos + klen + 2 < sizeof(shapeBuf)) {
                            if (hasKey) shapeBuf[pos++] = ',';
                            memcpy(shapeBuf + pos, source + ksb, klen);
                            pos += klen;
                            hasKey = true;
                        }
                    }
                }
                if (hasKey) {
                    shapeBuf[pos] = '\0';
                    return (*env)->NewStringUTF(env, shapeBuf);
                }
            } else if (et && strcmp(et, "new_expression") == 0) {
                TSNode elemCtor = ts_node_child_by_field_name(firstElem, "constructor", 11);
                if (!ts_node_is_null(elemCtor)) {
                    uint32_t csb = ts_node_start_byte(elemCtor);
                    uint32_t ceb = ts_node_end_byte(elemCtor);
                    if (csb < ceb && ceb <= source_len) {
                        uint32_t clen = ceb - csb;
                        char arrBuf[256];
                        if (clen > 0 && clen + 16 < sizeof(arrBuf)) {
                            memcpy(arrBuf, "@ARRAY_OF_TS:", 13);
                            memcpy(arrBuf + 13, source + csb, clen);
                            arrBuf[13 + clen] = '\0';
                            return (*env)->NewStringUTF(env, arrBuf);
                        }
                    }
                }
            }
        }
    }
    const char *cstr = infer_literal_type_hint_cstr(val_node);
    if (cstr) return (*env)->NewStringUTF(env, cstr);

    if (strcmp(vt, "new_expression") == 0) {
        TSNode ctor = ts_node_child_by_field_name(val_node, "constructor", 11);
        if (!ts_node_is_null(ctor) && source) {
            uint32_t sb = ts_node_start_byte(ctor);
            uint32_t eb = ts_node_end_byte(ctor);
            if (sb < eb && eb <= source_len) {
                uint32_t len = eb - sb;
                if (len == 4 && memcmp(source + sb, "Date", 4) == 0) return (*env)->NewStringUTF(env, "@DATE");
                if (len == 3 && memcmp(source + sb, "Map", 3) == 0) return (*env)->NewStringUTF(env, "@MAP");
                if (len == 3 && memcmp(source + sb, "Set", 3) == 0) return (*env)->NewStringUTF(env, "@SET");
                if (len == 6 && memcmp(source + sb, "RegExp", 6) == 0) return (*env)->NewStringUTF(env, "@REGEXP");
                if (len == 7 && memcmp(source + sb, "Promise", 7) == 0) return (*env)->NewStringUTF(env, "@PROMISE");
                if (len == 3 && memcmp(source + sb, "URL", 3) == 0) return (*env)->NewStringUTF(env, "@URL");
                if (len == 15 && memcmp(source + sb, "URLSearchParams", 15) == 0) return (*env)->NewStringUTF(env, "@URLSEARCHPARAMS");
                if (len == 7 && memcmp(source + sb, "Headers", 7) == 0) return (*env)->NewStringUTF(env, "@HEADERS");
                if (len == 7 && memcmp(source + sb, "Request", 7) == 0) return (*env)->NewStringUTF(env, "@REQUEST");
                if (len == 8 && memcmp(source + sb, "Response", 8) == 0) return (*env)->NewStringUTF(env, "@RESPONSE");
                if (len == 15 && memcmp(source + sb, "AbortController", 15) == 0) return (*env)->NewStringUTF(env, "@ABORT_CONTROLLER");
                if (len == 8 && memcmp(source + sb, "FormData", 8) == 0) return (*env)->NewStringUTF(env, "@FORMDATA");
                if (len == 5 && memcmp(source + sb, "Array", 5) == 0) return (*env)->NewStringUTF(env, "@ARRAY");
                if ((len == 5 && memcmp(source + sb, "Error", 5) == 0) ||
                    (len == 9 && memcmp(source + sb, "TypeError", 9) == 0) ||
                    (len == 10 && memcmp(source + sb, "RangeError", 10) == 0) ||
                    (len == 11 && memcmp(source + sb, "SyntaxError", 11) == 0) ||
                    (len == 14 && memcmp(source + sb, "ReferenceError", 14) == 0)) {
                    return (*env)->NewStringUTF(env, "@ERROR");
                }
                if ((len == 9 && memcmp(source + sb, "Int8Array", 9) == 0) ||
                    (len == 10 && memcmp(source + sb, "Uint8Array", 10) == 0) ||
                    (len == 17 && memcmp(source + sb, "Uint8ClampedArray", 17) == 0) ||
                    (len == 10 && memcmp(source + sb, "Int16Array", 10) == 0) ||
                    (len == 11 && memcmp(source + sb, "Uint16Array", 11) == 0) ||
                    (len == 10 && memcmp(source + sb, "Int32Array", 10) == 0) ||
                    (len == 11 && memcmp(source + sb, "Uint32Array", 11) == 0) ||
                    (len == 12 && memcmp(source + sb, "Float32Array", 12) == 0) ||
                    (len == 12 && memcmp(source + sb, "Float64Array", 12) == 0) ||
                    (len == 13 && memcmp(source + sb, "BigInt64Array", 13) == 0) ||
                    (len == 14 && memcmp(source + sb, "BigUint64Array", 14) == 0)) {
                    return (*env)->NewStringUTF(env, "@TYPED_ARRAY");
                }
                TSNode type_args = ts_node_child_by_field_name(val_node, "type_arguments", 14);
                if (ts_node_is_null(type_args)) {
                    uint32_t ncc = ts_node_named_child_count(val_node);
                    for (uint32_t ti = 0; ti < ncc; ti++) {
                        TSNode ch = ts_node_named_child(val_node, ti);
                        const char *cht = ts_node_type(ch);
                        if (cht && strcmp(cht, "type_arguments") == 0) {
                            type_args = ch;
                            break;
                        }
                    }
                }
                if (!ts_node_is_null(type_args)) {
                    uint32_t tsb = ts_node_start_byte(type_args);
                    uint32_t teb = ts_node_end_byte(type_args);
                    if (tsb >= eb && teb > tsb && teb <= source_len) {
                        uint32_t full_len = teb - sb;
                        if (full_len < 512) {
                            char gbuf[512];
                            memcpy(gbuf, source + sb, full_len);
                            gbuf[full_len] = '\0';
                            return (*env)->NewStringUTF(env, gbuf);
                        }
                    }
                }
                return extract_node_string(env, source, source_len, ctor);
            }
        }
    } else if (strcmp(vt, "call_expression") == 0 && source) {
        TSNode fn = ts_node_child_by_field_name(val_node, "function", 8);
        if (!ts_node_is_null(fn)) {
            uint32_t fsb = ts_node_start_byte(fn);
            uint32_t feb = ts_node_end_byte(fn);
            if (fsb < feb && feb <= source_len) {
                uint32_t flen = feb - fsb;
                if (flen == 7 && memcmp(source + fsb, "require", 7) == 0) {
                    TSNode argsNode = ts_node_child_by_field_name(val_node, "arguments", 9);
                    if (!ts_node_is_null(argsNode) && ts_node_named_child_count(argsNode) > 0) {
                        TSNode firstArg = ts_node_named_child(argsNode, 0);
                        const char *at = ts_node_type(firstArg);
                        if (at && strcmp(at, "string") == 0) {
                            uint32_t asb = ts_node_start_byte(firstArg);
                            uint32_t aeb = ts_node_end_byte(firstArg);
                            if (aeb >= asb + 2 && aeb <= source_len) {
                                uint32_t plen = aeb - asb - 2;
                                char reqBuf[512];
                                if (plen > 0 && plen < sizeof(reqBuf) - 16) {
                                    memcpy(reqBuf, "@REQUIRE:", 9);
                                    memcpy(reqBuf + 9, source + asb + 1, plen);
                                    reqBuf[9 + plen] = '\0';
                                    return (*env)->NewStringUTF(env, reqBuf);
                                }
                            }
                        }
                    }
                } else if (flen == 5 && memcmp(source + fsb, "fetch", 5) == 0) {
                    return (*env)->NewStringUTF(env, "@PROMISE<@RESPONSE>");
                } else if (flen == 14 && memcmp(source + fsb, "JSON.stringify", 14) == 0) {
                    return (*env)->NewStringUTF(env, "@STRING");
                } else if (flen == 15 && memcmp(source + fsb, "Promise.resolve", 15) == 0) {
                    TSNode argsNode = ts_node_child_by_field_name(val_node, "arguments", 9);
                    if (!ts_node_is_null(argsNode) && ts_node_named_child_count(argsNode) > 0) {
                        TSNode arg0 = ts_node_named_child(argsNode, 0);
                        const char *at0 = ts_node_type(arg0);
                        if (at0 && strcmp(at0, "object") == 0) {
                            char shapeBuf[512];
                            memcpy(shapeBuf, "@PROMISE_INLINE_SHAPE:", 22);
                            size_t pos = 22;
                            uint32_t occ = ts_node_named_child_count(arg0);
                            bool hasKey = false;
                            for (uint32_t i = 0; i < occ && i < 24; i++) {
                                TSNode prop = ts_node_named_child(arg0, i);
                                const char *pt = ts_node_type(prop);
                                if (!pt) continue;
                                TSNode keyNode = prop;
                                if (strcmp(pt, "pair") == 0) {
                                    keyNode = ts_node_child_by_field_name(prop, "key", 3);
                                } else if (strcmp(pt, "shorthand_property_identifier") != 0
                                        && strcmp(pt, "method_definition") != 0) {
                                    continue;
                                } else if (strcmp(pt, "method_definition") == 0) {
                                    keyNode = ts_node_child_by_field_name(prop, "name", 4);
                                }
                                if (ts_node_is_null(keyNode)) continue;
                                uint32_t ksb = ts_node_start_byte(keyNode);
                                uint32_t keb = ts_node_end_byte(keyNode);
                                if (keb >= ksb + 2 && keb <= source_len &&
                                        (source[ksb] == '\'' || source[ksb] == '"' || source[ksb] == '`')) {
                                    ksb++;
                                    keb--;
                                }
                                if (ksb < keb && keb <= source_len) {
                                    uint32_t klen = keb - ksb;
                                    if (klen > 0 && pos + klen + 2 < sizeof(shapeBuf)) {
                                        if (hasKey) shapeBuf[pos++] = ',';
                                        memcpy(shapeBuf + pos, source + ksb, klen);
                                        pos += klen;
                                        hasKey = true;
                                    }
                                }
                            }
                            if (hasKey) {
                                shapeBuf[pos] = '\0';
                                return (*env)->NewStringUTF(env, shapeBuf);
                            }
                        } else {
                            jstring innerHint = infer_js_value_type_hint(env, source, source_len, arg0);
                            if (innerHint) {
                                const char *innerUtf = (*env)->GetStringUTFChars(env, innerHint, NULL);
                                if (innerUtf && innerUtf[0] != '\0') {
                                    char pBuf[512];
                                    snprintf(pBuf, sizeof(pBuf), "@PROMISE_OF_TS:%s", innerUtf);
                                    (*env)->ReleaseStringUTFChars(env, innerHint, innerUtf);
                                    (*env)->DeleteLocalRef(env, innerHint);
                                    return (*env)->NewStringUTF(env, pBuf);
                                }
                                if (innerUtf) (*env)->ReleaseStringUTFChars(env, innerHint, innerUtf);
                                (*env)->DeleteLocalRef(env, innerHint);
                            }
                        }
                    }
                    return (*env)->NewStringUTF(env, "@PROMISE");
                } else if (flen >= 10 && memcmp(source + fsb, "Promise.", 8) == 0) {
                    return (*env)->NewStringUTF(env, "@PROMISE");
                }
            }
        }
    } else if (strcmp(vt, "parenthesized_expression") == 0 && ts_node_named_child_count(val_node) > 0) {
        return infer_js_value_type_hint(env, source, source_len, ts_node_named_child(val_node, 0));
    }
    return NULL;
}

static void append_csv_key(char *csvBuf, size_t csvCap, const char *key) {
    if (!csvBuf || csvCap == 0 || !key || key[0] == '\0') return;
    size_t cur = strlen(csvBuf);
    size_t klen = strlen(key);
    if (cur + klen + 2 >= csvCap) return;
    if (cur > 0) csvBuf[cur++] = ',';
    memcpy(csvBuf + cur, key, klen);
    csvBuf[cur + klen] = '\0';
}

static void emit_object_pattern_destructure(
        JNIEnv *env,
        jobject targetTree,
        jmethodID midAddNode,
        const uint8_t *source,
        uint32_t source_len,
        const int *u8_to_u16,
        bool is_ascii,
        TSNode patNode,
        int destructure_id,
        const char *prop_prefix,
        int extra_flag,
        int emit_type,
        int depth) {
    if (ts_node_is_null(patNode) || depth > 8 || !source) return;
    char excludedKeys[512] = {0};
    uint32_t cc = ts_node_named_child_count(patNode);
    for (uint32_t ci = 0; ci < cc; ci++) {
        TSNode child = ts_node_named_child(patNode, ci);
        if (ts_node_is_null(child)) continue;
        const char *ct = ts_node_type(child);
        if (!ct) continue;

        if (strcmp(ct, "shorthand_property_identifier_pattern") == 0
                || strcmp(ct, "shorthand_property_identifier") == 0
                || strcmp(ct, "identifier") == 0) {
            uint32_t sb = ts_node_start_byte(child);
            uint32_t eb = ts_node_end_byte(child);
            if (sb >= eb || eb > source_len) continue;
            uint32_t len = eb - sb;
            char keyBuf[256];
            if (len >= sizeof(keyBuf)) len = sizeof(keyBuf) - 1;
            memcpy(keyBuf, source + sb, len);
            keyBuf[len] = '\0';
            append_csv_key(excludedKeys, sizeof(excludedKeys), keyBuf);

            char annBuf[320];
            if (prop_prefix && prop_prefix[0] != '\0') {
                snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s.%s", prop_prefix, keyBuf);
            } else {
                snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s", keyBuf);
            }
            jstring j_var = (*env)->NewStringUTF(env, keyBuf);
            jstring j_ann = (*env)->NewStringUTF(env, annBuf);
            int s16 = utf8_to_utf16((int)sb, u8_to_u16, is_ascii, source_len);
            int e16 = utf8_to_utf16((int)eb, u8_to_u16, is_ascii, source_len);
            (*env)->CallIntMethod(env, targetTree, midAddNode,
                    emit_type, s16, e16, destructure_id, j_var, j_ann, extra_flag);
            if (j_var) (*env)->DeleteLocalRef(env, j_var);
            if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        } else if (strcmp(ct, "pair_pattern") == 0) {
            TSNode keyNode = ts_node_child_by_field_name(child, "key", 3);
            TSNode valNode = ts_node_child_by_field_name(child, "value", 5);
            if (ts_node_is_null(keyNode) || ts_node_is_null(valNode)) continue;

            uint32_t kb = ts_node_start_byte(keyNode);
            uint32_t ke = ts_node_end_byte(keyNode);
            if (kb >= ke || ke > source_len) continue;
            uint32_t klen = ke - kb;
            char keyBuf[256];
            if (klen >= sizeof(keyBuf)) klen = sizeof(keyBuf) - 1;
            memcpy(keyBuf, source + kb, klen);
            keyBuf[klen] = '\0';
            append_csv_key(excludedKeys, sizeof(excludedKeys), keyBuf);

            char fullKey[320];
            if (prop_prefix && prop_prefix[0] != '\0') {
                snprintf(fullKey, sizeof(fullKey), "%s.%s", prop_prefix, keyBuf);
            } else {
                snprintf(fullKey, sizeof(fullKey), "%s", keyBuf);
            }

            jstring defHint = NULL;
            if (strcmp(ts_node_type(valNode), "assignment_pattern") == 0) {
                TSNode rightNode = ts_node_child_by_field_name(valNode, "right", 5);
                if (!ts_node_is_null(rightNode)) {
                    defHint = infer_js_value_type_hint(env, source, source_len, rightNode);
                }
                TSNode leftNode = ts_node_child_by_field_name(valNode, "left", 4);
                if (!ts_node_is_null(leftNode)) valNode = leftNode;
            }
            const char *vt = ts_node_type(valNode);
            if (vt && strcmp(vt, "object_pattern") == 0) {
                if (defHint) (*env)->DeleteLocalRef(env, defHint);
                emit_object_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                        u8_to_u16, is_ascii, valNode, destructure_id, fullKey, extra_flag, emit_type, depth + 1);
            } else if (vt && (strcmp(vt, "identifier") == 0 || strcmp(vt, "shorthand_property_identifier_pattern") == 0)) {
                char annBuf[512];
                const char *defStr = defHint ? (*env)->GetStringUTFChars(env, defHint, NULL) : NULL;
                if (defStr && defStr[0] != '\0') {
                    snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s|%s", fullKey, defStr);
                } else {
                    snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s", fullKey);
                }
                if (defStr) (*env)->ReleaseStringUTFChars(env, defHint, defStr);
                if (defHint) (*env)->DeleteLocalRef(env, defHint);
                jstring j_var = extract_node_string(env, source, source_len, valNode);
                jstring j_ann = (*env)->NewStringUTF(env, annBuf);
                int s16 = utf8_to_utf16((int)ts_node_start_byte(valNode), u8_to_u16, is_ascii, source_len);
                int e16 = utf8_to_utf16((int)ts_node_end_byte(valNode), u8_to_u16, is_ascii, source_len);
                (*env)->CallIntMethod(env, targetTree, midAddNode,
                        emit_type, s16, e16, destructure_id, j_var, j_ann, extra_flag);
                if (j_var) (*env)->DeleteLocalRef(env, j_var);
                if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            } else if (defHint) {
                (*env)->DeleteLocalRef(env, defHint);
            }
        } else if (strcmp(ct, "object_assignment_pattern") == 0 && ts_node_named_child_count(child) > 0) {
            TSNode leftNode = ts_node_child_by_field_name(child, "left", 4);
            if (ts_node_is_null(leftNode)) leftNode = ts_node_named_child(child, 0);
            TSNode rightNode = ts_node_child_by_field_name(child, "right", 5);
            if (ts_node_is_null(rightNode) && ts_node_named_child_count(child) > 1) {
                rightNode = ts_node_named_child(child, 1);
            }
            if (!ts_node_is_null(leftNode) && (strcmp(ts_node_type(leftNode), "shorthand_property_identifier_pattern") == 0
                    || strcmp(ts_node_type(leftNode), "identifier") == 0)) {
                char keyBuf[256];
                uint32_t sb = ts_node_start_byte(leftNode);
                uint32_t eb = ts_node_end_byte(leftNode);
                if (sb < eb && eb <= source_len) {
                    uint32_t len = eb - sb;
                    if (len >= sizeof(keyBuf)) len = sizeof(keyBuf) - 1;
                    memcpy(keyBuf, source + sb, len);
                    keyBuf[len] = '\0';
                    append_csv_key(excludedKeys, sizeof(excludedKeys), keyBuf);

                    jstring defHint = !ts_node_is_null(rightNode)
                            ? infer_js_value_type_hint(env, source, source_len, rightNode)
                            : NULL;
                    const char *defStr = defHint ? (*env)->GetStringUTFChars(env, defHint, NULL) : NULL;
                    char annBuf[512];
                    if (prop_prefix && prop_prefix[0] != '\0') {
                        if (defStr && defStr[0] != '\0') {
                            snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s.%s|%s", prop_prefix, keyBuf, defStr);
                        } else {
                            snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s.%s", prop_prefix, keyBuf);
                        }
                    } else {
                        if (defStr && defStr[0] != '\0') {
                            snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s|%s", keyBuf, defStr);
                        } else {
                            snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_PROP:%s", keyBuf);
                        }
                    }
                    if (defStr) (*env)->ReleaseStringUTFChars(env, defHint, defStr);
                    if (defHint) (*env)->DeleteLocalRef(env, defHint);
                    jstring j_var = (*env)->NewStringUTF(env, keyBuf);
                    jstring j_ann = (*env)->NewStringUTF(env, annBuf);
                    int s16 = utf8_to_utf16((int)sb, u8_to_u16, is_ascii, source_len);
                    int e16 = utf8_to_utf16((int)eb, u8_to_u16, is_ascii, source_len);
                    (*env)->CallIntMethod(env, targetTree, midAddNode,
                            emit_type, s16, e16, destructure_id, j_var, j_ann, extra_flag);
                    if (j_var) (*env)->DeleteLocalRef(env, j_var);
                    if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
                    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                }
            }
        } else if ((strcmp(ct, "rest_property") == 0 || strcmp(ct, "rest_pattern") == 0)
                && ts_node_named_child_count(child) > 0) {
            TSNode restId = ts_node_named_child(child, 0);
            const char *rt = !ts_node_is_null(restId) ? ts_node_type(restId) : NULL;
            if (rt && strcmp(rt, "identifier") == 0) {
                char annBuf[600];
                snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_REST:%s", excludedKeys);
                jstring j_var = extract_node_string(env, source, source_len, restId);
                jstring j_ann = (*env)->NewStringUTF(env, annBuf);
                int s16 = utf8_to_utf16((int)ts_node_start_byte(restId), u8_to_u16, is_ascii, source_len);
                int e16 = utf8_to_utf16((int)ts_node_end_byte(restId), u8_to_u16, is_ascii, source_len);
                (*env)->CallIntMethod(env, targetTree, midAddNode,
                        emit_type, s16, e16, destructure_id, j_var, j_ann, extra_flag | FLAG_REST);
                if (j_var) (*env)->DeleteLocalRef(env, j_var);
                if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            }
        }
    }
}

static void emit_array_pattern_destructure(
        JNIEnv *env,
        jobject targetTree,
        jmethodID midAddNode,
        const uint8_t *source,
        uint32_t source_len,
        const int *u8_to_u16,
        bool is_ascii,
        TSNode patNode,
        int destructure_id,
        int extra_flag,
        int emit_type) {
    if (ts_node_is_null(patNode) || !source) return;
    uint32_t cc = ts_node_child_count(patNode);
    int elemIndex = 0;
    for (uint32_t ci = 0; ci < cc; ci++) {
        TSNode ch = ts_node_child(patNode, ci);
        if (ts_node_is_null(ch)) continue;
        const char *ct = ts_node_type(ch);
        if (!ct) continue;
        if (!ts_node_is_named(ch)) {
            if (strcmp(ct, ",") == 0) {
                elemIndex++;
            }
            continue;
        }
        TSNode target = ch;
        int itemExtra = extra_flag;
        bool isRest = false;
        if (strcmp(ct, "assignment_pattern") == 0) {
            TSNode aLeft = ts_node_child_by_field_name(ch, "left", 4);
            if (!ts_node_is_null(aLeft)) target = aLeft;
        } else if (strcmp(ct, "rest_pattern") == 0) {
            itemExtra |= FLAG_REST;
            isRest = true;
            if (ts_node_named_child_count(ch) > 0) {
                target = ts_node_named_child(ch, 0);
            }
        }
        const char *tt = ts_node_type(target);
        if (tt && strcmp(tt, "identifier") == 0) {
            char annBuf[64];
            if (emit_type == N_VAR_DECL) {
                if (isRest) {
                    snprintf(annBuf, sizeof(annBuf), "@ARRAY_REST:%d:", elemIndex);
                } else {
                    snprintf(annBuf, sizeof(annBuf), "@ARRAY_DESTRUCTURE:%d:", elemIndex);
                }
            } else {
                snprintf(annBuf, sizeof(annBuf), "@DESTRUCTURE_INDEX:%d", elemIndex);
            }
            jstring j_var = extract_node_string(env, source, source_len, target);
            jstring j_ann = (*env)->NewStringUTF(env, annBuf);
            int s16 = utf8_to_utf16((int)ts_node_start_byte(target), u8_to_u16, is_ascii, source_len);
            int e16 = utf8_to_utf16((int)ts_node_end_byte(target), u8_to_u16, is_ascii, source_len);
            (*env)->CallIntMethod(env, targetTree, midAddNode,
                    emit_type, s16, e16, destructure_id, j_var, j_ann, itemExtra);
            if (j_var) (*env)->DeleteLocalRef(env, j_var);
            if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        }
    }
}

static void emit_loop_var_decl(
        JNIEnv *env,
        jobject targetTree,
        jmethodID midAddNode,
        const uint8_t *source,
        uint32_t source_len,
        const int *u8_to_u16,
        bool is_ascii,
        TSNode varNode,
        int parent_id,
        const char *type_ann,
        int extra_flag) {
    if (ts_node_is_null(varNode) || !source || !type_ann) return;
    uint32_t sb = ts_node_start_byte(varNode);
    uint32_t eb = ts_node_end_byte(varNode);
    if (sb >= eb || eb > source_len) return;
    jstring j_var = extract_node_string(env, source, source_len, varNode);
    jstring j_ann = (*env)->NewStringUTF(env, type_ann);
    int s16 = utf8_to_utf16((int)sb, u8_to_u16, is_ascii, source_len);
    int e16 = utf8_to_utf16((int)eb, u8_to_u16, is_ascii, source_len);
    (*env)->CallIntMethod(env, targetTree, midAddNode,
            N_VAR_DECL, s16, e16, parent_id, j_var, j_ann, extra_flag);
    if (j_var) (*env)->DeleteLocalRef(env, j_var);
    if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static void extract_trimmed_expr_slice(
        const uint8_t *source,
        uint32_t source_len,
        TSNode exprNode,
        char *outBuf,
        size_t outCap) {
    if (!outBuf || outCap == 0) return;
    outBuf[0] = '\0';
    if (!source || ts_node_is_null(exprNode)) return;
    uint32_t sb = ts_node_start_byte(exprNode);
    uint32_t eb = ts_node_end_byte(exprNode);
    if (sb >= eb || eb > source_len) return;

    while (sb < eb && (source[sb] == ' ' || source[sb] == '\t' || source[sb] == '\r' || source[sb] == '\n')) sb++;
    while (eb > sb && (source[eb - 1] == ' ' || source[eb - 1] == '\t' || source[eb - 1] == '\r' || source[eb - 1] == '\n')) eb--;

    /* Strip matching outer parentheses only when they wrap the entire expression. */
    while (eb - sb >= 2 && source[sb] == '(' && source[eb - 1] == ')') {
        int depth = 0;
        bool wraps_all = true;
        for (uint32_t k = sb; k < eb; k++) {
            if (source[k] == '(') depth++;
            else if (source[k] == ')') {
                depth--;
                if (depth == 0 && k < eb - 1) {
                    wraps_all = false;
                    break;
                }
            }
        }
        if (!wraps_all || depth != 0) break;
        sb++;
        eb--;
        while (sb < eb && (source[sb] == ' ' || source[sb] == '\t' || source[sb] == '\r' || source[sb] == '\n')) sb++;
        while (eb > sb && (source[eb - 1] == ' ' || source[eb - 1] == '\t' || source[eb - 1] == '\r' || source[eb - 1] == '\n')) eb--;
    }

    uint32_t len = eb - sb;
    if (len >= outCap) len = (uint32_t)(outCap - 1);
    memcpy(outBuf, source + sb, len);
    outBuf[len] = '\0';
}

static bool emit_for_of_destructure(
        JNIEnv *env,
        jobject targetTree,
        jmethodID midAddNode,
        const uint8_t *source,
        uint32_t source_len,
        const int *u8_to_u16,
        bool is_ascii,
        TSNode leftNode,
        int for_id,
        const char *elemTag) {
    if (ts_node_is_null(leftNode) || !source || !elemTag) return false;
    const char *lt = ts_node_type(leftNode);
    if (!lt) return false;

    if (strcmp(lt, "array_pattern") == 0) {
        uint32_t cc = ts_node_child_count(leftNode);
        int elemIndex = 0;
        for (uint32_t ci = 0; ci < cc; ci++) {
            TSNode ch = ts_node_child(leftNode, ci);
            if (ts_node_is_null(ch)) continue;
            const char *ct = ts_node_type(ch);
            if (!ct) continue;
            if (!ts_node_is_named(ch)) {
                if (strcmp(ct, ",") == 0) {
                    elemIndex++;
                }
                continue;
            }
            TSNode target = ch;
            if (strcmp(ct, "assignment_pattern") == 0) {
                TSNode aLeft = ts_node_child_by_field_name(ch, "left", 4);
                if (!ts_node_is_null(aLeft)) target = aLeft;
            }
            const char *tt = ts_node_type(target);
            if (tt && strcmp(tt, "identifier") == 0) {
                char annBuf[384];
                snprintf(annBuf, sizeof(annBuf), "@TUPLE_ELEM:%d:%s", elemIndex, elemTag);
                emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                        u8_to_u16, is_ascii, target, for_id, annBuf, FLAG_CONST);
            }
        }
        return true;
    }

    if (strcmp(lt, "object_pattern") == 0) {
        uint32_t ncc = ts_node_named_child_count(leftNode);
        for (uint32_t ci = 0; ci < ncc; ci++) {
            TSNode ch = ts_node_named_child(leftNode, ci);
            if (ts_node_is_null(ch)) continue;
            const char *ct = ts_node_type(ch);
            if (!ct) continue;

            if (strcmp(ct, "shorthand_property_identifier_pattern") == 0
                    || strcmp(ct, "shorthand_property_identifier") == 0
                    || strcmp(ct, "identifier") == 0) {
                char propBuf[128];
                extract_trimmed_expr_slice(source, source_len, ch, propBuf, sizeof(propBuf));
                if (propBuf[0] != '\0') {
                    char annBuf[448];
                    snprintf(annBuf, sizeof(annBuf), "@PROP_OF:%s:%s", propBuf, elemTag);
                    emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, ch, for_id, annBuf, FLAG_CONST);
                }
            } else if (strcmp(ct, "pair_pattern") == 0) {
                TSNode keyNode = ts_node_child_by_field_name(ch, "key", 3);
                TSNode valNode = ts_node_child_by_field_name(ch, "value", 5);
                if (ts_node_is_null(keyNode) || ts_node_is_null(valNode)) continue;
                if (strcmp(ts_node_type(valNode), "assignment_pattern") == 0) {
                    TSNode aLeft = ts_node_child_by_field_name(valNode, "left", 4);
                    if (!ts_node_is_null(aLeft)) valNode = aLeft;
                }
                const char *vt = ts_node_type(valNode);
                if (vt && (strcmp(vt, "identifier") == 0 || strcmp(vt, "shorthand_property_identifier_pattern") == 0)) {
                    char propBuf[128];
                    extract_trimmed_expr_slice(source, source_len, keyNode, propBuf, sizeof(propBuf));
                    if (propBuf[0] != '\0') {
                        char annBuf[448];
                        snprintf(annBuf, sizeof(annBuf), "@PROP_OF:%s:%s", propBuf, elemTag);
                        emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                u8_to_u16, is_ascii, valNode, for_id, annBuf, FLAG_CONST);
                    }
                }
            } else if (strcmp(ct, "object_assignment_pattern") == 0) {
                TSNode aLeft = ts_node_child_by_field_name(ch, "left", 4);
                if (ts_node_is_null(aLeft) && ts_node_named_child_count(ch) > 0) {
                    aLeft = ts_node_named_child(ch, 0);
                }
                const char *at = !ts_node_is_null(aLeft) ? ts_node_type(aLeft) : NULL;
                if (at && (strcmp(at, "shorthand_property_identifier_pattern") == 0 || strcmp(at, "identifier") == 0)) {
                    char propBuf[128];
                    extract_trimmed_expr_slice(source, source_len, aLeft, propBuf, sizeof(propBuf));
                    if (propBuf[0] != '\0') {
                        char annBuf[448];
                        snprintf(annBuf, sizeof(annBuf), "@PROP_OF:%s:%s", propBuf, elemTag);
                        emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                u8_to_u16, is_ascii, aLeft, for_id, annBuf, FLAG_CONST);
                    }
                }
            }
        }
        return true;
    }

    return false;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeFlattenToSyntaxTree(
        JNIEnv *env, jclass clazz, jlong treePtr, jobject targetTree) {
    (void)clazz;
    if (treePtr == 0 || !targetTree) return;
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return;
    if (!vtree->tree) {
        release_tree(vtree);
        return;
    }

    TraversalFrame *stack = NULL;
    int *u8_to_u16 = NULL;

    jclass treeClass = (*env)->GetObjectClass(env, targetTree);
    jmethodID midReset = (*env)->GetMethodID(env, treeClass, "reset", "()V");
    jmethodID midAddNode = (*env)->GetMethodID(env, treeClass, "addNode", "(IIIILjava/lang/String;Ljava/lang/String;I)I");
    if (!midAddNode) goto cleanup;

    if (midReset) {
        (*env)->CallVoidMethod(env, targetTree, midReset);
    }

    const uint8_t *source = vtree->utf8_copy;
    uint32_t source_len = vtree->utf8_len;

    bool is_ascii = false;
    u8_to_u16 = (source && source_len > 0) ? build_utf8_to_utf16_map(source, source_len, &is_ascii) : NULL;

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) {
        goto cleanup;
    }

    int stack_capacity = 256;
    int stack_top = 0;
    stack = (TraversalFrame *)malloc(stack_capacity * sizeof(TraversalFrame));
    if (!stack) {
        goto cleanup;
    }

    stack[stack_top].node = root;
    stack[stack_top].parent_java_id = 0;
    stack[stack_top].inherited_flag = FLAG_NONE;
    stack_top++;

    while (stack_top > 0) {
        stack_top--;
        TraversalFrame current = stack[stack_top];
        TSNode node = current.node;
        int parent_id = current.parent_java_id;
        int inherited_flag = current.inherited_flag;

        const char *type_name = ts_node_type(node);
        int target_type = N_NONE;
        int target_extra = FLAG_NONE;
        int next_inherited_flag = inherited_flag;
        jstring j_name = NULL;
        jstring j_type_ann = NULL;
        bool custom_children_pushed = false;

        if (strcmp(type_name, "function_declaration") == 0 ||
            strcmp(type_name, "function_expression") == 0 ||
            strcmp(type_name, "generator_function") == 0 ||
            strcmp(type_name, "generator_function_declaration") == 0 ||
            strcmp(type_name, "function_signature") == 0) {
            target_type = N_FUNC_DECL;
            uint32_t fcc = ts_node_child_count(node);
            for (uint32_t ci = 0; ci < fcc; ci++) {
                const char *ct = ts_node_type(ts_node_child(node, ci));
                if (ct && strcmp(ct, "async") == 0) {
                    target_extra |= FLAG_ASYNC;
                    break;
                }
            }
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode ret_node = ts_node_child_by_field_name(node, "return_type", 11);
            if (!ts_node_is_null(ret_node)) {
                j_type_ann = extract_node_string(env, source, source_len, ret_node);
            }
        } else if (strcmp(type_name, "arrow_function") == 0) {
            target_type = N_ARROW_FUNC;
            uint32_t acc = ts_node_child_count(node);
            for (uint32_t ci = 0; ci < acc; ci++) {
                const char *ct = ts_node_type(ts_node_child(node, ci));
                if (ct && strcmp(ct, "async") == 0) {
                    target_extra |= FLAG_ASYNC;
                    break;
                }
            }
            TSNode ret_node = ts_node_child_by_field_name(node, "return_type", 11);
            if (!ts_node_is_null(ret_node)) {
                j_type_ann = extract_node_string(env, source, source_len, ret_node);
            }
        } else if (strcmp(type_name, "class_declaration") == 0 ||
                   strcmp(type_name, "abstract_class_declaration") == 0 ||
                   strcmp(type_name, "class") == 0) {
            target_type = N_CLASS_DECL;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            uint32_t cc = ts_node_child_count(node);
            for (uint32_t ci = 0; ci < cc; ci++) {
                TSNode ch = ts_node_child(node, ci);
                const char *cht = ts_node_type(ch);
                if (strcmp(cht, "class_heritage") == 0) {
                    uint32_t hcc = ts_node_child_count(ch);
                    for (uint32_t hi = 0; hi < hcc; hi++) {
                        TSNode hch = ts_node_child(ch, hi);
                        const char *ht = ts_node_type(hch);
                        if (strcmp(ht, "identifier") == 0 || strcmp(ht, "member_expression") == 0) {
                            j_type_ann = extract_node_string(env, source, source_len, hch);
                            break;
                        }
                    }
                    break;
                }
            }
            if (j_type_ann == NULL) {
                TSNode type_params = ts_node_child_by_field_name(node, "type_parameters", 15);
                if (!ts_node_is_null(type_params)) {
                    j_type_ann = extract_node_string(env, source, source_len, type_params);
                }
            }
        } else if (strcmp(type_name, "method_definition") == 0) {
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            uint32_t child_count = ts_node_child_count(node);
            for (uint32_t ci = 0; ci < child_count; ci++) {
                const char *ct = ts_node_type(ts_node_child(node, ci));
                if (strcmp(ct, "static") == 0) {
                    target_extra |= FLAG_STATIC;
                    break;
                }
            }
            if (child_count > 0 && strcmp(ts_node_type(ts_node_child(node, 0)), "get") == 0) {
                target_type = N_GETTER;
            } else if (child_count > 0 && strcmp(ts_node_type(ts_node_child(node, 0)), "set") == 0) {
                target_type = N_SETTER;
            } else {
                target_type = N_METHOD;
            }
            TSNode ret_node = ts_node_child_by_field_name(node, "return_type", 11);
            if (!ts_node_is_null(ret_node)) {
                j_type_ann = extract_node_string(env, source, source_len, ret_node);
            }
        } else if (strcmp(type_name, "field_definition") == 0 ||
                   strcmp(type_name, "public_field_definition") == 0 ||
                   strcmp(type_name, "class_field") == 0 ||
                   strcmp(type_name, "property_signature") == 0) {
            target_type = N_PROPERTY;
            uint32_t child_count = ts_node_child_count(node);
            for (uint32_t ci = 0; ci < child_count; ci++) {
                const char *ct = ts_node_type(ts_node_child(node, ci));
                if (strcmp(ct, "static") == 0) {
                    target_extra |= FLAG_STATIC;
                    break;
                }
            }
            TSNode name_node = ts_node_child_by_field_name(node, "property", 8);
            if (ts_node_is_null(name_node)) {
                name_node = ts_node_child_by_field_name(node, "name", 4);
            }
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode type_node = ts_node_child_by_field_name(node, "type", 4);
            if (!ts_node_is_null(type_node)) {
                j_type_ann = extract_node_string(env, source, source_len, type_node);
            } else {
                TSNode val_node = ts_node_child_by_field_name(node, "value", 5);
                j_type_ann = infer_js_value_type_hint(env, source, source_len, val_node);
            }
        } else if (strcmp(type_name, "method_signature") == 0 ||
                   strcmp(type_name, "abstract_method_signature") == 0) {
            target_type = N_METHOD;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode ret_node = ts_node_child_by_field_name(node, "return_type", 11);
            if (!ts_node_is_null(ret_node)) {
                j_type_ann = extract_node_string(env, source, source_len, ret_node);
            }
        } else if (strcmp(type_name, "lexical_declaration") == 0) {
            uint32_t child_count = ts_node_child_count(node);
            if (child_count > 0) {
                const char *kw = ts_node_type(ts_node_child(node, 0));
                if (strcmp(kw, "const") == 0) next_inherited_flag = FLAG_CONST;
                else if (strcmp(kw, "let") == 0) next_inherited_flag = FLAG_LET;
            }
        } else if (strcmp(type_name, "variable_declaration") == 0) {
            next_inherited_flag = FLAG_VAR;
        } else if (strcmp(type_name, "variable_declarator") == 0) {
            target_type = N_VAR_DECL;
            target_extra = (inherited_flag != FLAG_NONE) ? inherited_flag : FLAG_VAR;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            TSNode val_node = ts_node_child_by_field_name(node, "value", 5);
            if (!ts_node_is_null(name_node) && (strcmp(ts_node_type(name_node), "object_pattern") == 0
                    || strcmp(ts_node_type(name_node), "array_pattern") == 0)) {
                bool is_obj_pat = strcmp(ts_node_type(name_node), "object_pattern") == 0;
                j_name = (*env)->NewStringUTF(env, "{destructure}");
                int sb16 = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
                int eb16 = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
                int destruct_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_VAR_DECL, sb16, eb16, parent_id, j_name, NULL, target_extra);
                if (j_name) {
                    (*env)->DeleteLocalRef(env, j_name);
                    j_name = NULL;
                }
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);

                // Push RHS child first so resolveDestructuredType locates RHS expression under {destructure}
                if (!ts_node_is_null(val_node)) {
                    if (strcmp(ts_node_type(val_node), "object") == 0) {
                        if (stack_top + 1 >= stack_capacity) {
                            stack_capacity *= 2;
                            TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                            if (!new_stack) goto cleanup;
                            stack = new_stack;
                        }
                        stack[stack_top].node = val_node;
                        stack[stack_top].parent_java_id = destruct_id;
                        stack[stack_top].inherited_flag = inherited_flag;
                        stack_top++;
                    } else {
                        jstring rhs_text = extract_node_string(env, source, source_len, val_node);
                        jstring rhs_hint = infer_js_value_type_hint(env, source, source_len, val_node);
                        int rsb16 = utf8_to_utf16((int)ts_node_start_byte(val_node), u8_to_u16, is_ascii, source_len);
                        int reb16 = utf8_to_utf16((int)ts_node_end_byte(val_node), u8_to_u16, is_ascii, source_len);
                        (*env)->CallIntMethod(env, targetTree, midAddNode,
                                N_STATEMENT, rsb16, reb16, destruct_id, rhs_text, rhs_hint, FLAG_NONE);
                        if (rhs_text) (*env)->DeleteLocalRef(env, rhs_text);
                        if (rhs_hint) (*env)->DeleteLocalRef(env, rhs_hint);
                        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                    }
                }
                if (is_obj_pat) {
                    emit_object_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, name_node, destruct_id, "", target_extra, N_VAR_DECL, 0);
                } else {
                    emit_array_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, name_node, destruct_id, target_extra, N_VAR_DECL);
                }
                custom_children_pushed = true;
                target_type = N_NONE;
            } else {
                if (!ts_node_is_null(name_node)) {
                    j_name = extract_node_string(env, source, source_len, name_node);
                }
                TSNode type_node = ts_node_child_by_field_name(node, "type", 4);
                if (ts_node_is_null(type_node)) {
                    uint32_t vc_count = ts_node_child_count(node);
                    for (uint32_t ci = 0; ci < vc_count; ci++) {
                        TSNode vc = ts_node_child(node, ci);
                        if (strcmp(ts_node_type(vc), "type_annotation") == 0) {
                            type_node = vc;
                            break;
                        }
                    }
                }
                if (!ts_node_is_null(type_node)) {
                    j_type_ann = extract_node_string(env, source, source_len, type_node);
                } else {
                    j_type_ann = infer_js_value_type_hint(env, source, source_len, val_node);
                }
            }
        } else if (strcmp(type_name, "required_parameter") == 0 ||
                   strcmp(type_name, "optional_parameter") == 0 ||
                   strcmp(type_name, "rest_pattern") == 0) {
            target_type = N_PARAM;
            if (strcmp(type_name, "rest_pattern") == 0) target_extra = FLAG_REST;
            if (strcmp(type_name, "optional_parameter") == 0) target_extra |= FLAG_DEFAULT;
            TSNode default_val = ts_node_child_by_field_name(node, "value", 5);
            if (!ts_node_is_null(default_val)) {
                target_extra |= FLAG_DEFAULT;
            }
            uint32_t pcc = ts_node_child_count(node);
            for (uint32_t pci = 0; pci < pcc; pci++) {
                const char *pct = ts_node_type(ts_node_child(node, pci));
                if (pct && (strcmp(pct, "accessibility_modifier") == 0 || strcmp(pct, "readonly") == 0)) {
                    target_extra |= FLAG_PARAM_PROP;
                    break;
                }
            }
            TSNode pattern_node = ts_node_child_by_field_name(node, "pattern", 7);
            TSNode type_node = ts_node_child_by_field_name(node, "type", 4);
            if (!ts_node_is_null(type_node)) {
                j_type_ann = extract_node_string(env, source, source_len, type_node);
            }
            const char *pat_t = !ts_node_is_null(pattern_node) ? ts_node_type(pattern_node) : NULL;
            if (pat_t && (strcmp(pat_t, "object_pattern") == 0 || strcmp(pat_t, "array_pattern") == 0)) {
                const char *container_label = (strcmp(pat_t, "object_pattern") == 0) ? "{destructure}" : "[destructure]";
                jstring j_cont = (*env)->NewStringUTF(env, container_label);
                int psb = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
                int peb = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
                int param_destruct_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_PARAM, psb, peb, parent_id, j_cont, j_type_ann, target_extra);
                if (j_cont) (*env)->DeleteLocalRef(env, j_cont);
                if (j_type_ann) {
                    (*env)->DeleteLocalRef(env, j_type_ann);
                    j_type_ann = NULL;
                }
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                if (strcmp(pat_t, "object_pattern") == 0) {
                    emit_object_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, pattern_node, param_destruct_id, "", target_extra, N_PARAM, 0);
                } else {
                    emit_array_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, pattern_node, param_destruct_id, target_extra, N_PARAM);
                }
                custom_children_pushed = true;
                target_type = N_NONE;
            } else if (pat_t && strcmp(pat_t, "rest_pattern") == 0) {
                target_extra |= FLAG_REST;
                if (ts_node_named_child_count(pattern_node) > 0) {
                    TSNode innerId = ts_node_named_child(pattern_node, 0);
                    j_name = extract_node_string(env, source, source_len, innerId);
                } else {
                    j_name = extract_node_string(env, source, source_len, pattern_node);
                }
                custom_children_pushed = true;
            } else {
                if (!ts_node_is_null(pattern_node)) {
                    j_name = extract_node_string(env, source, source_len, pattern_node);
                } else {
                    TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
                    if (!ts_node_is_null(name_node)) {
                        j_name = extract_node_string(env, source, source_len, name_node);
                    }
                }
            }
        } else if (strcmp(type_name, "assignment_pattern") == 0) {
            TSNode pnode = ts_node_parent(node);
            if (!ts_node_is_null(pnode) && strcmp(ts_node_type(pnode), "formal_parameters") == 0) {
                target_type = N_PARAM;
                target_extra = FLAG_DEFAULT;
                TSNode left_node = ts_node_child_by_field_name(node, "left", 4);
                if (!ts_node_is_null(left_node) && strcmp(ts_node_type(left_node), "identifier") == 0) {
                    j_name = extract_node_string(env, source, source_len, left_node);
                }
                TSNode right_node = ts_node_child_by_field_name(node, "right", 5);
                j_type_ann = infer_js_value_type_hint(env, source, source_len, right_node);
            }
        } else if (strcmp(type_name, "statement_block") == 0) {
            target_type = N_BLOCK;
        } else if (strcmp(type_name, "import_statement") == 0) {
            TSNode src_node = ts_node_child_by_field_name(node, "source", 6);
            char modBuf[512] = {0};
            if (!ts_node_is_null(src_node) && source) {
                uint32_t ssb = ts_node_start_byte(src_node);
                uint32_t seb = ts_node_end_byte(src_node);
                if (seb >= ssb + 2 && seb <= source_len &&
                        (source[ssb] == '\'' || source[ssb] == '"' || source[ssb] == '`')) {
                    ssb++;
                    seb--;
                }
                if (seb > ssb && seb <= source_len) {
                    uint32_t mlen = seb - ssb;
                    if (mlen >= sizeof(modBuf)) mlen = sizeof(modBuf) - 1;
                    memcpy(modBuf, source + ssb, mlen);
                    modBuf[mlen] = '\0';
                }
            }
            jstring j_mod = (modBuf[0] != '\0') ? (*env)->NewStringUTF(env, modBuf) : NULL;
            int sb16 = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
            int eb16 = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
            int imp_id = (*env)->CallIntMethod(
                    env, targetTree, midAddNode,
                    N_IMPORT, sb16, eb16, parent_id, j_mod, NULL, FLAG_NONE);
            if (j_mod) (*env)->DeleteLocalRef(env, j_mod);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);

            if (modBuf[0] != '\0' && source) {
                uint32_t icc = ts_node_child_count(node);
                for (uint32_t i = 0; i < icc; i++) {
                    TSNode clause = ts_node_child(node, i);
                    const char *ct = ts_node_type(clause);
                    if (!ct || strcmp(ct, "import_clause") != 0) continue;
                    uint32_t ccc = ts_node_named_child_count(clause);
                    for (uint32_t j = 0; j < ccc; j++) {
                        TSNode item = ts_node_named_child(clause, j);
                        const char *it = ts_node_type(item);
                        if (!it) continue;
                        if (strcmp(it, "identifier") == 0) {
                            jstring j_loc = extract_node_string(env, source, source_len, item);
                            char annBuf[600];
                            snprintf(annBuf, sizeof(annBuf), "@IMPORT:%s:default", modBuf);
                            jstring j_ann = (*env)->NewStringUTF(env, annBuf);
                            int cs = utf8_to_utf16((int)ts_node_start_byte(item), u8_to_u16, is_ascii, source_len);
                            int ce = utf8_to_utf16((int)ts_node_end_byte(item), u8_to_u16, is_ascii, source_len);
                            (*env)->CallIntMethod(env, targetTree, midAddNode,
                                    N_VAR_DECL, cs, ce, imp_id, j_loc, j_ann, FLAG_CONST);
                            if (j_loc) (*env)->DeleteLocalRef(env, j_loc);
                            if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
                            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                        } else if (strcmp(it, "namespace_import") == 0) {
                            uint32_t ncc = ts_node_named_child_count(item);
                            for (uint32_t k = 0; k < ncc; k++) {
                                TSNode nc = ts_node_named_child(item, k);
                                const char *nct = ts_node_type(nc);
                                if (nct && strcmp(nct, "identifier") == 0) {
                                    jstring j_loc = extract_node_string(env, source, source_len, nc);
                                    char annBuf[600];
                                    snprintf(annBuf, sizeof(annBuf), "@IMPORT:%s:*", modBuf);
                                    jstring j_ann = (*env)->NewStringUTF(env, annBuf);
                                    int cs = utf8_to_utf16((int)ts_node_start_byte(nc), u8_to_u16, is_ascii, source_len);
                                    int ce = utf8_to_utf16((int)ts_node_end_byte(nc), u8_to_u16, is_ascii, source_len);
                                    (*env)->CallIntMethod(env, targetTree, midAddNode,
                                            N_VAR_DECL, cs, ce, imp_id, j_loc, j_ann, FLAG_CONST);
                                    if (j_loc) (*env)->DeleteLocalRef(env, j_loc);
                                    if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
                                    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                                }
                            }
                        } else if (strcmp(it, "named_imports") == 0) {
                            uint32_t nic = ts_node_named_child_count(item);
                            for (uint32_t k = 0; k < nic; k++) {
                                TSNode spec = ts_node_named_child(item, k);
                                const char *st = ts_node_type(spec);
                                if (!st || strcmp(st, "import_specifier") != 0) continue;
                                TSNode name_n = ts_node_child_by_field_name(spec, "name", 4);
                                TSNode alias_n = ts_node_child_by_field_name(spec, "alias", 5);
                                TSNode local_n = !ts_node_is_null(alias_n) ? alias_n : name_n;
                                if (!ts_node_is_null(name_n) && !ts_node_is_null(local_n)) {
                                    uint32_t nsb = ts_node_start_byte(name_n);
                                    uint32_t neb = ts_node_end_byte(name_n);
                                    char expBuf[256] = {0};
                                    if (nsb < neb && neb <= source_len) {
                                        uint32_t elen = neb - nsb;
                                        if (elen >= sizeof(expBuf)) elen = sizeof(expBuf) - 1;
                                        memcpy(expBuf, source + nsb, elen);
                                        expBuf[elen] = '\0';
                                    }
                                    jstring j_loc = extract_node_string(env, source, source_len, local_n);
                                    char annBuf[800];
                                    snprintf(annBuf, sizeof(annBuf), "@IMPORT:%s:%s", modBuf, expBuf);
                                    jstring j_ann = (*env)->NewStringUTF(env, annBuf);
                                    int cs = utf8_to_utf16((int)ts_node_start_byte(local_n), u8_to_u16, is_ascii, source_len);
                                    int ce = utf8_to_utf16((int)ts_node_end_byte(local_n), u8_to_u16, is_ascii, source_len);
                                    (*env)->CallIntMethod(env, targetTree, midAddNode,
                                            N_VAR_DECL, cs, ce, imp_id, j_loc, j_ann, FLAG_CONST);
                                    if (j_loc) (*env)->DeleteLocalRef(env, j_loc);
                                    if (j_ann) (*env)->DeleteLocalRef(env, j_ann);
                                    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                                }
                            }
                        }
                    }
                }
            }
            custom_children_pushed = true;
            target_type = N_NONE;
        } else if (strcmp(type_name, "export_statement") == 0 ||
                   strcmp(type_name, "export_default_declaration") == 0) {
            target_type = N_EXPORT;
        } else if (strcmp(type_name, "call_expression") == 0 ||
                   strcmp(type_name, "new_expression") == 0) {
            bool is_new_expr = (strcmp(type_name, "new_expression") == 0);
            TSNode fn_node = is_new_expr
                    ? ts_node_child_by_field_name(node, "constructor", 11)
                    : ts_node_child_by_field_name(node, "function", 8);
            if (!ts_node_is_null(fn_node)) {
                j_name = extract_node_string(env, source, source_len, fn_node);
            }
            int call_sb = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
            int call_eb = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
            int call_id = (*env)->CallIntMethod(
                    env, targetTree, midAddNode,
                    N_CALL_EXPR, call_sb, call_eb, parent_id, j_name, NULL, FLAG_NONE);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            if (j_name) {
                (*env)->DeleteLocalRef(env, j_name);
                j_name = NULL;
            }

            TSNode args_node = ts_node_child_by_field_name(node, "arguments", 9);
            if (!ts_node_is_null(args_node)) {
                uint32_t acc = ts_node_named_child_count(args_node);
                int inline_arg_ids[32];
                int *arg_ids = (acc <= 32) ? inline_arg_ids : (int *)malloc(acc * sizeof(int));
                if (arg_ids) {
                    for (uint32_t ai = 0; ai < acc; ai++) {
                        TSNode arg = ts_node_named_child(args_node, ai);
                        const char *arg_t = ts_node_type(arg);
                        if (arg_t && strcmp(arg_t, "comment") == 0) {
                            arg_ids[ai] = 0;
                            continue;
                        }
                        int arg_extra = (arg_t && strcmp(arg_t, "spread_element") == 0) ? FLAG_REST : FLAG_NONE;
                        int asb = utf8_to_utf16((int)ts_node_start_byte(arg), u8_to_u16, is_ascii, source_len);
                        int aeb = utf8_to_utf16((int)ts_node_end_byte(arg), u8_to_u16, is_ascii, source_len);
                        int arg_param_id = (*env)->CallIntMethod(
                                env, targetTree, midAddNode,
                                N_PARAM, asb, aeb, call_id, NULL, NULL, arg_extra);
                        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                        arg_ids[ai] = arg_param_id;
                    }
                    if (stack_top + (int)acc + 16 >= stack_capacity) {
                        stack_capacity = (stack_capacity * 2) + (int)acc + 16;
                        TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                        if (!new_stack) {
                            if (arg_ids != inline_arg_ids) free(arg_ids);
                            goto cleanup;
                        }
                        stack = new_stack;
                    }
                    for (int ai = (int)acc - 1; ai >= 0; ai--) {
                        if (arg_ids[ai] == 0) continue;
                        TSNode arg = ts_node_named_child(args_node, (uint32_t)ai);
                        stack[stack_top].node = arg;
                        stack[stack_top].parent_java_id = arg_ids[ai];
                        stack[stack_top].inherited_flag = FLAG_NONE;
                        stack_top++;
                    }
                    if (arg_ids != inline_arg_ids) free(arg_ids);
                }
            }

            uint32_t call_cc = ts_node_child_count(node);
            if (stack_top + (int)call_cc >= stack_capacity) {
                stack_capacity = (stack_capacity * 2) + (int)call_cc;
                TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                if (!new_stack) goto cleanup;
                stack = new_stack;
            }
            for (int ci = (int)call_cc - 1; ci >= 0; ci--) {
                TSNode c = ts_node_child(node, (uint32_t)ci);
                if (!ts_node_is_null(args_node) && ts_node_eq(c, args_node)) continue;
                stack[stack_top].node = c;
                stack[stack_top].parent_java_id = call_id;
                stack[stack_top].inherited_flag = FLAG_NONE;
                stack_top++;
            }
            custom_children_pushed = true;
            target_type = N_NONE;
        } else if (strcmp(type_name, "member_expression") == 0) {
            target_type = N_MEMBER_EXPR;
            TSNode prop_node = ts_node_child_by_field_name(node, "property", 8);
            if (!ts_node_is_null(prop_node)) {
                j_name = extract_node_string(env, source, source_len, prop_node);
            }
        } else if (strcmp(type_name, "interface_declaration") == 0) {
            target_type = N_INTERFACE;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            uint32_t icc = ts_node_child_count(node);
            for (uint32_t ci = 0; ci < icc; ci++) {
                TSNode ch = ts_node_child(node, ci);
                const char *cht = ts_node_type(ch);
                if (cht && strcmp(cht, "extends_type_clause") == 0) {
                    uint32_t ecc = ts_node_named_child_count(ch);
                    for (uint32_t ei = 0; ei < ecc; ei++) {
                        TSNode ech = ts_node_named_child(ch, ei);
                        const char *et = ts_node_type(ech);
                        if (et && (strcmp(et, "type_identifier") == 0 || strcmp(et, "identifier") == 0)) {
                            j_type_ann = extract_node_string(env, source, source_len, ech);
                            break;
                        }
                    }
                    break;
                }
            }
            if (j_type_ann == NULL) {
                TSNode type_params = ts_node_child_by_field_name(node, "type_parameters", 15);
                if (!ts_node_is_null(type_params)) {
                    j_type_ann = extract_node_string(env, source, source_len, type_params);
                }
            }
        } else if (strcmp(type_name, "type_alias_declaration") == 0) {
            target_type = N_TYPE_ALIAS;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode val_node = ts_node_child_by_field_name(node, "value", 5);
            if (!ts_node_is_null(val_node)) {
                j_type_ann = extract_node_string(env, source, source_len, val_node);
            } else {
                TSNode type_params = ts_node_child_by_field_name(node, "type_parameters", 15);
                if (!ts_node_is_null(type_params)) {
                    j_type_ann = extract_node_string(env, source, source_len, type_params);
                }
            }
        } else if (strcmp(type_name, "enum_declaration") == 0) {
            target_type = N_ENUM;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
        } else if (strcmp(type_name, "object") == 0) {
            target_type = N_OBJECT_LITERAL;
        } else if (strcmp(type_name, "shorthand_property_identifier") == 0) {
            TSNode pnode = ts_node_parent(node);
            if (!ts_node_is_null(pnode) && strcmp(ts_node_type(pnode), "object") == 0) {
                target_type = N_PROPERTY;
                j_name = extract_node_string(env, source, source_len, node);
            }
        } else if (strcmp(type_name, "property_identifier") == 0) {
            TSNode pnode = ts_node_parent(node);
            if (!ts_node_is_null(pnode)) {
                const char *ptype = ts_node_type(pnode);
                if (ptype && strcmp(ptype, "enum_body") == 0) {
                    target_type = N_PROPERTY;
                    j_name = extract_node_string(env, source, source_len, node);
                }
            }
        } else if (strcmp(type_name, "pair") == 0 || strcmp(type_name, "enum_assignment") == 0) {
            target_type = N_PROPERTY;
            TSNode key_node = ts_node_child_by_field_name(node, "key", 3);
            if (!ts_node_is_null(key_node)) {
                j_name = extract_node_string(env, source, source_len, key_node);
            } else {
                TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
                if (!ts_node_is_null(name_node)) {
                    j_name = extract_node_string(env, source, source_len, name_node);
                }
            }
            if (strcmp(type_name, "pair") == 0) {
                TSNode val_node = ts_node_child_by_field_name(node, "value", 5);
                if (!ts_node_is_null(val_node)) {
                    const char *vt = ts_node_type(val_node);
                    if (vt && strcmp(vt, "object") != 0) {
                        j_type_ann = infer_js_value_type_hint(env, source, source_len, val_node);
                    }
                }
            }
        } else if (strcmp(type_name, "for_statement") == 0 ||
                   strcmp(type_name, "for_in_statement") == 0 ||
                   strcmp(type_name, "for_of_statement") == 0) {
            if (strcmp(type_name, "for_in_statement") == 0 || strcmp(type_name, "for_of_statement") == 0) {
                int fsb16 = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
                int feb16 = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
                int for_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_FOR_STMT, fsb16, feb16, parent_id, NULL, NULL, FLAG_NONE);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);

                TSNode op_node = ts_node_child_by_field_name(node, "operator", 8);
                TSNode left_node = ts_node_child_by_field_name(node, "left", 4);
                TSNode right_node = ts_node_child_by_field_name(node, "right", 5);
                bool is_for_of = false;
                bool is_for_in = false;
                if (!ts_node_is_null(op_node) && source) {
                    uint32_t osb = ts_node_start_byte(op_node);
                    uint32_t oeb = ts_node_end_byte(op_node);
                    if (oeb - osb == 2 && oeb <= source_len) {
                        if (memcmp(source + osb, "of", 2) == 0) is_for_of = true;
                        else if (memcmp(source + osb, "in", 2) == 0) is_for_in = true;
                    }
                }
                if (!is_for_of && !is_for_in && strcmp(type_name, "for_of_statement") == 0) {
                    is_for_of = true;
                }

                uint32_t fcc = ts_node_child_count(node);
                bool is_await = false;
                if (is_for_of && !ts_node_is_null(left_node) && source) {
                    uint32_t left_sb = ts_node_start_byte(left_node);
                    for (uint32_t ci = 0; ci < fcc; ci++) {
                        TSNode ch = ts_node_child(node, ci);
                        uint32_t csb = ts_node_start_byte(ch);
                        uint32_t ceb = ts_node_end_byte(ch);
                        if (csb >= left_sb) break;
                        const char *ct = ts_node_type(ch);
                        if ((ct && strcmp(ct, "await") == 0)
                                || (ceb - csb == 5 && ceb <= source_len && memcmp(source + csb, "await", 5) == 0)) {
                            is_await = true;
                            break;
                        }
                    }
                }

                bool skip_left = false;
                if (is_for_in && !ts_node_is_null(left_node) && source) {
                    const char *lt = ts_node_type(left_node);
                    if (lt && strcmp(lt, "identifier") == 0) {
                        emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                u8_to_u16, is_ascii, left_node, for_id, "@STRING", FLAG_CONST);
                        skip_left = true;
                    } else if (lt && (strcmp(lt, "lexical_declaration") == 0 || strcmp(lt, "variable_declaration") == 0)) {
                        uint32_t lcc = ts_node_child_count(left_node);
                        for (uint32_t lci = 0; lci < lcc; lci++) {
                            TSNode lch = ts_node_child(left_node, lci);
                            const char *lct = ts_node_type(lch);
                            if (lct && strcmp(lct, "variable_declarator") == 0) {
                                TSNode nameNode = ts_node_child_by_field_name(lch, "name", 4);
                                if (!ts_node_is_null(nameNode) && strcmp(ts_node_type(nameNode), "identifier") == 0) {
                                    emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                            u8_to_u16, is_ascii, nameNode, for_id, "@STRING", FLAG_CONST);
                                    skip_left = true;
                                }
                            } else if (lct && strcmp(lct, "identifier") == 0) {
                                emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                        u8_to_u16, is_ascii, lch, for_id, "@STRING", FLAG_CONST);
                                skip_left = true;
                            }
                        }
                    }
                } else if (is_for_of && !ts_node_is_null(left_node) && !ts_node_is_null(right_node) && source) {
                    char rightBuf[256];
                    extract_trimmed_expr_slice(source, source_len, right_node, rightBuf, sizeof(rightBuf));
                    if (rightBuf[0] != '\0') {
                        char elemTag[300];
                        const char *elemPrefix = is_await ? "@AWAIT_ELEMENT_OF:" : "@ELEMENT_OF:";
                        snprintf(elemTag, sizeof(elemTag), "%s%s", elemPrefix, rightBuf);

                        const char *lt = ts_node_type(left_node);
                        if (lt && strcmp(lt, "identifier") == 0) {
                            emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                    u8_to_u16, is_ascii, left_node, for_id, elemTag, FLAG_CONST);
                            skip_left = true;
                        } else if (emit_for_of_destructure(env, targetTree, midAddNode, source, source_len,
                                u8_to_u16, is_ascii, left_node, for_id, elemTag)) {
                            skip_left = true;
                        }
                    }
                }

                if (fcc > 0) {
                    if (stack_top + (int)fcc >= stack_capacity) {
                        stack_capacity = (stack_capacity * 2) + (int)fcc;
                        TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                        if (!new_stack) goto cleanup;
                        stack = new_stack;
                    }
                    for (int ci = (int)fcc - 1; ci >= 0; ci--) {
                        TSNode ch = ts_node_child(node, (uint32_t)ci);
                        if (skip_left && !ts_node_is_null(left_node) && ts_node_eq(ch, left_node)) {
                            continue;
                        }
                        stack[stack_top].node = ch;
                        stack[stack_top].parent_java_id = for_id;
                        stack[stack_top].inherited_flag = next_inherited_flag;
                        stack_top++;
                    }
                }
                custom_children_pushed = true;
                target_type = N_NONE;
            } else {
                target_type = N_FOR_STMT;
            }
        } else if (strcmp(type_name, "catch_clause") == 0) {
            int csb16 = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
            int ceb16 = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
            int catch_id = (*env)->CallIntMethod(
                    env, targetTree, midAddNode,
                    N_CATCH_CLAUSE, csb16, ceb16, parent_id, NULL, NULL, FLAG_NONE);
            if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);

            TSNode param_node = ts_node_child_by_field_name(node, "parameter", 9);
            if (!ts_node_is_null(param_node) && strcmp(ts_node_type(param_node), "identifier") == 0 && source) {
                jstring j_p = extract_node_string(env, source, source_len, param_node);
                jstring j_err = (*env)->NewStringUTF(env, "@ERROR");
                int ps = utf8_to_utf16((int)ts_node_start_byte(param_node), u8_to_u16, is_ascii, source_len);
                int pe = utf8_to_utf16((int)ts_node_end_byte(param_node), u8_to_u16, is_ascii, source_len);
                (*env)->CallIntMethod(env, targetTree, midAddNode,
                        N_PARAM, ps, pe, catch_id, j_p, j_err, FLAG_NONE);
                if (j_p) (*env)->DeleteLocalRef(env, j_p);
                if (j_err) (*env)->DeleteLocalRef(env, j_err);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
            }

            uint32_t ccc = ts_node_child_count(node);
            if (ccc > 0) {
                if (stack_top + (int)ccc >= stack_capacity) {
                    stack_capacity = (stack_capacity * 2) + (int)ccc;
                    TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                    if (!new_stack) goto cleanup;
                    stack = new_stack;
                }
                for (int ci = (int)ccc - 1; ci >= 0; ci--) {
                    TSNode ch = ts_node_child(node, (uint32_t)ci);
                    if (!ts_node_is_null(param_node) && ts_node_eq(ch, param_node)) continue;
                    stack[stack_top].node = ch;
                    stack[stack_top].parent_java_id = catch_id;
                    stack[stack_top].inherited_flag = next_inherited_flag;
                    stack_top++;
                }
            }
            custom_children_pushed = true;
            target_type = N_NONE;
        } else if (strcmp(type_name, "if_statement") == 0) {
            target_type = N_IF_STMT;
        } else if (strcmp(type_name, "while_statement") == 0) {
            target_type = N_WHILE_STMT;
        } else if (strcmp(type_name, "do_statement") == 0) {
            target_type = N_DO_STMT;
        } else if (strcmp(type_name, "with_statement") == 0) {
            target_type = N_WITH_STMT;
        } else if (strcmp(type_name, "switch_statement") == 0) {
            target_type = N_SWITCH_STMT;
        } else if (strcmp(type_name, "switch_case") == 0 || strcmp(type_name, "switch_default") == 0) {
            target_type = N_CASE_CLAUSE;
        } else if (strcmp(type_name, "try_statement") == 0) {
            target_type = N_TRY_STMT;
        } else if (strcmp(type_name, "finally_clause") == 0) {
            target_type = N_FINALLY_CLAUSE;
        } else if (strcmp(type_name, "array_pattern") == 0 || strcmp(type_name, "object_pattern") == 0) {
            TSNode pnode = ts_node_parent(node);
            const char *ptype = !ts_node_is_null(pnode) ? ts_node_type(pnode) : NULL;
            if (ptype && strcmp(ptype, "formal_parameters") == 0) {
                const char *container_label = (strcmp(type_name, "object_pattern") == 0) ? "{destructure}" : "[destructure]";
                jstring j_cont = (*env)->NewStringUTF(env, container_label);
                int psb = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
                int peb = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
                int param_destruct_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_PARAM, psb, peb, parent_id, j_cont, NULL, FLAG_NONE);
                if (j_cont) (*env)->DeleteLocalRef(env, j_cont);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                if (strcmp(type_name, "object_pattern") == 0) {
                    emit_object_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, node, param_destruct_id, "", FLAG_NONE, N_PARAM, 0);
                } else {
                    emit_array_pattern_destructure(env, targetTree, midAddNode, source, source_len,
                            u8_to_u16, is_ascii, node, param_destruct_id, FLAG_NONE, N_PARAM);
                }
                custom_children_pushed = true;
                target_type = N_NONE;
            } else {
                target_type = N_DESTRUCTURE;
            }
        } else if (strcmp(type_name, "return_statement") == 0 ||
                   strcmp(type_name, "throw_statement") == 0 ||
                   strcmp(type_name, "expression_statement") == 0) {
            target_type = N_STATEMENT;
        } else if (strcmp(type_name, "ERROR") == 0) {
            // Recover enclosing unclosed function headers, object/class method shorthands,
            // unclosed call expressions (arr.forEach(...), for (...) {, catch (e) {),
            // and bare incomplete declarations inside ERROR nodes
            uint32_t err_cc = ts_node_child_count(node);
            int fn_kw_idx = -1;
            int fn_name_idx = -1;
            int method_name_idx = -1;
            int open_brace_idx = -1;
            int for_kw_idx = -1;
            int catch_kw_idx = -1;
            int call_callee_idx = -1;
            int call_open_paren_idx = -1;
            bool saw_params = false;
            TSNode err_parent = ts_node_parent(node);
            const char *err_parent_type = !ts_node_is_null(err_parent) ? ts_node_type(err_parent) : NULL;
            bool parent_is_member_container = err_parent_type != NULL && (
                    strcmp(err_parent_type, "object") == 0
                    || strcmp(err_parent_type, "class_body") == 0);
            for (uint32_t ci = 0; ci < err_cc; ci++) {
                const char *ct = ts_node_type(ts_node_child(node, ci));
                if (fn_kw_idx < 0 && strcmp(ct, "function") == 0) {
                    fn_kw_idx = (int)ci;
                } else if (for_kw_idx < 0 && strcmp(ct, "for") == 0) {
                    for_kw_idx = (int)ci;
                } else if (catch_kw_idx < 0 && strcmp(ct, "catch") == 0) {
                    catch_kw_idx = (int)ci;
                } else if (fn_kw_idx >= 0 && fn_name_idx < 0 && strcmp(ct, "identifier") == 0) {
                    fn_name_idx = (int)ci;
                } else if (fn_kw_idx < 0 && parent_is_member_container && !saw_params
                        && (strcmp(ct, "property_identifier") == 0 || strcmp(ct, "identifier") == 0)) {
                    method_name_idx = (int)ci;
                } else if (fn_kw_idx < 0 && (strcmp(ct, "formal_parameters") == 0 || strcmp(ct, "(") == 0)) {
                    saw_params = true;
                    if (strcmp(ct, "(") == 0 && call_open_paren_idx < 0 && ci > 0) {
                        const char *prev_ct = ts_node_type(ts_node_child(node, ci - 1));
                        if (prev_ct && (strcmp(prev_ct, "member_expression") == 0
                                || strcmp(prev_ct, "identifier") == 0
                                || strcmp(prev_ct, "property_identifier") == 0)) {
                            call_callee_idx = (int)(ci - 1);
                            call_open_paren_idx = (int)ci;
                        }
                    }
                } else if (strcmp(ct, "{") == 0 && open_brace_idx < 0) {
                    open_brace_idx = (int)ci;
                    break;
                }
            }

            int err_sb = utf8_to_utf16((int)ts_node_start_byte(node), u8_to_u16, is_ascii, source_len);
            int err_eb = utf8_to_utf16((int)ts_node_end_byte(node), u8_to_u16, is_ascii, source_len);
            int body_parent_id = parent_id;
            int header_parent_id = parent_id;

            if (fn_kw_idx >= 0 && open_brace_idx >= 0) {
                TSNode fn_kw = ts_node_child(node, (uint32_t)fn_kw_idx);
                int fn_sb = utf8_to_utf16((int)ts_node_start_byte(fn_kw), u8_to_u16, is_ascii, source_len);
                jstring j_fn_name = (fn_name_idx >= 0)
                        ? extract_node_string(env, source, source_len, ts_node_child(node, (uint32_t)fn_name_idx))
                        : NULL;
                int func_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_FUNC_DECL, fn_sb, err_eb, parent_id, j_fn_name, NULL, FLAG_NONE);
                if (j_fn_name) (*env)->DeleteLocalRef(env, j_fn_name);
                header_parent_id = func_id;

                TSNode brace_node = ts_node_child(node, (uint32_t)open_brace_idx);
                int brace_sb = utf8_to_utf16((int)ts_node_start_byte(brace_node), u8_to_u16, is_ascii, source_len);
                int block_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_BLOCK, brace_sb, err_eb, func_id, NULL, NULL, FLAG_NONE);
                body_parent_id = block_id;
            } else if (method_name_idx >= 0 && saw_params && open_brace_idx >= 0) {
                TSNode m_node = ts_node_child(node, (uint32_t)method_name_idx);
                int m_sb = utf8_to_utf16((int)ts_node_start_byte(m_node), u8_to_u16, is_ascii, source_len);
                jstring j_m_name = extract_node_string(env, source, source_len, m_node);
                int method_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_METHOD, m_sb, err_eb, parent_id, j_m_name, NULL, FLAG_NONE);
                if (j_m_name) (*env)->DeleteLocalRef(env, j_m_name);
                header_parent_id = method_id;

                TSNode brace_node = ts_node_child(node, (uint32_t)open_brace_idx);
                int brace_sb = utf8_to_utf16((int)ts_node_start_byte(brace_node), u8_to_u16, is_ascii, source_len);
                int block_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_BLOCK, brace_sb, err_eb, method_id, NULL, NULL, FLAG_NONE);
                body_parent_id = block_id;
            } else if (for_kw_idx >= 0) {
                TSNode for_kw = ts_node_child(node, (uint32_t)for_kw_idx);
                int for_sb = utf8_to_utf16((int)ts_node_start_byte(for_kw), u8_to_u16, is_ascii, source_len);
                int for_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_FOR_STMT, for_sb, err_eb, parent_id, NULL, NULL, FLAG_NONE);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                header_parent_id = for_id;
                body_parent_id = for_id;
                // Recover for...of / for...in loop variable if split into ERROR children
                for (uint32_t ci = (uint32_t)for_kw_idx + 1; ci + 2 < err_cc; ci++) {
                    const char *ct = ts_node_type(ts_node_child(node, ci));
                    if (ct && strcmp(ct, "{") == 0) break;
                    int lflag = FLAG_NONE;
                    if (ct && strcmp(ct, "const") == 0) lflag = FLAG_CONST;
                    else if (ct && strcmp(ct, "let") == 0) lflag = FLAG_LET;
                    else if (ct && strcmp(ct, "var") == 0) lflag = FLAG_VAR;
                    if (lflag != FLAG_NONE) {
                        TSNode id_n = ts_node_child(node, ci + 1);
                        TSNode op_n = ts_node_child(node, ci + 2);
                        const char *id_t = ts_node_type(id_n);
                        const char *op_t = ts_node_type(op_n);
                        if (id_t && strcmp(id_t, "identifier") == 0 && op_t && (strcmp(op_t, "of") == 0 || strcmp(op_t, "in") == 0)) {
                            if (strcmp(op_t, "in") == 0) {
                                emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                        u8_to_u16, is_ascii, id_n, for_id, "@STRING", lflag);
                            } else if (ci + 3 < err_cc) {
                                TSNode rhs_n = ts_node_child(node, ci + 3);
                                char rightBuf[256];
                                extract_trimmed_expr_slice(source, source_len, rhs_n, rightBuf, sizeof(rightBuf));
                                if (rightBuf[0] != '\0') {
                                    char elemTag[300];
                                    snprintf(elemTag, sizeof(elemTag), "@ELEMENT_OF:%s", rightBuf);
                                    emit_loop_var_decl(env, targetTree, midAddNode, source, source_len,
                                            u8_to_u16, is_ascii, id_n, for_id, elemTag, lflag);
                                }
                            }
                            break;
                        }
                    }
                }
                if (open_brace_idx >= 0) {
                    TSNode brace_node = ts_node_child(node, (uint32_t)open_brace_idx);
                    int brace_sb = utf8_to_utf16((int)ts_node_start_byte(brace_node), u8_to_u16, is_ascii, source_len);
                    body_parent_id = (*env)->CallIntMethod(
                            env, targetTree, midAddNode,
                            N_BLOCK, brace_sb, err_eb, for_id, NULL, NULL, FLAG_NONE);
                    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                }
            } else if (catch_kw_idx >= 0) {
                TSNode catch_kw = ts_node_child(node, (uint32_t)catch_kw_idx);
                int catch_sb = utf8_to_utf16((int)ts_node_start_byte(catch_kw), u8_to_u16, is_ascii, source_len);
                int catch_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_CATCH_CLAUSE, catch_sb, err_eb, parent_id, NULL, NULL, FLAG_NONE);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                header_parent_id = catch_id;
                body_parent_id = catch_id;
                // Recover catch (err) parameter if present inside ERROR children
                for (uint32_t ci = (uint32_t)catch_kw_idx + 1; ci < err_cc; ci++) {
                    TSNode ch = ts_node_child(node, ci);
                    const char *ct = ts_node_type(ch);
                    if (ct && strcmp(ct, "{") == 0) break;
                    if (ct && strcmp(ct, "identifier") == 0 && source) {
                        jstring j_p = extract_node_string(env, source, source_len, ch);
                        jstring j_err = (*env)->NewStringUTF(env, "@ERROR");
                        int ps = utf8_to_utf16((int)ts_node_start_byte(ch), u8_to_u16, is_ascii, source_len);
                        int pe = utf8_to_utf16((int)ts_node_end_byte(ch), u8_to_u16, is_ascii, source_len);
                        (*env)->CallIntMethod(env, targetTree, midAddNode,
                                N_PARAM, ps, pe, catch_id, j_p, j_err, FLAG_NONE);
                        if (j_p) (*env)->DeleteLocalRef(env, j_p);
                        if (j_err) (*env)->DeleteLocalRef(env, j_err);
                        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                        break;
                    }
                }
                if (open_brace_idx >= 0) {
                    TSNode brace_node = ts_node_child(node, (uint32_t)open_brace_idx);
                    int brace_sb = utf8_to_utf16((int)ts_node_start_byte(brace_node), u8_to_u16, is_ascii, source_len);
                    body_parent_id = (*env)->CallIntMethod(
                            env, targetTree, midAddNode,
                            N_BLOCK, brace_sb, err_eb, catch_id, NULL, NULL, FLAG_NONE);
                    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                }
            } else if (call_callee_idx >= 0 && call_open_paren_idx >= 0) {
                TSNode callee_first = ts_node_child(node, 0);
                TSNode callee_last = ts_node_child(node, (uint32_t)call_callee_idx);
                uint32_t csb = ts_node_start_byte(callee_first);
                uint32_t ceb = ts_node_end_byte(callee_last);
                jstring j_call_name = NULL;
                if (source && csb < ceb && ceb <= source_len) {
                    char callBuf[512];
                    uint32_t clen = ceb - csb;
                    if (clen >= sizeof(callBuf)) clen = sizeof(callBuf) - 1;
                    memcpy(callBuf, source + csb, clen);
                    callBuf[clen] = '\0';
                    j_call_name = (*env)->NewStringUTF(env, callBuf);
                }
                int call_sb16 = utf8_to_utf16((int)csb, u8_to_u16, is_ascii, source_len);
                int call_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_CALL_EXPR, call_sb16, err_eb, parent_id, j_call_name, NULL, FLAG_NONE);
                if (j_call_name) (*env)->DeleteLocalRef(env, j_call_name);
                if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
                header_parent_id = call_id;
                body_parent_id = call_id;
            } else {
                jstring j_err = (*env)->NewStringUTF(env, "Syntax error");
                body_parent_id = (*env)->CallIntMethod(
                        env, targetTree, midAddNode,
                        N_ERROR, err_sb, err_eb, parent_id, j_err, NULL, FLAG_NONE);
                header_parent_id = body_parent_id;
                if (j_err) (*env)->DeleteLocalRef(env, j_err);
            }

            // Recover flat variable declarations split directly into ERROR children (e.g. "const" + identifier + "=" + value)
            if (err_cc > 0) {
                for (uint32_t ci = 0; ci + 1 < err_cc; ci++) {
                    const char *ct = ts_node_type(ts_node_child(node, ci));
                    int decl_flag = FLAG_NONE;
                    if (strcmp(ct, "const") == 0) decl_flag = FLAG_CONST;
                    else if (strcmp(ct, "let") == 0) decl_flag = FLAG_LET;
                    else if (strcmp(ct, "var") == 0) decl_flag = FLAG_VAR;
                    if (decl_flag != FLAG_NONE) {
                        TSNode id_node = ts_node_child(node, ci + 1);
                        if (strcmp(ts_node_type(id_node), "identifier") == 0) {
                            jstring vname = extract_node_string(env, source, source_len, id_node);
                            jstring vtype = NULL;
                            uint32_t v_end_byte = ts_node_end_byte(id_node);
                            if (ci + 3 < err_cc && strcmp(ts_node_type(ts_node_child(node, ci + 2)), "=") == 0) {
                                TSNode rhs_node = ts_node_child(node, ci + 3);
                                vtype = infer_js_value_type_hint(env, source, source_len, rhs_node);
                                v_end_byte = ts_node_end_byte(rhs_node);
                            }
                            int vsb = utf8_to_utf16((int)ts_node_start_byte(id_node), u8_to_u16, is_ascii, source_len);
                            int veb = utf8_to_utf16((int)v_end_byte, u8_to_u16, is_ascii, source_len);
                            int target_p = (open_brace_idx >= 0 && (int)ci > open_brace_idx) ? body_parent_id : header_parent_id;
                            (*env)->CallIntMethod(
                                    env, targetTree, midAddNode,
                                    N_VAR_DECL, vsb, veb, target_p, vname, vtype, decl_flag);
                            if (vname) (*env)->DeleteLocalRef(env, vname);
                            if (vtype) (*env)->DeleteLocalRef(env, vtype);
                        }
                    }
                }

                if (stack_top + (int)err_cc >= stack_capacity) {
                    stack_capacity = (stack_capacity * 2) + (int)err_cc;
                    TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                    if (!new_stack) goto cleanup;
                    stack = new_stack;
                }
                for (int i = (int)err_cc - 1; i >= 0; i--) {
                    if (i == fn_name_idx || i == method_name_idx) continue;
                    TSNode c = ts_node_child(node, (uint32_t)i);
                    int child_parent = (open_brace_idx >= 0 && i <= open_brace_idx) ? header_parent_id : body_parent_id;
                    stack[stack_top].node = c;
                    stack[stack_top].parent_java_id = child_parent;
                    stack[stack_top].inherited_flag = next_inherited_flag;
                    stack_top++;
                }
            }
            custom_children_pushed = true;
        } else if (strcmp(type_name, "type_identifier") == 0 ||
                   strcmp(type_name, "predefined_type") == 0 ||
                   strcmp(type_name, "as_expression") == 0 ||
                   strcmp(type_name, "type_assertion") == 0) {
            target_type = N_TYPE_REF;
            j_name = extract_node_string(env, source, source_len, node);
        } else if (strcmp(type_name, "identifier") == 0) {
            TSNode pnode = ts_node_parent(node);
            bool is_decl_name = false;
            bool is_js_param = false;
            if (!ts_node_is_null(pnode)) {
                const char *ptype = ts_node_type(pnode);
                if (strcmp(ptype, "formal_parameters") == 0) {
                    is_js_param = true;
                } else if (strcmp(ptype, "arrow_function") == 0) {
                    TSNode param_child = ts_node_child_by_field_name(pnode, "parameter", 9);
                    if (ts_node_eq(param_child, node)) {
                        is_js_param = true;
                    }
                } else if (strcmp(ptype, "assignment_pattern") == 0) {
                    TSNode gp = ts_node_parent(pnode);
                    TSNode left_child = ts_node_child_by_field_name(pnode, "left", 4);
                    if (!ts_node_is_null(gp) && strcmp(ts_node_type(gp), "formal_parameters") == 0
                            && ts_node_eq(left_child, node)) {
                        is_decl_name = true;
                    }
                } else if (strcmp(ptype, "variable_declarator") == 0 ||
                    strcmp(ptype, "function_declaration") == 0 ||
                    strcmp(ptype, "function_expression") == 0 ||
                    strcmp(ptype, "generator_function") == 0 ||
                    strcmp(ptype, "function_signature") == 0 ||
                    strcmp(ptype, "class_declaration") == 0 ||
                    strcmp(ptype, "abstract_class_declaration") == 0 ||
                    strcmp(ptype, "method_definition") == 0 ||
                    strcmp(ptype, "interface_declaration") == 0 ||
                    strcmp(ptype, "type_alias_declaration") == 0 ||
                    strcmp(ptype, "enum_declaration") == 0 ||
                    strcmp(ptype, "required_parameter") == 0 ||
                    strcmp(ptype, "optional_parameter") == 0) {
                    TSNode name_child = ts_node_child_by_field_name(pnode, "name", 4);
                    if (ts_node_eq(name_child, node)) {
                        is_decl_name = true;
                    }
                }
            }
            if (is_js_param) {
                target_type = N_PARAM;
                j_name = extract_node_string(env, source, source_len, node);
            } else if (!is_decl_name) {
                target_type = N_IDENTIFIER;
                j_name = extract_node_string(env, source, source_len, node);
            }
        }

        int my_java_id = parent_id;
        if (target_type != N_NONE) {
            int sb = (int)ts_node_start_byte(node);
            int eb = (int)ts_node_end_byte(node);
            int start_char = utf8_to_utf16(sb, u8_to_u16, is_ascii, source_len);
            int end_char = utf8_to_utf16(eb, u8_to_u16, is_ascii, source_len);

            my_java_id = (*env)->CallIntMethod(
                    env, targetTree, midAddNode,
                    target_type, start_char, end_char, parent_id, j_name, j_type_ann, target_extra);
        }

        if (j_name) (*env)->DeleteLocalRef(env, j_name);
        if (j_type_ann) (*env)->DeleteLocalRef(env, j_type_ann);

        if (!custom_children_pushed) {
            uint32_t child_count = ts_node_child_count(node);
            if (child_count > 0) {
                if (stack_top + (int)child_count >= stack_capacity) {
                    stack_capacity = (stack_capacity * 2) + (int)child_count;
                    TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                    if (!new_stack) {
                        goto cleanup;
                    }
                    stack = new_stack;
                }

                for (int i = (int)child_count - 1; i >= 0; i--) {
                    TSNode c = ts_node_child(node, (uint32_t)i);
                    stack[stack_top].node = c;
                    stack[stack_top].parent_java_id = my_java_id;
                    stack[stack_top].inherited_flag = next_inherited_flag;
                    stack_top++;
                }
            }
        }
    }

cleanup:
    if (stack) free(stack);
    if (u8_to_u16) free(u8_to_u16);
    release_tree(vtree);
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeGetSyntaxErrors(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)clazz;
    if (treePtr == 0) return (*env)->NewIntArray(env, 0);
    VCodeTree *vtree = acquire_tree(treePtr);
    if (!vtree) return (*env)->NewIntArray(env, 0);
    if (!vtree->tree) {
        release_tree(vtree);
        return (*env)->NewIntArray(env, 0);
    }

    jintArray result = NULL;
    int *buf = NULL;
    TSNode *stack = NULL;

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root) || !ts_node_has_error(root)) {
        goto cleanup;
    }

    int capacity = 32;
    int count = 0;
    buf = (int *)malloc(capacity * 5 * sizeof(int));
    if (!buf) goto cleanup;

    int stack_cap = 64;
    int stack_top = 0;
    stack = (TSNode *)malloc(stack_cap * sizeof(TSNode));
    if (!stack) {
        goto cleanup;
    }

    stack[stack_top++] = root;

    while (stack_top > 0) {
        TSNode node = stack[--stack_top];
        if (ts_node_is_null(node)) continue;
        if (!ts_node_has_error(node)) continue;

        bool is_err = ts_node_is_error(node);
        bool is_missing = ts_node_is_missing(node);

        if (is_err || is_missing) {
            if (count >= capacity) {
                if (capacity >= 256) {
                    break;
                }
                int new_cap = capacity * 2;
                int *new_buf = (int *)realloc(buf, new_cap * 5 * sizeof(int));
                if (!new_buf) break;
                buf = new_buf;
                capacity = new_cap;
            }
            TSPoint sp = ts_node_start_point(node);
            TSPoint ep = ts_node_end_point(node);
            int base = count * 5;
            buf[base + 0] = (int)sp.row;
            buf[base + 1] = (int)sp.column;
            buf[base + 2] = (int)ep.row;
            buf[base + 3] = (int)ep.column;
            buf[base + 4] = is_missing ? 1 : 0;
            count++;
            continue;
        }

        uint32_t num_children = ts_node_child_count(node);
        if (num_children > 0) {
            if (stack_top + (int)num_children > stack_cap) {
                stack_cap = (stack_cap * 2) + (int)num_children;
                TSNode *new_stack = (TSNode *)realloc(stack, stack_cap * sizeof(TSNode));
                if (!new_stack) break;
                stack = new_stack;
            }
            for (int i = (int)num_children - 1; i >= 0; i--) {
                TSNode child = ts_node_child(node, (uint32_t)i);
                if (!ts_node_is_null(child) && ts_node_has_error(child)) {
                    stack[stack_top++] = child;
                }
            }
        }
    }

    result = (*env)->NewIntArray(env, count * 5);
    if (result && count > 0) {
        (*env)->SetIntArrayRegion(env, result, 0, count * 5, (const jint *)buf);
    }

cleanup:
    if (stack) free(stack);
    if (buf) free(buf);
    release_tree(vtree);
    return result ? result : (*env)->NewIntArray(env, 0);
}
