import { fetchText } from '../lib/http.mjs';

const BASE = 'https://json.vnres.co';

function parseJsonp(text) {
  const start = text.indexOf('(');
  const end = text.lastIndexOf(')');
  if (start === -1 || end <= start) return JSON.parse(text);
  return JSON.parse(text.slice(start + 1, end));
}

export async function fetchMatches() {
  const res = await fetchText(`${BASE}/match_recommend.json?v=${Date.now()}`);
  const payload = parseJsonp(res.text);
  const matches = payload?.data?.matches || [];
  const nowSec = Math.floor(Date.now() / 1000);
  const results = [];

  for (const m of matches) {
    if (m.categoryName !== 'Bóng đá') continue;
    const matchTimeSec = m.matchTime ? Math.floor(Number(m.matchTime) / 1000) : 0;
    const isLive = matchTimeSec > 0 && nowSec >= matchTimeSec && nowSec <= matchTimeSec + 7200;
    const home = (m.hostName || '').trim();
    const away = (m.guestName || '').trim();
    const title = home && away ? `${home} vs ${away}` : (m.subCateName || 'Bóng đá');
    const anchors = m.anchors || [];
    const firstRoom = anchors.find((a) => a?.anchor?.roomNum)?.anchor?.roomNum;
    if (!firstRoom) continue;

    const commentator = anchors.map((a) => a.nickName).filter(Boolean).slice(0, 2).join(', ');
    results.push({
      id: `socolive:${firstRoom}`,
      provider: 'SoCoLive',
      type: 'live',
      title,
      league: m.subCateName || 'Bóng đá',
      commentator: commentator || m.subCateName || '',
      homeTeam: home,
      awayTeam: away,
      homeLogo: m.hostIcon || '',
      awayLogo: m.guestIcon || '',
      poster: m.hostIcon || anchors[0]?.icon || '',
      startTimeEpochSec: matchTimeSec,
      isLive,
      target: String(firstRoom),
      roomNums: anchors.map((a) => a?.anchor?.roomNum).filter(Boolean),
    });
  }
  return results;
}

export async function resolveStreams(roomNum) {
  const res = await fetchText(`${BASE}/room/${encodeURIComponent(roomNum)}/detail.json?v=${Date.now()}`);
  const payload = parseJsonp(res.text);
  const stream = payload?.data?.stream;
  if (!stream) return [];

  const streams = [];
  if (stream.hdM3u8) streams.push({ label: 'HLS HD', url: stream.hdM3u8, type: 'hls', headers: {} });
  if (stream.m3u8) streams.push({ label: 'HLS', url: stream.m3u8, type: 'hls', headers: {} });
  if (stream.hdFlv) streams.push({ label: 'FLV HD', url: stream.hdFlv, type: 'flv', headers: {} });
  if (stream.flv) streams.push({ label: 'FLV', url: stream.flv, type: 'flv', headers: {} });
  return streams;
}
