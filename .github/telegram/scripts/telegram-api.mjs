/**
 * Minimal, zero-dependency Telegram Bot API client for GitHub Actions scripts.
 */

export function escapeHtml(text) {
  return String(text ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

/**
 * Converts inline `code` spans in plain text into Telegram HTML <code> tags
 * while escaping all surrounding HTML characters.
 */
export function formatInlineCodeToHtml(text) {
  const parts = String(text ?? '').split(/(`[^`]+`)/g);
  return parts
    .map((part) => {
      if (part.startsWith('`') && part.endsWith('`') && part.length >= 2) {
        return `<code>${escapeHtml(part.slice(1, -1))}</code>`;
      }
      return escapeHtml(part);
    })
    .join('');
}

export async function sendTelegramMessage({
  botToken,
  chatId,
  text,
  parseMode = 'HTML',
  disableWebPagePreview = true,
  replyMarkup = undefined,
}) {
  if (!botToken) {
    throw new Error('Missing TELEGRAM_BOT_TOKEN');
  }
  if (!chatId) {
    throw new Error('Missing target Telegram chat ID');
  }

  const payload = {
    chat_id: chatId,
    text,
    parse_mode: parseMode,
    disable_web_page_preview: disableWebPagePreview,
  };
  if (replyMarkup) {
    payload.reply_markup = replyMarkup;
  }

  const response = await fetch(`https://api.telegram.org/bot${botToken}/sendMessage`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });

  const data = await response.json();
  if (!response.ok || !data.ok) {
    throw new Error(
      `Telegram API error (${response.status}): ${data.description || JSON.stringify(data)}`
    );
  }
  return data.result;
}
