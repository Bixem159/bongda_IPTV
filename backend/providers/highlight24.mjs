import { DEFAULT_UA, fetchText } from '../lib/http.mjs';

const HIGHLIGHT_URL = 'https://www.24h.com.vn/video-highlight-c953.html';
const BASE = 'https://www.24h.com.vn';

function decodeHtmlEntities(s) {
  return (s || '')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#039;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>');
}

export async function fetchHighlights() {
  const res = await fetchText(HIGHLIGHT_URL, { timeoutMs: 8000 });
  const html = res.text;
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

    let rawTitle = decodeHtmlEntities(linkMatch[2].replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim());
    if (!rawTitle) {
      const titleAttr = art.match(/title=["']([^"']+)["']/i);
      rawTitle = titleAttr ? decodeHtmlEntities(titleAttr[1]) : 'Highlight Bóng đá';
    }
    rawTitle = rawTitle.replace(/^Video bóng đá\s*/i, '').trim();
    const paren = rawTitle.match(/^(.*?)\s*\(([^)]+)\)$/);
    const title = paren ? paren[1].trim() : rawTitle;
    const league = paren ? paren[2].trim() : 'Highlight 24h';

    const imgMatch = art.match(/<img\b[^>]*?(?:data-original|data-src|src)=["']([^"']+)["']/i);
    const poster = imgMatch ? imgMatch[1] : '';

    results.push({
      id: `hl24:${Buffer.from(href).toString('base64url')}`,
      provider: 'HighLight 24h',
      type: 'highlight',
      title,
      league,
      commentator: '',
      homeTeam: '',
      awayTeam: '',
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

export async function resolveStreams(articleUrl) {
  const res = await fetchText(articleUrl, {
    headers: { Referer: BASE },
    timeoutMs: 8000,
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
