/**
 * datom store client — the ONLY persistence layer used by the wallet and
 * storefronts modules. No SQL, no Postgres, no pg imports.
 *
 * Wire API (sibling module datom.maps.mobile.datom-store, served on
 * DATOM_STORE_URL, default http://127.0.0.1:8789):
 *
 *   POST /tx              { datoms: [[e a v], ...] }        -> { tx, head, count }
 *   POST /retract         { e, a, v }                       -> { tx, head, count }
 *   GET  /entity/<e>                                        -> { attr: value, ... }
 *   GET  /entity/<e>/<attr>                                 -> value (JSON) or 404
 *   GET  /query?prefix=<p>&attr=<a>                         -> { datoms: [[e a v tx meta], ...] }
 *   GET  /d5/<e>                                            -> { protocol, version, entity, head, count, datoms }
 *
 * Entities / attrs are plain strings: `shop:<slug>`, `shop:<slug>/item:<id>`,
 * `order:<slug>/<orderId>`, `user:<addr>`, `nonce:<addr>`, `session:<sid>`;
 * attrs `shop/name`, `shop/owner`, `shop/status`, ... Last write wins.
 *
 * Two interchangeable backends:
 *   1. `http` (DATOM_STORE_URL set): forwards every call to the datom store
 *      HTTP API. This is the production path.
 *   2. `jsonl` (fallback, no env needed): the SAME datoms [e a v] are
 *      appended as JSON lines to `DATOM_STORE_DIR` (default ./datoms) /
 *      `datoms.jsonl` and folded in-process (last write wins; a `retract`
 *      line drops the (e,a) attr). Lets the module run with zero external
 *      dependencies; the log is compatible with the wire shape.
 *
 * Swap points: point DATOM_STORE_URL at the datom store service (or pass a
 * different base/client via `createDatomClient`). Nothing else in the
 * modules touches storage.
 */
import fs from 'node:fs';
import path from 'node:path';

export type DatomTriple = [string, string, any];
export interface DatomRow {
  e: string;
  a: string;
  v: any;
  tx?: number;
}

export interface TransactResult {
  tx: number;
  head: string;
  count: number;
}

export interface DatomClient {
  mode: 'http' | 'jsonl';
  transact(datoms: DatomTriple[]): Promise<TransactResult>;
  retract(e: string, a: string, v?: any): Promise<TransactResult>;
  entity(e: string): Promise<Record<string, any>>;
  entityAttr(e: string, a: string): Promise<any>;
  query(prefix?: string, attr?: string): Promise<DatomRow[]>;
  d5(e: string): Promise<any>;
}

const DEFAULT_URL = 'http://127.0.0.1:8789';

function pickUrl(): string | null {
  const u = process.env.DATOM_STORE_URL;
  if (u === undefined) return null; // unset -> jsonl fallback
  const t = String(u).trim();
  if (!t || t === 'local' || t === 'jsonl' || t === 'off') return null;
  return t.replace(/\/+$/, '');
}

function dataDir(): string {
  return process.env.DATOM_STORE_DIR || path.resolve(process.cwd(), 'datoms');
}

/* ------------------------------------------------------------------------- */
/* HTTP backend                                                              */
/* ------------------------------------------------------------------------- */

function httpClient(base: string): DatomClient {
  const req = async (method: string, p: string, body?: any): Promise<any> => {
    const res = await fetch(`${base}${p}`, {
      method,
      headers: body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
      body: body !== undefined ? JSON.stringify(body) : undefined
    });
    const text = await res.text();
    let json: any = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch (e) {
      json = text;
    }
    if (!res.ok) {
      const msg =
        (json && (json.error?.message || json.error || json.message)) ||
        `datom store HTTP ${res.status} for ${method} ${p}`;
      const err: any = new Error(typeof msg === 'string' ? msg : JSON.stringify(msg));
      err.status = res.status;
      throw err;
    }
    return json;
  };
  return {
    mode: 'http',
    async transact(datoms) {
      const r = await req('POST', '/tx', { datoms });
      return {
        tx: Number(r?.tx ?? 0),
        head: String(r?.head ?? ''),
        count: Number(r?.count ?? 0)
      };
    },
    async retract(e, a, v) {
      const r = await req('POST', '/retract', { e, a, v: v === undefined ? null : v });
      return {
        tx: Number(r?.tx ?? 0),
        head: String(r?.head ?? ''),
        count: Number(r?.count ?? 0)
      };
    },
    async entity(e) {
      const r = await req('GET', `/entity/${encodeURIComponent(e)}`);
      if (!r || typeof r !== 'object') return {};
      // tolerate { entity: {attr: v} } wrappers as well as a bare attr map
      if (r.entity && typeof r.entity === 'object' && !Object.keys(r).some((k) => k.includes('/'))) {
        return r.entity;
      }
      return r;
    },
    async entityAttr(e, a) {
      try {
        const r = await req('GET', `/entity/${encodeURIComponent(e)}/${encodeURIComponent(a)}`);
        if (r && typeof r === 'object' && 'value' in r && Object.keys(r).length <= 2) return r.value;
        return r;
      } catch (err: any) {
        if (err?.status === 404) return undefined;
        throw err;
      }
    },
    async query(prefix, attr) {
      const qs = new URLSearchParams();
      if (prefix) qs.set('prefix', prefix);
      if (attr) qs.set('attr', attr);
      const r = await req('GET', `/query?${qs.toString()}`);
      const rows: any[] = Array.isArray(r) ? r : Array.isArray(r?.datoms) ? r.datoms : [];
      // rows may be [e a v tx meta] vectors or {e,a,v} maps
      return rows.map((d) =>
        Array.isArray(d)
          ? { e: d[0], a: d[1], v: d[2], tx: d[3] }
          : { e: d.e ?? d.entity, a: d.a ?? d.attr, v: d.v ?? d.value, tx: d.tx }
      );
    },
    async d5(e) {
      return req('GET', `/d5/${encodeURIComponent(e)}`);
    }
  };
}

/* ------------------------------------------------------------------------- */
/* JSONL fallback backend                                                    */
/* ------------------------------------------------------------------------- */

interface LogLine {
  tx?: number;
  datoms?: DatomTriple[];
  retract?: { e: string; a: string };
}

function jsonlClient(dir: string): DatomClient {
  const file = path.join(dir, 'datoms.jsonl');
  let cache: { rows: DatomRow[]; tx: number; count: number } | null = null;
  let lock: Promise<any> = Promise.resolve();

  const serial = <T>(fn: () => Promise<T> | T): Promise<T> => {
    const run = lock.then(fn, fn);
    lock = run.catch(() => undefined);
    return run;
  };

  const load = (): { rows: DatomRow[]; tx: number; count: number } => {
    if (cache) return cache;
    const rows: DatomRow[] = [];
    let tx = 0;
    let count = 0;
    if (fs.existsSync(file)) {
      const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
      for (const line of lines) {
        if (!line.trim()) continue;
        let rec: LogLine;
        try {
          rec = JSON.parse(line);
        } catch (e) {
          continue; // torn line
        }
        if (rec.tx && rec.tx > tx) tx = rec.tx;
        if (rec.retract) {
          const { e, a } = rec.retract;
          for (let i = rows.length - 1; i >= 0; i -= 1) {
            if (rows[i].e === e && rows[i].a === a) rows.splice(i, 1);
          }
          count += 1;
        }
        for (const d of rec.datoms || []) {
          if (!Array.isArray(d) || d.length < 3) continue;
          const [e, a, v] = d;
          for (let i = rows.length - 1; i >= 0; i -= 1) {
            if (rows[i].e === e && rows[i].a === a) rows.splice(i, 1);
          }
          rows.push({ e, a, v, tx: rec.tx });
          count += 1;
        }
      }
    }
    cache = { rows, tx, count };
    return cache;
  };

  const nextTx = (cur: number): number => Math.max(Math.floor(Date.now() / 1000), cur + 1);

  const append = (rec: LogLine) => {
    fs.mkdirSync(dir, { recursive: true });
    fs.appendFileSync(file, `${JSON.stringify(rec)}\n`, 'utf8');
  };

  const head = (): string => {
    try {
      return fs.existsSync(file) ? fs.readFileSync(file, 'utf8') : '';
    } catch (e) {
      return '';
    }
  };

  return {
    mode: 'jsonl',
    transact(datoms) {
      return serial(() => {
        const st = load();
        const tx = nextTx(st.tx);
        append({ tx, datoms });
        cache = null;
        return { tx, head: head(), count: load().count };
      });
    },
    retract(e, a) {
      return serial(() => {
        const st = load();
        const tx = nextTx(st.tx);
        append({ tx, retract: { e, a } });
        cache = null;
        return { tx, head: head(), count: load().count };
      });
    },
    async entity(e) {
      const st = load();
      const out: Record<string, any> = {};
      for (const r of st.rows) if (r.e === e) out[r.a] = r.v;
      return out;
    },
    async entityAttr(e, a) {
      const st = load();
      const r = st.rows.find((x) => x.e === e && x.a === a);
      return r ? r.v : undefined;
    },
    async query(prefix, attr) {
      const st = load();
      return st.rows.filter(
        (r) => (!prefix || r.e.startsWith(prefix)) && (!attr || r.a === attr)
      );
    },
    async d5(e) {
      const rows = await this.query(e);
      return { protocol: 'datom.world/d5', version: 1, entity: e, count: rows.length, datoms: rows };
    }
  };
}

/* ------------------------------------------------------------------------- */
/* factory                                                                   */
/* ------------------------------------------------------------------------- */

export function createDatomClient(): DatomClient {
  const url = pickUrl();
  return url ? httpClient(url) : jsonlClient(dataDir());
}

let singleton: DatomClient | null = null;
export function datom(): DatomClient {
  if (!singleton) singleton = createDatomClient();
  return singleton;
}
export function resetDatomClient(): void {
  singleton = null;
}

/** Helper: build [[e a v]] triples from a map of attrs (skips undefined). */
export function triples(e: string, attrs: Record<string, any>): DatomTriple[] {
  const out: DatomTriple[] = [];
  for (const [a, v] of Object.entries(attrs)) {
    if (v === undefined) continue;
    out.push([e, a, v]);
  }
  return out;
}
