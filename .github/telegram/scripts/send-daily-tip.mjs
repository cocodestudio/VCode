import fs from 'node:fs';
import path from 'node:path';
import { escapeHtml, formatInlineCodeToHtml, sendTelegramMessage } from './telegram-api.mjs';

const ROOT = process.cwd();
const TIPS_PATH = path.join(ROOT, '.github', 'telegram', 'easter-eggs.json');
const STATE_PATH = path.join(ROOT, '.github', 'telegram', 'posted-tips.json');

function loadJson(filePath, fallback) {
  if (!fs.existsSync(filePath)) return fallback;
  return JSON.parse(fs.readFileSync(filePath, 'utf8'));
}

export function selectNextTip(tips, state) {
  if (!Array.isArray(tips) || tips.length === 0) {
    throw new Error('easter-eggs.json contains no tips');
  }

  let cycle = Number.isInteger(state.cycle) && state.cycle > 0 ? state.cycle : 1;
  let postedIds = Array.isArray(state.postedIds) ? [...state.postedIds] : [];

  let unposted = tips.filter((tip) => !postedIds.includes(tip.id));
  if (unposted.length === 0) {
    // Every tip in the catalog has been shared once; start a fresh cycle
    // while avoiding repeating yesterday's tip back-to-back.
    cycle += 1;
    postedIds = [];
    unposted = tips.filter((tip) => tip.id !== state.lastPostedId);
    if (unposted.length === 0) {
      unposted = [...tips];
    }
  }

  const chosen = unposted[0];
  const updatedPostedIds = [...postedIds, chosen.id];
  const updatedState = {
    cycle,
    postedIds: updatedPostedIds,
    lastPostedAt: new Date().toISOString(),
    lastPostedId: chosen.id,
  };

  return {
    tip: chosen,
    positionInCycle: updatedPostedIds.length,
    totalTips: tips.length,
    updatedState,
  };
}

export function formatTipMessage(tip, positionInCycle, totalTips) {
  const title = escapeHtml(tip.title);
  const body = formatInlineCodeToHtml(tip.body);
  const category = escapeHtml(tip.category || 'Tip');

  return [
    `💡 <b>Do you know? — ${title}</b>`,
    '',
    body,
    '',
    `<i>🏷️ ${category} · Tip ${positionInCycle}/${totalTips}</i>`,
  ].join('\n');
}

async function main() {
  const dryRun = process.argv.includes('--dry-run');
  const tips = loadJson(TIPS_PATH, []);
  const state = loadJson(STATE_PATH, { cycle: 1, postedIds: [], lastPostedAt: null, lastPostedId: null });

  const { tip, positionInCycle, totalTips, updatedState } = selectNextTip(tips, state);
  const message = formatTipMessage(tip, positionInCycle, totalTips);

  if (dryRun) {
    console.log('--- DRY RUN MESSAGE ---');
    console.log(message);
    console.log('--- NEXT STATE ---');
    console.log(JSON.stringify(updatedState, null, 2));
    return;
  }

  const botToken = process.env.TELEGRAM_BOT_TOKEN;
  const communityChatId = process.env.TELEGRAM_COMMUNITY_CHAT_ID;

  await sendTelegramMessage({
    botToken,
    chatId: communityChatId,
    text: message,
    parseMode: 'HTML',
  });

  fs.writeFileSync(STATE_PATH, `${JSON.stringify(updatedState, null, 2)}\n`, 'utf8');
  console.log(`Posted tip "${tip.id}" (${positionInCycle}/${totalTips}, cycle ${updatedState.cycle}).`);
}

if (import.meta.url === `file://${process.argv[1]}` || process.argv[1]?.endsWith('send-daily-tip.mjs')) {
  main().catch((err) => {
    console.error(err);
    process.exit(1);
  });
}
