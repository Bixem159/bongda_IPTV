import { DEFAULT_UA, fetchText } from '../lib/http.mjs';

const BASE = 'https://www.24h.com.vn';
const HIGHLIGHT_URLS = [
  'https://www.24h.com.vn/video-highlight-c953.html',
  'https://www.24h.com.vn/video-bong-da-hot-c508.html',
];

function decodeHtmlEntities(s) {
  return (s || '')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#0?39;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&nbsp;/g, ' ');
}

function stripTags(s) {
  return (s || '')
    .replace(/<[^>]+>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function pickImage(art) {
  for (const re of [
    /<img\b[^>]*\bdata-original=["']([^"']+)["']/i,
    /<img\b[^>]*\bdata-src=["']([^"']+)["']/i,
    /<img\b[^>]*\bsrc=["']([^"']+)["']/i,
  ]) {
    const m = art.match(re);
    if (m && m[1] && !m[1].startsWith('data:')) return decodeHtmlEntities(m[1]);
  }
  return '';
}

function pickRawTitle(art, linkMatch) {
  const candidates = [];
  const h3 = art.match(/<h3[^>]*>([\s\S]*?)<\/h3>/i);
  if (h3) candidates.push(stripTags(h3[1]));
  const alt = art.match(/<img\b[^>]*\balt=["']([^"']+)["']/i);
  if (alt) candidates.push(decodeHtmlEntities(alt[1]));
  const titleAttr = art.match(/\btitle=["']([^"']+)["']/i);
  if (titleAttr) candidates.push(decodeHtmlEntities(titleAttr[1]));
  if (linkMatch) {
    const linkText = stripTags(linkMatch[2].replace(/<img\b[^>]*>/gi, ' '));
    if (linkText) candidates.push(decodeHtmlEntities(linkText));
  }
  return candidates.map((s) => stripTags(s)).find((s) => s.length > 3) || 'Highlight Bóng đá';
}

export function parseHighlightsFromHtml(html) {
  const results = [];
  const seen = new Set();
  const cardRegex = /<article\b[\s\S]*?<\/article>/gi;
  const articles = html.match(cardRegex) || [];
  for (const art of articles) {
    const linkMatch = art.match(/href=["']([^"']*video-bong-da[^"']+)["'][^>]*>([\s\S]*?)<\/a>/i);
    if (!linkMatch) continue;
    const href = linkMatch[1].startsWith('http') ? linkMatch[1] : `${BASE}${linkMatch[1]}`;
    if (seen.has(href)) continue;
    seen.add(href);

    let rawTitle = pickRawTitle(art, linkMatch);
    rawTitle = rawTitle.replace(/^Video bóng đá\s*/i, '').trim();
    const paren = rawTitle.match(/^(.*?)\s*\(([^)]+)\)$/);
    const title = (paren ? paren[1].trim() : rawTitle) || 'Highlight Bóng đá';
    const league = (paren ? paren[2].trim() : '') || 'Highlight 24h';
    const poster = pickImage(art);

    const matchPart = title.split(':')[0].trim();
    const teams = matchPart.split(/\s+-\s+/).map((s) => s.trim()).filter(Boolean);
    const homeTeam = teams.length >= 2 ? teams[0] : '';
    const awayTeam = teams.length >= 2 ? teams[1] : '';

    results.push({
      id: `hl24:${Buffer.from(href).toString('base64url')}`,
      provider: 'HighLight 24h',
      type: 'highlight',
      title,
      league,
      commentator: '',
      homeTeam,
      awayTeam,
      homeLogo: '',
      awayLogo: '',
      poster,
      startTimeEpochSec: 0,
      isLive: false,
      target: href,
    });
    if (results.length >= 25) break;
  }
  return results;
}

export async function fetchHighlights() {
  let lastError = null;
  for (const url of HIGHLIGHT_URLS) {
    try {
      const res = await fetchText(url, {
        headers: { 'User-Agent': DEFAULT_UA },
        timeoutMs: 15000,
      });
      if (res.status < 200 || res.status >= 300) continue;
      const items = parseHighlightsFromHtml(res.text);
      if (items.length) return items;
    } catch (err) {
      lastError = err;
    }
  }
  if (lastError) throw lastError;
  return [];
}

export async function resolveStreams(articleUrl) {
  const res = await fetchText(articleUrl, {
    headers: { Referer: BASE },
    timeoutMs: 10000,
  });
  const html = res.text;
  const headers = { 'User-Agent': DEFAULT_UA, Referer: BASE };
  const candidates = [];

  const varStream = html.match(/var\s+urlStream\s*=\s*["']([^"']+)["']/);
  if (varStream) candidates.push(varStream[1]);

  const m3u8Matches = [...html.matchAll(/https?:\/\/[^\s"'\\<>]+\.m3u8[^\s"'\\<>]*/gi)];
  for (const m of m3u8Matches) candidates.push(m[0].replace(/\\\//g, '/'));

  const mp4Matches = [...html.matchAll(/https?:\/\/[^\s"'\\<>]+\.mp4[^\s"'\\<>]*/gi)];
  for (const m of mp4Matches) candidates.push(m[0].replace(/\\\//g, '/'));

  return [...new Set(candidates)].slice(0, 4).map((url, idx) => ({
    label: `${url.includes('.mp4') ? 'MP4' : 'HLS'} #${idx + 1}`,
    url,
    type: url.includes('.mp4') ? 'mp4' : 'hls',
    headers,
  }));
}
