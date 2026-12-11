const ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const LIFETIME_MS = 5 * 60 * 1000;
const encoder = new TextEncoder();

function json(status, body) {
  return Response.json(body, {status, headers: {'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff'}});
}

function randomToken(bytes) {
  return Array.from(crypto.getRandomValues(new Uint8Array(bytes)),
    (n) => n.toString(16).padStart(2, '0')).join('');
}

async function digest(value) {
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', encoder.encode(value))),
    (n) => n.toString(16).padStart(2, '0')).join('');
}

function canonicalMac(value) {
  if (typeof value !== 'string') return null;
  const mac = value.trim().toUpperCase().replaceAll('-', ':');
  return /^02(?::[0-9A-F]{2}){5}$/.test(mac) ? mac : null;
}

function canonicalCode(value) {
  if (typeof value !== 'string') return null;
  const code = value.trim().toUpperCase().replaceAll('-', '').replaceAll(' ', '');
  return code.length === 8 && [...code].every((c) => ALPHABET.includes(c)) ? code : null;
}

function base64(value, max) {
  return typeof value === 'string' && value.length > 0 && value.length <= max
    && value.length % 4 === 0 && /^[A-Za-z0-9+/]+={0,2}$/.test(value);
}

async function readJson(request) {
  if (!request.headers.get('Content-Type')?.startsWith('application/json') || !request.body) return null;
  const reader = request.body.getReader();
  const chunks = [];
  let size = 0;
  try {
    while (true) {
      const {done, value} = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > 65536) {
        await reader.cancel();
        return null;
      }
      chunks.push(value);
    }
    const bytes = new Uint8Array(size);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    }
    const body = JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(bytes));
    return body && typeof body === 'object' && !Array.isArray(body) ? body : null;
  } catch {
    return null;
  }
}

async function start(db, body, now) {
  const mac = canonicalMac(body.mac);
  if (!mac || !base64(body.publicKey, 768)) return json(400, {error: 'Invalid TV registration.'});
  try {
    const key = await crypto.subtle.importKey('spki', Uint8Array.from(atob(body.publicKey), c => c.charCodeAt(0)),
      {name: 'RSA-OAEP', hash: 'SHA-256'}, false, ['encrypt']);
    if (key.algorithm.modulusLength !== 2048) return json(400, {error: 'Invalid TV registration.'});
  } catch {
    return json(400, {error: 'Invalid TV registration.'});
  }
  const id = randomToken(16);
  const token = randomToken(32);
  const code = Array.from(crypto.getRandomValues(new Uint8Array(8)), (n) => ALPHABET[n & 31]).join('');
  const expires = now + LIFETIME_MS;
  await db.batch([
    db.prepare('DELETE FROM pairing_sessions WHERE expires <= ?').bind(now),
    db.prepare('INSERT INTO pairing_sessions(id, mac, code_hash, token_hash, public_key, expires) VALUES (?, ?, ?, ?, ?, ?)')
      .bind(id, mac, await digest(mac + ':' + code), await digest(token), body.publicKey, expires)
  ]);
  return json(200, {id, token, code, expiresIn: LIFETIME_MS / 1000});
}

async function browserTransfer(db, path, body, now) {
  const mac = canonicalMac(body.mac);
  const code = canonicalCode(body.code);
  if (!mac || !code) return json(400, {error: 'Enter the MAC address and code shown on your TV.'});
  const codeHash = await digest(mac + ':' + code);
  const unavailable = () => json(404, {error: 'This pairing session is unavailable. Check the details or start a new session on your TV.'});
  if (path === '/api/lookup') {
    const session = await db.prepare('SELECT id, public_key FROM pairing_sessions WHERE mac=? AND code_hash=? AND expires>? AND envelope IS NULL')
      .bind(mac, codeHash, now).first();
    return session ? json(200, {id: session.id, publicKey: session.public_key}) : unavailable();
  }
  if (!/^[a-f0-9]{32}$/.test(body.id) || !base64(body.key, 344) || body.key.length !== 344
      || !base64(body.iv, 16) || body.iv.length !== 16 || !base64(body.data, 62000)) {
    return json(400, {error: 'The playlist details couldn’t be sent. Try again.'});
  }
  const envelope = JSON.stringify({key: body.key, iv: body.iv, data: body.data});
  const result = await db.prepare('UPDATE pairing_sessions SET envelope=? WHERE id=? AND mac=? AND code_hash=? AND expires>? AND envelope IS NULL')
    .bind(envelope, body.id, mac, codeHash, now).run();
  return result.meta.changes === 1 ? json(200, {sent: true}) : unavailable();
}

async function deviceTransfer(db, path, body, now) {
  if (!/^[a-f0-9]{32}$/.test(body.id) || !/^[a-f0-9]{64}$/.test(body.token)) {
    return json(400, {error: 'Invalid session.'});
  }
  const tokenHash = await digest(body.token);
  if (path === '/api/cancel') {
    await db.prepare('DELETE FROM pairing_sessions WHERE id=? AND token_hash=?').bind(body.id, tokenHash).run();
    return json(200, {closed: true});
  }
  const session = await db.prepare('SELECT envelope FROM pairing_sessions WHERE id=? AND token_hash=? AND expires>?')
    .bind(body.id, tokenHash, now).first();
  if (!session) return json(404, {error: 'Session ended.'});
  return session.envelope ? json(200, {envelope: JSON.parse(session.envelope)}) : json(200, {waiting: true});
}

const RELEASES_PAGE = 'https://github.com/samcex/samplay/releases/latest';
const LATEST_RELEASE_API = 'https://api.github.com/repos/samcex/samplay/releases/latest';

async function latestApkUrl() {
  try {
    const response = await fetch(LATEST_RELEASE_API, {
      headers: {'User-Agent': 'SamPlay-Upload', 'Accept': 'application/vnd.github+json'},
      cf: {cacheTtl: 300, cacheEverything: true}
    });
    if (!response.ok) return RELEASES_PAGE;
    const release = await response.json();
    const asset = Array.isArray(release.assets)
      ? release.assets.find((item) => typeof item.browser_download_url === 'string' && item.browser_download_url.endsWith('.apk'))
      : null;
    if (asset) return asset.browser_download_url;
    const match = typeof release.body === 'string'
      ? release.body.match(/https:\/\/raw\.githubusercontent\.com\/samcex\/(?:samplay|iptv)\/[0-9a-f]+\/[^\s)]+\.apk/i)
      : null;
    return match ? match[0] : RELEASES_PAGE;
  } catch {
    return RELEASES_PAGE;
  }
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === 'GET' && url.pathname === '/') {
      return new Response(PAGE, {headers: {
        'Content-Type': 'text/html; charset=utf-8', 'Referrer-Policy': 'no-referrer',
        'X-Content-Type-Options': 'nosniff',
        'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; script-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'"
      }});
    }
    if ((request.method === 'GET' || request.method === 'HEAD') && url.pathname === '/download') {
      return Response.redirect(await latestApkUrl(), 302);
    }
    if (request.method !== 'POST' || !['/api/start', '/api/lookup', '/api/send', '/api/take', '/api/cancel'].includes(url.pathname)) {
      return json(404, {error: 'Page not found.'});
    }
    const origin = request.headers.get('Origin');
    const browser = url.pathname === '/api/lookup' || url.pathname === '/api/send';
    if ((origin && origin !== url.origin) || (browser && origin !== url.origin)) {
      return json(403, {error: 'Use the SamPlay upload page.'});
    }
    const body = await readJson(request);
    if (!body) return json(400, {error: 'Check your input and try again.'});
    try {
      const now = Date.now();
      if (url.pathname === '/api/start') return await start(env.DB, body, now);
      if (browser) return await browserTransfer(env.DB, url.pathname, body, now);
      return await deviceTransfer(env.DB, url.pathname, body, now);
    } catch {
      return json(503, {error: 'The upload service is temporarily unavailable. Try again shortly.'});
    }
  }
};
