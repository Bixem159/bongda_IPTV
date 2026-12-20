import http from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as socolive from './providers/socolive.mjs';
import * as xoilac from './providers/xoilac.mjs';
import * as onplus from './providers/onplus.mjs';
import * as highlight24 from './providers/highlight24.mjs';
import * as vsc from './providers/vsc.mjs';
import * as colatv from './providers/colatv.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PORT = Number(process.env.PORT || 8787);
const CACHE_TTL_MS = 90 * 1000;

let feedCache = { data: null, expiresAt: 0 };

const PROVIDER_MAP = {
  socolive,
  xoilac,
  onplus,
  hl24: highlight24,
  vsc,
  colatv,
};

export async function buildFeed({ resolveM3uStreams = false } = {}) {
  const startedAt = Date.now();
  const tasks = [
    { name: 'SoCoLive', fn: () => socolive.fetchMatches() },
    { name: 'Xôi Lạc', fn: () => xoilac.fetchMatches() },
    { name: 'ON Plus', fn: () => onplus.fetchHighlights() },
    { name: 'HighLight 24h', fn: () => highlight24.fetchHighlights() },
    { name: 'VSC', fn: () => vsc.fetchMatches() },
    { name: 'CoLaTv', fn: () => colatv.fetchMatches() },
  ];

  const settled = await Promise.allSettled(tasks.map((t) => t.fn()));
  const status = {};
  const allItems = [];

  settled.forEach((res, idx) => {
    const name = tasks[idx].name;
    if (res.status === 'fulfilled') {
      status[name] = { ok: true, count: res.value.length };
      allItems.push(...res.value);
    } else {
      status[name] = { ok: false, error: res.reason?.message || String(res.reason) };
    }
  });

  const liveMatches = allItems
    .filter((i) => i.type === 'live')
    .sort((a, b) => Number(b.isLive) - Number(a.isLive) || (a.startTimeEpochSec || 9e12) - (b.startTimeEpochSec || 9e12));

  const highlights = allItems.filter((i) => i.type === 'highlight');

  const feed = {
    generatedAt: new Date().toISOString(),
    elapsedMs: Date.now() - startedAt,
    providerStatus: status,
    counts: {
      live: liveMatches.filter((m) => m.isLive).length,
      upcoming: liveMatches.filter((m) => !m.isLive).length,
      highlights: highlights.length,
    },
    matches: liveMatches,
    highlights,
  };

  if (resolveM3uStreams) {
    // Pre-resolve streams for currently live matches (capped to avoid slow export)
    const liveTargets = liveMatches.slice(0, 12);
    await Promise.allSettled(
      liveTargets.map(async (item) => {
        item.streams = await resolveItem(item.id, item.target);
      })
    );
  }

  return feed;
}

export async function getCachedFeed() {
  if (feedCache.data && Date.now() < feedCache.expiresAt) return feedCache.data;
  const data = await buildFeed();
  feedCache = { data, expiresAt: Date.now() + CACHE_TTL_MS };
  return data;
}

export async function resolveItem(id, explicitTarget = '') {
  const [prefix, encoded] = (id || '').split(':');
  const mod = PROVIDER_MAP[prefix];
  if (!mod) throw new Error(`Unknown provider prefix: ${prefix}`);

  let target = explicitTarget;
  if (!target) {
    if (prefix === 'xoilac' || prefix === 'hl24') {
      target = Buffer.from(encoded || '', 'base64url').toString('utf8');
    } else if (prefix === 'onplus') {
      target = `id=${encodeURIComponent(encoded || '')}&type=2`;
    } else {
      target = encoded || '';
    }
  }
  return mod.resolveStreams(target);
}

export function buildM3u(feed, baseUrl = '') {
  const lines = ['#EXTM3U'];
  for (const item of [...feed.matches, ...feed.highlights]) {
    const group = item.type === 'highlight' ? `Highlight - ${item.provider}` : item.isLive ? `Đang Trực Tiếp - ${item.provider}` : `Lịch Phát Sóng - ${item.provider}`;
    const logo = item.poster || item.homeLogo || '';
    if (Array.isArray(item.streams) && item.streams.length > 0) {
      for (const st of item.streams) {
        lines.push(`#EXTINF:-1 group-title="${group}" tvg-logo="${logo}",${item.title} [${st.label}]`);
        if (st.headers?.['User-Agent']) lines.push(`#EXTVLCOPT:http-user-agent=${st.headers['User-Agent']}`);
        if (st.headers?.Referer) lines.push(`#EXTVLCOPT:http-referrer=${st.headers.Referer}`);
        lines.push(st.url);
      }
    } else if (baseUrl) {
      lines.push(`#EXTINF:-1 group-title="${group}" tvg-logo="${logo}",${item.title}`);
      lines.push(`${baseUrl}/api/play?id=${encodeURIComponent(item.id)}&target=${encodeURIComponent(item.target)}`);
    }
  }
  return lines.join('\n') + '\n';
}

function sendJson(res, code, body) {
  const json = JSON.stringify(body);
  res.writeHead(code, {
    'Content-Type': 'application/json; charset=utf-8',
    'Access-Control-Allow-Origin': '*',
    'Cache-Control': 'public, max-age=30',
  });
  res.end(json);
}

export function createServer() {
  return http.createServer(async (req, res) => {
    try {
      const u = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`);
      if (u.pathname === '/health') {
        return sendJson(res, 200, { ok: true, time: new Date().toISOString() });
      }
      if (u.pathname === '/api/feed.json') {
        const force = u.searchParams.get('refresh') === '1';
        const feed = force ? await buildFeed() : await getCachedFeed();
        if (force) feedCache = { data: feed, expiresAt: Date.now() + CACHE_TTL_MS };
        return sendJson(res, 200, feed);
      }
      if (u.pathname === '/api/resolve') {
        const id = u.searchParams.get('id') || '';
        const target = u.searchParams.get('target') || '';
        const streams = await resolveItem(id, target);
        return sendJson(res, 200, { id, streams });
      }
      if (u.pathname === '/api/play') {
        const id = u.searchParams.get('id') || '';
        const target = u.searchParams.get('target') || '';
        const streams = await resolveItem(id, target);
        if (!streams.length) {
          res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
          return res.end('No playable stream found');
        }
        res.writeHead(302, { Location: streams[0].url });
        return res.end();
      }
      if (u.pathname === '/playlist.m3u') {
        const feed = await getCachedFeed();
        const origin = `http://${req.headers.host || `localhost:${PORT}`}`;
        const m3u = buildM3u(feed, origin);
        res.writeHead(200, {
          'Content-Type': 'audio/x-mpegurl; charset=utf-8',
          'Access-Control-Allow-Origin': '*',
        });
        return res.end(m3u);
      }
      return sendJson(res, 404, { error: 'Not found' });
    } catch (err) {
      return sendJson(res, 500, { error: err?.message || 'Internal error' });
    }
  });
}

if (process.argv.includes('--export')) {
  const outDir = path.join(__dirname, 'dist');
  await fs.mkdir(outDir, { recursive: true });
  const feed = await buildFeed({ resolveM3uStreams: true });
  await fs.writeFile(path.join(outDir, 'feed.json'), JSON.stringify(feed, null, 2), 'utf8');
  await fs.writeFile(path.join(outDir, 'playlist.m3u'), buildM3u(feed), 'utf8');
  console.log('Exported dist/feed.json & dist/playlist.m3u:', feed.counts, feed.providerStatus);
} else if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const server = createServer();
  server.listen(PORT, '0.0.0.0', () => {
    console.log(`IPTV_bongda backend listening on http://0.0.0.0:${PORT}`);
  });
}
