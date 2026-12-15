/**
 * Seed the datom store with store settings + demo products (no SQL).
 * Run:  DATOM_URL=http://127.0.0.1:8789 node packages/evershop/dist/modules/datom/seed.js
 */
import * as store from './store.js';
const PRODUCTS = [
    {
        name: 'Algorand Coffee Beans (250g)',
        sku: 'ALGO-COFFEE',
        price: 12,
        price_algo: 12_000_000,
        price_usdc: 12_000_000,
        description: 'Single-origin beans roasted for the datom.world ledger.',
        thumbnail: null
    },
    {
        name: 'Datom Maps T-Shirt (M)',
        sku: 'DATOM-TEE-M',
        price: 25,
        price_algo: 25_000_000,
        price_usdc: 25_000_000,
        description: 'Organic cotton tee with the datom.maps mark.',
        thumbnail: null
    },
    {
        name: 'Ledger Hardware Wallet',
        sku: 'LEDGER-HW',
        price: 79,
        price_algo: 79_000_000,
        price_usdc: 79_000_000,
        description: 'Cold storage for your keys.',
        thumbnail: null
    }
];
async function main() {
    const up = await store.client.health();
    if (!up) {
        console.error(`datom store not reachable at ${store.clientBaseUrl()}`);
        process.exit(1);
    }
    await store.saveSettings({
        storeName: 'datom.maps store',
        storeEmail: 'shop@datom.maps',
        storeDescription: 'One-click storefronts on Algorand, stored as datoms.',
        storeCurrency: 'USD',
        storeLanguage: 'en',
        allowGuestCheckout: true,
        showShippingNote: false,
        algorandPaymentStatus: 1,
        algorandDisplayName: 'Algorand (ALGO / USDC)',
        algorandMerchantAddress: 'ALGOMERCHANT7X3Q5H6J7K8L9M2N3P4Q5R6S7T8U9V0W1X2Y3Z4A5B6C7D8E9F0',
        algorandNetwork: 'testnet',
        algorandUsdcAssetId: '31566704'
    });
    const existing = await store.listProducts({});
    const seeded = [];
    for (const p of PRODUCTS) {
        const have = existing.items.find((x) => x.sku === p.sku);
        if (have) {
            seeded.push({ sku: p.sku, uuid: have.uuid, status: 'exists' });
            continue;
        }
        const created = await store.createProduct({ ...p, status: 1, no_shipping_required: true, visibility: 1 });
        seeded.push({ sku: created.sku, uuid: created.uuid, status: 'created' });
    }
    console.log(JSON.stringify({ ok: true, settings: 'setting:store', products: seeded }, null, 2));
}
main().catch((e) => {
    console.error(e);
    process.exit(1);
});
