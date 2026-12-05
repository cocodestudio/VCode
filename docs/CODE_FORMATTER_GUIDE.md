# VCode Code Formatter Guide

VCode includes a built-in, syntax-aware code formatter that keeps your files clean and consistent without jumping your cursor or scroll position.

---

## Supported Languages

- **JavaScript & JSX** (`.js`, `.mjs`, `.cjs`, `.jsx`)
- **TypeScript & TSX** (`.ts`, `.tsx`)
- **CSS, SCSS & LESS** (`.css`, `.scss`, `.less`)
- **HTML** (`.html`, `.htm`) — including embedded `<script>` and `<style>` blocks
- **JSON & JSONC** (`.json`, `.jsonc`, `tsconfig.json`, `.eslintrc.json`)
- **Markdown** (`.md`, `.markdown`) — including GFM tables and fenced code blocks (`js`, `ts`, `css`, `html`, `json`)

### Safety Built In
- **Syntax-error protection:** If a file has a syntax error, VCode leaves the file untouched instead of breaking your code.
- **Minimal diffs & single-step Undo:** Formatting updates only the changed parts of your file inside one atomic Undo step, keeping your cursor position, scroll offset, and code folds intact.
- **Large-file guard:** Files larger than 1 MB are skipped automatically to keep the editor responsive.

---

## How to Format Code in VCode

1. **Format the whole file:** Open the editor options menu (top-right) and tap **Format Code**.
2. **Format a selection:** Highlight the lines you want to format, tap the **More options (`...`)** button on the floating selection toolbar, and choose **Format Selection**.
3. **Format automatically on save:** Go to **Settings → Editor → Code Formatter** and turn on **Format on Save** (or set `"formatOnSave": true` in `project_settings.json`).
4. **Configure global defaults & live preview:** Go to **Settings → Editor → Code Formatter** to adjust any rule and see a live preview across JS, CSS, HTML, JSON, and Markdown.

---

## Overriding Formatter Rules Per Project (`.formatterrc`)

To share formatting rules with your team or customize a specific project, create a `.formatterrc` file in your project root (or in any subfolder—VCode walks upward from the file you are editing until it reaches the project root).

You can also generate one automatically from your current global settings: open **Settings → Editor → Code Formatter** while a project is open, scroll to the bottom, and tap **Save to Project .formatterrc**.

### Rule Precedence (Lowest to Highest)

1. Built-in VCode defaults
2. Global settings (**Settings → Editor → Code Formatter**)
3. Project editor overrides (`project_settings.json` for `tabSize` / `insertSpaces`)
4. Nearest **`.formatterrc`** file

### Supported Formats

`.formatterrc` supports **both YAML and JSON/JSONC** (JSON with comments and trailing commas).

**YAML example (`.formatterrc`):**
```yaml
printWidth: 100
tabWidth: 2
useTabs: false
semi: false
singleQuote: true
trailingComma: es5

markdown:
  proseWrap: always
```

**JSONC example (`.formatterrc`):**
```jsonc
{
  // Team formatting rules
  "printWidth": 100,
  "tabWidth": 2,
  "singleQuote": true,
  "semi": false,
  "overrides": [
    {
      "files": ["*.md", "*.markdown"],
      "options": {
        "proseWrap": "always"
      }
    }
  ]
}
```

---

## Formatter Properties Explained (With Examples)

### General & Layout

#### `printWidth`
- **Default:** `80` (allowed range: `40`–`200`)
- **What it does:** The target maximum line length. When a line fits within `printWidth`, the formatter keeps it on one line; when it exceeds `printWidth`, it wraps cleanly across multiple lines.
- **Example (`printWidth: 40` vs `80`):**
  ```js
  // printWidth: 80 (fits on one line)
  const colors = ["red", "green", "blue"];

  // printWidth: 20 / 40 (wraps across lines)
  const colors = [
    "red",
    "green",
    "blue",
  ];
  ```

#### `tabWidth`
- **Default:** `2` (allowed range: `1`–`16`)
- **What it does:** Number of spaces per indentation level (or visual tab width when `useTabs` is `true`).
- **Example (`tabWidth: 4`):**
  ```js
  function greet() {
      return "hello";
  }
  ```

#### `useTabs`
- **Default:** `false`
- **What it does:** Indent lines with tab characters (`\t`) instead of spaces when set to `true`.
- **Example:**
  ```yaml
  useTabs: true
  tabWidth: 4
  ```

#### `endOfLine`
- **Default:** `lf` | **Options:** `lf`, `crlf`, `cr`, `auto`
- **What it does:** Controls which line-ending sequence is written (`\n` for `lf`, `\r\n` for `crlf`, `\r` for `cr`, or `auto` to keep the file's existing line endings).

#### `embeddedLanguageFormatting`
- **Default:** `auto` | **Options:** `auto`, `off`
- **What it does:** When `auto`, VCode formats `<script>` and `<style>` blocks inside HTML and fenced code blocks (`js`, `ts`, `css`, `html`, `json`) inside Markdown using your active options. Set to `off` to leave embedded code untouched.

---

### JavaScript & TypeScript

#### `semi`
- **Default:** `true`
- **What it does:** Adds semicolons at the end of statements (`true`), or omits them except where required (`false`).
- **Example:**
  ```js
  // semi: true
  const count = 42;

  // semi: false
  const count = 42
  ```

#### `singleQuote`
- **Default:** `false`
- **What it does:** Uses single quotes (`'...'`) instead of double quotes (`"..."`) in JS/TS/CSS. *(Strict JSON always uses double quotes.)*
- **Example:**
  ```js
  // singleQuote: false
  const name = "VCode";

  // singleQuote: true
  const name = 'VCode';
  ```

#### `quoteProps`
- **Default:** `as-needed` | **Options:** `as-needed`, `consistent`, `preserve`
- **What it does:** Controls when object property names are wrapped in quotes:
  - `as-needed`: Only quotes keys that require quotes (e.g. `"my-key"`).
  - `consistent`: If at least one key in an object needs quotes, quotes all keys in that object.
  - `preserve`: Keeps your original quoting as written.
- **Example (`consistent`):**
  ```js
  const headers = {
    "content-type": "application/json",
    "accept": "application/json",
  };
  ```

#### `trailingComma`
- **Default:** `all` | **Options:** `all`, `es5`, `none`
- **What it does:** Controls trailing commas in multi-line lists:
  - `all`: Trailing commas everywhere valid (arrays, objects, function parameters/arguments).
  - `es5`: Trailing commas in arrays and objects, but not function parameters/arguments.
  - `none`: No trailing commas.
- **Example:**
  ```js
  // trailingComma: all
  function sum(
    firstValue,
    secondValue,
  ) {
    return firstValue + secondValue;
  }

  // trailingComma: none
  function sum(
    firstValue,
    secondValue
  ) {
    return firstValue + secondValue;
  }
  ```

#### `bracketSpacing`
- **Default:** `true`
- **What it does:** Adds spaces inside single-line object braces (`{ a: 1 }` vs `{a: 1}`).
- **Example:**
  ```js
  // bracketSpacing: true
  const user = { id: 1 };

  // bracketSpacing: false
  const user = {id: 1};
  ```

#### `arrowParens`
- **Default:** `always` | **Options:** `always`, `avoid`
- **What it does:** Always wraps single-parameter arrow functions in parentheses (`(x) => x`), or omits them when possible (`x => x`).
- **Example:**
  ```js
  // arrowParens: always
  const double = (x) => x * 2;

  // arrowParens: avoid
  const double = x => x * 2;
  ```

---

### HTML & JSX

#### `jsxSingleQuote`
- **Default:** `false`
- **What it does:** Uses single quotes instead of double quotes inside JSX attributes.
- **Example:**
  ```jsx
  // jsxSingleQuote: false
  <Button label="Save" />

  // jsxSingleQuote: true
  <Button label='Save' />
  ```

#### `bracketSameLine`
- **Default:** `false`
- **What it does:** When a multi-line HTML or JSX tag wraps its attributes, puts the closing `>` on the same line as the last attribute (`true`) instead of on its own line (`false`).
- **Example:**
  ```html
  <!-- bracketSameLine: false -->
  <button
    type="button"
    class="primary"
  >
    Save
  </button>

  <!-- bracketSameLine: true -->
  <button
    type="button"
    class="primary">
    Save
  </button>
  ```

#### `singleAttributePerLine`
- **Default:** `false`
- **What it does:** Forces every attribute in HTML/JSX elements onto its own line, even if the tag would otherwise fit within `printWidth`.
- **Example (`singleAttributePerLine: true`):**
  ```html
  <input
    type="email"
    placeholder="you@example.com" />
  ```

#### `htmlWhitespaceSensitivity`
- **Default:** `css` | **Options:** `css`, `strict`, `ignore`
- **What it does:** Controls how HTML handles whitespace around inline tags like `<span>` or `<a>`:
  - `css`: Preserves whitespace sensitivity around inline tags (`<p>Hello<span>world</span></p>` stays together) while formatting block tags cleanly.
  - `strict`: Treats whitespace around all tags as significant.
  - `ignore`: Treats whitespace around tags as insignificant and breaks tags freely onto separate lines.

#### `vueIndentScriptAndStyle`
- **Default:** `false`
- **What it does:** When `true`, indents top-level `<script>` and `<style>` tag contents by one level.

---

### Markdown & Pragmas

#### `proseWrap`
- **Default:** `preserve` | **Options:** `always`, `never`, `preserve`
- **What it does:** Controls how Markdown paragraphs wrap against `printWidth`:
  - `always`: Wraps paragraphs to fit `printWidth`.
  - `never`: Unwraps each paragraph onto a single line (while preserving explicit hard line breaks).
  - `preserve`: Keeps your existing paragraph line breaks as written.

#### `requirePragma`
- **Default:** `false`
- **What it does:** When `true`, VCode only formats files that contain an `@format` pragma comment at the top of the file:
  ```js
  /** @format */
  ```
  ```html
  <!-- @format -->
  ```

#### `insertPragma`
- **Default:** `false`
- **What it does:** When `true`, VCode automatically inserts an `@format` pragma at the top of formatted files that do not already have one.

---

## Ignoring Specific Blocks

To tell the formatter to leave a specific statement, rule, element, or Markdown block untouched, place a `formatter-ignore` comment right before it:

- **JS / TS / JSONC:** `// formatter-ignore` or `/* formatter-ignore */`
- **CSS / SCSS:** `/* formatter-ignore */`
- **HTML / Markdown:** `<!-- formatter-ignore -->`

```js
// formatter-ignore
const matrix = [
  1, 0, 0,
  0, 1, 0,
  0, 0, 1,
];
```
