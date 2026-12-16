import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const TIPS_PATH = path.join(ROOT, '.github', 'telegram', 'easter-eggs.json');
const RELEASE_NOTES_DIR = path.join(ROOT, 'tmp', 'release_notes');
const DOCS_DIR = path.join(ROOT, 'docs');

function slugify(text) {
  return String(text)
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48);
}

function readLatestReleaseNotes() {
  if (!fs.existsSync(RELEASE_NOTES_DIR)) return [];
  const files = fs
    .readdirSync(RELEASE_NOTES_DIR)
    .filter((f) => f.endsWith('.md'))
    .sort()
    .reverse();

  return files.slice(0, 2).map((file) => ({
    source: `tmp/release_notes/${file}`,
    content: fs.readFileSync(path.join(RELEASE_NOTES_DIR, file), 'utf8'),
  }));
}

function readDocs() {
  if (!fs.existsSync(DOCS_DIR)) return [];
  return fs
    .readdirSync(DOCS_DIR)
    .filter((f) => f.endsWith('.md'))
    .map((file) => ({
      source: `docs/${file}`,
      content: fs.readFileSync(path.join(DOCS_DIR, file), 'utf8'),
    }));
}

function extractFeatureCandidatesDeterministic(sources) {
  const candidates = [];
  for (const { source, content } of sources) {
    const lines = content.split(/\r?\n/);
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i].trim();
      // Match release note headings or bold feature bullets:
      // e.g. "- **Short 'Format' Tile Label (`...`)**:"
      const bulletMatch = line.match(/^-\s+\*\*([^*]+)\*\*\s*:?\s*(.*)$/);
      if (bulletMatch) {
        const rawTitle = bulletMatch[1].replace(/\([^)]*\)/g, '').trim();
        let body = bulletMatch[2].trim();
        if (!body && i + 1 < lines.length) {
          const next = lines[i + 1].trim();
          if (next.startsWith('- ')) {
            body = next.slice(2).trim();
          }
        }
        if (rawTitle.length >= 6 && body.length >= 25) {
          candidates.push({
            id: slugify(rawTitle),
            title: rawTitle,
            body,
            category: 'What’s New',
            source,
          });
        }
      }
    }
  }
  return candidates;
}

async function extractWithGemini(apiKey, existingTips, sources) {
  const existingSummary = existingTips.map((t) => `- ${t.id}: ${t.title}`).join('\n');
  const docsText = sources
    .map((s) => `### ${s.source}\n${s.content.slice(0, 8000)}`)
    .join('\n\n');

  const prompt = [
    'You maintain a "Do you know?" daily tips catalog for VCode (an Android IDE for web development).',
    'Review the existing tips and the latest release notes/docs below.',
    'Identify ONLY genuinely new, non-obvious, user-facing features or hidden productivity tips that are NOT already covered by existing tips.',
    'Skip internal refactors, performance plumbing, or bug fixes unless they expose a useful user-facing capability.',
    'DO NOT include any tips about NPM, node_modules, package installation, or the package manager (partially implemented and excluded until explicitly requested by the owner).',
    'Return ONLY a JSON array of objects with keys: id (kebab-case), title (max 60 chars), body (1-2 friendly sentences using backticks for filenames/settings), category (Editor|Formatting|Settings|Productivity|Web Preview|Git|Terminal|Tooling), source.',
    'If there are no new user-facing tips to add, return [].',
    '',
    'EXISTING TIPS:',
    existingSummary,
    '',
    'RECENT DOCS & RELEASE NOTES:',
    docsText,
  ].join('\n');

  const url = `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${encodeURIComponent(apiKey)}`;
  const response = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      contents: [{ parts: [{ text: prompt }] }],
      generationConfig: {
        responseMimeType: 'application/json',
        temperature: 0.2,
      },
    }),
  });

  if (!response.ok) {
    throw new Error(`Gemini API failed with status ${response.status}`);
  }

  const data = await response.json();
  const rawText = data?.candidates?.[0]?.content?.parts?.[0]?.text || '[]';
  const parsed = JSON.parse(rawText);
  return Array.isArray(parsed) ? parsed : [];
}

// Exclude partially implemented NPM/package-manager features unless explicitly enabled.
const EXCLUDED_TOPIC_PATTERN = /\b(npm|npx|node_modules|package manager|package-lock|yarn|pnpm)\b/i;

function isExcludedTopic(item) {
  if (process.env.ALLOW_NPM_TIPS === 'true') return false;
  const combined = `${item.id ?? ''} ${item.title ?? ''} ${item.body ?? ''}`;
  return EXCLUDED_TOPIC_PATTERN.test(combined);
}

function mergeTips(existingTips, candidates) {
  const seenIds = new Set(existingTips.map((t) => t.id));
  const seenTitles = new Set(existingTips.map((t) => t.title.toLowerCase()));
  const added = [];

  for (const item of candidates) {
    if (!item || !item.title || !item.body) continue;
    if (isExcludedTopic(item)) continue;
    const id = slugify(item.id || item.title);
    const normTitle = String(item.title).trim().toLowerCase();
    if (!id || seenIds.has(id) || seenTitles.has(normTitle)) continue;

    seenIds.add(id);
    seenTitles.add(normTitle);
    added.push({
      id,
      title: String(item.title).trim(),
      body: String(item.body).trim(),
      category: String(item.category || 'Productivity').trim(),
      source: String(item.source || 'tmp/release_notes').trim(),
    });
  }

  return { merged: [...existingTips, ...added], added };
}

async function main() {
  const existingTips = fs.existsSync(TIPS_PATH)
    ? JSON.parse(fs.readFileSync(TIPS_PATH, 'utf8'))
    : [];

  const sources = [...readLatestReleaseNotes(), ...readDocs()];
  if (sources.length === 0) {
    console.log('No release notes or docs found to scan.');
    return;
  }

  let candidates = [];
  const geminiKey = process.env.GEMINI_API_KEY;
  if (geminiKey) {
    try {
      console.log('Using Gemini API to extract new user-facing tips...');
      candidates = await extractWithGemini(geminiKey, existingTips, sources);
    } catch (err) {
      console.warn(`Gemini extraction failed (${err.message}); falling back to deterministic parser.`);
      candidates = extractFeatureCandidatesDeterministic(sources);
    }
  } else {
    console.log('GEMINI_API_KEY not set; using deterministic release-notes parser.');
    candidates = extractFeatureCandidatesDeterministic(sources);
  }

  // Cap per-run additions to avoid flooding the catalog from a single large changelog.
  const { merged, added } = mergeTips(existingTips, candidates.slice(0, 5));
  if (added.length === 0) {
    console.log('No new tips to add; easter-eggs.json is up to date.');
    return;
  }

  fs.writeFileSync(TIPS_PATH, `${JSON.stringify(merged, null, 2)}\n`, 'utf8');
  console.log(`Added ${added.length} new tip(s): ${added.map((t) => t.id).join(', ')}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
