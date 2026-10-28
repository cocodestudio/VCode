cmake_minimum_required(VERSION 3.22.1)
project(vcode C)

find_library(log-lib log)

# Terminal PTY native bridge
add_library(vcode-pty SHARED
    vcode-pty.c
)

target_compile_options(vcode-pty PRIVATE
    -O3
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    -Wall
    -Wextra
    -Werror
)

target_link_options(vcode-pty PRIVATE
    -Wl,--gc-sections
    -Wl,-z,relro
    -Wl,-z,now
)

target_link_libraries(vcode-pty
    ${log-lib}
)

# Tree-sitter C99 runtime and JavaScript / TypeScript / HTML / CSS / Markdown grammars
add_library(vcode-treesitter SHARED
    treesitter/tree-sitter/lib/src/lib.c
    treesitter/grammars/javascript/src/parser.c
    treesitter/grammars/javascript/src/scanner.c
    treesitter/grammars/typescript/src/parser.c
    treesitter/grammars/typescript/src/scanner.c
    treesitter/grammars/html/src/parser.c
    treesitter/grammars/html/src/scanner.c
    treesitter/grammars/css/src/parser.c
    treesitter/grammars/css/src/scanner.c
    treesitter/grammars/markdown/src/parser.c
    treesitter/grammars/markdown/src/scanner.c
    treesitter/grammars/markdown-inline/src/parser.c
    treesitter/grammars/markdown-inline/src/scanner.c
    treesitter/grammars/json/src/parser.c
    vcode_treesitter_jni.c
)

target_include_directories(vcode-treesitter PRIVATE
    treesitter/include
    treesitter/tree-sitter/lib/src
    treesitter/grammars/typescript/src
    treesitter/grammars/javascript/src
    treesitter/grammars/html/src
    treesitter/grammars/css/src
    treesitter/grammars/markdown/src
    treesitter/grammars/markdown-inline/src
    treesitter/grammars/json/src
)

target_compile_options(vcode-treesitter PRIVATE
    -O3
    -std=c99
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
)

target_link_options(vcode-treesitter PRIVATE
    -Wl,--gc-sections
    -Wl,-z,relro
    -Wl,-z,now
)

target_link_libraries(vcode-treesitter
    ${log-lib}
)
