// castbay.weenas.com's Worker: the website is static assets (dist/); only /api/* runs here.
//
// POST /api/reports: a problem report the person chose to send from CastBay (About →
// Diagnostics → Upload): plain text, already stripped on the device of media titles, links
// and names. It is kept in R2 under its ID, which the person passes on with their problem
// report; there is no way to read reports back from here. The bucket deletes them after 90
// days (a lifecycle rule). The sender's address is used only by the rate limiter, not kept.
//
// Devices that can't reach Cloudflare send the same requests through cast.weenas.com, a relay
// on the developer's server (RELAY_IPS) that passes them on unchanged and names the device's
// address in X-CastBay-Client-IP; that header is believed only from the relay's address.
//
// POST /api/stats: a day's anonymous usage summary from an app whose owner turned statistics
// on (one row per installation and day in D1; only whitelisted fields and counters are kept,
// anything else is refused). POST /api/stats/delete {id}: deletes an installation's rows, sent
// when statistics are turned off. A daily cron deletes rows older than a year.
//
// GET /latest.json (the apps' once-a-day update check) is served from the static assets as
// before; the Worker only adds one to a per-day, per-version counter in D1 (update_checks: no
// address, no identifier). It counts every app, whether or not statistics are on; a failure to
// count never changes the answer.
//
// The daily cron also reads GitHub's download counters for the releases' files (release_downloads),
// so the admin dashboard can show downloads per day (the counters only grow; a day's downloads are the difference).

const MAX_BYTES = 512 * 1024;

// Google Search Console's ownership file. The static assets would answer its .html address with
// a redirect to a clean one (as for every page), which the check doesn't follow; so the Worker
// answers it as it is (wrangler.jsonc: run_worker_first).
const GOOGLE_VERIFICATION_PATH = '/google4a41bd36656ece7a.html';
const GOOGLE_VERIFICATION = 'google-site-verification: google4a41bd36656ece7a.html';
// Crockford's base 32: no I, L, O or U, so an ID read off a TV is not misread.
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (url.pathname === '/latest.json' && (request.method === 'GET' || request.method === 'HEAD')) {
      if (request.method === 'GET') ctx.waitUntil(countUpdateCheck(request, env));
      return env.ASSETS.fetch(request);
    }
    if (url.pathname === GOOGLE_VERIFICATION_PATH && (request.method === 'GET' || request.method === 'HEAD')) {
      return new Response(request.method === 'HEAD' ? null : GOOGLE_VERIFICATION, {
        headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'public, max-age=3600' },
      });
    }
    const routes = {
      '/api/reports': receiveReport,
      '/api/stats': receiveStats,
      '/api/stats/delete': deleteStats,
    };
    const route = routes[url.pathname];
    if (!route) return json({ error: 'not found' }, 404);
    if (request.method !== 'POST') return json({ error: 'method' }, 405, { Allow: 'POST' });
    return route(request, env);
  },

  async scheduled(event, env) {
    await env.STATS.batch([
      env.STATS.prepare("DELETE FROM daily WHERE day < date('now', '-365 days')"),
      env.STATS.prepare("DELETE FROM desktop_daily WHERE day < date('now', '-365 days')"),
      env.STATS.prepare("DELETE FROM update_checks WHERE day < date('now', '-365 days')"),
      env.STATS.prepare("DELETE FROM release_downloads WHERE day < date('now', '-730 days')"),
    ]);
    await snapshotDownloads(env);
  },
};

/** Today's download counters of the releases' files, from GitHub's public API (best effort; tried again tomorrow). */
async function snapshotDownloads(env) {
  try {
    const headers = { 'User-Agent': 'castbay-worker (https://castbay.weenas.com)', Accept: 'application/vnd.github+json' };
    if (env.GITHUB_TOKEN) headers.Authorization = `Bearer ${env.GITHUB_TOKEN}`;
    const response = await fetch('https://api.github.com/repos/weenas/castbay/releases?per_page=100', { headers });
    if (!response.ok) return;
    const releases = await response.json();
    const total = (release, pattern) => release.assets.filter((a) => pattern.test(a.name)).reduce((sum, a) => sum + (a.download_count || 0), 0);
    const statements = releases
      .filter((r) => !r.draft && /^[A-Za-z0-9._-]{1,40}$/.test(r.tag_name))
      .map((r) => env.STATS.prepare(
        "INSERT OR REPLACE INTO release_downloads (day, tag, apk, installers) VALUES (date('now'), ?, ?, ?)",
      ).bind(r.tag_name, total(r, /\.apk$/), total(r, /\.(msi|zip|deb)$/)));
    if (statements.length) await env.STATS.batch(statements);
  } catch (error) {
    // Dashboard snapshot failures are non-fatal; the next scheduled run retries.
  }
}

const relayAddresses = (env) => (env.RELAY_IPS ?? '').split(',').map((ip) => ip.trim()).filter(Boolean);

// The apps send "CastBay/<version> (https://github.com/weenas/castbay)". Only a release version
// is kept as it is (test builds and anything else count as 'other'), so the table stays small.
const RELEASE_AGENT = /^CastBay\/(\d{1,3}\.\d{1,3}\.\d{1,3}(?:-(?:beta|rc)[0-9.]{0,8})?)(?:[ ;(]|$)/;

/** One more update check for today, from this app version, directly or through the relay. */
async function countUpdateCheck(request, env) {
  try {
    const match = RELEASE_AGENT.exec(request.headers.get('User-Agent') ?? '');
    const via = relayAddresses(env).includes(request.headers.get('CF-Connecting-IP') ?? '') ? 'relay' : 'web';
    await env.STATS.prepare(
      `INSERT INTO update_checks (day, app, via, hits) VALUES (date('now'), ?, ?, 1)
       ON CONFLICT (day, app, via) DO UPDATE SET hits = hits + 1`,
    ).bind(match ? match[1] : 'other', via).run();
  } catch (error) {
    // Counting is best effort (e.g. before the table exists): never fail the update check for it.
  }
}

/** The sender's address, for the rate limits only: the device's, also through the relay. */
function clientAddress(request, env) {
  const address = request.headers.get('CF-Connecting-IP') ?? 'unknown';
  const relays = relayAddresses(env);
  const forwarded = request.headers.get('X-CastBay-Client-IP');
  if (relays.includes(address) && forwarded && /^[0-9a-fA-F.:]{2,45}$/.test(forwarded)) return forwarded;
  return address;
}

async function receiveReport(request, env) {
  const version = request.headers.get('X-CastBay-Version') ?? '';
  // 1.1.0, or a test build's 1.1.0-dev+6228385.
  if (!/^\d+(\.\d+){1,3}(-[0-9A-Za-z.]+)?(\+[0-9A-Za-z.]+)?$/.test(version) || version.length > 40) {
    return json({ error: 'version' }, 400);
  }
  // manual (the person pressed Upload), crash (the program ended badly), failure (a cast failed; CastBay Desktop only).
  const sent = request.headers.get('X-CastBay-Report');
  const kind = sent === 'crash' || sent === 'failure' ? sent : 'manual';
  // Which program sent it: the TV app (no header, as before) or CastBay Desktop.
  const app = request.headers.get('X-CastBay-App') === 'desktop' ? 'desktop' : 'tv';
  if (env.UPLOAD_LIMIT) {
    const { success } = await env.UPLOAD_LIMIT.limit({ key: clientAddress(request, env) });
    if (!success) return json({ error: 'too many' }, 429);
  }
  const length = Number(request.headers.get('Content-Length') ?? 0);
  if (length > MAX_BYTES) return json({ error: 'too large' }, 413);
  const body = await request.arrayBuffer();
  if (body.byteLength === 0) return json({ error: 'empty' }, 400);
  if (body.byteLength > MAX_BYTES) return json({ error: 'too large' }, 413);

  for (let attempt = 0; attempt < 5; attempt++) {
    const id = 'CB-' + randomId(6);
    const key = `reports/${id}.txt`;
    // onlyIf: written only if no report has this ID yet.
    const stored = await env.REPORTS.put(key, body, {
      onlyIf: { etagDoesNotMatch: '*' },
      httpMetadata: { contentType: 'text/plain; charset=utf-8' },
      customMetadata: { version, kind, app, received: new Date().toISOString() },
    });
    if (stored) return json({ id }, 201);
  }
  return json({ error: 'busy' }, 503);
}

function randomId(length) {
  const bytes = crypto.getRandomValues(new Uint8Array(length));
  return Array.from(bytes, (b) => ALPHABET[b % 32]).join('');
}

function json(value, status, headers = {}) {
  return new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers },
  });
}

// Every counter the app may send (UsageStats.kt); anything else refuses the whole summary.
const COUNTER = /^(cast\.(airplay|dlna)\.(mirror|music|video)|length\.(under1m|1to10m|over10m)|mirror\.(2160p|1440p|1080p|720p|smaller)\.(h264|h265)|fail\.(receiver|decoder|video))$/;
const SETTINGS = ['access', 'resolution', 'codec', 'dlna', 'lyrics', 'stats', 'picture', 'language', 'updates', 'errorReports', 'startOnBoot'];
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const MAX_STATS_BYTES = 8 * 1024;

async function receiveStats(request, env) {
  if (env.STATS_LIMIT) {
    const { success } = await env.STATS_LIMIT.limit({ key: clientAddress(request, env) });
    if (!success) return json({ error: 'too many' }, 429);
  }
  const body = await readJson(request);
  if (body && body.platform === 'desktop') return receiveDesktopStats(body, env);
  const row = body && validStats(body);
  if (!row) return json({ error: 'invalid' }, 400);
  await env.STATS.prepare(
    `INSERT OR REPLACE INTO daily (id, day, app, android, sdk, maker, model, screen, device, touch, lang, counts, settings, received)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
  ).bind(row.id, row.day, row.app, row.android, row.sdk, row.maker, row.model, row.screen, row.device,
    row.touch ? 1 : 0, row.lang, JSON.stringify(row.counts), JSON.stringify(row.settings), new Date().toISOString()).run();
  return json({ ok: true }, 200);
}

async function deleteStats(request, env) {
  const body = await readJson(request);
  if (!body || typeof body.id !== 'string' || !UUID.test(body.id)) return json({ error: 'invalid' }, 400);
  await env.STATS.batch([
    env.STATS.prepare('DELETE FROM daily WHERE id = ?').bind(body.id),
    env.STATS.prepare('DELETE FROM desktop_daily WHERE id = ?').bind(body.id),
  ]);
  return json({ ok: true }, 200);
}

// What CastBay Desktop may send (desktop/app/src/usage.rs); anything else refuses the whole summary.
const DESKTOP_COUNTER = /^(cast\.(screen|window)|length\.(under1m|1to10m|over10m)|encoder\.(amf|nvenc|x264)|fps\.(30|60)|bitrate\.(under6|6to11|12plus)|sound\.(on|off)|fail\.(encoder|capture|no_picture|protocol|network|other)|update\.installed)$/;
const DESKTOP_SETTINGS = ['encoder', 'language', 'updates', 'errorReports'];

async function receiveDesktopStats(body, env) {
  const row = validDesktopStats(body);
  if (!row) return json({ error: 'invalid' }, 400);
  await env.STATS.prepare(
    `INSERT OR REPLACE INTO desktop_daily (id, day, app, os, os_version, arch, session, screen, lang, encoders, counts, settings, received)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
  ).bind(row.id, row.day, row.app, row.os, row.osVersion, row.arch, row.session, row.screen, row.lang,
    JSON.stringify(row.encoders), JSON.stringify(row.counts), JSON.stringify(row.settings), new Date().toISOString()).run();
  return json({ ok: true }, 200);
}

/** CastBay Desktop's summary with only known fields, each checked; null if anything is off. */
function validDesktopStats(b) {
  const text = (v, max, pattern) => typeof v === 'string' && v.length > 0 && v.length <= max && (!pattern || pattern.test(v));
  const now = Date.now();
  const day = Date.parse(b.day + 'T00:00:00Z');
  if (!text(b.id, 36, UUID) || !text(b.day, 10, /^\d{4}-\d{2}-\d{2}$/) || !(day > now - 9 * 86400000 && day < now + 2 * 86400000)) return null;
  if (!text(b.app, 40, /^\d+(\.\d+){1,3}(-[0-9A-Za-z.]+)?(\+[0-9A-Za-z.]+)?$/)) return null;
  if (!['windows', 'linux'].includes(b.os) || !text(b.osVersion, 40, /^[A-Za-z0-9._ -]+$/)) return null;
  if (!['x86_64', 'aarch64'].includes(b.arch) || !['windows', 'wayland', 'x11', 'other'].includes(b.session)) return null;
  if (!['2160p', '1440p', '1080p', '720p', 'smaller', 'unknown'].includes(b.screen) || !text(b.lang, 8, /^[a-z]{2,3}$/)) return null;
  if (!Array.isArray(b.encoders) || b.encoders.length > 3 || !b.encoders.every((e) => ['amf', 'nvenc', 'x264'].includes(e))) return null;
  const counts = {};
  if (!b.counts || typeof b.counts !== 'object' || Object.keys(b.counts).length > 40) return null;
  for (const [key, value] of Object.entries(b.counts)) {
    if (!DESKTOP_COUNTER.test(key) || !Number.isInteger(value) || value < 1 || value > 100000) return null;
    counts[key] = value;
  }
  const settings = {};
  if (!b.settings || typeof b.settings !== 'object') return null;
  for (const [key, value] of Object.entries(b.settings)) {
    if (!DESKTOP_SETTINGS.includes(key)) return null;
    if (typeof value === 'boolean' || (typeof value === 'string' && /^[A-Za-z0-9_. -]{1,20}$/.test(value))) settings[key] = value;
    else return null;
  }
  return { id: b.id, day: b.day, app: b.app, os: b.os, osVersion: b.osVersion, arch: b.arch, session: b.session,
    screen: b.screen, lang: b.lang, encoders: b.encoders, counts, settings };
}

async function readJson(request) {
  const text = await request.text();
  if (text.length > MAX_STATS_BYTES) return null;
  try { return JSON.parse(text); } catch { return null; }
}

/** The summary with only known fields, each checked; null if anything is off. */
function validStats(b) {
  const text = (v, max, pattern) => typeof v === 'string' && v.length > 0 && v.length <= max && (!pattern || pattern.test(v));
  const now = Date.now();
  const day = Date.parse(b.day + 'T00:00:00Z');
  if (!text(b.id, 36, UUID) || !text(b.day, 10, /^\d{4}-\d{2}-\d{2}$/) || !(day > now - 9 * 86400000 && day < now + 2 * 86400000)) return null;
  if (!text(b.app, 40, /^\d+(\.\d+){1,3}(-[0-9A-Za-z.]+)?(\+[0-9A-Za-z.]+)?$/) || !text(b.android, 10, /^[0-9.]+$/)) return null;
  if (!Number.isInteger(b.sdk) || b.sdk < 21 || b.sdk > 99) return null;
  if (!text(b.maker, 40, /^[\x20-\x7e]+$/) || !text(b.model, 40, /^[\x20-\x7e]+$/)) return null;
  if (!['2160p', '1440p', '1080p', '720p', 'smaller'].includes(b.screen) || !['tv', 'car', 'other'].includes(b.device)) return null;
  if (typeof b.touch !== 'boolean' || !text(b.lang, 8, /^[a-z]{2,3}$/)) return null;
  const counts = {};
  if (!b.counts || typeof b.counts !== 'object' || Object.keys(b.counts).length > 40) return null;
  for (const [key, value] of Object.entries(b.counts)) {
    if (!COUNTER.test(key) || !Number.isInteger(value) || value < 1 || value > 100000) return null;
    counts[key] = value;
  }
  const settings = {};
  if (!b.settings || typeof b.settings !== 'object') return null;
  for (const [key, value] of Object.entries(b.settings)) {
    if (!SETTINGS.includes(key)) return null;
    if (typeof value === 'boolean' || (typeof value === 'string' && /^[A-Za-z0-9_. -]{1,20}$/.test(value))) settings[key] = value;
    else return null;
  }
  return { id: b.id, day: b.day, app: b.app, android: b.android, sdk: b.sdk, maker: b.maker, model: b.model,
    screen: b.screen, device: b.device, touch: b.touch, lang: b.lang, counts, settings };
}
