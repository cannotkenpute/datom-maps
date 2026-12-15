/**
 * Standalone (no-SQL, no Postgres) server for the wallet auth + multi-tenant
 * storefronts modules. Mounts ONLY:
 *   - /api/wallet/*            (nonce, verify, me, logout)
 *   - /api/storefronts*        (owner-scoped REST)
 *   - /s/:slug                 (public storefront page + Pera checkout)
 *   - /account/storefronts     (merchant console, signed-in wallet only)
 *   - /api/storefronts/:slug/orders/:id/tx (indexer-verified payment)
 *
 * Run: node packages/evershop/dist/modules/storefronts/standalone.js
 *      (PORT=3007; DATOM_STORE_URL=http://127.0.0.1:8789 or DATOM_STORE_DIR)
 *
 * No pg pool, no @evershop/postgres-query-builder import. EverShop core is
 * not booted; the pages are server-rendered HTML + a small client script
 * (esm.sh Pera WalletConnect + algosdk) so nothing needs a webpack build.
 */
import express from 'express';
import { issueNonce, verifyAndLogin, walletFromRequest, destroySession, parseCookies, SESSION_COOKIE, SESSION_MAX_AGE, sessionCookieHeader, clearedCookieHeader, isValidAddress } from '../wallet/services/auth.js';
import { getStorefront, listStorefronts, upsertStorefront, publishStorefront, putItems, deleteItem, createOrder, listOrders, getOrder, setOrderStatus, submitOrderTx, markOrderPaid, markOrderPaying, txUsedByOtherOrder, RepoError } from './services/storefrontRepo.js';
import { verifyPaymentForOrder, findPaymentByNote } from './services/verifyPayment.js';
import { datom } from '../datom/client.js';
import { renderStorefrontPage, renderAccountPage, renderHomePage } from './services/pages.js';
const PORT = Number(process.env.PORT || 3007);
function sendError(res, status, message, extra) {
    res.status(status).json({ error: { status, message, ...(extra || {}) } });
}
async function requireWallet(req, res) {
    const address = await walletFromRequest(req);
    if (!address) {
        sendError(res, 401, 'Sign in with your Algorand wallet first');
        return null;
    }
    return address;
}
const app = express();
app.disable('x-powered-by');
app.use(express.json({ limit: '256kb' }));
/**
 * Express 4 does NOT catch rejected promises from async handlers (they
 * become unhandled rejections and kill the process). Wrap every async
 * handler so any thrown RepoError/Error reaches the error funnel below.
 */
function wrap(fn) {
    return (req, res, next) => {
        Promise.resolve(fn(req, res)).catch(next);
    };
}
/* ------------------------------ wallet auth ------------------------------ */
app.post('/api/wallet/nonce', wrap(async (req, res) => {
    const address = String(req.body?.address || '').trim();
    if (!isValidAddress(address))
        return sendError(res, 400, 'Invalid Algorand address');
    const { nonce, expires_at } = await issueNonce(address);
    res.json({ nonce, expires_at });
}));
app.post('/api/wallet/verify', wrap(async (req, res) => {
    const out = await verifyAndLogin({
        address: req.body?.address,
        signature: req.body?.signature,
        nonce: req.body?.nonce
    });
    if (!out.ok)
        return sendError(res, out.status || 401, out.error || 'Verification failed');
    res.setHeader('Set-Cookie', sessionCookieHeader(out.cookie, SESSION_MAX_AGE));
    res.json({ address: out.address, ok: true });
}));
app.get('/api/wallet/me', wrap(async (req, res) => {
    const address = await walletFromRequest(req);
    if (!address)
        return sendError(res, 401, 'Not signed in');
    res.json({ address });
}));
app.post('/api/wallet/logout', wrap(async (req, res) => {
    const cookies = parseCookies(req.headers.cookie);
    await destroySession(cookies[SESSION_COOKIE]);
    res.setHeader('Set-Cookie', clearedCookieHeader());
    res.json({ ok: true });
}));
/* ------------------------------ storefronts REST ------------------------- */
// GET /api/storefronts?owner=<addr> — owner's storefronts (requires session == owner)
// Without owner: public list of published storefronts (slug/name/blurb only).
app.get('/api/storefronts', wrap(async (req, res) => {
    const owner = String(req.query.owner || '').trim();
    if (owner) {
        const me = await requireWallet(req, res);
        if (!me)
            return;
        if (me !== owner)
            return sendError(res, 403, 'You can only list your own storefronts');
        const list = await listStorefronts(owner);
        return res.json({ storefronts: list });
    }
    const list = (await listStorefronts()).filter((s) => s.status === 'published');
    res.json({
        storefronts: list.map((s) => ({ slug: s.slug, name: s.name, blurb: s.blurb, template: s.template }))
    });
}));
// POST /api/storefronts — create or update a draft owned by the session wallet
app.post('/api/storefronts', wrap(async (req, res) => {
    const me = await requireWallet(req, res);
    if (!me)
        return;
    const sf = await upsertStorefront(me, req.body || {});
    res.status(200).json({ storefront: sf });
}));
// GET /api/storefronts/:slug — public for published; drafts only for owner
app.get('/api/storefronts/:slug', wrap(async (req, res) => {
    const sf = await getStorefront(String(req.params.slug));
    if (!sf)
        return sendError(res, 404, 'Storefront not found');
    if (sf.status !== 'published') {
        const me = await walletFromRequest(req);
        if (!me || me !== sf.owner)
            return sendError(res, 404, 'Storefront not found');
        return res.json({ storefront: sf, preview: true });
    }
    // public view omits the owner's private order info (none is embedded) and keeps everything display-safe
    res.json({ storefront: sf });
}));
// POST /api/storefronts/:slug/items — add/update one item (or replace with {items:[...]})
app.post('/api/storefronts/:slug/items', wrap(async (req, res) => {
    const me = await requireWallet(req, res);
    if (!me)
        return;
    const sf = await putItems(me, String(req.params.slug), req.body || {});
    res.json({ storefront: sf });
}));
// DELETE /api/storefronts/:slug/items/:itemId
app.delete('/api/storefronts/:slug/items/:itemId', wrap(async (req, res) => {
    const me = await requireWallet(req, res);
    if (!me)
        return;
    const sf = await deleteItem(me, String(req.params.slug), String(req.params.itemId));
    res.json({ storefront: sf });
}));
// POST /api/storefronts/:slug/publish { publish?: boolean }
app.post('/api/storefronts/:slug/publish', wrap(async (req, res) => {
    const me = await requireWallet(req, res);
    if (!me)
        return;
    const publish = req.body?.publish === false ? false : true;
    const sf = await publishStorefront(me, String(req.params.slug), publish);
    res.json({ storefront: sf });
}));
// POST /api/storefronts/:slug/orders — buyer creates an order (cart)
app.post('/api/storefronts/:slug/orders', wrap(async (req, res) => {
    const created = await createOrder(String(req.params.slug), req.body || {});
    const order = created.status === 'cart' ? await markOrderPaying(created.shop, created.id) : created;
    res.status(201).json({ order });
}));
// GET /api/storefronts/:slug/orders — owner only
app.get('/api/storefronts/:slug/orders', wrap(async (req, res) => {
    const me = await requireWallet(req, res);
    if (!me)
        return;
    const sf = await getStorefront(String(req.params.slug));
    if (!sf)
        return sendError(res, 404, 'Storefront not found');
    if (sf.owner !== me)
        return sendError(res, 403, 'You do not own this storefront');
    res.json({ orders: await listOrders(sf.slug) });
}));
// POST /api/storefronts/:slug/orders/:id/status { status } — owner only
app.post('/api/storefronts/:slug/orders/:id/status', wrap(async (req, res) => {
    const me = await requireWallet(req, res);
    if (!me)
        return;
    const order = await setOrderStatus(me, String(req.params.slug), String(req.params.id), String(req.body?.status || ''));
    res.json({ order });
}));
// POST /api/storefronts/:slug/orders/:id/tx { tx_id } — buyer submits tx; verify via indexer
app.post('/api/storefronts/:slug/orders/:id/tx', wrap(async (req, res) => {
    const slug = String(req.params.slug);
    const orderId = String(req.params.id);
    const txId = String(req.body?.tx_id || '').trim();
    const order = await getOrder(slug, orderId);
    if (!order)
        return sendError(res, 404, 'Order not found');
    if (order.status === 'paid') {
        return res.json({ order, payment_status: 'paid', message: 'Order is already paid' });
    }
    const submitted = await submitOrderTx(slug, orderId, txId);
    const orderEntityId = `order:${slug}/${orderId}`;
    const result = await verifyPaymentForOrder({
        txId,
        merchant: submitted.pay_to,
        assetId: submitted.pay_asset,
        expectedMicro: submitted.total,
        txUsedByOtherOrder: (t) => txUsedByOtherOrder(t, orderEntityId)
    });
    if (!result.ok) {
        return sendError(res, 400, result.message, { code: result.code });
    }
    const paid = await markOrderPaid(slug, orderId, txId, result.payment.confirmedRound, result.payment.sender);
    res.json({
        order: paid,
        payment_status: 'paid',
        tx_id: txId,
        confirmed_round: result.payment.confirmedRound,
        message: result.message
    });
}));
/* ------------------------------ pages ------------------------------------ */
/**
 * POST /api/storefronts/:slug/orders/:id/check — QR direct-pay polling.
 * The shopper scanned the order QR (algorand:// URI with amount + asset +
 * xnote=<order id>) and paid from ANY wallet; no login. The server checks
 * the indexer for a confirmed payment to the merchant carrying this order id
 * in the note, verifies it, and marks the order paid. No body needed.
 */
app.post('/api/storefronts/:slug/orders/:id/check', wrap(async (req, res) => {
    const slug = String(req.params.slug);
    const orderId = String(req.params.id);
    const order = await getOrder(slug, orderId);
    if (!order)
        return sendError(res, 404, 'Order not found');
    if (order.status === 'paid') {
        return res.json({ order, payment_status: 'paid', message: 'Order is already paid', tx_id: order.tx_id || '' });
    }
    if (!['cart', 'paying'].includes(order.status)) {
        return sendError(res, 409, `Order is ${order.status}`);
    }
    const sf = await getStorefront(slug);
    if (!sf)
        return sendError(res, 404, 'Storefront not found');
    const payment = await findPaymentByNote({
        merchant: order.pay_to,
        notePrefix: orderId,
        assetId: order.pay_asset,
        expectedMicro: order.total
    });
    if (!payment) {
        return res.json({ payment_status: order.status, pending: true, message: 'Waiting for payment…' });
    }
    // Reuse the same verification checks the tx path does (receiver, asset,
    // amount, replay guard) — the payment was found by note, so it is checked
    // against the order before being recorded.
    const orderEntityId = `order:${slug}/${orderId}`;
    const result = await verifyPaymentForOrder({
        txId: payment.id,
        merchant: order.pay_to,
        assetId: order.pay_asset,
        expectedMicro: order.total,
        txUsedByOtherOrder: (t) => txUsedByOtherOrder(t, orderEntityId)
    });
    if (!result.ok) {
        return sendError(res, 400, result.message, { code: result.code });
    }
    const paid = await markOrderPaid(slug, orderId, payment.id, payment.confirmedRound, payment.sender);
    res.json({
        order: paid,
        payment_status: 'paid',
        tx_id: payment.id,
        confirmed_round: payment.confirmedRound,
        message: result.message
    });
}));
app.get('/s/:slug', wrap(async (req, res) => {
    const slug = String(req.params.slug);
    const sf = await getStorefront(slug);
    if (!sf) {
        res.status(404).type('html').send('<!doctype html><title>Not found</title><p style="font:15px system-ui;padding:40px">Storefront not found.</p>');
        return;
    }
    const me = await walletFromRequest(req);
    const isOwner = Boolean(me && me === sf.owner);
    if (sf.status !== 'published' && !isOwner) {
        res.status(404).type('html').send('<!doctype html><title>Not published</title><p style="font:15px system-ui;padding:40px">This storefront is a draft. Publish it from the merchant console to open it here.</p>');
        return;
    }
    res.type('html').send(renderStorefrontPage(sf, { isOwner, preview: sf.status !== 'published', wallet: me || '' }));
}));
app.get('/account/storefronts', wrap(async (req, res) => {
    const me = await walletFromRequest(req);
    res.type('html').send(renderAccountPage(me || ''));
}));
app.get('/', wrap(async (req, res) => {
    const me = await walletFromRequest(req);
    const list = (await listStorefronts()).filter((s) => s.status === 'published');
    res.type('html').send(renderHomePage(me || '', list));
}));
// JSON API index for the client pages
app.get('/api/health', wrap(async (req, res) => {
    res.json({ ok: true, datom_mode: datom().mode, port: PORT });
}));
// error funnel
app.use((err, req, res, next) => {
    if (err instanceof RepoError) {
        return sendError(res, err.status, err.message, err.field ? { field: err.field } : undefined);
    }
    if (err?.type === 'entity.parse.failed')
        return sendError(res, 400, 'Invalid JSON body');
    // eslint-disable-next-line no-console
    console.error('[standalone] error', err);
    return sendError(res, 500, err?.message || 'Internal error');
});
if (process.env.STANDALONE_NO_LISTEN !== '1') {
    app.listen(PORT, '0.0.0.0', () => {
        // eslint-disable-next-line no-console
        console.log(`[datom-maps] wallet+storefronts standalone server on :${PORT} (datom store: ${datom().mode}, port=${PORT})`);
    });
}
export default app;
