import { DEFAULT_UA, fetchJson, fetchText } from '../lib/http.mjs';

const API_URL = 'https://tv-web.api.vinasports.com.vn/api/v2/publish/events/';
const SITE_URL = 'https://onplus.com.vn';
const FOOTBALL_BLOCK_REGEX = /CHAMPIONS|EUROPA|CONFERENCE|LA LIGA|LIGUE 1|BÓNG ĐÁ|HIGHLIGHT|FOOTBALL|UEFA|PREMIER|SERIE A|BUNDESLIGA/i;

let cachedBuildId = null;
let buildIdExpiresAt = 0;

async function getBuildId() {
  if (cachedBuildId && Date.now() < buildIdExpiresAt) return cachedBuildId;
  const res = await fetchText(SITE_URL, { timeoutMs: 8000 });
  const m = res.text.match(/<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)<\/script>/);
  if (!m) throw new Error('OnPlus __NEXT_DATA__ not found');
  const nextData = JSON.parse(m[1]);
  cachedBuildId = nextData.buildId;
  buildIdExpiresAt = Date.now() + 30 * 60 * 1000;
  return cachedBuildId;
}

export async function fetchHighlights() {
  const json = await fetchJson(API_URL, { timeoutMs: 8000 });
  const blocks = json?.data || [];
  const results = [];
  const seen = new Set();

  for (const block of blocks) {
    const blockName = block?.name || '';
    // Skip TV channel block (user requested football/sports only)
    if (/KÊNH TV/i.test(blockName)) continue;
    if (!FOOTBALL_BLOCK_REGEX.test(blockName)) continue;

    for (const ev of block.events || []) {
      if (!ev?.id || seen.has(ev.id)) continue;
      seen.add(ev.id);
      const target = `id=${encodeURIComponent(ev.id)}&type=${encodeURIComponent(ev.type ?? 2)}`;
      results.push({
        id: `onplus:${ev.id}`,
        provider: 'ON Plus',
        type: 'highlight',
        title: ev.name || 'Highlight',
        league: blockName,
        commentator: '',
        homeTeam: '',
        awayTeam: '',
        homeLogo: '',
        awayLogo: '',
        poster: ev.thumbnail_horizontal || ev.thumbnail || '',
        startTimeEpochSec: ev.created ? Math.floor(Date.parse(ev.created) / 1000) || 0 : 0,
        isLive: Boolean(block.is_live),
        target,
      });
    }
  }
  return results;
}

function collectStreamUrls(node, out = []) {
  if (!node) return out;
  if (typeof node === 'string') {
    if (/^https?:\/\/.*\.(m3u8|mpd|mp4|flv)/i.test(node)) out.push(node);
    return out;
  }
  if (Array.isArray(node)) {
    for (const item of node) collectStreamUrls(item, out);
    return out;
  }
  if (typeof node === 'object') {
    for (const val of Object.values(node)) collectStreamUrls(val, out);
  }
  return out;
}

export async function resolveStreams(query) {
  const buildId = await getBuildId();
  const url = `${SITE_URL}/_next/data/${buildId}/video.json?${query}`;
  const data = await fetchJson(url, {
    headers: { 'User-Agent': DEFAULT_UA, Referer: SITE_URL },
    timeoutMs: 8000,
  });
  const urls = [...new Set(collectStreamUrls(data))];
  const headers = { 'User-Agent': DEFAULT_UA, Referer: SITE_URL };
  return urls.map((u, idx) => ({
    label: `${u.includes('.mpd') ? 'DASH' : 'HLS'} #${idx + 1}`,
    url: u,
    type: u.includes('.mpd') ? 'dash' : 'hls',
    headers,
  }));
}
