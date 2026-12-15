/**
 * Datom-backed EverShop data layer.  Every read/write goes to the datom HTTP
 * store (see ./client.ts) — no SQL, no Postgres.
 *
 * Entity / attribute schema (entity ids are strings):
 *   setting:store                 setting/<key>          e.g. setting/storeName, setting/algorandMerchantAddress
 *   admin:<uuid>                  admin/uuid, admin/email, admin/name, admin/status
 *   product:<uuid>                product/uuid|name|sku|status|price|price_algo|price_usdc|
 *                                 no_shipping_required|...
 *   shop:<slug>/product:<uuid>    same attrs, for per-storefront multi-tenant mode
 *   category:<uuid>               category/uuid|name|url_key|...
 *   user:<algorand-address>       customer identity = wallet address:
 *                                 customer/address|email|full_name|created_at
 *   cart:<uuid>                   cart/uuid|status|currency|... cart/<itemUuid> = JSON item
 *   order:<uuid>                  order/uuid|order_number|status|payment_status|payment_method|...
 *                                 order/pay_asset  ("ALGO" | "USDC" | ASA id)
 *                                 order/total      (grand total, store currency)
 *                                 order/total_algo|total_usdc (micro units, int)
 *                                 order/items      [item rows]   order/activities [rows]
 *                                 order/payment_transactions [rows]
 *   address:<uuid>                address/uuid|recipient|... (cart/order addresses)
 */
import { v4 as uuidv4 } from 'uuid';
import * as client from './client.js';
import type { Datom, Entity } from './client.js';

const STORE_SETTING_ENTITY = 'setting:store';
const MICRO = 1_000_000;

export const datomMode = (): boolean =>
  Boolean(process.env.DATOM_URL || process.env.DATOM_STORE_URL);

const nowIso = () => new Date().toISOString();

function stripNamespace(attrs: Entity, ns: string): Entity {
  const out: Entity = {};
  const pre = `${ns}/`;
  for (const [k, v] of Object.entries(attrs)) {
    out[k.startsWith(pre) ? k.slice(pre.length) : k] = v;
  }
  return out;
}

// ---------------------------------------------------------------------------
// settings
// ---------------------------------------------------------------------------
export async function getSettings(): Promise<Entity> {
  const attrs = await client.getEntity(STORE_SETTING_ENTITY);
  return stripNamespace(attrs, 'setting');
}

export async function getSetting<T = any>(key: string, fallback: T): Promise<T> {
  const v = await client.getAttr(STORE_SETTING_ENTITY, `setting/${key}`);
  return v === undefined || v === null ? fallback : (v as T);
}

export async function saveSettings(values: Entity): Promise<client.DatomResult> {
  const attrs: Entity = {};
  for (const [k, v] of Object.entries(values)) {
    if (v !== undefined) attrs[`setting/${k}`] = v;
  }
  return client.putEntity(STORE_SETTING_ENTITY, attrs);
}

// ---------------------------------------------------------------------------
// products
// ---------------------------------------------------------------------------
export interface ProductRow {
  productId: string;
  uuid: string;
  [k: string]: any;
}

function productEntity(uuid: string, storeSlug?: string): string {
  const slug = storeSlug || process.env.DATOM_STORE_SLUG;
  return slug ? `shop:${slug}/product:${uuid}` : `product:${uuid}`;
}

function productFromAttrs(entity: string, attrs: Entity): ProductRow {
  const a = stripNamespace(attrs, 'product');
  const uuid = a.uuid || entity.split(':').pop() || entity;
  return {
    ...a,
    productId: a.product_id ?? a.productId ?? uuid,
    uuid,
    name: a.name ?? '',
    sku: a.sku ?? '',
    status: a.status ?? 1,
    price: a.price ?? 0,
    price_algo: a.price_algo ?? 0,
    price_usdc: a.price_usdc ?? 0,
    no_shipping_required: a.no_shipping_required ?? a.noShippingRequired ?? true,
    visibility: a.visibility ?? 1,
    weight: a.weight ?? 0,
    description: a.description ?? '',
    thumbnail: a.thumbnail ?? null,
    inventory: a.inventory ?? null,
    _entity: entity
  };
}

function productToAttrs(input: Entity): Entity {
  const a: Entity = { ...input };
  delete a._entity;
  delete a.productId;
  const uuid = a.uuid || uuidv4().replace(/-/g, '');
  a.uuid = uuid;
  // normalise snake/camel
  const map: Record<string, string> = {
    noShippingRequired: 'no_shipping_required',
    priceAlgo: 'price_algo',
    priceUsdc: 'price_usdc',
    urlKey: 'url_key',
    metaTitle: 'meta_title',
    metaDescription: 'meta_description'
  };
  for (const [camel, snake] of Object.entries(map)) {
    if (camel in a) {
      a[snake] = a[camel];
      delete a[camel];
    }
  }
  if (a.status === undefined) a.status = 1;
  if (a.no_shipping_required === undefined) a.no_shipping_required = true;
  if (a.price === undefined) a.price = 0;
  if (a.price_algo === undefined) a.price_algo = Math.round(Number(a.price) * MICRO);
  if (a.price_usdc === undefined) a.price_usdc = Math.round(Number(a.price) * MICRO);
  if (a.sku === undefined) a.sku = `SKU-${uuid.slice(0, 8)}`;
  if (a.created_at === undefined) a.created_at = nowIso();
  a.updated_at = nowIso();
  const out: Entity = {};
  for (const [k, v] of Object.entries(a)) {
    if (v === undefined) continue;
    out[`product/${k}`] = v;
  }
  return out;
}

export async function listProducts(
  filters: { sku?: string; name?: string; status?: number; page?: number; limit?: number } = {}
): Promise<{ items: ProductRow[]; total: number; page: number; limit: number }> {
  const prefix = process.env.DATOM_STORE_SLUG
    ? `shop:${process.env.DATOM_STORE_SLUG}/product:`
    : 'product:';
  const rows = (await client.queryEntities(prefix)).map(({ entity, attrs }) =>
    productFromAttrs(entity, attrs)
  );
  let items = rows;
  if (filters.status !== undefined) items = items.filter((p) => Number(p.status) === Number(filters.status));
  if (filters.sku) items = items.filter((p) => p.sku === filters.sku);
  if (filters.name) items = items.filter((p) => String(p.name).toLowerCase().includes(String(filters.name).toLowerCase()));
  items.sort((a, b) => String(a.name).localeCompare(String(b.name)));
  const total = items.length;
  const limit = Number(filters.limit || 0);
  const page = Number(filters.page || 1);
  if (limit > 0) {
    items = items.slice((page - 1) * limit, page * limit);
  }
  return { items, total, page, limit };
}

export async function getProductBySku(sku: string): Promise<ProductRow | null> {
  const { items } = await listProducts({ sku });
  return items[0] || null;
}

export async function getProductById(
  id: string,
  opts: { by?: 'uuid' | 'sku' | 'id' | 'any' } = {}
): Promise<ProductRow | null> {
  if (!id) return null;
  // direct entity lookup first (uuid)
  for (const key of [id]) {
    const attrs = await client.getEntity(productEntity(key));
    if (attrs && Object.keys(attrs).length) return productFromAttrs(productEntity(key), attrs);
  }
  const all = await listProducts({});
  const by = opts.by || 'any';
  const hit = all.items.find((p) => {
    if (by === 'sku') return p.sku === id;
    if (by === 'uuid') return p.uuid === id;
    if (by === 'id') return String(p.productId) === String(id);
    return p.uuid === id || p.sku === id || String(p.productId) === String(id);
  });
  return hit || null;
}

export async function createProduct(input: Entity): Promise<ProductRow> {
  const attrs = productToAttrs(input);
  const entity = productEntity(attrs['product/uuid']);
  await client.putEntity(entity, attrs);
  return productFromAttrs(entity, attrs);
}

export async function updateProduct(uuidOrId: string, input: Entity): Promise<ProductRow | null> {
  const existing = await getProductById(uuidOrId);
  if (!existing) return null;
  const entity = existing._entity as string;
  const attrs = productToAttrs({ ...existing, ...input, uuid: existing.uuid });
  await client.putEntity(entity, attrs);
  return productFromAttrs(entity, attrs);
}

export async function deleteProduct(uuidOrId: string): Promise<boolean> {
  const existing = await getProductById(uuidOrId);
  if (!existing) return false;
  const entity = existing._entity as string;
  const attrs = await client.getEntity(entity);
  for (const attr of Object.keys(attrs)) {
    await client.retract(entity, attr, attrs[attr]);
  }
  return true;
}

// ---------------------------------------------------------------------------
// categories
// ---------------------------------------------------------------------------
export async function listCategories(): Promise<Entity[]> {
  return (await client.queryEntities('category:')).map(({ attrs }) => stripNamespace(attrs, 'category'));
}

export async function saveCategory(input: Entity): Promise<Entity> {
  const uuid = input.uuid || uuidv4().replace(/-/g, '');
  const attrs: Entity = {};
  for (const [k, v] of Object.entries({ ...input, uuid, updated_at: nowIso() })) {
    if (v !== undefined) attrs[`category/${k}`] = v;
  }
  await client.putEntity(`category:${uuid}`, attrs);
  return { ...input, uuid };
}

// ---------------------------------------------------------------------------
// customers (identity = Algorand wallet address)
// ---------------------------------------------------------------------------
function customerEntity(address: string): string {
  return `user:${address}`;
}

function customerFromAttrs(entity: string, attrs: Entity): Entity {
  const a = stripNamespace(attrs, 'customer');
  const address = a.address || entity.slice('user:'.length);
  return { ...a, address, customer_id: address, full_name: a.full_name ?? a.fullName ?? '' };
}

export async function getCustomer(address: string): Promise<Entity | null> {
  if (!address) return null;
  const attrs = await client.getEntity(customerEntity(address));
  if (!attrs || !Object.keys(attrs).length) return null;
  return customerFromAttrs(customerEntity(address), attrs);
}

export async function upsertCustomer(address: string, values: Entity): Promise<Entity> {
  const existing: Entity = (await getCustomer(address)) || {};
  const merged = { ...existing, ...values, address, updated_at: nowIso() };
  if (!merged.created_at) merged.created_at = nowIso();
  const attrs: Entity = {};
  for (const [k, v] of Object.entries(merged)) {
    if (k === 'customer_id' || k === 'customerId' || k === 'fullName') continue;
    if (v !== undefined) attrs[`customer/${k}`] = v;
  }
  await client.putEntity(customerEntity(address), attrs);
  return customerFromAttrs(customerEntity(address), attrs);
}

export async function listCustomers(): Promise<Entity[]> {
  return (await client.queryEntities('user:')).map(({ entity, attrs }) =>
    customerFromAttrs(entity, attrs)
  );
}

// ---------------------------------------------------------------------------
// admin users
// ---------------------------------------------------------------------------
export async function listAdmins(): Promise<Entity[]> {
  return (await client.queryEntities('admin:')).map(({ attrs }) => stripNamespace(attrs, 'admin'));
}

export async function saveAdmin(input: Entity): Promise<Entity> {
  const uuid = input.uuid || uuidv4().replace(/-/g, '');
  const attrs: Entity = {};
  for (const [k, v] of Object.entries({ ...input, uuid, updated_at: nowIso() })) {
    if (v !== undefined) attrs[`admin/${k}`] = v;
  }
  await client.putEntity(`admin:${uuid}`, attrs);
  return { ...input, uuid };
}

// ---------------------------------------------------------------------------
// carts
// ---------------------------------------------------------------------------
function cartEntity(uuid: string): string {
  return `cart:${uuid}`;
}

function recomputeCart(cart: Entity): Entity {
  const items: Entity[] = cart.items || [];
  let subTotal = 0;
  let totalQty = 0;
  let totalWeight = 0;
  let noShipping = true;
  for (const it of items) {
    const price = Number(it.product_price ?? it.price ?? 0);
    const qty = Number(it.qty ?? 0);
    subTotal += price * qty;
    totalQty += qty;
    totalWeight += Number(it.product_weight ?? 0) * qty;
    if (it.no_shipping_required === false) noShipping = false;
  }
  const round = (n: number) => Math.round(n * 100) / 100;
  cart.sub_total = round(subTotal);
  cart.grand_total = round(subTotal);
  cart.total_qty = totalQty;
  cart.total_weight = totalWeight;
  cart.no_shipping_required = noShipping;
  cart.tax_amount = 0;
  cart.shipping_fee_excl_tax = 0;
  cart.shipping_fee_incl_tax = 0;
  cart.discount_amount = 0;
  return cart;
}

function cartToAttrs(cart: Entity): Entity {
  const c = { ...cart };
  delete c._entity;
  const items = c.items || [];
  delete c.items;
  const attrs: Entity = {};
  for (const [k, v] of Object.entries(c)) {
    if (v === undefined) continue;
    attrs[`cart/${k}`] = v;
  }
  // items are stored as item entities: cart:<uuid>/item:<itemUuid>
  const itemUuids = items.map((it: Entity) => it.uuid);
  attrs['cart/item_uuids'] = itemUuids;
  const out: Datom[] = Object.entries(attrs).map(([a, v]) => [cartEntity(c.uuid), a, v] as Datom);
  for (const it of items) {
    const itemEntity = `${cartEntity(c.uuid)}/item:${it.uuid}`;
    for (const [k, v] of Object.entries(it)) {
      if (v === undefined || k === 'uuid') continue;
      out.push([itemEntity, `cart_item/${k}`, v]);
    }
    out.push([itemEntity, 'cart_item/uuid', it.uuid]);
  }
  return { datoms: out } as any;
}

export async function saveCart(cart: Entity): Promise<Entity> {
  const c = recomputeCart({
    ...cart,
    status: cart.status === undefined ? 1 : cart.status,
    updated_at: nowIso(),
    created_at: cart.created_at || nowIso()
  });
  const { datoms } = cartToAttrs(c) as any;
  await client.txMany(datoms);
  return c;
}

async function loadCart(uuid: string): Promise<Entity | null> {
  const attrs = await client.getEntity(cartEntity(uuid));
  if (!attrs || !Object.keys(attrs).length) return null;
  const cart = stripNamespace(attrs, 'cart');
  const itemUuids: string[] = Array.isArray(cart.item_uuids) ? cart.item_uuids : [];
  delete cart.item_uuids;
  const items: Entity[] = [];
  for (const iu of itemUuids) {
    const iattrs = await client.getEntity(`${cartEntity(uuid)}/item:${iu}`);
    if (iattrs && Object.keys(iattrs).length) {
      items.push(stripNamespace(iattrs, 'cart_item'));
    }
  }
  cart.items = items;
  cart.uuid = cart.uuid || uuid;
  return cart;
}

export async function getCartByUUID(uuid: string): Promise<Entity | null> {
  return loadCart(uuid);
}

export async function createCart(input: { currency?: string; customer_email?: string; customer_full_name?: string; customer_address?: string } = {}): Promise<Entity> {
  const cart: Entity = {
    uuid: uuidv4().replace(/-/g, ''),
    currency: input.currency || 'USD',
    customer_email: input.customer_email || null,
    customer_full_name: input.customer_full_name || null,
    customer_address: input.customer_address || null,
    payment_method: null,
    status: 1,
    items: [],
    created_at: nowIso(),
    updated_at: nowIso()
  };
  return saveCart(cart);
}

export async function addCartItem(
  cartUuid: string,
  productOrSku: ProductRow | string,
  qty: number,
  opts: { customOptions?: string } = {}
): Promise<Entity> {
  const cart = await loadCart(cartUuid);
  if (!cart) throw new Error('Invalid cart id');
  const product =
    typeof productOrSku === 'string' ? await getProductById(productOrSku) : productOrSku;
  if (!product) throw new Error('Product not found');
  const items = cart.items || [];
  const existing = items.find((i: Entity) => i.product_id === product.uuid && (i.custom_options || null) === (opts.customOptions || null));
  if (existing) {
    existing.qty += qty;
  } else {
    const price = Number(product.price || 0);
    items.push({
      uuid: uuidv4().replace(/-/g, ''),
      cart_id: cartUuid,
      product_id: product.uuid,
      product_sku: product.sku,
      product_name: product.name,
      thumbnail: product.thumbnail || null,
      no_shipping_required: product.no_shipping_required !== false,
      product_weight: Number(product.weight || 0),
      product_price: price,
      product_price_algo: product.price_algo ?? Math.round(price * MICRO),
      product_price_usdc: product.price_usdc ?? Math.round(price * MICRO),
      qty,
      final_price: price,
      tax_amount: 0,
      discount_amount: 0,
      line_total: Math.round(price * qty * 100) / 100,
      variant_group_id: null,
      variant_options: null,
      product_custom_options: opts.customOptions || null
    });
  }
  cart.items = items;
  const saved = await saveCart(cart);
  const item = saved.items.find((i: Entity) => i.product_id === product.uuid) || saved.items[saved.items.length - 1];
  return { cart: saved, item: item || null };
}

export async function removeCartItem(cartUuid: string, itemUuid: string): Promise<Entity | null> {
  const cart = await loadCart(cartUuid);
  if (!cart) return null;
  const items = (cart.items || []).filter((i: Entity) => i.uuid !== itemUuid);
  cart.items = items;
  const saved = await saveCart(cart);
  await client.retract(`${cartEntity(cartUuid)}/item:${itemUuid}`, 'cart_item/uuid', itemUuid).catch(() => {});
  return saved;
}

export async function updateCartItemQty(cartUuid: string, itemUuid: string, qty: number): Promise<Entity | null> {
  const cart = await loadCart(cartUuid);
  if (!cart) return null;
  const items = cart.items || [];
  const it = items.find((i: Entity) => i.uuid === itemUuid);
  if (!it) return cart;
  if (qty <= 0) return removeCartItem(cartUuid, itemUuid);
  it.qty = qty;
  it.line_total = Math.round(Number(it.product_price) * qty * 100) / 100;
  cart.items = items;
  return saveCart(cart);
}

export async function setCartPaymentMethod(cartUuid: string, methodCode: string, methodName?: string): Promise<Entity | null> {
  const cart = await loadCart(cartUuid);
  if (!cart) return null;
  cart.payment_method = methodCode;
  if (methodName) cart.payment_method_name = methodName;
  return saveCart(cart);
}

export async function setCartCustomer(cartUuid: string, data: Entity): Promise<Entity | null> {
  const cart = await loadCart(cartUuid);
  if (!cart) return null;
  for (const k of ['customer_email', 'customer_full_name', 'customer_address']) {
    if (data[k] !== undefined) cart[k] = data[k];
  }
  return saveCart(cart);
}

// ---------------------------------------------------------------------------
// orders
// ---------------------------------------------------------------------------
function orderEntity(uuid: string): string {
  return `order:${uuid}`;
}

function orderPaymentStatus(paymentMethod: string, explicit?: string): string {
  if (explicit) return explicit;
  if (paymentMethod === 'algorand') return 'algorand_pending';
  return 'pending';
}

/**
 * Checkout: converts a cart to an order persisted as datoms.
 * Algorand orders: status pso 'processing', payment_status 'algorand_pending',
 * payment_method 'algorand', payment_transactions gets an authorize record.
 */
export async function checkoutCart(
  cartUuid: string,
  data: { paymentMethod?: string; customer?: Entity; shippingNote?: string; [k: string]: any } = {}
): Promise<Entity | null> {
  const cart = await loadCart(cartUuid);
  if (!cart) return null;
  if (Number(cart.status) === 0) throw new Error('Cart is not active');
  if (!cart.items || cart.items.length === 0) {
    // allow explicit empty-order path only when the caller passes items; else fail
    throw new Error('Cart is empty');
  }
  const paymentMethod = data.paymentMethod || cart.payment_method || 'algorand';
  const paymentStatus = orderPaymentStatus(paymentMethod, data.paymentStatus);
  const ts = nowIso();
  const uuid = uuidv4().replace(/-/g, '');
  const orderNumber = `ORD-${Date.now().toString(36).toUpperCase()}`;
  const status = paymentMethod === 'algorand' ? 'processing' : 'new';
  const customer = data.customer || {};
  const address = customer.address || cart.customer_address || null;
  if (address) {
    await upsertCustomer(address, {
      email: customer.email || cart.customer_email,
      full_name: customer.fullName || cart.customer_full_name
    });
  }
  const total = Number(cart.grand_total || cart.sub_total || 0);
  const totalAlgo = data.totalAlgo ?? Math.round(total * MICRO);
  const totalUsdc = data.totalUsdc ?? Math.round(total * MICRO);
  const order: Entity = {
    uuid,
    order_number: orderNumber,
    cashier: 'Algorand',
    status,
    payment_status: paymentStatus,
    payment_method: paymentMethod,
    payment_method_name: paymentMethod === 'algorand' ? 'Algorand (ALGO / USDC)' : paymentMethod,
    pay_asset: data.pay_asset || data.payAsset || 'ALGO',
    total,
    total_algo: totalAlgo,
    total_usdc: totalUsdc,
    currency: cart.currency || 'USD',
    customer_id: address || null,
    customer_address: address,
    customer_email: customer.email || cart.customer_email || null,
    customer_full_name: customer.fullName || cart.customer_full_name || null,
    no_shipping_required: cart.no_shipping_required !== false,
    sub_total: Number(cart.sub_total || total),
    grand_total: total,
    total_qty: cart.total_qty || 0,
    total_weight: cart.total_weight || 0,
    tax_amount: 0,
    shipping_fee_excl_tax: 0,
    shipping_fee_incl_tax: 0,
    discount_amount: 0,
    shipping_note: data.shippingNote || data.note || cart.shipping_note || null,
    shipment_status: cart.no_shipping_required !== false ? 'delivered' : 'pending',
    items: (cart.items || []).map((it: Entity) => ({
      ...it,
      order_item_uuid: uuidv4().replace(/-/g, ''),
      order_id: uuid
    })),
    activities: [
      { order_activity_uuid: uuidv4().replace(/-/g, ''), order_id: uuid, comment: 'Order has been created', customer_notified: 0, created_at: ts, updated_at: ts }
    ],
    payment_transactions: [
      {
        payment_transaction_uuid: uuidv4().replace(/-/g, ''),
        order_id: uuid,
        amount: total,
        amount_algo: totalAlgo,
        amount_usdc: totalUsdc,
        pay_asset: data.pay_asset || data.payAsset || 'ALGO',
        transaction_id: paymentMethod === 'algorand' ? `algorand-pending-${uuid}` : `pending-${uuid}`,
        payment_method: paymentMethod,
        payment_action: 'authorize',
        status: 'pending',
        created_at: ts
      }
    ],
    placed_at: cart.no_shipping_required !== false || paymentMethod === 'algorand' ? ts : null,
    created_at: ts,
    updated_at: ts
  };
  const attrs: Entity = {};
  for (const [k, v] of Object.entries(order)) {
    if (v === undefined) continue;
    attrs[`order/${k}`] = v;
  }
  await client.putEntity(orderEntity(uuid), attrs);
  // disable the cart (retain it but mark status 0)
  await saveCart({ ...cart, status: 0 });
  return order;
}

function orderFromAttrs(entity: string, attrs: Entity): Entity {
  const a = stripNamespace(attrs, 'order');
  a.uuid = a.uuid || entity.slice('order:'.length);
  a.orderId = a.uuid;
  a.orderNumber = a.order_number || a.orderNumber;
  a.items = a.items || [];
  a.activities = a.activities || [];
  a.payment_transactions = a.payment_transactions || [];
  return a;
}

export async function getOrderByUUID(uuid: string): Promise<Entity | null> {
  const attrs = await client.getEntity(orderEntity(uuid));
  if (!attrs || !Object.keys(attrs).length) return null;
  const order = orderFromAttrs(orderEntity(uuid), attrs);
  if (order.order_number && order.uuid !== order.order_number) {
    // also accept order number lookups? no — exact uuid only
  }
  return order;
}

export async function listOrders(filters: { status?: string; customer_address?: string; page?: number; limit?: number } = {}): Promise<{ items: Entity[]; total: number }> {
  let items = (await client.queryEntities('order:')).map(({ entity, attrs }) => orderFromAttrs(entity, attrs));
  if (filters.status) items = items.filter((o) => o.status === filters.status);
  if (filters.customer_address) items = items.filter((o) => o.customer_address === filters.customer_address);
  items.sort((a, b) => String(b.created_at).localeCompare(String(a.created_at)));
  const total = items.length;
  if (filters.limit) {
    const p = Number(filters.page || 1);
    items = items.slice((p - 1) * filters.limit, p * filters.limit);
  }
  return { items, total };
}

export async function updateOrder(orderUuid: string, patch: Entity): Promise<Entity | null> {
  const existing = await getOrderByUUID(orderUuid);
  if (!existing) return null;
  const attrs: Entity = {};
  for (const [k, v] of Object.entries({ ...patch, updated_at: nowIso() })) {
    if (v !== undefined) attrs[`order/${k}`] = v;
  }
  await client.putEntity(orderEntity(orderUuid), attrs);
  return getOrderByUUID(orderUuid);
}

export async function updateOrderStatus(orderUuid: string, status: string): Promise<Entity | null> {
  return updateOrder(orderUuid, { status });
}

export async function updateOrderPaymentStatus(orderUuid: string, paymentStatus: string, extra: Entity = {}): Promise<Entity | null> {
  const existing = await getOrderByUUID(orderUuid);
  if (!existing) return null;
  const ts = nowIso();
  const activities = [{ order_activity_uuid: uuidv4().replace(/-/g, ''), order_id: orderUuid, comment: `Payment status changed to ${paymentStatus}`, customer_notified: 0, created_at: ts, updated_at: ts }, ...(existing.activities || [])];
  return updateOrder(orderUuid, { payment_status: paymentStatus, activities, ...extra });
}

export async function addPaymentTransaction(orderUuid: string, tx: Entity): Promise<Entity | null> {
  const existing = await getOrderByUUID(orderUuid);
  if (!existing) return null;
  const record = {
    payment_transaction_uuid: uuidv4().replace(/-/g, ''),
    order_id: orderUuid,
    payment_method: 'algorand',
    created_at: nowIso(),
    ...tx
  };
  const list = [record, ...(existing.payment_transactions || [])];
  return updateOrder(orderUuid, { payment_transactions: list });
}

export async function addOrderActivity(orderUuid: string, comment: string, customerNotified = 0): Promise<Entity | null> {
  const existing = await getOrderByUUID(orderUuid);
  if (!existing) return null;
  const ts = nowIso();
  const activities = [
    { order_activity_uuid: uuidv4().replace(/-/g, ''), order_id: orderUuid, comment, customer_notified: customerNotified, created_at: ts, updated_at: ts },
    ...(existing.activities || [])
  ];
  return updateOrder(orderUuid, { activities });
}

/** Mark an algorand order paid (records tx id; call after on-chain verification). */
export async function markOrderAlgorandPaid(orderUuid: string, txId: string): Promise<Entity | null> {
  const updated = await addPaymentTransaction(orderUuid, {
    transaction_id: txId,
    payment_action: 'capture',
    status: 'completed',
    amount: (await getOrderByUUID(orderUuid))?.total ?? 0
  });
  return updateOrderPaymentStatus(orderUuid, 'algorand_paid', { status: 'processing' });
}

export { client };
export const clientBaseUrl = () => client.baseUrl();
export default {
  getSettings,
  getSetting,
  saveSettings,
  listProducts,
  getProductById,
  getProductBySku,
  createProduct,
  updateProduct,
  deleteProduct,
  listCategories,
  saveCategory,
  getCustomer,
  upsertCustomer,
  listCustomers,
  listAdmins,
  saveAdmin,
  createCart,
  getCartByUUID,
  saveCart,
  addCartItem,
  removeCartItem,
  updateCartItemQty,
  setCartPaymentMethod,
  setCartCustomer,
  checkoutCart,
  getOrderByUUID,
  listOrders,
  updateOrder,
  updateOrderStatus,
  updateOrderPaymentStatus,
  addPaymentTransaction,
  addOrderActivity,
  markOrderAlgorandPaid
};
