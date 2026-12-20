import { DEFAULT_UA, fetchText } from '../lib/http.mjs';

const BASE = 'https://vsc9.vip';
const HTML_TIMEOUT_MS = 15000;

// Extract the React Server Component (RSC) flight payload that Next.js embeds
// in the page as self.__next_f.push([1,"..."]).
function extractRsc(html) {
  const chunks = [];
  const marker = 'self.__next_f.push(';
  let idx = 0;
  while ((idx = html.indexOf(marker, idx)) !== -1) {
    const start = idx + marker.length;
    if (html[start] !== '[') {
      idx = start;
      continue;
    }
    let depth = 0;
    let inStr = false;
    let esc = false;
    let end = -1;
    for (let i = start; i < html.length; i++) {
      const ch = html[i];
      if (inStr) {
        if (esc) esc = false;
        else if (ch === '\\') esc = true;
        else if (ch === '"') inStr = false;
        continue;
      }
      if (ch === '"') inStr = true;
      else if (ch === '[' || ch === '{' || ch === '(') depth++;
      else if (ch === ']' || ch === '}' || ch === ')') {
        depth--;
        if (depth === 0) {
          end = i;
          break;
        }
      }
    }
    if (end < 0) break;
    try {
      const arr = JSON.parse(html.slice(start, end + 1));
      if (Array.isArray(arr) && typeof arr[1] === 'string') chunks.push(arr[1]);
    } catch {}
    idx = end + 1;
  }
  return chunks.join('\n');
}

function objectEndAt(text, start) {
  let depth = 0;
  let inStr = false;
  let esc = false;
  for (let i = start; i < text.length; i++) {
    const ch = text[i];
    if (inStr) {
      if (esc) esc = false;
      else if (ch === '\\') esc = true;
      else if (ch === '"') inStr = false;
      continue;
    }
    if (ch === '"') inStr = true;
    else if (ch === '{') depth++;
    else if (ch === '}') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

function isValidMatch(obj) {
  return Boolean(
    obj &&
      obj.matchId &&
      obj.home &&
      typeof obj.home.name === 'string' &&
      obj.away &&
      typeof obj.away.name === 'string' &&
      (obj.matchTime || (obj.date && obj.time))
  );
}

function matchScore(obj) {
  const lives = Array.isArray(obj.lives) ? obj.lives.length : 0;
  const hasLeague = obj.league && obj.league.name ? 10 : 0;
  return lives * 100 + hasLeague + Object.keys(obj).length;
}

function extractMatchObjects(rsc) {
  const map = new Map();
  const needle = '"matchId":"';
  let pos = 0;
  while ((pos = rsc.indexOf(needle, pos)) !== -1) {
    const brace = rsc.lastIndexOf('{', pos);
    if (brace !== -1) {
      const end = objectEndAt(rsc, brace);
      if (end !== -1) {
        try {
          const obj = JSON.parse(rsc.slice(brace, end + 1));
          if (isValidMatch(obj)) {
            const prev = map.get(obj.matchId);
            if (!prev || matchScore(obj) > matchScore(prev)) map.set(obj.matchId, obj);
          }
        } catch {}
      }
    }
    pos += needle.length;
  }
  return [...map.values()];
}

function kickoffEpochSec(match) {
  const mt = Number(match.matchTime);
  if (Number.isFinite(mt) && mt > 0) return Math.floor(mt);
  if (match.date && match.time) {
    const ms = Date.parse(`${match.date}T${match.time}:00+07:00`);
    if (!Number.isNaN(ms)) return Math.floor(ms / 1000);
  }
  return 0;
}

function extractStreams(match) {
  const streams = [];
  const seen = new Set();
  for (const live of match.lives || []) {
    const commentator = String(live?.commentator || live?.commentatorSource || 'VSC').trim() || 'VSC';
    const source = String(live?.commentatorSource || '').trim();
    const baseLabel =
      source && !commentator.toLowerCase().includes(source.toLowerCase())
        ? `${commentator} (${source})`
        : commentator;
    const candidates = [
      { url: live?.link, suffix: '' },
      { url: live?.linkHls, suffix: ' HLS' },
      { url: live?.linkFlv, suffix: ' FLV' },
    ];
    for (const c of candidates) {
      const url = typeof c.url === 'string' ? c.url.trim() : '';
      if (!url.startsWith('http') || seen.has(url)) continue;
      seen.add(url);
      streams.push({
        label: `${baseLabel}${c.suffix}`,
        url,
        type: /\.flv(\?|$)/i.test(url) ? 'flv' : 'hls',
        headers: { 'User-Agent': DEFAULT_UA },
      });
    }
  }
  return streams;
}

function extractMatchId(target) {
  const s = String(target || '').trim();
  if (!s) return '';
  if (/^https?:\/\//i.test(s)) {
    const last = s.replace(/\/+$/, '').split('/').pop() || '';
    return last.split('-').pop() || '';
  }
  return s;
}

function toItem(match) {
  const home = match.home?.name || '';
  const away = match.away?.name || '';
  const title = home && away ? `${home} vs ${away}` : home || away || 'Bóng đá';
  const league = match.league?.name || 'Bóng đá';
  const statusCode = Number(match.status || 0);
  const isLive = statusCode >= 2 && statusCode <= 4;
  const minutes = Number(match.currentMinutes);
  const statusLabel = isLive ? (Number.isFinite(minutes) && minutes > 0 ? `${minutes}'` : 'LIVE') : '';
  const commentators = [
    ...new Set((match.lives || []).map((l) => String(l?.commentator || '').trim()).filter(Boolean)),
  ];
  const commentator = commentators.slice(0, 3).join(', ');
  const homeLogo = match.home?.logo || '';
  const awayLogo = match.away?.logo || '';

  return {
    id: `vsc:${match.matchId}`,
    provider: 'VSC',
    type: 'live',
    title,
    league,
    commentator,
    homeTeam: home,
    awayTeam: away,
    homeLogo,
    awayLogo,
    poster: homeLogo || awayLogo,
    startTimeEpochSec: kickoffEpochSec(match),
    isLive,
    statusLabel,
    scoreText: isLive ? `${Number(match.homeScores) || 0}-${Number(match.awayScores) || 0}` : '',
    target: match.matchId,
  };
}

async function fetchPage() {
  const res = await fetchText(`${BASE}/`, {
    headers: { 'User-Agent': DEFAULT_UA, Accept: 'text/html,application/xhtml+xml' },
    timeoutMs: HTML_TIMEOUT_MS,
  });
  return res.text;
}

export function parseMatchesFromHtml(html) {
  const rsc = extractRsc(html);
  return extractMatchObjects(rsc);
}

export async function fetchMatches() {
  const html = await fetchPage();
  return parseMatchesFromHtml(html).map(toItem);
}

export async function resolveStreams(matchIdOrUrl) {
  const matchId = extractMatchId(matchIdOrUrl);
  if (!matchId) return [];
  const html = await fetchPage();
  const match = parseMatchesFromHtml(html).find((m) => m.matchId === matchId);
  if (!match) return [];
  return extractStreams(match);
}
