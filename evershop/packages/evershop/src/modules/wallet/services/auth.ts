/**
 * Algorand wallet auth (Pera / any ed25519 wallet) — no SQL.
 *
 *   POST /api/wallet/nonce   { address }                     -> { nonce, expires_at }
 *   POST /api/wallet/verify  { address, signature, nonce? }  -> { address } + Set-Cookie shop_sid
 *   GET  /api/wallet/me                                      -> { address } | 401
 *   POST /api/wallet/logout                                  -> { ok: true }
 *
 * Flow: the dapp asks for a nonce, the wallet signs the ASCII nonce bytes
 * (Pera WalletConnect `signData(new TextEncoder().encode(nonce))`), the
 * signature (base64) is posted back. We verify ed25519 over the nonce bytes
 * with the public key decoded from the Algorand address, consume the nonce
 * (single use, 5 minute expiry), create a session and set an HMAC-signed
 * `shop_sid` cookie.
 *
 * Everything is persisted as datoms: `nonce:<address>` (wallet/nonce,
 * wallet/nonce_expires) and `session:<sid>` (session/address,
 * session/created_at, session/expires_at). Stateless cookie: `sid.hmac`
 * where sid = random 32 hex chars, hmac = HMAC-SHA256(secret, sid).
 */
import crypto from 'node:crypto';
import algosdk from 'algosdk';
import nacl from 'tweetnacl';
import { datom } from '../../datom/client.js';

export const SESSION_COOKIE = 'shop_sid';
const NONCE_TTL_SEC = 300; // 5 minutes
const SESSION_TTL_SEC = 30 * 24 * 3600; // 30 days
const ADDRESS_RE = /^[A-Z2-7]{58}$/;

export function isValidAddress(a: any): a is string {
  if (typeof a !== 'string') return false;
  const s = a.trim();
  if (!ADDRESS_RE.test(s)) return false;
  try {
    algosdk.decodeAddress(s);
    return true;
  } catch (e) {
    return false;
  }
}

function sessionSecret(): string {
  return process.env.SESSION_SECRET || 'datom-maps-dev-session-secret';
}

function signSid(sid: string): string {
  return crypto.createHmac('sha256', sessionSecret()).update(sid).digest('hex').slice(0, 32);
}

function nowSec(): number {
  return Math.floor(Date.now() / 1000);
}

/* ------------------------------------------------------------------------- */
/* nonces                                                                    */
/* ------------------------------------------------------------------------- */

export async function issueNonce(address: string): Promise<{ nonce: string; expires_at: number }> {
  const nonceBytes = crypto.randomBytes(24).toString('base64url');
  const nonce = `datom.maps wallet login ${nonceBytes} ${nowSec()}`;
  const expiresAt = nowSec() + NONCE_TTL_SEC;
  const e = `nonce:${address}`;
  await datom().transact([
    [e, 'address', address],
    [e, 'wallet/nonce', nonce],
    [e, 'wallet/nonce_expires', expiresAt],
    [e, 'wallet/nonce_issued_at', nowSec()]
  ]);
  return { nonce, expires_at: expiresAt };
}

export async function consumeNonce(address: string): Promise<string | null> {
  const e = `nonce:${address}`;
  const ent = await datom().entity(e);
  const nonce = ent['wallet/nonce'];
  const exp = Number(ent['wallet/nonce_expires'] || 0);
  if (!nonce || !exp || exp < nowSec()) return null;
  await datom().retract(e, 'wallet/nonce');
  await datom().retract(e, 'wallet/nonce_expires');
  await datom().transact([
    [e, 'wallet/nonce_consumed_at', nowSec()],
    [e, 'wallet/last_login', nowSec()]
  ]);
  return nonce;
}

/**
 * Verify an ed25519 signature of `message` by the Algorand address.
 * Pera Wallet's `signData` (perawallet/connect 1.10.x) signs the message
 * prefixed with the two bytes "MX" ([77, 88]) — its `verifySignature` checks
 * nacl.sign.detached.verify("MX" + msg, sig, pub). Some wallets sign the raw
 * message. Accept both. `signature` is base64.
 */
export function verifySignature(address: string, message: string, signatureB64: string): boolean {
  try {
    if (!isValidAddress(address) || typeof signatureB64 !== 'string' || !signatureB64) return false;
    const pub = algosdk.decodeAddress(address).publicKey; // Uint8Array(32)
    const sig = Buffer.from(signatureB64, 'base64'); // Buffer is a Uint8Array
    if (sig.length !== 64) return false;
    const msg = Buffer.from(message, 'utf8');
    const mx = Buffer.concat([Buffer.from([77, 88]), msg]);
    return (
      nacl.sign.detached.verify(new Uint8Array(mx), new Uint8Array(sig), new Uint8Array(pub)) ||
      nacl.sign.detached.verify(new Uint8Array(msg), new Uint8Array(sig), new Uint8Array(pub))
    );
  } catch (e) {
    return false;
  }
}

export interface VerifyOutcome {
  ok: boolean;
  address?: string;
  cookie?: string;
  error?: string;
  status?: number;
}

/** Full verify: nonce lookup (or given nonce), signature check, session. */
export async function verifyAndLogin(params: {
  address?: string;
  signature?: string;
  nonce?: string;
}): Promise<VerifyOutcome> {
  const address = String(params.address || '').trim();
  const signature = String(params.signature || '');
  if (!isValidAddress(address)) {
    return { ok: false, error: 'Invalid Algorand address', status: 400 };
  }
  if (!signature) return { ok: false, error: 'signature is required', status: 400 };

  const stored = await consumeNonce(address);
  const expected = stored || '';
  const given = String(params.nonce || '');
  // When the client echoes the nonce, it must match the one stored for the
  // address (prevents cross-address replay). Without stored nonce, require
  // the caller to present a previously issued nonce (we keep it single use).
  if (!expected) {
    return { ok: false, error: 'nonce expired or not issued — request a new nonce', status: 400 };
  }
  if (given && given !== expected) {
    return { ok: false, error: 'nonce does not match', status: 400 };
  }
  if (!verifySignature(address, expected, signature)) {
    return { ok: false, error: 'invalid signature', status: 401 };
  }
  const cookie = await createSession(address);
  return { ok: true, address, cookie };
}

/* ------------------------------------------------------------------------- */
/* sessions                                                                  */
/* ------------------------------------------------------------------------- */

export async function createSession(address: string): Promise<string> {
  const sid = crypto.randomBytes(16).toString('hex');
  const sig = signSid(sid);
  const e = `session:${sid}`;
  const t = nowSec();
  await datom().transact([
    [e, 'session/address', address],
    [e, 'session/created_at', t],
    [e, 'session/expires_at', t + SESSION_TTL_SEC],
    [`user:${address}`, 'user/address', address],
    [`user:${address}`, 'user/last_login', t]
  ]);
  return `${sid}.${sig}`;
}

export async function readSessionValue(value: string | undefined): Promise<string | null> {
  if (!value || typeof value !== 'string') return null;
  const [sid, sig] = value.split('.');
  if (!sid || !sig || signSid(sid) !== sig) return null;
  const ent = await datom().entity(`session:${sid}`);
  const address = ent['session/address'];
  const exp = Number(ent['session/expires_at'] || 0);
  if (!address || !exp || exp < nowSec()) return null;
  return address;
}

export async function destroySession(value: string | undefined): Promise<void> {
  if (!value) return;
  const [sid, sig] = String(value).split('.');
  if (!sid || !sig || signSid(sid) !== sig) return;
  await datom().retract(`session:${sid}`, 'session/address');
  await datom().retract(`session:${sid}`, 'session/expires_at');
}

/* ------------------------------------------------------------------------- */
/* cookies (tiny parser so we don't depend on cookie-parser being mounted)   */
/* ------------------------------------------------------------------------- */

export function parseCookies(header: string | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  if (!header) return out;
  for (const part of header.split(';')) {
    const idx = part.indexOf('=');
    if (idx < 0) continue;
    const k = part.slice(0, idx).trim();
    const v = part.slice(idx + 1).trim();
    try {
      out[k] = decodeURIComponent(v);
    } catch (e) {
      out[k] = v;
    }
  }
  return out;
}

export function sessionCookieHeader(value: string, maxAgeSec: number): string {
  const parts = [
    `${SESSION_COOKIE}=${encodeURIComponent(value)}`,
    'Path=/',
    'HttpOnly',
    'SameSite=Lax',
    `Max-Age=${maxAgeSec}`
  ];
  if (process.env.COOKIE_SECURE === '1') parts.push('Secure');
  return parts.join('; ');
}

export function clearedCookieHeader(): string {
  return `${SESSION_COOKIE}=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0`;
}

/** Wallet address from the signed session cookie sent with `req` (or null). */
export async function walletFromRequest(req: any): Promise<string | null> {
  const cookies = parseCookies(req?.headers?.cookie);
  const address = await readSessionValue(cookies[SESSION_COOKIE]);
  if (!address) return null;
  // Prefer: header override is NOT trusted; cookie only.
  return address;
}

export const SESSION_MAX_AGE = SESSION_TTL_SEC;
