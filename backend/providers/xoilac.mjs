import { DEFAULT_UA, fetchText } from '../lib/http.mjs';

let cachedHomeUrl = 'https://xoilacvav.tv';

async function getActiveBaseUrl() {
  try {
    const res = await fetchText(cachedHomeUrl, { timeoutMs: 7000 });
    const origin = new URL(res.url).origin;
    cachedHomeUrl = origin;
    return { baseUrl: origin, html: res.text };
  } catch {
    const fallback = await fetchText('https://xoilacz.vip', { timeoutMs: 7000 });
    const origin = new URL(fallback.url).origin;
    cachedHomeUrl = origin;
    return { baseUrl: origin, html: fallback.text };
  }
}

function stripTags(s) {
  return (s || '').replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
}

function extractKickoffEpochSec(href) {
  const m = href.match(/(\d{2})-?(\d{2})-(?:ngay-)?(\d{2})-?(\d{2})-?(\d{4})/);
  if (!m) return 0;
  const [, hh, mm, dd, mo, yyyy] = m;
  const iso = `${yyyy}-${mo}-${dd}T${hh}:${mm}:00+07:00`;
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? 0 : Math.floor(ms / 1000);
}

export async function fetchMatches() {
  const { baseUrl, html } = await getActiveBaseUrl();
  const seen = new Set();
  const results = [];
  const nowSec = Math.floor(Date.now() / 1000);

  // Match anchor tags pointing to /truc-tiep/...
  const anchorRegex = /<a\b[^>]*href=["']([^"']*\/truc-tiep\/[^"']+)["'][^>]*>([\s\S]*?)<\/a>/gi;
  let match;
  while ((match = anchorRegex.exec(html)) !== null) {
    const rawHref = match[1];
    const innerHtml = match[2];
    const fullUrl = rawHref.startsWith('http') ? rawHref : new URL(rawHref, baseUrl).toString();
    if (seen.has(fullUrl)) continue;
    seen.add(fullUrl);

    const imgs = [...innerHtml.matchAll(/<img\b[^>]*?(?:data-src|src)=["']([^"']+)["'][^>]*>/gi)].map((i) => i[1]);
    const text = stripTags(innerHtml);
    if (!text) continue;

    // Extract "Team A vs Team B" or fallback to slug
    const slugName = fullUrl
      .replace(/.*\/truc-tiep\//, '')
      .replace(/-luc-\d+.*$/, '')
      .replace(/-ngay-\d+.*$/, '')
      .replace(/-/g, ' ')
      .trim();

    const startTimeEpochSec = extractKickoffEpochSec(fullUrl);
    if (startTimeEpochSec > 0 && nowSec > startTimeEpochSec + 10800) continue;
    const isLive =
      /live|đang diễn ra|trực tiếp/i.test(text) ||
      (startTimeEpochSec > 0 && nowSec >= startTimeEpochSec && nowSec <= startTimeEpochSec + 7200);

    // Try splitting team names from slug on " vs "
    const vsParts = slugName.split(/\s+vs\s+/i);
    const homeTeam = vsParts.length === 2 ? vsParts[0] : '';
    const awayTeam = vsParts.length === 2 ? vsParts[1] : '';
    const title = vsParts.length === 2 ? `${homeTeam} vs ${awayTeam}` : text.slice(0, 80);

    results.push({
      id: `xoilac:${Buffer.from(fullUrl).toString('base64url')}`,
      provider: 'Xôi Lạc',
      type: 'live',
      title,
      league: 'Bóng đá trực tiếp',
      commentator: '',
      homeTeam,
      awayTeam,
      homeLogo: imgs[0] || '',
      awayLogo: imgs[1] || '',
      poster: imgs[0] || '',
      startTimeEpochSec,
      isLive,
      target: fullUrl,
    });
    if (results.length >= 40) break;
  }
  return results;
}

export async function resolveStreams(matchUrl) {
  const res = await fetchText(matchUrl, {
    headers: { Referer: cachedHomeUrl },
    timeoutMs: 8000,
  });
  const html = res.text;
  const origin = new URL(res.url).origin;
  const headers = { 'User-Agent': DEFAULT_UA, Referer: `${origin}/` };
  const streams = [];

  // 1. Check var list_stream = [[...]]
  const listMatch = html.match(/var\s+list_stream\s*=\s*(\[[\s\S]*?\]);/);
  if (listMatch) {
    try {
      const arr = JSON.parse(listMatch[1]);
      const ajaxUrls = [...new Set(arr.map((item) => Array.isArray(item) ? item[0] : item).filter(Boolean))];
      const settled = await Promise.allSettled(
        ajaxUrls.slice(0, 4).map(async (ajaxUrl, idx) => {
          const r = await fetchText(ajaxUrl, { headers, timeoutMs: 6000 });
          const m3u8 = r.text.match(/https?:\/\/[^\s"'\\<>]+\.(?:m3u8|flv)[^\s"'\\<>]*/i);
          if (m3u8) {
            const url = m3u8[0].replace(/\\\//g, '/');
            return {
              label: `Server ${idx + 1}`,
              url,
              type: url.includes('.flv') ? 'flv' : 'hls',
              headers,
            };
          }
          // Sometimes ajax returns JSON { link / url / stream }
          try {
            const j = JSON.parse(r.text);
            const cand = j.url || j.link || j.stream || j?.data?.url || j?.data?.link;
            if (typeof cand === 'string' && cand.startsWith('http')) {
              return {
                label: `Server ${idx + 1}`,
                url: cand,
                type: cand.includes('.flv') ? 'flv' : 'hls',
                headers,
              };
            }
          } catch {}
          return null;
        })
      );
      for (const s of settled) {
        if (s.status === 'fulfilled' && s.value) streams.push(s.value);
      }
    } catch {}
  }

  // 2. Fallback direct regex scan in HTML
  if (!streams.length) {
    const direct = [...html.matchAll(/https?:\/\/[^\s"'\\<>]+\.(?:m3u8|flv)[^\s"'\\<>]*/gi)]
      .map((m) => m[0].replace(/\\\//g, '/'));
    for (const [i, u] of [...new Set(direct)].slice(0, 4).entries()) {
      streams.push({
        label: `HLS ${i + 1}`,
        url: u,
        type: u.includes('.flv') ? 'flv' : 'hls',
        headers,
      });
    }
  }
  return streams;
}
