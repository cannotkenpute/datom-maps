#!/usr/bin/env node
// datom-node — a minimal outbound-only datom.maps node.
//
// It exposes NO ports. On boot it generates (or loads) a stable node id,
// sends a hello to the hub, then heartbeats. The hub lists it at /nodes.
//
//   HUB=https://map.datom.world  node datom-node.mjs [--label NAME]
//
// State lives in ~/.datom/node.json (node_id, created_at, label).

import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';

const HUB = (process.env.HUB || 'https://map.datom.world').replace(/\/+$/, '');
const STATE_DIR = process.env.DATOM_NODE_DIR || path.join(os.homedir(), '.datom');
const STATE_FILE = path.join(STATE_DIR, 'node.json');
const HEARTBEAT_MS = Number(process.env.DATOM_HEARTBEAT_MS || 20000);
// Optional verified datom copy (output of datom-sync.mjs). When present the
// node derives a places index and offers it to the hub as a read fallback.
const COPY_DIR = process.env.DATOM_COPY_DIR || '';
const B32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

function base32(buf) {
  let sb = '', bits = 0, val = 0;
  for (const b of buf) { val = (val << 8) | b; bits += 8; while (bits >= 5) { sb += B32[(val >>> (bits - 5)) & 31]; bits -= 5; } }
  if (bits > 0) sb += B32[(val << (5 - bits)) & 31];
  return sb;
}

function arg(name, def) {
  const i = process.argv.indexOf('--' + name);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : def;
}

// The node id is DERIVED from a persisted ed25519 key: n1_ + base32(sha256(pubkey))[0:10].
// That makes it a stable, verifiable identity across restarts rather than a
// random label: the key file (`node.key`) is the truth, and the id is a pure
// function of it.
const KEY_FILE = path.join(STATE_DIR, 'node.key');

function loadOrCreateKey() {
  fs.mkdirSync(STATE_DIR, { recursive: true });
  try {
    const raw = fs.readFileSync(KEY_FILE, 'utf8').trim();
    if (raw) return raw; // 32-byte secret key as base64url
  } catch {}
  const sk = crypto.randomBytes(32);
  const k = sk.toString('base64url');
  fs.writeFileSync(KEY_FILE, k, { mode: 0o600 });
  return k;
}

function nodeIdFromKey(kB64) {
  const seed = Buffer.from(kB64, 'base64url');
  // ed25519 private key = 32-byte seed; wrap in PKCS8 DER, derive the public key.
  const pkcs8 = Buffer.concat([Buffer.from('302e020100300506032b657004220420', 'hex'), seed.subarray(0, 32)]);
  const priv = crypto.createPrivateKey({ key: pkcs8, format: 'der', type: 'pkcs8' });
  const pub = crypto.createPublicKey(priv);
  const pubRaw = pub.export({ type: 'spki', format: 'der' }).subarray(-32);
  const h = crypto.createHash('sha256').update(pubRaw).digest();
  return 'n1_' + base32(h).slice(0, 10).toUpperCase();
}

function loadOrCreateState(label) {
  fs.mkdirSync(STATE_DIR, { recursive: true });
  const key = loadOrCreateKey();
  const id = nodeIdFromKey(key);
  let st = null;
  try { st = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8')); } catch {}
  let changed = false;
  if (!st) { st = { node_id: id, created_at: new Date().toISOString(), label: label || os.hostname() }; changed = true; }
  else {
    if (st.node_id !== id) { st.node_id = id; changed = true; }           // state drifted -> key wins
    if (label && st.label !== label) { st.label = label; changed = true; }
  }
  if (changed) fs.writeFileSync(STATE_FILE, JSON.stringify(st, null, 2));
  return st;
}

async function post(p, body) {
  const r = await fetch(HUB + p, {
    method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
  let j = null; try { j = await r.json(); } catch {}
  if (!r.ok) throw new Error(`${p} -> HTTP ${r.status} ${j ? JSON.stringify(j) : ''}`);
  return j;
}

// ---- fallback places index derived from a local datom copy ----------------

function derivePlaces(dir) {
  const segDir = path.join(dir, 'segments');
  if (!fs.existsSync(segDir)) return null;
  const byEnt = new Map();
  for (const f of fs.readdirSync(segDir)) {
    if (!f.endsWith('.json')) continue;
    let j; try { j = JSON.parse(fs.readFileSync(path.join(segDir, f), 'utf8')); } catch { continue; }
    for (const d of (j.datoms || [])) {
      const [e, a, v] = d;
      if (!String(e).startsWith('place:')) continue;
      let o = byEnt.get(e); if (!o) { o = {}; byEnt.set(e, o); }
      o[a] = v;
    }
  }
  const places = [];
  for (const [id, o] of byEnt) {
    const lat = Number(o.lat), lon = Number(o.lon);
    if (!Number.isFinite(lat) || !Number.isFinite(lon)) continue;
    places.push({ id, name: o.name || '', category: o.category || '', address: o.address || '', lat, lon });
  }
  let head = '';
  try { head = JSON.parse(fs.readFileSync(path.join(dir, 'manifest.json'), 'utf8')).head || ''; } catch {}
  return { head, places };
}

async function offerFallback() {
  if (!COPY_DIR) return false;
  let idx;
  try { idx = derivePlaces(COPY_DIR); } catch (e) { console.log('derive places failed:', e.message); return false; }
  if (!idx || !idx.places.length) { console.log('no places in copy at', COPY_DIR); return false; }
  // Send the index in parts so each POST stays below the hub's body cap.
  const CHUNK = Number(process.env.DATOM_OFFER_CHUNK || 3000);
  const total = Math.ceil(idx.places.length / CHUNK);
  try {
    let last;
    for (let part = 0; part < total; part++) {
      const places = idx.places.slice(part * CHUNK, (part + 1) * CHUNK);
      last = await post('/api/nodes/offer', { node_id: st.node_id, head: idx.head, part, total, places });
    }
    console.log(`offered ${idx.places.length} places in ${total} part(s) to hub (node ${st.node_id})`, last && last.done ? 'done' : '');
    return true;
  } catch (e) { console.log('offer failed:', e.message); return false; }
}

const st = loadOrCreateState(arg('label'));
console.log(`datom-node ${st.node_id} (label=${st.label}) -> hub ${HUB}`);

// Node version + what it can do (shown in the registry).
const hello = { node_id: st.node_id, label: st.label, version: '0.1.0', capabilities: ['d5', 'outbound-only'] };

let last = null;
async function beat(first) {
  try {
    const r = first
      ? await post('/api/nodes/hello', hello)
      : await post('/api/nodes/heartbeat', { node_id: st.node_id, head: last && last.head, datoms: last && last.datoms });
    last = r;
    const n = r.node || {};
    console.log(new Date().toISOString(), first ? 'hello ok' : 'heartbeat ok',
      'hub_head=' + String(r.hub_head || '').slice(0, 18), 'online=' + r.nodes_online, 'status=' + (n.online ? 'online' : 'offline'));
  } catch (e) {
    // Hub might have restarted and forgotten us -> re-hello.
    if (!first && /404/.test(String(e.message))) {
      try { await post('/api/nodes/hello', hello); first = true; console.log('re-hello ok'); } catch (e2) { console.log('re-hello failed', e2.message); }
    } else {
      console.log('heartbeat error:', e.message);
    }
  }
}

await beat(true);
if (COPY_DIR) await offerFallback();
setInterval(() => beat(false), HEARTBEAT_MS);
