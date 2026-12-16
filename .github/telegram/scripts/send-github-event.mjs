import fs from 'node:fs';
import { escapeHtml, sendTelegramMessage } from './telegram-api.mjs';

function smartExcerpt(text, maxLen = 200) {
  const clean = String(text ?? '')
    .split(/\r?\n/)
    .map((line) => line.trim())
    // Skip top-level version title lines like "# VCode 7.1.0" so the 200-char excerpt
    // highlights actual changes instead of repeating the release title.
    .filter((line) => line && !/^#\s+vcode\b/i.test(line))
    .join('\n')
    .trim();

  if (!clean || clean.length <= maxLen) return clean;

  const window = clean.slice(0, maxLen);
  // Prefer ending at a complete sentence if one finishes past ~40% of the budget.
  const sentenceEnd = Math.max(
    window.lastIndexOf('. '),
    window.lastIndexOf('.\n'),
    window.lastIndexOf('! '),
    window.lastIndexOf('? ')
  );
  if (sentenceEnd >= Math.floor(maxLen * 0.4)) {
    return window.slice(0, sentenceEnd + 1).trimEnd();
  }

  // Otherwise break cleanly at the last whitespace before maxLen, avoiding unclosed `code` or **bold**.
  const lastSpace = window.lastIndexOf(' ');
  let cut = (lastSpace > 40 ? window.slice(0, lastSpace) : window.slice(0, maxLen - 1)).trimEnd();
  if ((cut.match(/`/g) || []).length % 2 !== 0) {
    cut = cut.slice(0, cut.lastIndexOf('`')).trimEnd();
  }
  if ((cut.match(/\*\*/g) || []).length % 2 !== 0) {
    cut = cut.slice(0, cut.lastIndexOf('**')).trimEnd();
  }
  return `${cut}…`;
}

function formatInlineMarkdown(text) {
  // Split out inline `code` first so asterisks/brackets inside code aren't formatted.
  const parts = String(text ?? '').split(/(`[^`]+`)/g);
  return parts
    .map((part) => {
      if (part.startsWith('`') && part.endsWith('`') && part.length >= 2) {
        return `<code>${escapeHtml(part.slice(1, -1))}</code>`;
      }
      let html = escapeHtml(part);
      html = html.replace(/\[([^\]]+)\]\((https?:\/\/[^)\s]+)\)/g, '<a href="$2">$1</a>');
      html = html.replace(/\*\*([^*]+)\*\*/g, '<b>$1</b>');
      html = html.replace(/__([^_]+)__/g, '<b>$1</b>');
      html = html.replace(/(^|[\s(])\*([^*\n]+)\*(?=[\s).,!?:;]|$)/g, '$1<i>$2</i>');
      return html;
    })
    .join('');
}

function markdownToTelegramHtml(markdown) {
  const lines = String(markdown ?? '').split(/\r?\n/);
  const out = [];

  for (const rawLine of lines) {
    const trimmed = rawLine.trim();
    if (!trimmed) {
      out.push('');
      continue;
    }

    const headingMatch = trimmed.match(/^#{1,6}\s+(.+)$/);
    if (headingMatch) {
      out.push(`<b>${formatInlineMarkdown(headingMatch[1])}</b>`);
      continue;
    }

    const quoteMatch = trimmed.match(/^>\s*(.+)$/);
    if (quoteMatch) {
      out.push(`<blockquote>${formatInlineMarkdown(quoteMatch[1])}</blockquote>`);
      continue;
    }

    const bulletMatch = rawLine.match(/^(\s*)[-*]\s+(.+)$/);
    if (bulletMatch) {
      const indent = bulletMatch[1].length >= 2 ? '  ' : '';
      out.push(`${indent}• ${formatInlineMarkdown(bulletMatch[2])}`);
      continue;
    }

    out.push(formatInlineMarkdown(trimmed));
  }

  return out.join('\n').replace(/\n{3,}/g, '\n\n').trim();
}

function truncate(text, maxLen = 900) {
  const clean = String(text ?? '').trim();
  if (!clean) return '';
  if (clean.length <= maxLen) return clean;
  return `${clean.slice(0, maxLen - 1).trimEnd()}…`;
}

function formatRelease(event) {
  const rel = event.release;
  const repo = event.repository?.full_name || 'cocodestudio/VCode';
  const rawTag = rel.tag_name || rel.name || 'New Release';
  const tag = escapeHtml(rawTag);
  const title = escapeHtml(rel.name || rawTag);
  const author = escapeHtml(rel.author?.login || 'maintainer');
  const excerpt = smartExcerpt(rel.body, 200);
  const body = markdownToTelegramHtml(excerpt);
  const version = String(rawTag).replace(/^v/i, '');
  const changelogUrl = `https://github.com/${repo}/blob/master/changelogs/${encodeURIComponent(version)}.md`;
  const assets = Array.isArray(rel.assets) ? rel.assets : [];
  const apkAsset = assets.find((a) => a.name?.endsWith('.apk'));

  const lines = [
    `🚀 <b>New VCode Release: ${title}</b>`,
    `📦 <code>${escapeHtml(repo)}</code> · Tag <code>${tag}</code> · by @${author}`,
  ];

  if (body) {
    lines.push('', body);
  }
  lines.push('', `📖 <a href="${changelogUrl}">Read full changelog (${escapeHtml(version)})</a>`);

  const buttons = [[{ text: '📋 View Release', url: rel.html_url }]];
  if (apkAsset?.browser_download_url) {
    buttons[0].push({ text: '⬇️ Download APK', url: apkAsset.browser_download_url });
  }

  return {
    // Post only to Community; Telegram's linked Discussion Group auto-forwards it once to Chat.
    targets: ['community'],
    text: lines.join('\n'),
    replyMarkup: { inline_keyboard: buttons },
  };
}

function formatIssue(event) {
  const issue = event.issue;
  const action = event.action;
  const repo = event.repository?.full_name || 'cocodestudio/VCode';
  const user = escapeHtml(issue.user?.login || 'user');
  const title = escapeHtml(issue.title);
  const body = escapeHtml(truncate(issue.body, 400));

  const badge =
    action === 'opened'
      ? '🐛 <b>New Issue Opened</b>'
      : action === 'closed'
        ? '✅ <b>Issue Closed</b>'
        : '🔄 <b>Issue Reopened</b>';

  const lines = [
    `${badge} (#${issue.number})`,
    `<b>${title}</b>`,
    `👤 by <code>${user}</code> in <code>${escapeHtml(repo)}</code>`,
  ];

  if (action === 'opened' && body) {
    lines.push('', `<blockquote>${body}</blockquote>`);
  }

  return {
    targets: ['group'],
    text: lines.join('\n'),
    replyMarkup: {
      inline_keyboard: [[{ text: `🔗 Open Issue #${issue.number}`, url: issue.html_url }]],
    },
  };
}

function formatPullRequest(event) {
  const pr = event.pull_request;
  const action = event.action;
  const repo = event.repository?.full_name || 'cocodestudio/VCode';
  const user = escapeHtml(pr.user?.login || 'contributor');
  const title = escapeHtml(pr.title);
  const base = escapeHtml(pr.base?.ref || 'master');
  const head = escapeHtml(pr.head?.ref || 'branch');

  let badge = '🔀 <b>Pull Request Updated</b>';
  if (action === 'opened') badge = '✨ <b>New Pull Request Opened</b>';
  else if (action === 'reopened') badge = '🔄 <b>Pull Request Reopened</b>';
  else if (action === 'closed' && pr.merged) badge = '🎉 <b>Pull Request Merged!</b>';
  else if (action === 'closed') badge = '🚫 <b>Pull Request Closed</b>';

  const lines = [
    `${badge} (#${pr.number})`,
    `<b>${title}</b>`,
    `🌿 <code>${head}</code> → <code>${base}</code> · 👤 <code>${user}</code>`,
    `📦 <code>${escapeHtml(repo)}</code>`,
  ];

  const body = escapeHtml(truncate(pr.body, 350));
  if (action === 'opened' && body) {
    lines.push('', `<blockquote>${body}</blockquote>`);
  }

  return {
    targets: ['group'],
    text: lines.join('\n'),
    replyMarkup: {
      inline_keyboard: [[{ text: `🔗 View PR #${pr.number}`, url: pr.html_url }]],
    },
  };
}

async function fetchReleaseByTag(repo, tag, githubToken) {
  const headers = {
    Accept: 'application/vnd.github+json',
    'User-Agent': 'vcode-telegram-notifier',
  };
  if (githubToken) {
    headers.Authorization = `Bearer ${githubToken}`;
  }

  const res = await fetch(
    `https://api.github.com/repos/${repo}/releases/tags/${encodeURIComponent(tag)}`,
    { headers }
  );
  if (!res.ok) {
    throw new Error(`Failed to fetch release "${tag}" from ${repo} (${res.status})`);
  }
  return res.json();
}

async function main() {
  const releaseTag = process.env.RELEASE_TAG?.trim();
  const repo = process.env.GITHUB_REPOSITORY || 'cocodestudio/VCode';
  let eventLabel = '';
  let formatted;

  if (releaseTag) {
    eventLabel = `release (${releaseTag})`;
    const release = await fetchReleaseByTag(repo, releaseTag, process.env.GITHUB_TOKEN);
    formatted = formatRelease({
      release,
      repository: { full_name: repo },
    });
  } else {
    const eventName = process.env.GITHUB_EVENT_NAME;
    const eventPath = process.env.GITHUB_EVENT_PATH;
    if (!eventName || !eventPath || !fs.existsSync(eventPath)) {
      throw new Error('Missing GITHUB_EVENT_NAME or GITHUB_EVENT_PATH');
    }

    eventLabel = eventName;
    const event = JSON.parse(fs.readFileSync(eventPath, 'utf8'));
    if (eventName === 'release') {
      formatted = formatRelease(event);
    } else if (eventName === 'issues') {
      formatted = formatIssue(event);
    } else if (eventName === 'pull_request' || eventName === 'pull_request_target') {
      formatted = formatPullRequest(event);
    } else {
      console.log(`Unsupported event "${eventName}", skipping.`);
      return;
    }
  }

  const botToken = process.env.TELEGRAM_BOT_TOKEN;
  const chatMap = {
    community: process.env.TELEGRAM_COMMUNITY_CHAT_ID,
    group: process.env.TELEGRAM_GROUP_CHAT_ID,
  };

  for (const target of formatted.targets) {
    const chatId = chatMap[target];
    if (!chatId) {
      console.warn(`Skipping target "${target}" because chat ID secret is not set.`);
      continue;
    }
    await sendTelegramMessage({
      botToken,
      chatId,
      text: formatted.text,
      parseMode: 'HTML',
      replyMarkup: formatted.replyMarkup,
    });
    console.log(`Sent ${eventLabel} notification to ${target}.`);
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
