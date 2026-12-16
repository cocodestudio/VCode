import fs from 'node:fs';
import { escapeHtml, sendTelegramMessage } from './telegram-api.mjs';

function truncate(text, maxLen = 900) {
  const clean = String(text ?? '').trim();
  if (!clean) return '';
  if (clean.length <= maxLen) return clean;
  return `${clean.slice(0, maxLen - 1).trimEnd()}…`;
}

function formatRelease(event) {
  const rel = event.release;
  const repo = event.repository?.full_name || 'cocodestudio/VCode';
  const tag = escapeHtml(rel.tag_name || rel.name || 'New Release');
  const title = escapeHtml(rel.name || rel.tag_name);
  const author = escapeHtml(rel.author?.login || 'maintainer');
  const body = escapeHtml(truncate(rel.body, 900));
  const assets = Array.isArray(rel.assets) ? rel.assets : [];
  const apkAsset = assets.find((a) => a.name?.endsWith('.apk'));

  const lines = [
    `🚀 <b>New VCode Release: ${title}</b>`,
    `📦 <code>${escapeHtml(repo)}</code> · Tag <code>${tag}</code> · by @${author}`,
  ];

  if (body) {
    lines.push('', `<b>What’s Changed:</b>\n${body}`);
  }

  const buttons = [[{ text: '📋 View Release Notes', url: rel.html_url }]];
  if (apkAsset?.browser_download_url) {
    buttons[0].push({ text: '⬇️ Download APK', url: apkAsset.browser_download_url });
  }

  return {
    targets: ['community', 'group'],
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
  let formatted;

  if (releaseTag) {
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
    console.log(`Sent ${eventName} notification to ${target}.`);
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
