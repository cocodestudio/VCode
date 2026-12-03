# Per-Project Settings Overrides in VCode

Your global VCode settings (font size, tab size, word wrap, auto-indent, and so on) apply to every project by default. When you work on a project that follows different conventions—for example, a 4-space workspace when your global default is 2 spaces—you can override those editor settings for that project alone without touching your global preferences.

---

## Where Project Overrides Live

VCode checks two locations inside your project folder:

1. **`<project-root>/project_settings.json`** *(recommended)*
2. **`<project-root>/.vcode/meta/project.json`** (inside a `"settings"` object)

If `project_settings.json` exists, VCode reads it first. Otherwise, it falls back to `.vcode/meta/project.json`.

> **Tip:** Put `project_settings.json` in your project root if you want to commit and share editor settings with collaborators on Git, or use `.vcode/meta/project.json` if you want to keep overrides local.

---

## Supported Override Properties

You only need to include the keys you want to override. Any key you omit continues to use your global setting.

| Property | Type | What it controls |
|---|---|---|
| `tabSize` | `number` | Number of spaces per indentation level (e.g. `2` or `4`). |
| `insertSpaces` | `boolean` | `true` inserts spaces when pressing Tab; `false` inserts real tab characters (`\t`). |
| `autoIndent` | `boolean` | Automatically indents new lines to match the surrounding block. |
| `formatOnSave` | `boolean` | Automatically formats supported files whenever you save them. |
| `autoCloseBrackets` | `boolean` | Automatically inserts matching `)`, `]`, `}`, and quotes as you type. |
| `autoCloseHtmlTags` | `boolean` | Automatically inserts closing tags like `</div>` in HTML/JSX files. |
| `fontSize` | `number` | Editor code font size (in `sp`) for this project. |
| `wordWrap` | `boolean` | Wraps long lines visually inside the editor instead of scrolling horizontally. |

---

## Examples

### Example 1: 4-Space Project With Format-on-Save (`project_settings.json`)

Create `project_settings.json` in the root folder of your project:

```json
{
  "tabSize": 4,
  "insertSpaces": true,
  "formatOnSave": true,
  "wordWrap": true
}
```

### Example 2: Tab-Indented Project With Larger Font (`project_settings.json`)

```json
{
  "tabSize": 4,
  "insertSpaces": false,
  "autoIndent": true,
  "fontSize": 16
}
```

### Example 3: Using `.vcode/meta/project.json`

If you already have `.vcode/meta/project.json`, place the overrides under a `"settings"` key:

```json
{
  "settings": {
    "tabSize": 2,
    "insertSpaces": true,
    "autoCloseBrackets": true,
    "autoCloseHtmlTags": true
  }
}
```

---

## How VCode Protects Your Global Settings

Project overrides are **non-destructive**:

- When you open a project with `project_settings.json`, VCode merges those values on top of your global settings in memory for that session.
- If you change an unrelated setting in **Settings → Editor** while that project is open, VCode does **not** overwrite your global defaults with the project's temporary overrides.
- When you switch to another project that has no `project_settings.json`, your original global settings are used again.

---

## Looking to Customize Code Style Rules?

`project_settings.json` controls **editor behavior** (`tabSize`, `insertSpaces`, `formatOnSave`, `wordWrap`, etc.). If you also want per-project **code formatting rules** (such as quotes, semicolons, trailing commas, line width, or Markdown prose wrapping), use a `.formatterrc` file—see [Code Formatter Guide](CODE_FORMATTER_GUIDE.md).
