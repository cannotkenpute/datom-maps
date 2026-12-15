/**
 * Multi-tenant storefronts repository — ALL persistence is datoms via the
 * datom store client (`modules/datom/client.ts`). No SQL.
 *
 * Entity layout:
 *   shop:<slug>                shop/name shop/slug shop/owner shop/blurb
 *                              shop/template shop/branding shop/payments
 *                              shop/status (draft|published) shop/created_at
 *                              shop/updated_at shop/published_at shop/order_seq
 *   shop:<slug>/item:<itemId>  shop (back-ref) item/name item/group item/desc
 *                              item/price_algo item/price_usdc (micro units)
 *                              item/id item/created_at item/active
 *   order:<slug>/<orderId>     order/shop order/id order/status order/items
 *                              order/total order/pay_asset order/pay_to
 *                              order/buyer order/tx_id order/created_at
 *                              order/updated_at order/note
 *   tx:<txid>                  tx/order tx/shop tx/round (replay guard)
 *
 * Embedding: the whole item list is ALSO mirrored on the shop as
 * `shop/items` (array) so the shop entity is self-contained for the d5 doc.
 * Order status transitions: cart -> paying -> paid -> preparing -> ready ->
 * done | cancelled.
 */
import { datom, triples } from '../../datom/client.js';

export const USDC_ASSET_ID = 31566704;
export const ATLS_ASSET_ID = 3804567837;
export const ALGO_ASSET_ID = 0;
export const VALID_ASSETS = [ALGO_ASSET_ID, USDC_ASSET_ID, ATLS_ASSET_ID];
export const ASSET_NAMES: Record<number, string> = {
  0: 'ALGO',
  [USDC_ASSET_ID]: 'USDC',
  [ATLS_ASSET_ID]: 'ATLS'
};
export const TEMPLATES = ['counter', 'menu-board', 'shelf', 'makers', 'events-tickets'];
export const ORDER_STATUSES = ['cart', 'paying', 'paid', 'preparing', 'ready', 'done', 'cancelled'];
export const ORDER_TRANSITIONS: Record<string, string[]> = {
  cart: ['paying', 'paid', 'cancelled'],
  paying: ['paid', 'cancelled'],
  paid: ['preparing', 'cancelled'],
  preparing: ['ready', 'cancelled'],
  ready: ['done'],
  done: [],
  cancelled: []
};

const SLUG_RE = /^[a-z0-9][a-z0-9-]{0,39}$/;
const ADDRESS_RE = /^[A-Z2-7]{58}$/;

export function validSlug(s: any): s is string {
  return typeof s === 'string' && SLUG_RE.test(s);
}
export function validAddress(s: any): s is string {
  return typeof s === 'string' && ADDRESS_RE.test(s.trim());
}
export function slugify(s: string): string {
  return String(s || '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 40);
}
function now(): number {
  return Math.floor(Date.now() / 1000);
}
function clampStr(s: any, n: number): string {
  return String(s ?? '').slice(0, n);
}
function toInt(v: any, def = 0): number {
  if (v === undefined || v === null || v === '') return def;
  const n = Number(v);
  if (!Number.isFinite(n)) return def;
  return Math.round(n);
}

export interface Item {
  id: string;
  name: string;
  group: string;
  desc: string;
  price_algo: number; // micro
  price_usdc: number; // micro
  price_atls?: number; // micro
}

export interface Payments {
  merchant: string;
  assets: number[];
  network: 'mainnet' | 'testnet';
}

export interface Branding {
  accent: string;
  bg: 'light' | 'dark';
  align: 'left' | 'center';
}

export interface Storefront {
  slug: string;
  name: string;
  blurb: string;
  template: string;
  owner: string;
  status: 'draft' | 'published';
  branding: Branding;
  payments: Payments;
  items: Item[];
  created_at: number;
  updated_at: number;
  published_at?: number;
}

export interface Order {
  id: string;
  shop: string;
  status: string;
  items: [string, number][];
  total: number; // micro units in pay_asset
  pay_asset: number;
  pay_to: string;
  buyer: string;
  tx_id?: string;
  note?: string;
  created_at: number;
  updated_at: number;
}

export class RepoError extends Error {
  status: number;
  field?: string;
  constructor(message: string, status = 400, field?: string) {
    super(message);
    this.status = status;
    this.field = field;
  }
}

/* ------------------------------------------------------------------------- */
/* mapping                                                                   */
/* ------------------------------------------------------------------------- */

function parseItems(raw: any): Item[] {
  let arr: any = raw;
  if (typeof arr === 'string') {
    try {
      arr = JSON.parse(arr);
    } catch (e) {
      arr = [];
    }
  }
  if (!Array.isArray(arr)) return [];
  return arr.map((it: any) => ({
    id: String(it.id || ''),
    name: String(it.name || ''),
    group: String(it.group || ''),
    desc: String(it.desc || ''),
    price_algo: toInt(it.price_algo, 0),
    price_usdc: toInt(it.price_usdc, 0),
    price_atls: toInt(it.price_atls, 0)
  }));
}

function entityToStorefront(slug: string, ent: Record<string, any>): Storefront | null {
  if (!ent || !ent['shop/name']) return null;
  let branding: any = ent['shop/branding'] || {};
  if (typeof branding === 'string') {
    try {
      branding = JSON.parse(branding);
    } catch (e) {
      branding = {};
    }
  }
  let payments: any = ent['shop/payments'] || {};
  if (typeof payments === 'string') {
    try {
      payments = JSON.parse(payments);
    } catch (e) {
      payments = {};
    }
  }
  return {
    slug: String(ent['shop/slug'] || slug),
    name: String(ent['shop/name'] || ''),
    blurb: String(ent['shop/blurb'] || ''),
    template: String(ent['shop/template'] || 'counter'),
    owner: String(ent['shop/owner'] || ''),
    status: String(ent['shop/status'] || 'draft') === 'published' ? 'published' : 'draft',
    branding: {
      accent: /^#[0-9a-fA-F]{3,8}$/.test(String(branding.accent || '')) ? branding.accent : '#0a5cd1',
      bg: branding.bg === 'dark' ? 'dark' : 'light',
      align: branding.align === 'center' ? 'center' : 'left'
    },
    payments: {
      merchant: String(payments.merchant || ent['shop/owner'] || ''),
      assets: Array.isArray(payments.assets) ? payments.assets.map(Number) : [ALGO_ASSET_ID],
      network: payments.network === 'testnet' ? 'testnet' : 'mainnet'
    },
    items: parseItems(ent['shop/items']),
    created_at: toInt(ent['shop/created_at'], 0),
    updated_at: toInt(ent['shop/updated_at'], 0),
    published_at: ent['shop/published_at'] ? toInt(ent['shop/published_at'], 0) : undefined
  };
}

function storefrontDatoms(sf: Storefront): [string, string, any][] {
  const e = `shop:${sf.slug}`;
  return [
    [e, 'shop/slug', sf.slug],
    [e, 'shop/name', sf.name],
    [e, 'shop/blurb', sf.blurb],
    [e, 'shop/template', sf.template],
    [e, 'shop/owner', sf.owner],
    [e, 'shop/status', sf.status],
    [e, 'shop/branding', sf.branding],
    [e, 'shop/payments', sf.payments],
    [e, 'shop/items', sf.items],
    [e, 'shop/created_at', sf.created_at],
    [e, 'shop/updated_at', sf.updated_at],
    ...(sf.published_at ? ([e, 'shop/published_at', sf.published_at] as [string, string, any]) : [])
  ];
}

function itemDatoms(slug: string, it: Item): [string, string, any][] {
  const e = `shop:${slug}/item:${it.id}`;
  return [
    [e, 'item/id', it.id],
    [e, 'shop', `shop:${slug}`],
    [e, 'item/name', it.name],
    [e, 'item/group', it.group],
    [e, 'item/desc', it.desc],
    [e, 'item/price_algo', it.price_algo],
    [e, 'item/price_usdc', it.price_usdc],
    [e, 'item/price_atls', it.price_atls ?? 0]
  ];
}

function entityToOrder(ent: Record<string, any>): Order | null {
  if (!ent || !ent['order/id']) return null;
  let items: any = ent['order/items'];
  if (typeof items === 'string') {
    try {
      items = JSON.parse(items);
    } catch (e) {
      items = [];
    }
  }
  return {
    id: String(ent['order/id']),
    shop: String(ent['order/shop'] || ''),
    status: String(ent['order/status'] || 'cart'),
    items: Array.isArray(items) ? items : [],
    total: toInt(ent['order/total'], 0),
    pay_asset: toInt(ent['order/pay_asset'], 0),
    pay_to: String(ent['order/pay_to'] || ''),
    buyer: String(ent['order/buyer'] || ''),
    tx_id: ent['order/tx_id'] ? String(ent['order/tx_id']) : undefined,
    note: ent['order/note'] ? String(ent['order/note']) : undefined,
    created_at: toInt(ent['order/created_at'], 0),
    updated_at: toInt(ent['order/updated_at'], 0)
  };
}

/* ------------------------------------------------------------------------- */
/* storefronts                                                               */
/* ------------------------------------------------------------------------- */

export async function getStorefront(slug: string): Promise<Storefront | null> {
  if (!validSlug(slug)) return null;
  const ent = await datom().entity(`shop:${slug}`);
  return entityToStorefront(slug, ent);
}

export async function listStorefronts(owner?: string): Promise<Storefront[]> {
  const rows = await datom().query('shop:', 'shop/name');
  const slugs = new Set<string>();
  for (const r of rows) {
    const m = /^shop:([a-z0-9][a-z0-9-]{0,39})$/.exec(r.e);
    if (m && !m[1].includes('/')) slugs.add(m[1]);
  }
  const out: Storefront[] = [];
  for (const slug of slugs) {
    const sf = await getStorefront(slug);
    if (!sf) continue;
    if (owner && sf.owner !== owner) continue;
    out.push(sf);
  }
  out.sort((a, b) => b.updated_at - a.updated_at);
  return out;
}

export interface StorefrontInput {
  slug?: string;
  name?: string;
  blurb?: string;
  template?: string;
  branding?: Partial<Branding>;
  payments?: Partial<Payments>;
}

/**
 * Create or update a storefront owned by `owner`.
 * - New: `owner` becomes shop/owner; merchant defaults to owner.
 * - Existing: must be owned by `owner` (403 otherwise); partial updates.
 * `publish` is handled separately via publishStorefront.
 */
export async function upsertStorefront(
  owner: string,
  input: StorefrontInput
): Promise<Storefront> {
  if (!validAddress(owner)) throw new RepoError('Wallet address required', 401);
  const name = clampStr(input.name ?? '', 80).trim();
  const slug0 = String(input.slug ?? '').trim();
  // An explicit slug must be valid as given (reject 'Bad Slug!!'); only a
  // missing slug is derived from the name.
  let slug: string;
  if (slug0) {
    if (!validSlug(slug0)) throw new RepoError('Slug: lowercase letters, digits, dashes (max 40)', 422, 'slug');
    slug = slug0;
  } else {
    slug = slugify(name);
    if (!validSlug(slug)) throw new RepoError('Name or slug is required', 422, 'slug');
  }

  const existing = await getStorefront(slug);
  if (existing && existing.owner !== owner) {
    throw new RepoError('You do not own this storefront', 403, 'owner');
  }
  const t = now();
  const base: Storefront = existing || {
    slug,
    name: '',
    blurb: '',
    template: 'counter',
    owner,
    status: 'draft',
    branding: { accent: '#0a5cd1', bg: 'light', align: 'left' },
    payments: { merchant: owner, assets: [ALGO_ASSET_ID, USDC_ASSET_ID], network: 'mainnet' },
    items: [],
    created_at: t,
    updated_at: t
  };
  if (!existing && input.name !== undefined && !name) throw new RepoError('Name is required', 422, 'name');

  const br: any = input.branding || {};
  const pay: any = input.payments || {};
  const next: Storefront = {
    ...base,
    slug,
    name: input.name !== undefined ? name || 'Untitled storefront' : base.name,
    blurb: input.blurb !== undefined ? clampStr(input.blurb, 120) : base.blurb,
    template: input.template && TEMPLATES.includes(input.template) ? input.template : base.template,
    branding: {
      accent:
        br.accent !== undefined && /^#[0-9a-fA-F]{3,8}$/.test(String(br.accent))
          ? String(br.accent)
          : base.branding.accent,
      bg: br.bg !== undefined ? (br.bg === 'dark' ? 'dark' : 'light') : base.branding.bg,
      align: br.align !== undefined ? (br.align === 'center' ? 'center' : 'left') : base.branding.align
    },
    payments: {
      merchant:
        pay.merchant !== undefined
          ? (() => {
              const m = String(pay.merchant).trim();
              if (m && !validAddress(m)) throw new RepoError('Merchant must be a 58-char Algorand address', 422, 'payments.merchant');
              return m || owner;
            })()
          : base.payments.merchant || owner,
      assets:
        pay.assets !== undefined
          ? (Array.isArray(pay.assets) ? pay.assets : [])
              .map(Number)
              .filter((a: number) => VALID_ASSETS.includes(a))
              .filter((a: number, i: number, arr: number[]) => arr.indexOf(a) === i)
          : base.payments.assets,
      network: pay.network !== undefined ? (pay.network === 'testnet' ? 'testnet' : 'mainnet') : base.payments.network
    },
    updated_at: t
  };
  if (!next.name) throw new RepoError('Name is required', 422, 'name');
  if (!next.payments.assets.length) next.payments.assets = [ALGO_ASSET_ID];

  await datom().transact(storefrontDatoms(next));
  return next;
}

export async function publishStorefront(owner: string, slug: string, publish: boolean): Promise<Storefront> {
  const sf = await getStorefront(slug);
  if (!sf) throw new RepoError('Storefront not found', 404);
  if (sf.owner !== owner) throw new RepoError('You do not own this storefront', 403);
  if (publish) {
    if (!sf.name) throw new RepoError('Name is required to publish', 422, 'name');
    sf.status = 'published';
    sf.published_at = sf.published_at || now();
  } else {
    sf.status = 'draft';
  }
  sf.updated_at = now();
  await datom().transact(storefrontDatoms(sf));
  return sf;
}

/* ------------------------------------------------------------------------- */
/* items                                                                     */
/* ------------------------------------------------------------------------- */

export function normalizeItems(slug: string, raw: any[]): Item[] {
  if (!Array.isArray(raw)) throw new RepoError('items must be a list', 422, 'items');
  if (raw.length > 200) throw new RepoError('at most 200 items', 422, 'items');
  const seen = new Set<string>();
  return raw.map((it: any, idx: number) => {
    const name = clampStr(it?.name ?? '', 80).trim();
    if (!name) throw new RepoError(`items.${idx}.name is required`, 422, `items.${idx}.name`);
    let id = String(it?.id ?? '').trim();
    if (!/^[a-zA-Z0-9_-]{1,48}$/.test(id) || seen.has(id)) id = `${slug}-i${idx}`;
    while (seen.has(id)) id = `${id}x`;
    seen.add(id);
    const price_algo = toInt(it?.price_algo ?? it?.price_algo_micro, 0);
    const price_usdc = toInt(it?.price_usdc ?? it?.price_usdc_micro, 0);
    const price_atls = toInt(it?.price_atls ?? it?.price_atls_micro, 0);
    if (price_algo < 0 || price_usdc < 0 || price_atls < 0) {
      throw new RepoError(`items.${idx}: prices must be non-negative micro units`, 422, `items.${idx}.price_algo`);
    }
    if (!price_algo && !price_usdc && !price_atls) {
      throw new RepoError(`items.${idx}: at least one price must be > 0`, 422, `items.${idx}.price_algo`);
    }
    return {
      id,
      name,
      group: clampStr(it?.group || 'Menu', 40),
      desc: clampStr(it?.desc || '', 200),
      price_algo,
      price_usdc,
      price_atls
    };
  });
}

/**
 * Add (or update, when `item.id` matches an existing one) a single item.
 * POST /api/storefronts/:slug/items { name, group, desc, price_algo, price_usdc, id? }
 * A full list can also be sent as { items: [...] } (replace all).
 */
export async function putItems(owner: string, slug: string, body: any): Promise<Storefront> {
  const sf = await getStorefront(slug);
  if (!sf) throw new RepoError('Storefront not found', 404);
  if (sf.owner !== owner) throw new RepoError('You do not own this storefront', 403);
  let nextItems: Item[];
  const wantId = String(body?.id ?? '').trim();
  const explicitId = /^[a-zA-Z0-9_-]{1,48}$/.test(wantId);
  if (Array.isArray(body?.items)) {
    nextItems = normalizeItems(slug, body.items);
  } else if (body?.delete === true || body?.active === false) {
    if (!explicitId) throw new RepoError('id is required to delete an item', 422, 'id');
    nextItems = sf.items.filter((i) => i.id !== wantId);
  } else {
    const exists = explicitId && sf.items.some((i) => i.id === wantId);
    // auto-id for NEW items must not collide with existing ones
    const one = normalizeItems(slug, [{ ...body, id: explicitId ? wantId : undefined }])[0];
    if (!explicitId) {
      let n = sf.items.length;
      let candidate = `${slug}-i${n}`;
      while (sf.items.some((i) => i.id === candidate)) {
        n += 1;
        candidate = `${slug}-i${n}`;
      }
      one.id = candidate;
    }
    if (exists) nextItems = sf.items.map((i) => (i.id === one.id ? one : i));
    else nextItems = [...sf.items, one];
  }
  sf.items = nextItems;
  sf.updated_at = now();
  const t = now();
  const datoms: [string, string, any][] = [
    [`shop:${slug}`, 'shop/items', sf.items],
    [`shop:${slug}`, 'shop/updated_at', sf.updated_at],
    ...sf.items.map((it) => [`shop:${slug}/item:${it.id}`, 'item/updated_at', t] as [string, string, any])
  ];
  // write every live item entity as well (new ones get their full attrs)
  for (const it of sf.items) datoms.push(...itemDatoms(slug, it));
  await datom().transact(datoms);
  return sf;
}

export async function deleteItem(owner: string, slug: string, itemId: string): Promise<Storefront> {
  const sf = await getStorefront(slug);
  if (!sf) throw new RepoError('Storefront not found', 404);
  if (sf.owner !== owner) throw new RepoError('You do not own this storefront', 403);
  const existing = sf.items.find((i) => i.id === itemId);
  if (!existing) throw new RepoError('Item not found', 404);
  sf.items = sf.items.filter((i) => i.id !== itemId);
  sf.updated_at = now();
  const e = `shop:${slug}/item:${itemId}`;
  for (const a of ['item/name', 'item/group', 'item/desc', 'item/price_algo', 'item/price_usdc', 'item/price_atls', 'item/id']) {
    await datom().retract(e, a);
  }
  await datom().transact([
    [`shop:${slug}`, 'shop/items', sf.items],
    [`shop:${slug}`, 'shop/updated_at', sf.updated_at]
  ]);
  return sf;
}

/* ------------------------------------------------------------------------- */
/* orders                                                                    */
/* ------------------------------------------------------------------------- */

function orderEntity(slug: string, orderId: string): string {
  return `order:${slug}/${orderId}`;
}

export async function getOrder(slug: string, orderId: string): Promise<Order | null> {
  const ent = await datom().entity(orderEntity(slug, orderId));
  return entityToOrder(ent);
}

export async function listOrders(slug: string): Promise<Order[]> {
  const rows = await datom().query(`order:${slug}/`, 'order/id');
  const out: Order[] = [];
  for (const r of rows) {
    const ent = await datom().entity(r.e);
    const o = entityToOrder(ent);
    if (o) out.push(o);
  }
  out.sort((a, b) => b.created_at - a.created_at);
  return out;
}

export function priceFor(item: Item, asset: number): number {
  if (asset === ALGO_ASSET_ID) return item.price_algo || 0;
  if (asset === USDC_ASSET_ID) return item.price_usdc || 0;
  if (asset === ATLS_ASSET_ID) return item.price_atls || 0;
  return 0;
}

export function newOrderId(): string {
  return `o${Date.now().toString(36)}${Math.floor(Math.random() * 1e6).toString(36)}`;
}

/**
 * Create an order in status `cart`. Body:
 *   { items: [[itemId, qty], ...], asset: 0|31566704|3804567837, buyer?, note?, id? }
 * Total is computed server-side from the storefront's current prices.
 */
export async function createOrder(slug: string, body: any): Promise<Order> {
  const sf = await getStorefront(slug);
  if (!sf) throw new RepoError('Storefront not found', 404);
  if (sf.status !== 'published') throw new RepoError('Storefront is not published', 404);

  const asset = Number(body?.asset ?? ALGO_ASSET_ID);
  if (!VALID_ASSETS.includes(asset)) throw new RepoError('Unsupported asset', 422, 'asset');
  if (!sf.payments.assets.includes(asset)) {
    throw new RepoError(`${ASSET_NAMES[asset]} is not accepted by this storefront`, 422, 'asset');
  }
  const rawItems = body?.items;
  if (!Array.isArray(rawItems) || !rawItems.length) throw new RepoError('Order needs at least one item', 422, 'items');

  const byId = new Map(sf.items.map((i) => [i.id, i]));
  const lines: [string, number][] = [];
  let total = 0;
  for (const line of rawItems) {
    let id: string;
    let qty: number;
    if (Array.isArray(line)) {
      id = String(line[0]);
      qty = Math.round(Number(line[1]));
    } else {
      id = String(line?.id ?? line?.item ?? '');
      qty = Math.round(Number(line?.qty ?? 1));
    }
    const item = byId.get(id);
    if (!item) throw new RepoError(`Unknown item ${id}`, 422, 'items');
    if (!(qty >= 1 && qty <= 999)) throw new RepoError('Quantity must be 1..999', 422, 'items');
    const unit = priceFor(item, asset);
    if (!unit) throw new RepoError(`Item ${id} has no ${ASSET_NAMES[asset]} price`, 422, 'items');
    total += unit * qty;
    lines.push([id, qty]);
  }
  const buyer = body?.buyer ? String(body.buyer).trim() : '';
  if (buyer && !validAddress(buyer)) throw new RepoError('buyer must be a 58-char Algorand address', 422, 'buyer');
  const id = body?.id && /^[a-zA-Z0-9_-]{6,48}$/.test(String(body.id)) ? String(body.id) : newOrderId();
  const existing = await getOrder(slug, id);
  if (existing) return existing; // idempotent retry
  const t = now();
  const order: Order = {
    id,
    shop: slug,
    status: 'cart',
    items: lines,
    total,
    pay_asset: asset,
    pay_to: sf.payments.merchant || sf.owner,
    buyer: buyer || '',
    note: clampStr(body?.note || '', 200),
    created_at: t,
    updated_at: t
  };
  await datom().transact([
    [orderEntity(slug, id), 'order/id', order.id],
    [orderEntity(slug, id), 'order/shop', slug],
    [orderEntity(slug, id), 'order/status', order.status],
    [orderEntity(slug, id), 'order/items', order.items],
    [orderEntity(slug, id), 'order/total', order.total],
    [orderEntity(slug, id), 'order/pay_asset', order.pay_asset],
    [orderEntity(slug, id), 'order/pay_to', order.pay_to],
    [orderEntity(slug, id), 'order/buyer', order.buyer],
    [orderEntity(slug, id), 'order/note', order.note],
    [orderEntity(slug, id), 'order/created_at', order.created_at],
    [orderEntity(slug, id), 'order/updated_at', order.updated_at]
  ]);
  return order;
}

/** Merchant advances/cancels an order. Ownership checked. */
export async function setOrderStatus(
  owner: string,
  slug: string,
  orderId: string,
  status: string
): Promise<Order> {
  const sf = await getStorefront(slug);
  if (!sf) throw new RepoError('Storefront not found', 404);
  if (sf.owner !== owner) throw new RepoError('You do not own this storefront', 403);
  const order = await getOrder(slug, orderId);
  if (!order) throw new RepoError('Order not found', 404);
  if (!ORDER_STATUSES.includes(status)) throw new RepoError('Invalid status', 422, 'status');
  if (!(ORDER_TRANSITIONS[order.status] || []).includes(status)) {
    throw new RepoError(`Cannot move order from ${order.status} to ${status}`, 422, 'status');
  }
  const t = now();
  order.status = status;
  order.updated_at = t;
  await datom().transact([
    [orderEntity(slug, orderId), 'order/status', status],
    [orderEntity(slug, orderId), 'order/updated_at', t],
    [`order:${slug}/${orderId}/event:${t}-${status}`, 'order_event/status', status],
    [`order:${slug}/${orderId}/event:${t}-${status}`, 'order_event/at', t],
    [`order:${slug}/${orderId}/event:${t}-${status}`, 'order_event/order', `order:${slug}/${orderId}`]
  ]);
  return order;
}

/** Buyer submits the payment tx id: cart -> paying, record tx_id. */
export async function submitOrderTx(slug: string, orderId: string, txId: string): Promise<Order> {
  const order = await getOrder(slug, orderId);
  if (!order) throw new RepoError('Order not found', 404);
  if (!/^[A-Z2-7]{52}$/.test(txId)) throw new RepoError('Invalid transaction id', 422, 'tx_id');
  if (order.status === 'paid') return order;
  if (!['cart', 'paying'].includes(order.status)) {
    throw new RepoError(`Order is ${order.status}; cannot accept payment`, 409, 'status');
  }
  const t = now();
  order.tx_id = txId;
  order.updated_at = t;
  await datom().transact([
    [orderEntity(slug, orderId), 'order/tx_id', txId],
    [orderEntity(slug, orderId), 'order/updated_at', t]
  ]);
  return order;
}

/** Mark order paid + record the verified tx + replay guard entity. */
export async function markOrderPaid(
  slug: string,
  orderId: string,
  txId: string,
  round: number,
  sender: string
): Promise<Order> {
  const order = await getOrder(slug, orderId);
  if (!order) throw new RepoError('Order not found', 404);
  const t = now();
  order.status = 'paid';
  order.tx_id = txId;
  order.updated_at = t;
  await datom().transact([
    [orderEntity(slug, orderId), 'order/status', 'paid'],
    [orderEntity(slug, orderId), 'order/tx_id', txId],
    [orderEntity(slug, orderId), 'order/paid_at', t],
    [orderEntity(slug, orderId), 'order/pay_from', sender],
    [orderEntity(slug, orderId), 'order/pay_round', round],
    [orderEntity(slug, orderId), 'order/updated_at', t],
    [`tx:${txId}`, 'tx/order', `order:${slug}/${orderId}`],
    [`tx:${txId}`, 'tx/shop', `shop:${slug}`],
    [`tx:${txId}`, 'tx/round', round],
    [`tx:${txId}`, 'tx/sender', sender],
    [`tx:${txId}`, 'tx/at', t]
  ]);
  return order;
}

export async function markOrderPaying(slug: string, orderId: string): Promise<Order> {
  const order = await getOrder(slug, orderId);
  if (!order) throw new RepoError('Order not found', 404);
  if (order.status !== 'cart' && order.status !== 'paying') return order;
  order.status = 'paying';
  order.updated_at = now();
  await datom().transact([
    [orderEntity(slug, orderId), 'order/status', 'paying'],
    [orderEntity(slug, orderId), 'order/updated_at', order.updated_at]
  ]);
  return order;
}

export async function txUsedByOtherOrder(txId: string, orderEntityId: string): Promise<boolean> {
  const ent = await datom().entity(`tx:${txId}`);
  const usedBy = ent['tx/order'];
  return Boolean(usedBy && usedBy !== orderEntityId);
}

export { triples };
