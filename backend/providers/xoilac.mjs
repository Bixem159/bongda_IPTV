import { DEFAULT_UA, fetchText } from '../lib/http.mjs';

let cachedHomeUrl = 'https://xoilacz.vip';

async function getActiveBaseUrl() {
  const candidates = [...new Set([cachedHomeUrl, 'https://xoilacz.vip', 'https://xoilacvav.tv'])];
  try {
    const winner = await Promise.any(
      candidates.map(async (u) => {
        const res = await fetchText(u, { timeoutMs: 5000 });
        return { baseUrl: new URL(res.url).origin, html: res.text };
      })
    );
    cachedHomeUrl = winner.baseUrl;
    return winner;
  } catch (err) {
    throw new Error(`XoiLac unreachable: ${err?.message || 'all domains failed'}`);
  }
}

const UPPER_TOKENS = new Set([
  'FC', 'SC', 'SFC', 'CF', 'AC', 'AS', 'AFC', 'FK', 'SK', 'SV', 'CD', 'UD', 'SD',
  'NK', 'GNK', 'CSKA', 'PSV', 'PAOK', 'AEK', 'QPR', 'NWU', 'PSG', 'RB', 'PT',
  'BFB', 'NPU', 'SP', 'SBT', 'UTD', 'AIK', 'IFK', 'HJK', 'II', 'III', 'CAHN', 'HAGL',
]);
const LOWER_CONNECTORS = new Set(['de', 'da', 'do', 'dos', 'das', 'del', 'la', 'le', 'van', 'von', 'der', 'den', 'and', 'of', 'the', 'al', 'el']);

function stripTags(s) {
  return (s || '')
    .replace(/<[^>]+>/g, ' ')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#0?39;/g, "'")
    .replace(/&nbsp;/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function formatClubName(raw) {
  const trimmed = (raw || '').replace(/\s+/g, ' ').trim();
  if (!trimmed) return '';
  const normalizeCase = trimmed === trimmed.toLowerCase() || trimmed === trimmed.toUpperCase();
  const fmtToken = (tok, isFirst) => {
    if (!tok) return tok;
    if (tok.includes('-')) return tok.split('-').map((p, i) => fmtToken(p, isFirst && i === 0)).join('-');
    const up = tok.toUpperCase();
    if (UPPER_TOKENS.has(up) || /^U\d{2}$/i.test(tok)) return up;
    const low = tok.toLowerCase();
    if (!isFirst && LOWER_CONNECTORS.has(low)) return normalizeCase ? low : tok;
    if (!normalizeCase) return tok;
    return tok[0].toUpperCase() + tok.slice(1).toLowerCase();
  };
  return trimmed.split(' ').map((t, i) => fmtToken(t, i === 0)).join(' ');
}

function extractKickoffEpochSec(href) {
  const m = href.match(/(\d{2})-?(\d{2})-(?:ngay-)?(\d{2})-?(\d{2})-?(\d{4})/);
  if (!m) return 0;
  const [, hh, mm, dd, mo, yyyy] = m;
  const iso = `${yyyy}-${mo}-${dd}T${hh}:${mm}:00+07:00`;
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? 0 : Math.floor(ms / 1000);
}

function parseFootballCards(html, baseUrl, nowSec) {
  const results = [];
  const cardRegex = /<div\b[^>]*class=["'][^"']*match-football-item[^"']*["'][\s\S]*?(?=<div\b[^>]*class=["']grid-matches__item|$)/gi;
  for (const m of html.matchAll(cardRegex)) {
    const block = m[0];
    const sportAttr = (block.match(/data-sport=["']([^"']+)["']/i) || [])[1] || '';
    if (sportAttr && sportAttr.toLowerCase() !== 'football') continue;

    const rawHref = (block.match(/href=["']([^"']*\/truc-tiep\/[^"']+)["']/i) || [])[1];
    if (!rawHref) continue;
    const fullUrl = rawHref.startsWith('http') ? rawHref : new URL(rawHref, baseUrl).toString();

    const statusCode = Number((block.match(/data-status=["']?(\d+)["']?/i) || [])[1] || 1);
    if (statusCode >= 8 && statusCode <= 12) continue;

    const runtimeSec = Number((block.match(/data-runtime=["']?(\d+)["']?/i) || [])[1] || 0);
    const startTimeEpochSec = runtimeSec > 0 ? runtimeSec : extractKickoffEpochSec(fullUrl);
    if (startTimeEpochSec > 0 && nowSec > startTimeEpochSec + 10800) continue;
    if (startTimeEpochSec > 0 && (statusCode < 2 || statusCode > 7) && startTimeEpochSec > nowSec + 48 * 3600) continue;

    const statusLabelMap = { 2: 'Hiệp 1', 3: 'HT', 4: 'Hiệp 2', 5: 'Hiệp phụ', 6: 'Hiệp phụ', 7: 'Pen' };
    const statusLabel = statusLabelMap[statusCode] || '';
    const isLive = (statusCode >= 2 && statusCode <= 7) ||
      (startTimeEpochSec > 0 && nowSec >= startTimeEpochSec && nowSec <= startTimeEpochSec + 6900);

    const league = stripTags((block.match(/grid-match__league[\s\S]*?<span\b[^>]*>([\s\S]*?)<\/span>/i) || [])[1]) ||
      stripTags((block.match(/grid-match__league[\s\S]*?data-attr=["']([^"']+)["']/i) || [])[1]) ||
      'Bóng đá';

    let homeTeam = stripTags((block.match(/grid-match__team--home-name[^>]*>([\s\S]*?)<\/div>/i) || [])[1]);
    let awayTeam = stripTags((block.match(/grid-match__team--away-name[^>]*>([\s\S]*?)<\/div>/i) || [])[1]);
    if (!homeTeam || !awayTeam) {
      const slugName = fullUrl.replace(/.*\/truc-tiep\//, '').replace(/-luc-\d+.*$/, '').replace(/-ngay-\d+.*$/, '').replace(/-/g, ' ').trim();
      const vsParts = slugName.split(/\s+vs\s+/i);
      if (vsParts.length === 2) {
        homeTeam = homeTeam || vsParts[0].trim();
        awayTeam = awayTeam || vsParts[1].trim();
      }
    }
    homeTeam = formatClubName(homeTeam);
    awayTeam = formatClubName(awayTeam);
    const title = homeTeam && awayTeam ? `${homeTeam} vs ${awayTeam}` : (homeTeam || awayTeam || league);

    const homeLogo = (block.match(/team-logo-group-home-logo[\s\S]*?<img\b[^>]*?(?:data-src|src)=["']([^"']+)["']/i) || [])[1] || '';
    const awayLogo = (block.match(/team-logo-group-away-logo[\s\S]*?<img\b[^>]*?(?:data-src|src)=["']([^"']+)["']/i) || [])[1] || '';
    const blvs = [...block.matchAll(/class=["'][^"']*\bcommentator\b[^"']*["'][\s\S]*?<span[^>]*>([\s\S]*?)<\/span>/gi)]
      .map((x) => stripTags(x[1])).filter(Boolean);
    const commentator = [...new Set(blvs)].slice(0, 3).join(', ');

    results.push({
      id: `xoilac:${Buffer.from(fullUrl).toString('base64url')}`,
      provider: 'Xôi Lạc',
      type: 'live',
      title,
      league,
      commentator,
      homeTeam,
      awayTeam,
      homeLogo,
      awayLogo,
      poster: homeLogo,
      startTimeEpochSec,
      isLive,
      statusLabel,
      scoreText: '',
      target: fullUrl,
    });
  }
  return results;
}

export async function fetchMatches() {
  const { baseUrl, html } = await getActiveBaseUrl();
  const seen = new Set();
  const results = [];
  const nowSec = Math.floor(Date.now() / 1000);
  const appendHtml = (chunk) => {
    for (const item of parseFootballCards(chunk, baseUrl, nowSec)) {
      if (!seen.has(item.target)) {
        seen.add(item.target);
        results.push(item);
      }
    }
  };
  appendHtml(html);

  const sportTime = (html.match(/var\s+sport_times\s*=\s*\{[^}]*"football"\s*:\s*"?(\d+)"?/) || [])[1] || '';
  const extraPages = await Promise.all(
    [2, 3, 4, 5].map(async (page) => {
      try {
        const q = sportTime ? `?t=${sportTime}` : '';
        const res = await fetchText(`${baseUrl}/sport/football/load-more/home/page/${page}/per/20${q}`, {
          headers: { Referer: `${baseUrl}/`, 'X-Requested-With': 'XMLHttpRequest' },
          timeoutMs: 7000,
        });
        const j = JSON.parse(res.text);
        return j?.success ? (j.data?.html || '') : '';
      } catch {
        return '';
      }
    })
  );
  for (const chunk of extraPages) {
    if (chunk) appendHtml(chunk);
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
  const ajaxHeaders = { 'User-Agent': DEFAULT_UA, Referer: `${origin}/` };
  const fallbackHeaders = { 'User-Agent': DEFAULT_UA };
  const streams = [];

  // 1. Check var list_stream = [[...]]
  const listMatch = html.match(/var\s+list_stream\s*=\s*(\[[\s\S]*?\]);/);
  if (listMatch) {
    try {
      const arr = JSON.parse(listMatch[1]);
      const ajaxUrls = [...new Set(arr.map((item) => Array.isArray(item) ? item[0] : item).filter(Boolean))];
      const settled = await Promise.allSettled(
        ajaxUrls.slice(0, 4).map(async (ajaxUrl, idx) => {
          // The player iframe is served from the ajax host (e.g. xlz.domainkqt.cc).
          // Its CDN only allows that origin as Referer; the match-page origin gets 403.
          const streamHeaders = {
            'User-Agent': DEFAULT_UA,
            Referer: `${new URL(ajaxUrl).origin}/`,
          };
          const r = await fetchText(ajaxUrl, { headers: ajaxHeaders, timeoutMs: 6000 });
          const urlStream = r.text.match(/var\s+urlStream\s*=\s*["']([^"']+)["']/);
          const m3u8 = r.text.match(/https?:\/\/[^\s"'\\<>]+\.(?:m3u8|flv)[^\s"'\\<>]*/i);
          const url = (urlStream?.[1] || m3u8?.[0] || '').replace(/\\\//g, '/');
          if (url) {
            return {
              label: `Server ${idx + 1}`,
              url,
              type: url.includes('.flv') ? 'flv' : 'hls',
              headers: streamHeaders,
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
                headers: streamHeaders,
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
        headers: fallbackHeaders,
      });
    }
  }
  return streams;
}
