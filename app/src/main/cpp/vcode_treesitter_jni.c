#include <jni.h>
#include <string.h>
#include <stdlib.h>
#include <stdbool.h>
#include <stdint.h>
#include <android/log.h>

#include "tree_sitter/api.h"

#define TAG "VCodeTreeSitter"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

// External grammar entry points
extern const TSLanguage *tree_sitter_javascript(void);
extern const TSLanguage *tree_sitter_typescript(void);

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

typedef struct {
    TSTree *tree;
    TSTree *working_tree;
    uint8_t *utf8_copy;
    uint32_t utf8_len;
} VCodeTree;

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

    const TSLanguage *lang = (langId == 2) ? tree_sitter_typescript() : tree_sitter_javascript();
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
        ts_parser_delete(parser);
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeDeleteTree(
        JNIEnv *env, jclass clazz, jlong treePtr) {
    (void)env;
    (void)clazz;
    if (treePtr != 0) {
        VCodeTree *vtree = (VCodeTree *)(intptr_t)treePtr;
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
        free(vtree);
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeEditTree(
        JNIEnv *env, jclass clazz, jlong treePtr,
        jint startByte, jint oldEndByte, jint newEndByte,
        jint startRow, jint startCol,
        jint oldEndRow, jint oldEndCol,
        jint newEndRow, jint newEndCol) {
    (void)env;
    (void)clazz;
    if (treePtr == 0) return;
    VCodeTree *vtree = (VCodeTree *)(intptr_t)treePtr;
    if (!vtree || !vtree->tree) return;

    // Transactional isolation: mutate a working copy instead of corrupting the established tree
    if (!vtree->working_tree) {
        vtree->working_tree = ts_tree_copy(vtree->tree);
    }
    if (!vtree->working_tree) return;

    TSInputEdit edit;
    edit.start_byte = (uint32_t)startByte;
    edit.old_end_byte = (uint32_t)oldEndByte;
    edit.new_end_byte = (uint32_t)newEndByte;
    edit.start_point.row = (uint32_t)startRow;
    edit.start_point.column = (uint32_t)startCol;
    edit.old_end_point.row = (uint32_t)oldEndRow;
    edit.old_end_point.column = (uint32_t)oldEndCol;
    edit.new_end_point.row = (uint32_t)newEndRow;
    edit.new_end_point.column = (uint32_t)newEndCol;

    ts_tree_edit(vtree->working_tree, &edit);
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeParse(
        JNIEnv *env, jclass clazz, jlong parserPtr, jobject source, jlong oldTreePtr, jlong cancellationFlagPtr) {
    (void)clazz;
    if (parserPtr == 0 || !source) return 0;
    TSParser *parser = (TSParser *)(intptr_t)parserPtr;

    jclass textSourceClass = (*env)->GetObjectClass(env, source);
    jmethodID midGetUtf8 = (*env)->GetMethodID(env, textSourceClass, "getUtf8Bytes", "()[B");
    if (!midGetUtf8) return 0;

    jbyteArray bytes = (jbyteArray)(*env)->CallObjectMethod(env, source, midGetUtf8);
    if (!bytes) return 0;

    jsize len = (*env)->GetArrayLength(env, bytes);
    jbyte *raw = (*env)->GetByteArrayElements(env, bytes, NULL);
    if (!raw) return 0;

    TSTree *old_ts_tree = NULL;
    VCodeTree *old_vtree = NULL;
    if (oldTreePtr != 0) {
        old_vtree = (VCodeTree *)(intptr_t)oldTreePtr;
        if (old_vtree) {
            old_ts_tree = old_vtree->working_tree ? old_vtree->working_tree : old_vtree->tree;
        }
    }

    if (cancellationFlagPtr != 0) {
        ts_parser_set_cancellation_flag(parser, (const size_t *)(intptr_t)cancellationFlagPtr);
    } else {
        ts_parser_set_cancellation_flag(parser, NULL);
    }

    TSTree *new_ts_tree = ts_parser_parse_string_encoding(
            parser, old_ts_tree, (const char *)raw, (uint32_t)len, TSInputEncodingUTF8);

    // Reset cancellation flag so subsequent parser invocations are unaffected
    ts_parser_set_cancellation_flag(parser, NULL);

    if (!new_ts_tree) {
        // Discard failed working copy; previous committed tree remains untouched and uncorrupted
        if (old_vtree && old_vtree->working_tree) {
            ts_tree_delete(old_vtree->working_tree);
            old_vtree->working_tree = NULL;
        }
        (*env)->ReleaseByteArrayElements(env, bytes, raw, JNI_ABORT);
        return 0;
    }

    // Success: clean up transient working copy
    if (old_vtree && old_vtree->working_tree) {
        ts_tree_delete(old_vtree->working_tree);
        old_vtree->working_tree = NULL;
    }

    VCodeTree *vtree = (VCodeTree *)malloc(sizeof(VCodeTree));
    if (!vtree) {
        ts_tree_delete(new_ts_tree);
        (*env)->ReleaseByteArrayElements(env, bytes, raw, JNI_ABORT);
        return 0;
    }

    vtree->tree = new_ts_tree;
    vtree->working_tree = NULL;
    vtree->utf8_len = (uint32_t)len;
    vtree->utf8_copy = (uint8_t *)malloc(len > 0 ? len : 1);
    if (vtree->utf8_copy && len > 0) {
        memcpy(vtree->utf8_copy, raw, len);
    }

    (*env)->ReleaseByteArrayElements(env, bytes, raw, JNI_ABORT);
    return (jlong)(intptr_t)vtree;
}

JNIEXPORT jlong JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeCreateCancellationFlag(
        JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    size_t *flag = (size_t *)calloc(1, sizeof(size_t));
    return (jlong)(intptr_t)flag;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeSetCancellationFlag(
        JNIEnv *env, jclass clazz, jlong flagPtr, jboolean cancelled) {
    (void)env;
    (void)clazz;
    if (flagPtr != 0) {
        size_t *flag = (size_t *)(intptr_t)flagPtr;
        *flag = cancelled ? 1 : 0;
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeDeleteCancellationFlag(
        JNIEnv *env, jclass clazz, jlong flagPtr) {
    (void)env;
    (void)clazz;
    if (flagPtr != 0) {
        free((void *)(intptr_t)flagPtr);
    }
}

// Stack element for iterative depth-first traversal of TSTree
typedef struct {
    TSNode node;
    int parent_java_id;
    int inherited_flag;
} TraversalFrame;

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_language_treesitter_NativeTreeSitterBridge_nativeFlattenToSyntaxTree(
        JNIEnv *env, jclass clazz, jlong treePtr, jobject targetTree) {
    (void)clazz;
    if (treePtr == 0 || !targetTree) return;
    VCodeTree *vtree = (VCodeTree *)(intptr_t)treePtr;
    if (!vtree || !vtree->tree) return;

    jclass treeClass = (*env)->GetObjectClass(env, targetTree);
    jmethodID midReset = (*env)->GetMethodID(env, treeClass, "reset", "()V");
    jmethodID midAddNode = (*env)->GetMethodID(env, treeClass, "addNode", "(IIIILjava/lang/String;Ljava/lang/String;I)I");
    if (!midAddNode) return;

    if (midReset) {
        (*env)->CallVoidMethod(env, targetTree, midReset);
    }

    const uint8_t *source = vtree->utf8_copy;
    uint32_t source_len = vtree->utf8_len;

    bool is_ascii = false;
    int *u8_to_u16 = build_utf8_to_utf16_map(source, source_len, &is_ascii);

    TSNode root = ts_tree_root_node(vtree->tree);
    if (ts_node_is_null(root)) {
        if (u8_to_u16) free(u8_to_u16);
        return;
    }

    // Traversal stack
    int stack_capacity = 256;
    int stack_top = 0;
    TraversalFrame *stack = (TraversalFrame *)malloc(stack_capacity * sizeof(TraversalFrame));
    if (!stack) {
        if (u8_to_u16) free(u8_to_u16);
        return;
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

        if (strcmp(type_name, "function_declaration") == 0) {
            target_type = N_FUNC_DECL;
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
            TSNode ret_node = ts_node_child_by_field_name(node, "return_type", 11);
            if (!ts_node_is_null(ret_node)) {
                j_type_ann = extract_node_string(env, source, source_len, ret_node);
            }
        } else if (strcmp(type_name, "class_declaration") == 0 || strcmp(type_name, "class") == 0) {
            target_type = N_CLASS_DECL;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode type_params = ts_node_child_by_field_name(node, "type_parameters", 15);
            if (!ts_node_is_null(type_params)) {
                j_type_ann = extract_node_string(env, source, source_len, type_params);
            }
        } else if (strcmp(type_name, "method_definition") == 0) {
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            uint32_t child_count = ts_node_child_count(node);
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
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode type_node = ts_node_child_by_field_name(node, "type", 4);
            if (!ts_node_is_null(type_node)) {
                j_type_ann = extract_node_string(env, source, source_len, type_node);
            }
        } else if (strcmp(type_name, "required_parameter") == 0 ||
                   strcmp(type_name, "optional_parameter") == 0 ||
                   strcmp(type_name, "rest_pattern") == 0) {
            target_type = N_PARAM;
            if (strcmp(type_name, "rest_pattern") == 0) target_extra = FLAG_REST;
            TSNode pattern_node = ts_node_child_by_field_name(node, "pattern", 7);
            if (!ts_node_is_null(pattern_node)) {
                j_name = extract_node_string(env, source, source_len, pattern_node);
            } else {
                TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
                if (!ts_node_is_null(name_node)) {
                    j_name = extract_node_string(env, source, source_len, name_node);
                }
            }
            TSNode type_node = ts_node_child_by_field_name(node, "type", 4);
            if (!ts_node_is_null(type_node)) {
                j_type_ann = extract_node_string(env, source, source_len, type_node);
            }
        } else if (strcmp(type_name, "statement_block") == 0) {
            target_type = N_BLOCK;
        } else if (strcmp(type_name, "import_statement") == 0) {
            target_type = N_IMPORT;
            TSNode src_node = ts_node_child_by_field_name(node, "source", 6);
            if (!ts_node_is_null(src_node)) {
                j_name = extract_node_string(env, source, source_len, src_node);
            }
        } else if (strcmp(type_name, "export_statement") == 0) {
            target_type = N_EXPORT;
        } else if (strcmp(type_name, "call_expression") == 0) {
            target_type = N_CALL_EXPR;
            TSNode fn_node = ts_node_child_by_field_name(node, "function", 8);
            if (!ts_node_is_null(fn_node)) {
                j_name = extract_node_string(env, source, source_len, fn_node);
            }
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
            TSNode type_params = ts_node_child_by_field_name(node, "type_parameters", 15);
            if (!ts_node_is_null(type_params)) {
                j_type_ann = extract_node_string(env, source, source_len, type_params);
            }
        } else if (strcmp(type_name, "type_alias_declaration") == 0) {
            target_type = N_TYPE_ALIAS;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
            TSNode type_params = ts_node_child_by_field_name(node, "type_parameters", 15);
            if (!ts_node_is_null(type_params)) {
                j_type_ann = extract_node_string(env, source, source_len, type_params);
            }
        } else if (strcmp(type_name, "enum_declaration") == 0) {
            target_type = N_ENUM;
            TSNode name_node = ts_node_child_by_field_name(node, "name", 4);
            if (!ts_node_is_null(name_node)) {
                j_name = extract_node_string(env, source, source_len, name_node);
            }
        } else if (strcmp(type_name, "object") == 0) {
            target_type = N_OBJECT_LITERAL;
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
        } else if (strcmp(type_name, "for_statement") == 0 ||
                   strcmp(type_name, "for_in_statement") == 0 ||
                   strcmp(type_name, "for_of_statement") == 0) {
            target_type = N_FOR_STMT;
        } else if (strcmp(type_name, "catch_clause") == 0) {
            target_type = N_CATCH_CLAUSE;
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
        } else if (strcmp(type_name, "ERROR") == 0) {
            target_type = N_ERROR;
            j_name = (*env)->NewStringUTF(env, "Syntax error");
        } else if (strcmp(type_name, "type_identifier") == 0 || strcmp(type_name, "predefined_type") == 0) {
            target_type = N_TYPE_REF;
            j_name = extract_node_string(env, source, source_len, node);
        } else if (strcmp(type_name, "identifier") == 0) {
            TSNode pnode = ts_node_parent(node);
            bool is_decl_name = false;
            if (!ts_node_is_null(pnode)) {
                const char *ptype = ts_node_type(pnode);
                if (strcmp(ptype, "variable_declarator") == 0 ||
                    strcmp(ptype, "function_declaration") == 0 ||
                    strcmp(ptype, "class_declaration") == 0 ||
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
            if (!is_decl_name) {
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

        // Push children in reverse order so first child is popped and processed first
        uint32_t child_count = ts_node_child_count(node);
        if (child_count > 0) {
            if (stack_top + (int)child_count >= stack_capacity) {
                stack_capacity = (stack_capacity * 2) + (int)child_count;
                TraversalFrame *new_stack = (TraversalFrame *)realloc(stack, stack_capacity * sizeof(TraversalFrame));
                if (!new_stack) {
                    free(stack);
                    if (u8_to_u16) free(u8_to_u16);
                    return;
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

    free(stack);
    if (u8_to_u16) free(u8_to_u16);
}
