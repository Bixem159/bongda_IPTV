import http from 'node:http';
import https from 'node:https';
import dns from 'node:dns';

const DEFAULT_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

const dohCache = new Map();

export async function resolveViaDoh(hostname) {
  const cached = dohCache.get(hostname);
  if (cached && cached.expiresAt > Date.now()) return cached.ips;
  try {
    const res = await fetch(
      `https://1.1.1.1/dns-query?name=${encodeURIComponent(hostname)}&type=A`,
      {
        headers: { Accept: 'application/dns-json' },
        signal: AbortSignal.timeout(4000),
      }
    );
    if (!res.ok) return [];
    const json = await res.json();
    const ips = (json.Answer || [])
      .filter((a) => a.type === 1 && a.data)
      .map((a) => a.data);
    if (ips.length) {
      dohCache.set(hostname, { ips, expiresAt: Date.now() + 5 * 60 * 1000 });
    }
    return ips;
  } catch {
    return [];
  }
}

function makeDohLookup(hostname) {
  return (name, options, callback) => {
    const cb = typeof options === 'function' ? options : callback;
    const all = typeof options === 'object' && options?.all;
    dns.lookup(name, options, async (err, address, family) => {
      if (!err && address) return cb(null, address, family);
      const ips = await resolveViaDoh(name);
      if (!ips.length) return cb(err || new Error(`DNS failed for ${name}`));
      if (all) return cb(null, ips.map((ip) => ({ address: ip, family: 4 })));
      return cb(null, ips[0], 4);
    });
  };
}

export function fetchText(url, options = {}, redirectCount = 0) {
  const {
    method = 'GET',
    headers = {},
    body = null,
    timeoutMs = 8000,
    maxRedirects = 5,
  } = options;

  return new Promise((resolve, reject) => {
    let parsed;
    try {
      parsed = new URL(url);
    } catch (e) {
      return reject(e);
    }
    const isHttps = parsed.protocol === 'https:';
    const lib = isHttps ? https : http;
    const reqHeaders = {
      'User-Agent': DEFAULT_UA,
      Accept: '*/*',
      ...headers,
    };
    if (body && !reqHeaders['Content-Length']) {
      reqHeaders['Content-Length'] = Buffer.byteLength(body);
    }

    const req = lib.request(
      {
        protocol: parsed.protocol,
        hostname: parsed.hostname,
        port: parsed.port || (isHttps ? 443 : 80),
        path: parsed.pathname + parsed.search,
        method,
        headers: reqHeaders,
        timeout: timeoutMs,
        lookup: makeDohLookup(parsed.hostname),
      },
      (res) => {
        if (
          res.statusCode >= 300 &&
          res.statusCode < 400 &&
          res.headers.location &&
          redirectCount < maxRedirects
        ) {
          res.resume();
          const nextUrl = new URL(res.headers.location, url).toString();
          return resolve(fetchText(nextUrl, options, redirectCount + 1));
        }
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          resolve({
            status: res.statusCode || 0,
            url,
            headers: res.headers,
            text: Buffer.concat(chunks).toString('utf8'),
          });
        });
      }
    );
    req.on('timeout', () => {
      req.destroy(new Error(`Request timeout (${timeoutMs}ms): ${url}`));
    });
    req.on('error', reject);
    if (body) req.write(body);
    req.end();
  });
}

export async function fetchJson(url, options = {}) {
  const res = await fetchText(url, options);
  if (res.status < 200 || res.status >= 300) {
    throw new Error(`HTTP ${res.status} for ${url}`);
  }
  return JSON.parse(res.text);
}

export { DEFAULT_UA };
