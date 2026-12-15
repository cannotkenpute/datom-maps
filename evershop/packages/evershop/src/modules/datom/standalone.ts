/**
 * Standalone datom-mode EverShop storefront server (NO Postgres / NO SQL).
 * Serves GraphQL at POST /api/graphql and REST cart routes at /api/* from the
 * datom HTTP store (DATOM_URL, default http://127.0.0.1:8789).
 *
 *   node packages/evershop/dist/modules/datom/standalone.js   (PORT=3006)
 */
import express from 'express';
import { buildSchema, graphql } from 'graphql';
import * as store from './store.js';

const SDL = `
scalar JSON
type Price { value: Float!  currency(currency: String): String!  text(currency: String): String! }
type Weight { value: Float!  unit: String!  text: String! }
type Image { id: ID!  uuid: String!  alt: String  url: String  listing: String  single: String  thumb: String  origin: String }
type ProductImageRef { image: Image  gallery: [Image] }
type ProductPrice { regular: Price!  special: Price! }
type Product {
  productId: ID!
  uuid: String!
  name: String!
  status: Int!
  sku: String!
  weight: Weight!
  noShippingRequired: Boolean
  taxClass: Int
  description: JSON
  urlKey: String
  visibility: Int
  price: ProductPrice!
  priceAlgo: Int
  priceUsdc: Int
  image: Image
  gallery: [Image]
  url: String
}
type ProductCollection { items: [Product]  currentPage: Int!  total: Int! }
type ProductSearch { products: ProductCollection  keyword: String }
type Setting {
  storeName: String
  storeEmail: String
  storeDescription: String
  storeCurrency: String
  storeLanguage: String
  algorandPaymentStatus: Int
  algorandDisplayName: String
  algorandMerchantAddress: String
  algorandNetwork: String
  algorandUsdcAssetId: String
  allowGuestCheckout: Boolean
  showShippingNote: Boolean
}
type AvailablePaymentMethod { code: String!  name: String! }
type PaymentStatus { name: String  code: String  badge: String  isDefault: Boolean  isCancelable: Boolean  isCapturable: Boolean  isRefundable: Boolean }
type OrderStatus { name: String  code: String  badge: String }
type OrderAddress { uuid: String  recipient: String  givenName: String  familyName: String  addressLine1: String  addressLine2: String  city: String  province: String  postcode: String  country: String  telephone: String }
type CartItem {
  uuid: String!
  productId: ID!
  productSku: String!
  productName: String
  thumbnail: String
  noShippingRequired: Boolean!
  productWeight: Weight!
  productPrice: Price!
  qty: Int!
  finalPrice: Price!
  taxAmount: Price!
  discountAmount: Price!
  lineTotal: Price!
  lineTotalInclTax: Price!
  productUrl: String
}
type Cart {
  uuid: String!
  cartId: ID
  currency: String!
  customerId: Int
  customerEmail: String
  customerFullName: String
  customerAddress: String
  noShippingRequired: Boolean!
  subTotal: Price!
  subTotalInclTax: Price!
  discountAmount: Price!
  totalQty: Int!
  totalWeight: Weight!
  taxAmount: Price!
  grandTotal: Price!
  shippingFeeExclTax: Price!
  shippingFeeInclTax: Price!
  paymentMethod: String
  paymentMethodName: String
  shippingNote: String
  status: Int!
  items: [CartItem]
  availablePaymentMethods: [AvailablePaymentMethod]
  createdAt: String
  updatedAt: String
}
type OrderItem {
  orderItemId: ID!
  uuid: String!
  orderId: ID!
  productId: ID!
  productSku: String!
  productName: String
  thumbnail: String
  noShippingRequired: Boolean!
  productWeight: Weight!
  productPrice: Price!
  qty: Int!
  finalPrice: Price!
  lineTotal: Price!
  lineTotalInclTax: Price!
  productUrl: String
}
type Activity { orderActivityId: String!  comment: String  customerNotified: Int  createdAt: String  updatedAt: String }
type PaymentTransaction { uuid: String!  orderId: ID!  amount: Price!  amountAlgo: Int  amountUsdc: Int  payAsset: String  transactionId: String  paymentMethod: String  paymentAction: String  status: String  createdAt: String }
type Order {
  orderId: ID!
  uuid: String!
  orderNumber: String!
  status: OrderStatus
  paymentStatus: PaymentStatus
  paymentMethod: String
  paymentMethodName: String
  payAsset: String
  items: [OrderItem]
  noShippingRequired: Boolean
  currency: String!
  customerId: Int
  customerEmail: String
  customerFullName: String
  customerAddress: String
  subTotal: Price!
  discountAmount: Price!
  totalQty: Int!
  totalWeight: Weight!
  taxAmount: Price!
  grandTotal: Price!
  totalAlgo: Int
  totalUsdc: Int
  shippingNote: String
  createdAt: String!
  updatedAt: String!
  placedAt: String
  activities: [Activity]
  paymentTransactions: [PaymentTransaction]
}
type Customer { address: String!  customerId: String  email: String  fullName: String  createdAt: String }
type OrderCollection { items: [Order]  total: Int!  currentPage: Int! }
type CartItemResult { item: CartItem  cart: Cart }
type OrderResult { order: Order  uuid: String! }
type Query {
  hello: String
  product(id: ID, uuid: String, sku: String): Product
  products(filters: [JSON], page: Int, limit: Int): ProductCollection
  productSearch(keyword: String): ProductSearch
  setting: Setting
  cart(id: String!): Cart
  order(uuid: String!): Order
  orders(customerAddress: String, status: String, page: Int, limit: Int): OrderCollection
  customers: [Customer]
  categories: [JSON]
}
type Mutation {
  createProduct(input: JSON!): Product
  updateProduct(uuid: String!, input: JSON!): Product
  deleteProduct(uuid: String!): Boolean
  createCart(customerEmail: String, customerFullName: String, customerAddress: String): Cart
  addCartItem(cartId: String!, sku: String!, qty: Int = 1): CartItemResult
  updateCartItemQty(cartId: String!, itemId: String!, qty: Int!): Cart
  removeCartItem(cartId: String!, itemId: String!): Cart
  setCartPaymentMethod(cartId: String!, methodCode: String!, methodName: String): Cart
  checkout(cartId: String!, paymentMethod: String, customerEmail: String, customerFullName: String, customerAddress: String, payAsset: String, shippingNote: String): Order
  updateOrderStatus(uuid: String!, status: String!): Order
  markOrderAlgorandPaid(uuid: String!, txId: String!): Order
  saveSetting(key: String!, value: JSON!): Setting
}
`;

const money = (v: any) => (v === undefined || v === null || v === '' ? 0 : Number(v));
const camel = (a: any) => {
  // expose snake_case -> camelCase lookup for resolver sugar
  return a;
};
const statusList: Record<string, any> = {
  pending: { name: 'Pending', badge: 'default' },
  new: { name: 'New', badge: 'default' },
  processing: { name: 'Processing', badge: 'warning' },
  shipped: { name: 'Shipped', badge: 'success' },
  delivered: { name: 'Delivered', badge: 'success' },
  complete: { name: 'Complete', badge: 'success' },
  closed: { name: 'Closed', badge: 'critical' },
  canceled: { name: 'Canceled', badge: 'critical' }
};
const payStatusList: Record<string, any> = {
  pending: { name: 'Pending', badge: 'default', isDefault: true },
  algorand_pending: { name: 'Awaiting Algorand payment', badge: 'warning', isCancelable: true, isCapturable: true },
  algorand_paid: { name: 'Paid (Algorand)', badge: 'success', isRefundable: true },
  algorand_failed: { name: 'Payment failed', badge: 'critical', isCancelable: true },
  algorand_refunded: { name: 'Refunded', badge: 'destructive' }
};
const priceFields = (v: any) => ({ value: money(v) });
const weightFields = (v: any) => ({ value: money(v) });

const resolvers: any = {
  Query: {
    hello: () => 'Hello EverShop (datom mode)',
    products: async (_: any, args: any) => {
      const r = await store.listProducts({ page: args.page || 1, limit: args.limit || 0 });
      return { items: r.items, currentPage: r.page, total: r.total };
    },
    product: async (_: any, args: any) => {
      const id = args.id || args.uuid || args.sku;
      if (!id) return null;
      const by = args.id ? 'id' : args.uuid ? 'uuid' : 'sku';
      return store.getProductById(String(id), { by } as any);
    },
    productSearch: async (_: any, args: any) => {
      const r = await store.listProducts({});
      const kw = String(args.keyword || '').toLowerCase();
      const items = kw ? r.items.filter((p: any) => `${p.name} ${p.sku}`.toLowerCase().includes(kw)) : r.items;
      return { products: { items, currentPage: 1, total: items.length }, keyword: args.keyword || '' };
    },
    setting: async () => store.getSettings(),
    cart: async (_: any, { id }: any) => store.getCartByUUID(id),
    order: async (_: any, { uuid }: any) => store.getOrderByUUID(uuid),
    orders: async (_: any, args: any) => {
      const r = await store.listOrders({ page: args.page, limit: args.limit, status: args.status, customer_address: args.customerAddress });
      return { items: r.items, total: r.total, currentPage: args.page || 1 };
    },
    customers: async () => store.listCustomers(),
    categories: async () => store.listCategories()
  },
  Mutation: {
    createProduct: (_: any, { input }: any) => store.createProduct(input || {}),
    updateProduct: (_: any, { uuid, input }: any) => store.updateProduct(uuid, input || {}),
    deleteProduct: (_: any, { uuid }: any) => store.deleteProduct(uuid),
    createCart: (_: any, args: any) =>
      store.createCart({
        customer_email: args.customerEmail,
        customer_full_name: args.customerFullName,
        customer_address: args.customerAddress
      }),
    addCartItem: async (_: any, { cartId, sku, qty }: any) => {
      const r = await store.addCartItem(cartId, sku, Number(qty || 1));
      return { item: r.item, cart: r.cart };
    },
    updateCartItemQty: (_: any, { cartId, itemId, qty }: any) => store.updateCartItemQty(cartId, itemId, Number(qty)),
    removeCartItem: (_: any, { cartId, itemId }: any) => store.removeCartItem(cartId, itemId),
    setCartPaymentMethod: (_: any, { cartId, methodCode, methodName }: any) => store.setCartPaymentMethod(cartId, methodCode, methodName),
    checkout: async (_: any, args: any) => {
      const cart = await store.getCartByUUID(args.cartId);
      if (!cart) throw new Error('Invalid cart');
      const order = await store.checkoutCart(args.cartId, {
        paymentMethod: args.paymentMethod || 'algorand',
        payAsset: args.payAsset,
        shippingNote: args.shippingNote,
        customer: {
          email: args.customerEmail || cart.customer_email,
          fullName: args.customerFullName || cart.customer_full_name,
          address: args.customerAddress || cart.customer_address
        }
      });
      return order;
    },
    updateOrderStatus: (_: any, { uuid, status }: any) => store.updateOrderStatus(uuid, status),
    markOrderAlgorandPaid: (_: any, { uuid, txId }: any) => store.markOrderAlgorandPaid(uuid, txId),
    saveSetting: async (_: any, { key, value }: any) => {
      await store.saveSettings({ [key]: value });
      return store.getSettings();
    }
  },
  Product: {
    productId: (p: any) => p.productId ?? p.uuid,
    status: (p: any) => Number(p.status ?? 1),
    noShippingRequired: (p: any) => (p.no_shipping_required !== false && p.noShippingRequired !== false),
    urlKey: (p: any) => p.url_key ?? p.urlKey ?? p.sku,
    price: (p: any) => ({
      regular: { value: money(p.price), currency: p.currency || 'USD' },
      special: { value: money(p.price), currency: p.currency || 'USD' }
    }),
    priceAlgo: (p: any) => Number(p.price_algo ?? Math.round(money(p.price) * 1e6)),
    priceUsdc: (p: any) => Number(p.price_usdc ?? Math.round(money(p.price) * 1e6)),
    weight: (p: any) => weightFields(p.weight || 0),
    description: (p: any) => {
      if (!p.description) return [];
      try { return typeof p.description === 'string' ? JSON.parse(p.description) : p.description; } catch { return []; }
    },
    image: (p: any) => (p.thumbnail ? { id: 0, uuid: 'thumb', url: p.thumbnail, thumb: p.thumbnail } : null),
    gallery: (p: any) => (p.thumbnail ? [{ id: 0, uuid: 'thumb', url: p.thumbnail, thumb: p.thumbnail }] : []),
    url: (p: any) => `/product/${p.url_key || p.uuid}`
  },
  Setting: {
    storeName: (s: any) => s?.storeName ?? s?.store_name ?? 'EverShop Store',
    storeEmail: (s: any) => s?.storeEmail ?? s?.store_email ?? null,
    storeDescription: (s: any) => s?.storeDescription ?? s?.store_description ?? null,
    storeCurrency: (s: any) => s?.storeCurrency ?? s?.store_currency ?? 'USD',
    storeLanguage: (s: any) => s?.storeLanguage ?? s?.store_language ?? 'en',
    algorandPaymentStatus: (s: any) => parseInt(String(s?.algorandPaymentStatus ?? s?.algorand_payment_status ?? 0), 10) || 0,
    algorandDisplayName: (s: any) => s?.algorandDisplayName ?? 'Algorand (ALGO / USDC)',
    algorandMerchantAddress: (s: any) => s?.algorandMerchantAddress ?? s?.algorand_merchant_address ?? '',
    algorandNetwork: (s: any) => s?.algorandNetwork ?? s?.algorand_network ?? 'mainnet',
    algorandUsdcAssetId: (s: any) => String(s?.algorandUsdcAssetId ?? s?.algorand_usdc_asset_id ?? '31566704'),
    allowGuestCheckout: (s: any) => s?.allowGuestCheckout !== undefined ? Boolean(s.allowGuestCheckout) : true,
    showShippingNote: (s: any) => s?.showShippingNote !== undefined ? Boolean(s.showShippingNote) : true
  },
  Cart: {
    cartId: (c: any) => c.uuid,
    customerId: (c: any) => c.customer_id ?? null,
    customerEmail: (c: any) => c.customer_email ?? null,
    customerFullName: (c: any) => c.customer_full_name ?? null,
    customerAddress: (c: any) => c.customer_address ?? null,
    noShippingRequired: (c: any) => c.no_shipping_required !== false,
    subTotal: (c: any) => priceFields(c.sub_total),
    subTotalInclTax: (c: any) => priceFields(c.sub_total),
    discountAmount: (c: any) => priceFields(c.discount_amount ?? 0),
    totalQty: (c: any) => Number(c.total_qty ?? 0),
    totalWeight: (c: any) => weightFields(c.total_weight ?? 0),
    taxAmount: (c: any) => priceFields(c.tax_amount ?? 0),
    grandTotal: (c: any) => priceFields(c.grand_total),
    shippingFeeExclTax: (c: any) => priceFields(c.shipping_fee_excl_tax ?? 0),
    shippingFeeInclTax: (c: any) => priceFields(c.shipping_fee_incl_tax ?? 0),
    paymentMethod: (c: any) => c.payment_method ?? null,
    paymentMethodName: (c: any) => c.payment_method_name ?? (c.payment_method === 'algorand' ? 'Algorand (ALGO / USDC)' : c.payment_method ?? null),
    shippingNote: (c: any) => c.shipping_note ?? null,
    status: (c: any) => Number(c.status ?? 1),
    items: (c: any) => (c.items || []).map((it: any) => ({ ...it, productId: it.product_id, productSku: it.product_sku, productName: it.product_name, noShippingRequired: it.no_shipping_required !== false })),
    availablePaymentMethods: async () => {
      const s = await store.getSettings();
      const out: any[] = [];
      if (Number(s.algorandPaymentStatus ?? 0) === 1 || s.algorandMerchantAddress) {
        out.push({ code: 'algorand', name: s.algorandDisplayName || 'Algorand (ALGO / USDC)' });
      }
      return out;
    },
    createdAt: (c: any) => c.created_at ?? null,
    updatedAt: (c: any) => c.updated_at ?? null
  },
  CartItem: {
    productId: (i: any) => i.product_id ?? i.productId,
    productSku: (i: any) => i.product_sku ?? i.productSku,
    productName: (i: any) => i.product_name ?? i.productName,
    noShippingRequired: (i: any) => i.no_shipping_required !== false,
    productWeight: (i: any) => weightFields(i.product_weight ?? 0),
    productPrice: (i: any) => priceFields(i.product_price),
    qty: (i: any) => Number(i.qty ?? 0),
    finalPrice: (i: any) => priceFields(i.final_price ?? i.product_price),
    taxAmount: (i: any) => priceFields(i.tax_amount ?? 0),
    discountAmount: (i: any) => priceFields(i.discount_amount ?? 0),
    lineTotal: (i: any) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0)),
    lineTotalInclTax: (i: any) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0)),
    productUrl: (i: any) => `/product/${i.product_sku}`
  },
  Order: {
    orderId: (o: any) => o.uuid,
    orderNumber: (o: any) => o.order_number ?? o.orderNumber,
    status: (o: any) => ({ ...(statusList[o.status] || { name: 'Unknown', badge: 'default' }), code: o.status }),
    paymentStatus: (o: any) => ({ ...(payStatusList[o.payment_status] || { name: 'Unknown', badge: 'default' }), code: o.payment_status }),
    paymentMethod: (o: any) => o.payment_method ?? null,
    paymentMethodName: (o: any) => o.payment_method_name ?? (o.payment_method === 'algorand' ? 'Algorand (ALGO / USDC)' : o.payment_method ?? null),
    payAsset: (o: any) => o.pay_asset ?? null,
    customerId: (o: any) => o.customer_id ?? null,
    customerEmail: (o: any) => o.customer_email ?? null,
    customerFullName: (o: any) => o.customer_full_name ?? null,
    customerAddress: (o: any) => o.customer_address ?? null,
    noShippingRequired: (o: any) => o.no_shipping_required !== false,
    subTotal: (o: any) => priceFields(o.sub_total ?? o.total),
    discountAmount: (o: any) => priceFields(o.discount_amount ?? 0),
    totalQty: (o: any) => Number(o.total_qty ?? 0),
    totalWeight: (o: any) => weightFields(o.total_weight ?? 0),
    taxAmount: (o: any) => priceFields(o.tax_amount ?? 0),
    grandTotal: (o: any) => priceFields(o.grand_total ?? o.total),
    totalAlgo: (o: any) => Number(o.total_algo ?? 0),
    totalUsdc: (o: any) => Number(o.total_usdc ?? 0),
    items: (o: any) => (o.items || []).map((it: any, idx: number) => ({ ...it, orderItemId: it.order_item_uuid || String(idx), orderId: o.uuid, productId: it.product_id, productSku: it.product_sku, productName: it.product_name, noShippingRequired: it.no_shipping_required !== false })),
    activities: (o: any) => (o.activities || []).map((a: any, idx: number) => ({ ...a, orderActivityId: a.order_activity_uuid || String(idx), customerNotified: a.customer_notified ?? 0 })),
    paymentTransactions: (o: any) => (o.payment_transactions || []).map((t: any) => ({ ...t, uuid: t.payment_transaction_uuid || t.transaction_id, orderId: o.uuid, amount: { value: money(t.amount) }, amountAlgo: t.amount_algo ?? 0, amountUsdc: t.amount_usdc ?? 0, payAsset: t.pay_asset, transactionId: t.transaction_id, paymentMethod: t.payment_method, paymentAction: t.payment_action, status: t.status, createdAt: t.created_at })),
    createdAt: (o: any) => o.created_at,
    updatedAt: (o: any) => o.updated_at,
    placedAt: (o: any) => o.placed_at ?? null
  },
  OrderItem: {
    orderItemId: (i: any) => i.orderItemId ?? i.uuid,
    orderId: (i: any) => i.orderId ?? i.order_id,
    productId: (i: any) => i.product_id ?? i.productId,
    productSku: (i: any) => i.product_sku ?? i.productSku,
    productName: (i: any) => i.product_name ?? i.productName,
    noShippingRequired: (i: any) => i.no_shipping_required !== false,
    productWeight: (i: any) => weightFields(i.product_weight ?? 0),
    productPrice: (i: any) => priceFields(i.product_price),
    qty: (i: any) => Number(i.qty ?? 0),
    finalPrice: (i: any) => priceFields(i.final_price ?? i.product_price),
    lineTotal: (i: any) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0)),
    lineTotalInclTax: (i: any) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0))
  },
  Customer: {
    customerId: (c: any) => c.address,
    fullName: (c: any) => c.full_name ?? c.fullName ?? ''
  },
  Price: {
    value: (raw: any) => money(raw?.value ?? raw),
    currency: (raw: any, { currency }: any) => currency || raw?.currency || 'USD',
    text: (raw: any, { currency }: any) => `${(currency || raw?.currency || 'USD')} ${money(raw?.value ?? raw).toFixed(2)}`
  },
  Weight: { value: (w: any) => money(w?.value ?? w), unit: () => 'kg', text: (w: any) => `${money(w?.value ?? w)} kg` }
};

export const schema = buildSchema(SDL);

function makeExecutable() {
  // graphql-js buildSchema + attach resolvers via the rootValue/type resolver map
  return schema;
}

async function runGraphQL(query: string, variables: any, operationName?: string) {
  const rootValue = {
    ...resolvers.Query,
    ...resolvers.Mutation
  };
  // Field resolvers for object types: graphql-js uses defaultFieldResolver on the
  // returned object; our store rows are snake_case with some derived fields, so we
  // intercept via fieldResolver.
  const { defaultFieldResolver } = await import('graphql');
  const fieldResolver = (source: any, args: any, context: any, info: any) => {
    const parent = info.parentType.name;
    const fn = resolvers[parent]?.[info.fieldName];
    if (typeof fn === 'function') return fn(source, args, context, info);
    return defaultFieldResolver(source, args, context, info);
  };
  return graphql({ schema, source: query, rootValue, variableValues: variables, operationName, fieldResolver });
}

const app = express();
app.use(express.json({ limit: '2mb' }));

app.get('/health', async (_req, res) => {
  const up = await store.client.health();
  res.json({ ok: true, mode: 'datom', datomStore: store.clientBaseUrl(), storeUp: up });
});

// GraphQL endpoint (datom-mode schema; same path as EverShop)
app.post('/api/graphql', async (req, res) => {
  try {
    const { query, variables, operationName } = req.body || {};
    const result = await runGraphQL(query, variables, operationName);
    if (result.errors?.length) {
      res.status(400).json({ errors: result.errors.map((e) => ({ message: e.message })) });
      return;
    }
    res.json({ data: result.data });
  } catch (e: any) {
    res.status(500).json({ errors: [{ message: e.message }] });
  }
});
app.get('/api/graphql', async (req, res) => {
  try {
    const result = await runGraphQL(String(req.query.query || ''), (req.query.variables && JSON.parse(String(req.query.variables))) || {});
    res.json(result.errors ? { errors: result.errors.map((e) => ({ message: e.message })) } : { data: result.data });
  } catch (e: any) {
    res.status(500).json({ errors: [{ message: e.message }] });
  }
});

// REST routes mirroring EverShop's cart API (datom-backed)
app.post('/api/carts', async (req, res) => {
  try {
    const { items, customer_email, customer_full_name, customer_address } = req.body || {};
    if (!Array.isArray(items) || items.length === 0) {
      res.status(422).json({ error: { status: 422, message: 'Requires at least one item to create a cart' } });
      return;
    }
    let cart = await store.createCart({ customer_email, customer_full_name, customer_address });
    for (const it of items) {
      cart = (await store.addCartItem(cart.uuid, it.sku, Number(it.qty || 1))).cart;
    }
    res.status(201).json({ data: { cart: { uuid: cart.uuid, ...cart } } });
  } catch (e: any) {
    res.status(500).json({ error: { message: e.message } });
  }
});
app.post('/api/cart/:cart_id/items', async (req, res) => {
  try {
    const { sku, qty } = req.body || {};
    const product = await store.getProductById(sku, { by: 'sku' });
    if (!product) { res.status(422).json({ error: { message: 'Product not found' } }); return; }
    const r = await store.addCartItem(req.params.cart_id, product, Number(qty || 1));
    res.json({ data: { item: r.item, count: r.cart.total_qty, cartId: req.params.cart_id } });
  } catch (e: any) { res.status(500).json({ error: { message: e.message } }); }
});
app.post('/api/cart/:cart_id/paymentMethods', async (req, res) => {
  try {
    const { method_code, method_name } = req.body || {};
    const cart = await store.setCartPaymentMethod(req.params.cart_id, method_code, method_name);
    if (!cart) { res.status(404).json({ error: { message: 'Invalid cart' } }); return; }
    res.json({ data: { method: { code: method_code, name: method_name } } });
  } catch (e: any) { res.status(500).json({ error: { message: e.message } }); }
});
app.post('/api/carts/:cart_id/checkout', async (req, res) => {
  try {
    const b = req.body || {};
    const cart = await store.getCartByUUID(req.params.cart_id);
    if (!cart) { res.status(404).json({ error: { status: 404, message: 'Invalid cart' } }); return; }
    const order = await store.checkoutCart(req.params.cart_id, {
      paymentMethod: b.paymentMethod || b.payment_method || cart.payment_method || 'algorand',
      payAsset: b.payAsset || b.pay_asset,
      shippingNote: b.shippingNote || b.note,
      customer: {
        email: b.customer?.email || cart.customer_email,
        fullName: b.customer?.fullName || cart.customer_full_name,
        address: b.customer?.address || b.customerAddress || cart.customer_address
      }
    });
    res.json({ data: order });
  } catch (e: any) { res.status(500).json({ error: { message: e.message } }); }
});
app.get('/api/orders/:uuid', async (req, res) => {
  const order = await store.getOrderByUUID(req.params.uuid);
  if (!order) { res.status(404).json({ error: { message: 'Order not found' } }); return; }
  res.json({ data: order });
});
app.get('/api/orders', async (req, res) => {
  const r = await store.listOrders({ status: req.query.status as string, customer_address: req.query.customer_address as string });
  res.json({ data: { orders: r.items, total: r.total } });
});
app.get('/api/setting', async (_req, res) => res.json({ data: await store.getSettings() }));
app.get('/api/products', async (_req, res) => {
  const r = await store.listProducts({});
  res.json({ data: { products: r.items, total: r.total } });
});

const port = Number(process.env.PORT || 3006);
const isMain = process.argv[1] && /standalone\.js$/.test(process.argv[1]);
if (isMain) {
  app.listen(port, () => {
    // eslint-disable-next-line no-console
    console.log(`datom-mode EverShop (no SQL) listening on :${port} -> datom store ${store.clientBaseUrl()}`);
  });
}

export { app, runGraphQL };
export default app;
