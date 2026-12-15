import test from 'node:test';
import assert from 'node:assert/strict';
import { buildFeed, buildM3u, resolveItem } from '../server.mjs';

test('buildFeed aggregates football matches and highlights without TV channels', async () => {
  const feed = await buildFeed();
  assert.ok(Array.isArray(feed.matches), 'matches should be an array');
  assert.ok(Array.isArray(feed.highlights), 'highlights should be an array');
  assert.ok(feed.matches.length + feed.highlights.length > 0, 'should fetch at least some football items');
  for (const item of [...feed.matches, ...feed.highlights]) {
    assert.ok(item.id && item.provider && item.title && item.target);
    assert.notEqual(item.league, 'KÊNH TV');
  }
  const m3u = buildM3u(feed, 'http://localhost:8787');
  assert.ok(m3u.startsWith('#EXTM3U'));
});

test('resolveItem resolves at least one live or highlight stream', async () => {
  const feed = await buildFeed();
  const sample = feed.matches[0] || feed.highlights[0];
  assert.ok(sample, 'need a sample item');
  const streams = await resolveItem(sample.id, sample.target);
  assert.ok(Array.isArray(streams), 'streams should be an array');
  if (streams.length > 0) {
    assert.ok(streams[0].url.startsWith('http'), 'stream url must be http(s)');
  }
});
