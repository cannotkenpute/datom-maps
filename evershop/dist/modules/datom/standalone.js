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
const money = (v) => (v === undefined || v === null || v === '' ? 0 : Number(v));
const camel = (a) => {
    // expose snake_case -> camelCase lookup for resolver sugar
    return a;
};
const statusList = {
    pending: { name: 'Pending', badge: 'default' },
    new: { name: 'New', badge: 'default' },
    processing: { name: 'Processing', badge: 'warning' },
    shipped: { name: 'Shipped', badge: 'success' },
    delivered: { name: 'Delivered', badge: 'success' },
    complete: { name: 'Complete', badge: 'success' },
    closed: { name: 'Closed', badge: 'critical' },
    canceled: { name: 'Canceled', badge: 'critical' }
};
const payStatusList = {
    pending: { name: 'Pending', badge: 'default', isDefault: true },
    algorand_pending: { name: 'Awaiting Algorand payment', badge: 'warning', isCancelable: true, isCapturable: true },
    algorand_paid: { name: 'Paid (Algorand)', badge: 'success', isRefundable: true },
    algorand_failed: { name: 'Payment failed', badge: 'critical', isCancelable: true },
    algorand_refunded: { name: 'Refunded', badge: 'destructive' }
};
const priceFields = (v) => ({ value: money(v) });
const weightFields = (v) => ({ value: money(v) });
const resolvers = {
    Query: {
        hello: () => 'Hello EverShop (datom mode)',
        products: async (_, args) => {
            const r = await store.listProducts({ page: args.page || 1, limit: args.limit || 0 });
            return { items: r.items, currentPage: r.page, total: r.total };
        },
        product: async (_, args) => {
            const id = args.id || args.uuid || args.sku;
            if (!id)
                return null;
            const by = args.id ? 'id' : args.uuid ? 'uuid' : 'sku';
            return store.getProductById(String(id), { by });
        },
        productSearch: async (_, args) => {
            const r = await store.listProducts({});
            const kw = String(args.keyword || '').toLowerCase();
            const items = kw ? r.items.filter((p) => `${p.name} ${p.sku}`.toLowerCase().includes(kw)) : r.items;
            return { products: { items, currentPage: 1, total: items.length }, keyword: args.keyword || '' };
        },
        setting: async () => store.getSettings(),
        cart: async (_, { id }) => store.getCartByUUID(id),
        order: async (_, { uuid }) => store.getOrderByUUID(uuid),
        orders: async (_, args) => {
            const r = await store.listOrders({ page: args.page, limit: args.limit, status: args.status, customer_address: args.customerAddress });
            return { items: r.items, total: r.total, currentPage: args.page || 1 };
        },
        customers: async () => store.listCustomers(),
        categories: async () => store.listCategories()
    },
    Mutation: {
        createProduct: (_, { input }) => store.createProduct(input || {}),
        updateProduct: (_, { uuid, input }) => store.updateProduct(uuid, input || {}),
        deleteProduct: (_, { uuid }) => store.deleteProduct(uuid),
        createCart: (_, args) => store.createCart({
            customer_email: args.customerEmail,
            customer_full_name: args.customerFullName,
            customer_address: args.customerAddress
        }),
        addCartItem: async (_, { cartId, sku, qty }) => {
            const r = await store.addCartItem(cartId, sku, Number(qty || 1));
            return { item: r.item, cart: r.cart };
        },
        updateCartItemQty: (_, { cartId, itemId, qty }) => store.updateCartItemQty(cartId, itemId, Number(qty)),
        removeCartItem: (_, { cartId, itemId }) => store.removeCartItem(cartId, itemId),
        setCartPaymentMethod: (_, { cartId, methodCode, methodName }) => store.setCartPaymentMethod(cartId, methodCode, methodName),
        checkout: async (_, args) => {
            const cart = await store.getCartByUUID(args.cartId);
            if (!cart)
                throw new Error('Invalid cart');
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
        updateOrderStatus: (_, { uuid, status }) => store.updateOrderStatus(uuid, status),
        markOrderAlgorandPaid: (_, { uuid, txId }) => store.markOrderAlgorandPaid(uuid, txId),
        saveSetting: async (_, { key, value }) => {
            await store.saveSettings({ [key]: value });
            return store.getSettings();
        }
    },
    Product: {
        productId: (p) => p.productId ?? p.uuid,
        status: (p) => Number(p.status ?? 1),
        noShippingRequired: (p) => (p.no_shipping_required !== false && p.noShippingRequired !== false),
        urlKey: (p) => p.url_key ?? p.urlKey ?? p.sku,
        price: (p) => ({
            regular: { value: money(p.price), currency: p.currency || 'USD' },
            special: { value: money(p.price), currency: p.currency || 'USD' }
        }),
        priceAlgo: (p) => Number(p.price_algo ?? Math.round(money(p.price) * 1e6)),
        priceUsdc: (p) => Number(p.price_usdc ?? Math.round(money(p.price) * 1e6)),
        weight: (p) => weightFields(p.weight || 0),
        description: (p) => {
            if (!p.description)
                return [];
            try {
                return typeof p.description === 'string' ? JSON.parse(p.description) : p.description;
            }
            catch {
                return [];
            }
        },
        image: (p) => (p.thumbnail ? { id: 0, uuid: 'thumb', url: p.thumbnail, thumb: p.thumbnail } : null),
        gallery: (p) => (p.thumbnail ? [{ id: 0, uuid: 'thumb', url: p.thumbnail, thumb: p.thumbnail }] : []),
        url: (p) => `/product/${p.url_key || p.uuid}`
    },
    Setting: {
        storeName: (s) => s?.storeName ?? s?.store_name ?? 'EverShop Store',
        storeEmail: (s) => s?.storeEmail ?? s?.store_email ?? null,
        storeDescription: (s) => s?.storeDescription ?? s?.store_description ?? null,
        storeCurrency: (s) => s?.storeCurrency ?? s?.store_currency ?? 'USD',
        storeLanguage: (s) => s?.storeLanguage ?? s?.store_language ?? 'en',
        algorandPaymentStatus: (s) => parseInt(String(s?.algorandPaymentStatus ?? s?.algorand_payment_status ?? 0), 10) || 0,
        algorandDisplayName: (s) => s?.algorandDisplayName ?? 'Algorand (ALGO / USDC)',
        algorandMerchantAddress: (s) => s?.algorandMerchantAddress ?? s?.algorand_merchant_address ?? '',
        algorandNetwork: (s) => s?.algorandNetwork ?? s?.algorand_network ?? 'mainnet',
        algorandUsdcAssetId: (s) => String(s?.algorandUsdcAssetId ?? s?.algorand_usdc_asset_id ?? '31566704'),
        allowGuestCheckout: (s) => s?.allowGuestCheckout !== undefined ? Boolean(s.allowGuestCheckout) : true,
        showShippingNote: (s) => s?.showShippingNote !== undefined ? Boolean(s.showShippingNote) : true
    },
    Cart: {
        cartId: (c) => c.uuid,
        customerId: (c) => c.customer_id ?? null,
        customerEmail: (c) => c.customer_email ?? null,
        customerFullName: (c) => c.customer_full_name ?? null,
        customerAddress: (c) => c.customer_address ?? null,
        noShippingRequired: (c) => c.no_shipping_required !== false,
        subTotal: (c) => priceFields(c.sub_total),
        subTotalInclTax: (c) => priceFields(c.sub_total),
        discountAmount: (c) => priceFields(c.discount_amount ?? 0),
        totalQty: (c) => Number(c.total_qty ?? 0),
        totalWeight: (c) => weightFields(c.total_weight ?? 0),
        taxAmount: (c) => priceFields(c.tax_amount ?? 0),
        grandTotal: (c) => priceFields(c.grand_total),
        shippingFeeExclTax: (c) => priceFields(c.shipping_fee_excl_tax ?? 0),
        shippingFeeInclTax: (c) => priceFields(c.shipping_fee_incl_tax ?? 0),
        paymentMethod: (c) => c.payment_method ?? null,
        paymentMethodName: (c) => c.payment_method_name ?? (c.payment_method === 'algorand' ? 'Algorand (ALGO / USDC)' : c.payment_method ?? null),
        shippingNote: (c) => c.shipping_note ?? null,
        status: (c) => Number(c.status ?? 1),
        items: (c) => (c.items || []).map((it) => ({ ...it, productId: it.product_id, productSku: it.product_sku, productName: it.product_name, noShippingRequired: it.no_shipping_required !== false })),
        availablePaymentMethods: async () => {
            const s = await store.getSettings();
            const out = [];
            if (Number(s.algorandPaymentStatus ?? 0) === 1 || s.algorandMerchantAddress) {
                out.push({ code: 'algorand', name: s.algorandDisplayName || 'Algorand (ALGO / USDC)' });
            }
            return out;
        },
        createdAt: (c) => c.created_at ?? null,
        updatedAt: (c) => c.updated_at ?? null
    },
    CartItem: {
        productId: (i) => i.product_id ?? i.productId,
        productSku: (i) => i.product_sku ?? i.productSku,
        productName: (i) => i.product_name ?? i.productName,
        noShippingRequired: (i) => i.no_shipping_required !== false,
        productWeight: (i) => weightFields(i.product_weight ?? 0),
        productPrice: (i) => priceFields(i.product_price),
        qty: (i) => Number(i.qty ?? 0),
        finalPrice: (i) => priceFields(i.final_price ?? i.product_price),
        taxAmount: (i) => priceFields(i.tax_amount ?? 0),
        discountAmount: (i) => priceFields(i.discount_amount ?? 0),
        lineTotal: (i) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0)),
        lineTotalInclTax: (i) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0)),
        productUrl: (i) => `/product/${i.product_sku}`
    },
    Order: {
        orderId: (o) => o.uuid,
        orderNumber: (o) => o.order_number ?? o.orderNumber,
        status: (o) => ({ ...(statusList[o.status] || { name: 'Unknown', badge: 'default' }), code: o.status }),
        paymentStatus: (o) => ({ ...(payStatusList[o.payment_status] || { name: 'Unknown', badge: 'default' }), code: o.payment_status }),
        paymentMethod: (o) => o.payment_method ?? null,
        paymentMethodName: (o) => o.payment_method_name ?? (o.payment_method === 'algorand' ? 'Algorand (ALGO / USDC)' : o.payment_method ?? null),
        payAsset: (o) => o.pay_asset ?? null,
        customerId: (o) => o.customer_id ?? null,
        customerEmail: (o) => o.customer_email ?? null,
        customerFullName: (o) => o.customer_full_name ?? null,
        customerAddress: (o) => o.customer_address ?? null,
        noShippingRequired: (o) => o.no_shipping_required !== false,
        subTotal: (o) => priceFields(o.sub_total ?? o.total),
        discountAmount: (o) => priceFields(o.discount_amount ?? 0),
        totalQty: (o) => Number(o.total_qty ?? 0),
        totalWeight: (o) => weightFields(o.total_weight ?? 0),
        taxAmount: (o) => priceFields(o.tax_amount ?? 0),
        grandTotal: (o) => priceFields(o.grand_total ?? o.total),
        totalAlgo: (o) => Number(o.total_algo ?? 0),
        totalUsdc: (o) => Number(o.total_usdc ?? 0),
        items: (o) => (o.items || []).map((it, idx) => ({ ...it, orderItemId: it.order_item_uuid || String(idx), orderId: o.uuid, productId: it.product_id, productSku: it.product_sku, productName: it.product_name, noShippingRequired: it.no_shipping_required !== false })),
        activities: (o) => (o.activities || []).map((a, idx) => ({ ...a, orderActivityId: a.order_activity_uuid || String(idx), customerNotified: a.customer_notified ?? 0 })),
        paymentTransactions: (o) => (o.payment_transactions || []).map((t) => ({ ...t, uuid: t.payment_transaction_uuid || t.transaction_id, orderId: o.uuid, amount: { value: money(t.amount) }, amountAlgo: t.amount_algo ?? 0, amountUsdc: t.amount_usdc ?? 0, payAsset: t.pay_asset, transactionId: t.transaction_id, paymentMethod: t.payment_method, paymentAction: t.payment_action, status: t.status, createdAt: t.created_at })),
        createdAt: (o) => o.created_at,
        updatedAt: (o) => o.updated_at,
        placedAt: (o) => o.placed_at ?? null
    },
    OrderItem: {
        orderItemId: (i) => i.orderItemId ?? i.uuid,
        orderId: (i) => i.orderId ?? i.order_id,
        productId: (i) => i.product_id ?? i.productId,
        productSku: (i) => i.product_sku ?? i.productSku,
        productName: (i) => i.product_name ?? i.productName,
        noShippingRequired: (i) => i.no_shipping_required !== false,
        productWeight: (i) => weightFields(i.product_weight ?? 0),
        productPrice: (i) => priceFields(i.product_price),
        qty: (i) => Number(i.qty ?? 0),
        finalPrice: (i) => priceFields(i.final_price ?? i.product_price),
        lineTotal: (i) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0)),
        lineTotalInclTax: (i) => priceFields(i.line_total ?? money(i.product_price) * Number(i.qty ?? 0))
    },
    Customer: {
        customerId: (c) => c.address,
        fullName: (c) => c.full_name ?? c.fullName ?? ''
    },
    Price: {
        value: (raw) => money(raw?.value ?? raw),
        currency: (raw, { currency }) => currency || raw?.currency || 'USD',
        text: (raw, { currency }) => `${(currency || raw?.currency || 'USD')} ${money(raw?.value ?? raw).toFixed(2)}`
    },
    Weight: { value: (w) => money(w?.value ?? w), unit: () => 'kg', text: (w) => `${money(w?.value ?? w)} kg` }
};
export const schema = buildSchema(SDL);
function makeExecutable() {
    // graphql-js buildSchema + attach resolvers via the rootValue/type resolver map
    return schema;
}
async function runGraphQL(query, variables, operationName) {
    const rootValue = {
        ...resolvers.Query,
        ...resolvers.Mutation
    };
    // Field resolvers for object types: graphql-js uses defaultFieldResolver on the
    // returned object; our store rows are snake_case with some derived fields, so we
    // intercept via fieldResolver.
    const { defaultFieldResolver } = await import('graphql');
    const fieldResolver = (source, args, context, info) => {
        const parent = info.parentType.name;
        const fn = resolvers[parent]?.[info.fieldName];
        if (typeof fn === 'function')
            return fn(source, args, context, info);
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
    }
    catch (e) {
        res.status(500).json({ errors: [{ message: e.message }] });
    }
});
app.get('/api/graphql', async (req, res) => {
    try {
        const result = await runGraphQL(String(req.query.query || ''), (req.query.variables && JSON.parse(String(req.query.variables))) || {});
        res.json(result.errors ? { errors: result.errors.map((e) => ({ message: e.message })) } : { data: result.data });
    }
    catch (e) {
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
    }
    catch (e) {
        res.status(500).json({ error: { message: e.message } });
    }
});
app.post('/api/cart/:cart_id/items', async (req, res) => {
    try {
        const { sku, qty } = req.body || {};
        const product = await store.getProductById(sku, { by: 'sku' });
        if (!product) {
            res.status(422).json({ error: { message: 'Product not found' } });
            return;
        }
        const r = await store.addCartItem(req.params.cart_id, product, Number(qty || 1));
        res.json({ data: { item: r.item, count: r.cart.total_qty, cartId: req.params.cart_id } });
    }
    catch (e) {
        res.status(500).json({ error: { message: e.message } });
    }
});
app.post('/api/cart/:cart_id/paymentMethods', async (req, res) => {
    try {
        const { method_code, method_name } = req.body || {};
        const cart = await store.setCartPaymentMethod(req.params.cart_id, method_code, method_name);
        if (!cart) {
            res.status(404).json({ error: { message: 'Invalid cart' } });
            return;
        }
        res.json({ data: { method: { code: method_code, name: method_name } } });
    }
    catch (e) {
        res.status(500).json({ error: { message: e.message } });
    }
});
app.post('/api/carts/:cart_id/checkout', async (req, res) => {
    try {
        const b = req.body || {};
        const cart = await store.getCartByUUID(req.params.cart_id);
        if (!cart) {
            res.status(404).json({ error: { status: 404, message: 'Invalid cart' } });
            return;
        }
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
    }
    catch (e) {
        res.status(500).json({ error: { message: e.message } });
    }
});
app.get('/api/orders/:uuid', async (req, res) => {
    const order = await store.getOrderByUUID(req.params.uuid);
    if (!order) {
        res.status(404).json({ error: { message: 'Order not found' } });
        return;
    }
    res.json({ data: order });
});
app.get('/api/orders', async (req, res) => {
    const r = await store.listOrders({ status: req.query.status, customer_address: req.query.customer_address });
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
