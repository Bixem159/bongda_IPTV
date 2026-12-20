import { DEFAULT_UA, fetchJson } from '../lib/http.mjs';

const BASE = 'https://api.colatv88xd.cc';
const HEADERS = { 'User-Agent': DEFAULT_UA, Accept: 'application/json' };

function scoreValue(v) {
  if (Array.isArray(v)) return Number(v[0]) || 0;
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
}

function extractStreams(match) {
  const streams = [];
  const seen = new Set();
  const push = (label, rawUrl) => {
    const url = typeof rawUrl === 'string' ? rawUrl.trim() : '';
    if (!url.startsWith('http') || seen.has(url)) return;
    seen.add(url);
    streams.push({
      label,
      url,
      type: /\.flv(\?|$)/i.test(url) ? 'flv' : 'hls',
      headers: HEADERS,
    });
  };

  push('HLS', match?.videoUrl || match?.video_url);

  const anchors = Array.isArray(match?.anchorAppointmentVoList) ? match.anchorAppointmentVoList : [];
  for (const anchor of anchors) {
    const name = String(anchor?.nickName || 'BLV').trim() || 'BLV';
    push(`${name} (FLV)`, anchor?.playStreamAddress);
    push(`${name} (HLS)`, anchor?.playStreamAddress2);
    if (Array.isArray(anchor?.servers)) {
      anchor.servers.forEach((u, i) => push(`${name} (HLS ${i + 1})`, u));
    }
  }
  return streams;
}

function extractEntries(json) {
  const data = json?.data;
  if (!data) return [];
  if (Array.isArray(data)) return data.filter(Boolean);
  if (typeof data === 'object') return Object.values(data).filter(Boolean);
  return [];
}

function toItem(match) {
  const matchId = String(match.matchId || match.match_id || '').trim();
  if (!matchId) return null;
  const home = String(match.homeTeamName || match.home_team?.name || '').trim();
  const away = String(match.awayTeamName || match.away_team?.name || '').trim();
  const homeLogo = match.homeTeamLogo || match.home_team?.logo || '';
  const awayLogo = match.awayTeamLogo || match.away_team?.logo || '';
  const league = String(match.competitionName || match.competition?.name || 'Bóng đá').trim() || 'Bóng đá';
  const anchors = Array.isArray(match.anchorAppointmentVoList) ? match.anchorAppointmentVoList : [];
  const commentators = [
    ...new Set(anchors.map((a) => String(a?.nickName || '').trim()).filter(Boolean)),
  ];
  const commentator = commentators.slice(0, 3).join(', ');
  const isLive = Number(match.matchStatus) === 2;
  const rawTime = Number(match.matchTime) || 0;
  const startTimeEpochSec = rawTime > 1_000_000_000_000 ? Math.floor(rawTime / 1000) : Math.floor(rawTime);

  return {
    id: `colatv:${matchId}`,
    provider: 'CoLaTv',
    type: 'live',
    title: home && away ? `${home} vs ${away}` : home || away || 'Bóng đá',
    league,
    commentator,
    homeTeam: home,
    awayTeam: away,
    homeLogo,
    awayLogo,
    poster: homeLogo || awayLogo,
    startTimeEpochSec,
    isLive,
    statusLabel: isLive ? 'LIVE' : '',
    scoreText: isLive ? `${scoreValue(match.homeScore)}-${scoreValue(match.awayScore)}` : '',
    target: matchId,
  };
}

async function fetchEntries() {
  const json = await fetchJson(`${BASE}/api/matches?t=${Date.now()}`, {
    headers: HEADERS,
    timeoutMs: 12000,
  });
  return extractEntries(json);
}

export async function fetchMatches() {
  const entries = await fetchEntries();
  return entries
    .filter((m) => Number(m.sportId) === 1)
    .map(toItem)
    .filter(Boolean);
}

export async function resolveStreams(matchId) {
  const id = String(matchId || '').trim();
  if (!id) return [];
  const entries = await fetchEntries();
  const match = entries.find(
    (m) => String(m.matchId || '') === id || String(m.match_id || '') === id
  );
  if (!match) return [];
  return extractStreams(match);
}
