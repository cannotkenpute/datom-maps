#!/usr/bin/env node
/**
 * End-to-end verification of wallet auth + multi-tenant storefronts against
 * the standalone no-SQL server (http://127.0.0.1:3007 by default).
 *
 *   node verify.mjs [baseUrl]
 *
 * Uses tweetnacl + algosdk (installed in the fork) to make two real ed25519
 * wallets (A = owner, B = attacker). Signs the server nonce, verifies the
 * session cookie, creates a storefront + items, publishes, opens /s/:slug,
 * places an order, exercises the indexer verification FAILURE path, checks
 * the datoms landed in the datom store, and checks 403 for B on every
 * mutating route.
 */
import nacl from 'tweetnacl';
import algosdk from 'algosdk';
import fs from 'node:fs';

const BASE = process.argv[2] || 'http://127.0.0.1:3007';
const DATOM_HTTP = process.env.DATOM_STORE_URL || '';
const DATOM_DIR = process.env.DATOM_STORE_DIR || '/tmp/dm-ed-c/evershop/datoms';

let pass = 0;
let fail = 0;
function check(name, cond, extra = '') {
  if (cond) {
    pass += 1;
    console.log(`PASS  ${name}${extra ? `  ${extra}` : ''}`);
  } else {
    fail += 1;
    console.log(`FAIL  ${name}${extra ? `  ${extra}` : ''}`);
  }
}
function b64(u8) {
  return Buffer.from(u8).toString('base64');
}
function makeWallet() {
  const kp = nacl.sign.keyPair();
  const address = algosdk.encodeAddress(new Uint8Array(kp.publicKey));
  return { address, secretKey: kp.secretKey, publicKey: kp.publicKey };
}
function sign(wallet, msg) {
  return b64(nacl.sign.detached(Buffer.from(msg, 'utf8'), wallet.secretKey));
}

class Session {
  constructor() {
    this.cookie = '';
  }
  async req(method, path, body) {
    const res = await fetch(`${BASE}${path}`, {
      method,
      headers: {
        ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
        ...(this.cookie ? { Cookie: this.cookie } : {})
      },
      body: body !== undefined ? JSON.stringify(body) : undefined
    });
    const setCookie = res.headers.get('set-cookie');
    if (setCookie) {
      const m = /shop_sid=([^;]*)/.exec(setCookie);
      if (m) this.cookie = `shop_sid=${m[1]}`;
      if (/Max-Age=0/.test(setCookie)) this.cookie = '';
    }
    const text = await res.text();
    let json = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch (e) {
      json = null;
    }
    return { status: res.status, json, text, headers: res.headers };
  }
  async signIn(wallet) {
    const n = await this.req('POST', '/api/wallet/nonce', { address: wallet.address });
    if (n.status !== 200) throw new Error(`nonce failed ${n.status} ${n.text}`);
    const sig = sign(wallet, n.json.nonce);
    const v = await this.req('POST', '/api/wallet/verify', {
      address: wallet.address,
      signature: sig,
      nonce: n.json.nonce
    });
    return v;
  }
}

async function readDatomEntity(e) {
  if (DATOM_HTTP) {
    const r = await fetch(`${DATOM_HTTP}/entity/${encodeURIComponent(e)}`);
    if (!r.ok) return {};
    return r.json();
  }
  // jsonl fallback: fold the log
  const rows = {};
  if (fs.existsSync(`${DATOM_DIR}/datoms.jsonl`)) {
    for (const line of fs.readFileSync(`${DATOM_DIR}/datoms.jsonl`, 'utf8').split('\n')) {
      if (!line.trim()) continue;
      const rec = JSON.parse(line);
      if (rec.retract) {
        delete rows[`${rec.retract.e}|${rec.retract.a}`];
        continue;
      }
      if (!Array.isArray(rec.datoms)) continue;
      for (const d of rec.datoms) {
        if (!Array.isArray(d) || d.length < 3) continue;
        rows[`${d[0]}|${d[1]}`] = d[2];
      }
    }
  }
  const out = {};
  for (const [k, v] of Object.entries(rows)) {
    const [ee, aa] = k.split('|');
    if (ee === e) out[aa] = v;
  }
  return out;
}

const A = makeWallet();
const B = makeWallet();
const sA = new Session();
const sB = new Session();
console.log(`wallet A (owner):    ${A.address}`);
console.log(`wallet B (attacker): ${B.address}\n`);

/* 1. auth ---------------------------------------------------------------- */
{
  const bad = await fetch(`${BASE}/api/wallet/nonce`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ address: 'not-an-address' })
  });
  check('nonce rejects invalid address (400)', bad.status === 400);

  const n = await sA.req('POST', '/api/wallet/nonce', { address: A.address });
  check('nonce issued', n.status === 200 && typeof n.json.nonce === 'string', n.json?.nonce?.slice(0, 30));

  // wrong signature
  const forged = b64(nacl.sign.detached(Buffer.from('other message', 'utf8'), A.secretKey));
  const vf = await sA.req('POST', '/api/wallet/verify', { address: A.address, signature: forged, nonce: n.json.nonce });
  check('verify rejects bad signature (401)', vf.status === 401, vf.json?.error?.message);

  // fresh nonce, correct signature
  const n2 = await sA.req('POST', '/api/wallet/nonce', { address: A.address });
  const v = await sA.req('POST', '/api/wallet/verify', {
    address: A.address,
    signature: sign(A, n2.json.nonce),
    nonce: n2.json.nonce
  });
  check('verify accepts real ed25519 signature (200 + cookie)', v.status === 200 && /shop_sid=/.test(sA.cookie), v.json?.address?.slice(0, 8));

  const me = await sA.req('GET', '/api/wallet/me');
  check('GET /api/wallet/me returns A', me.status === 200 && me.json.address === A.address);
  const meAnon = await new Session().req('GET', '/api/wallet/me');
  check('GET /api/wallet/me without cookie -> 401', meAnon.status === 401);

  // nonce is single-use: replaying the same signed nonce fails
  const replay = await new Session().req('POST', '/api/wallet/verify', {
    address: A.address,
    signature: sign(A, n2.json.nonce),
    nonce: n2.json.nonce
  });
  check('nonce is single-use (replay -> 400)', replay.status === 400, replay.json?.error?.message);

  const nB = await sB.req('POST', '/api/wallet/nonce', { address: B.address });
  const vB = await sB.req('POST', '/api/wallet/verify', { address: B.address, signature: sign(B, nB.json.nonce), nonce: nB.json.nonce });
  check('wallet B signs in', vB.status === 200 && /shop_sid=/.test(sB.cookie));
}

/* 2. create storefront (A) ------------------------------------------------ */
const slug = `pho-lee-${Date.now().toString(36).slice(-4)}`;
{
  const anon = await new Session().req('POST', '/api/storefronts', { slug, name: 'Anon' });
  check('create storefront without session -> 401', anon.status === 401);

  const c = await sA.req('POST', '/api/storefronts', {
    slug,
    name: 'Pho Lee',
    blurb: 'Beef noodle soup, corner of 8th',
    template: 'counter',
    branding: { accent: '#c5221f', bg: 'light', align: 'left' },
    payments: { assets: [0, 31566704], network: 'mainnet' }
  });
  check('A creates storefront (200)', c.status === 200 && c.json.storefront.slug === slug && c.json.storefront.status === 'draft');
  check('merchant defaults to owner wallet', c.json.storefront.payments.merchant === A.address);

  const badSlug = await sA.req('POST', '/api/storefronts', { slug: 'Bad Slug!!', name: 'X' });
  check('invalid slug rejected (422)', badSlug.status === 422);

  // item
  const it = await sA.req('POST', `/api/storefronts/${slug}/items`, {
    name: 'Pho Special', group: 'Soups', desc: 'Rare beef, brisket, tendon', price_algo: 120000, price_usdc: 100000
  });
  check('A adds item (200)', it.status === 200 && it.json.storefront.items.length === 1, it.json.storefront?.items?.[0]?.id);
  const itemId = it.json.storefront.items[0].id;

  const it2 = await sA.req('POST', `/api/storefronts/${slug}/items`, {
    name: 'Spring Rolls', group: 'Apps', price_algo: 60000, price_usdc: 50000
  });
  check('A adds second item', it2.status === 200 && it2.json.storefront.items.length === 2);

  const ls = await sA.req('GET', `/api/storefronts?owner=${A.address}`);
  check('GET /api/storefronts?owner=A lists it', ls.status === 200 && ls.json.storefronts.some((s) => s.slug === slug));

  // draft not public yet
  const pub0 = await new Session().req('GET', `/api/storefronts/${slug}`);
  check('draft storefront not public (404)', pub0.status === 404);
  const pubOwner = await sA.req('GET', `/api/storefronts/${slug}`);
  check('owner can read draft', pubOwner.status === 200 && pubOwner.json.storefront.slug === slug);

  // publish
  const pub = await sA.req('POST', `/api/storefronts/${slug}/publish`, {});
  check('A publishes (published)', pub.status === 200 && pub.json.storefront.status === 'published');
}

/* 3. ownership: B cannot touch A's storefront ----------------------------- */
{
  const cases = [
    ['POST', '/api/storefronts', { slug, name: 'Hijacked' }],
    ['POST', `/api/storefronts/${slug}/items`, { name: 'Evil Item', price_algo: 1 }],
    ['POST', `/api/storefronts/${slug}/publish`, { publish: false }],
    ['GET', `/api/storefronts/${slug}/orders`, undefined],
    ['POST', `/api/storefronts/${slug}/orders/x/status`, { status: 'done' }]
  ];
  for (const [m, p, b] of cases) {
    const r = await sB.req(m, p, b);
    check(`B -> ${m} ${p} is 403`, r.status === 403, `got ${r.status} ${r.json?.error?.message || ''}`);
  }
  const still = await sA.req('GET', `/api/storefronts/${slug}`);
  check("A's storefront unchanged after B attempts", still.json.storefront.name === 'Pho Lee' && still.json.storefront.status === 'published' && still.json.storefront.items.length === 2);
  const lsB = await sB.req('GET', `/api/storefronts?owner=${A.address}`);
  check('B cannot list A storefronts via owner param (403)', lsB.status === 403);
}

/* 4. public page + order (anonymous buyer) -------------------------------- */
let orderId;
let itemId2;
{
  const detail = await new Session().req('GET', `/api/storefronts/${slug}`);
  itemId2 = detail.json.storefront.items[0].id;
  const page = await fetch(`${BASE}/s/${slug}`);
  const html = await page.text();
  check('GET /s/:slug -> 200 HTML with items', page.status === 200 && html.includes('Pho Special') && html.includes('Spring Rolls'));
  check('/s/:slug is QR direct-pay (no login): qrcode-generator + algorand:// URI + order note, no wallet login required', html.includes('window.qrcode') && html.includes('algorand://') && html.includes('xnote=') && html.includes('Scan to pay') && !html.includes('signinBtn') && !html.includes('esm.sh/qrcode'));
  const acct = await fetch(`${BASE}/account/storefronts`);
  const acctHtml = await acct.text();
  check('GET /account/storefronts -> 200 (sign-in shell)', acct.status === 200 && acctHtml.includes('Sign in required'));
  const acctA = await sA.req('GET', '/account/storefronts');
  check('GET /account/storefronts signed-in embeds merchant console', acctA.status === 200 && acctA.text.includes('merchant console') && acctA.text.includes(A.address));

  const badOrder = await new Session().req('POST', `/api/storefronts/${slug}/orders`, { items: [['nope', 1]], asset: 0 });
  check('order with unknown item rejected (422)', badOrder.status === 422);

  const o = await new Session().req('POST', `/api/storefronts/${slug}/orders`, {
    items: [[itemId2, 2]],
    asset: 0,
    buyer: B.address
  });
  check('anonymous buyer creates order (201)', o.status === 201 && o.json.order.total === 120000 * 2, `total=${o.json?.order?.total} status=${o.json?.order?.status}`);
  check('order pay_to == merchant (owner wallet)', o.json.order.pay_to === A.address);
  check('order entered paying status', o.json.order.status === 'paying');
  orderId = o.json.order.id;

  // indexer failure path: a syntactically valid tx id that does not exist
  const fakeTx = 'A'.repeat(52); // 52 base32 chars, valid tx-id shape (not on chain)
  const badConfirm = /^[A-Z2-7]{52}$/.test(fakeTx);
  const txr = await new Session().req('POST', `/api/storefronts/${slug}/orders/${orderId}/tx`, { tx_id: fakeTx });
  check('tx verification failure path (unknown tx -> 400)', badConfirm && txr.status === 400 && ['TX_NOT_FOUND', 'TX_UNCONFIRMED'].includes(txr.json?.error?.code), `${txr.json?.error?.code} ${txr.json?.error?.message}`);
  const malformed = await new Session().req('POST', `/api/storefronts/${slug}/orders/${orderId}/tx`, { tx_id: 'not-a-tx' });
  check('malformed tx_id rejected (4xx, INVALID_TX_ID)', [400,422].includes(malformed.status) && (malformed.json?.error?.code === 'INVALID_TX_ID' || /Invalid transaction id/.test(malformed.json?.error?.message||'')), `got ${malformed.status} ${malformed.json?.error?.code||malformed.json?.error?.message}`);

  // owner sees the order and advances it
  const ords = await sA.req('GET', `/api/storefronts/${slug}/orders`);
  check('owner lists orders', ords.status === 200 && ords.json.orders.some((x) => x.id === orderId));
  const st = await sA.req('POST', `/api/storefronts/${slug}/orders/${orderId}/status`, { status: 'cancelled' });
  check('owner advances order status (paying -> cancelled)', st.status === 200 && st.json.order.status === 'cancelled');
  const badSt = await sA.req('POST', `/api/storefronts/${slug}/orders/${orderId}/status`, { status: 'done' });
  check('invalid transition cancelled -> done rejected (422)', badSt.status === 422);
}

/* 5. datoms landed in the store ------------------------------------------ */
{
  const shop = await readDatomEntity(`shop:${slug}`);
  check('datom shop:<slug> has shop/name + shop/owner + shop/status', shop['shop/name'] === 'Pho Lee' && shop['shop/owner'] === A.address && shop['shop/status'] === 'published');
  check('datom shop:<slug> has shop/payments + shop/branding(JSON/obj)', Boolean(shop['shop/payments']) && Boolean(shop['shop/branding']));
  const itemEnt = await readDatomEntity(`shop:${slug}/item:${itemId2.split('-i')[0] === itemId2 ? itemId2 : (await readDatomEntity(`shop:${slug}`))['shop/items']?.[0]?.id ?? ''}`);
  const items = shop['shop/items'];
  const realItemId = Array.isArray(items) && items[0] ? items[0].id : '';
  const itemDatom = await readDatomEntity(`shop:${slug}/item:${realItemId}`);
  check('datom shop:<slug>/item:<id> has item/name + item/price_algo', itemDatom['item/name'] === 'Pho Special' && Number(itemDatom['item/price_algo']) === 120000, `entity shop:${slug}/item:${realItemId}`);
  const ord = await readDatomEntity(`order:${slug}/${orderId}`);
  check('datom order:<slug>/<id> has order/status + order/total + order/pay_to', ord['order/status'] === 'cancelled' && Number(ord['order/total']) === 240000 && ord['order/pay_to'] === A.address, `status=${ord['order/status']} total=${ord['order/total']}`);
  if (DATOM_HTTP) {
    const d5 = await fetch(`${DATOM_HTTP}/d5/${encodeURIComponent(`shop:${slug}`)}`).then((r) => r.json());
    check('datom-store /d5/shop:<slug> returns a d5 document', Array.isArray(d5.datoms) && d5.datoms.length > 0, `count=${d5.count}`);
  } else {
    const log = fs.readFileSync(`${DATOM_DIR}/datoms.jsonl`, 'utf8').trim().split('\n');
    check(`jsonl datom store has ${log.length} transactions (no SQL used)`, log.length > 5);
    check('no SQL/pg files in the module tree', !fs.readdirSync('/tmp/dm-ed-c/evershop/packages/evershop/src/modules/storefronts').some((f) => /migration|sql/i.test(f)));
  }
}

/* 6. logout ---------------------------------------------------------------- */
{
  const out = await sA.req('POST', '/api/wallet/logout', {});
  check('POST /api/wallet/logout clears session', out.status === 200 && !sA.cookie, `cookie="${sA.cookie}"`);
  const after = await sA.req('GET', '/api/wallet/me');
  check('after logout /api/wallet/me -> 401', after.status === 401);
}

console.log(`\n==== ${pass} passed, ${fail} failed ====`);
process.exit(fail ? 1 : 0);
