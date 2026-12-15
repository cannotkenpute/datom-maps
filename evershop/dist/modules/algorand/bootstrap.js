import config from 'config';
import { error } from '../../lib/log/logger.js';
import { getConfig } from '../../lib/util/getConfig.js';
import { hookAfter } from '../../lib/util/hookable.js';
import { registerPaymentMethod } from '../checkout/services/getAvailablePaymentMethods.js';
import { addPaymentTransaction } from '../oms/services/addPaymentTransaction.js';
import { markOrderPlaced } from '../oms/services/markOrderPlaced.js';
import { updatePaymentStatus } from '../oms/services/updatePaymentStatus.js';
import { getSetting } from '../setting/services/setting.js';
/**
 * Algorand payment module.
 *
 * The shopper pays the merchant's Algorand address directly (ALGO, USDC or any
 * ASA) from a self-custody wallet (Pera / Defly / Lute / MyAlgo) — no gateway
 * sits in between and no card data is ever collected. The order is created
 * with `algorand_pending`; it becomes `algorand_paid` once the payment
 * transaction is verified against the merchant's address (by `tx_id`, sent
 * back from the wallet's signed transaction) — either by the customer on the
 * checkout success page calling `POST /algorand/verify` or by the merchant
 * from the order admin.
 *
 * Payment status lifecycle:
 *   algorand_pending  → placed, awaiting an on-chain transfer. Capturable (the
 *                       merchant may record the payment manually).
 *   algorand_paid     → verified on-chain (tx id recorded). Paid, refundable.
 *   algorand_refunded → refunded (recorded offline; the merchant sends the
 *                       ALGO/USDC back from their wallet).
 *   algorand_failed   → verification failed / timed out.
 */
export default async () => {
    config.util.setModuleDefaults('oms', {
        order: {
            paymentStatus: {
                algorand_pending: {
                    name: 'Awaiting Algorand payment',
                    badge: 'warning',
                    isDefault: false,
                    isCancelable: true,
                    isCapturable: true,
                    isVoidable: true
                },
                algorand_paid: {
                    name: 'Paid (Algorand)',
                    badge: 'success',
                    isDefault: false,
                    isCancelable: false,
                    isRefundable: true
                },
                algorand_failed: {
                    name: 'Payment failed',
                    badge: 'critical',
                    isDefault: false,
                    isCancelable: true
                },
                algorand_refunded: {
                    name: 'Refunded',
                    badge: 'destructive',
                    isDefault: false,
                    isCancelable: false,
                    isRefundable: true
                }
            },
            psoMapping: {
                'algorand_pending:*': 'processing',
                'algorand_paid:*': 'processing',
                'algorand_paid:delivered': 'completed',
                'algorand_failed:*': 'new',
                'algorand_refunded:*': 'closed'
            }
        }
    });
    registerPaymentMethod({
        init: async () => ({
            code: 'algorand',
            name: await getSetting('algorandDisplayName', 'Algorand (ALGO / USDC)')
        }),
        validator: async () => {
            const algoConfig = getConfig('system.algorand', {});
            let status;
            if (algoConfig.status) {
                status = algoConfig.status;
            }
            else {
                status = await getSetting('algorandPaymentStatus', 0);
            }
            if (parseInt(String(status), 10) === 1) {
                const merchant = await getSetting('algorandMerchantAddress', '');
                return Boolean(merchant);
            }
            return false;
        },
        // The merchant settles in their own wallet; capture only records that the
        // on-chain transfer was received.
        capture: async ({ order }) => ({
            transactionId: `algorand-capture-${order.uuid}-${Date.now()}`,
            amount: Number(order.grand_total),
            offline: true
        }),
        refund: async ({ order, amount }) => ({
            transactionId: `algorand-refund-${order.uuid}-${Date.now()}`,
            amount,
            offline: true
        })
    });
    // An algorand order is created in the shared `pending` status; move it into
    // `algorand_pending` and record a pending `authorize` transaction, in the
    // same transaction as order creation (like COD does).
    hookAfter('saveOrder', async function AlgorandInitializePayment(order, _cart, connection) {
        if (order.payment_method !== 'algorand') {
            return;
        }
        await addPaymentTransaction(connection, order.insertId, Number(order.grand_total), `algorand-pending-${order.uuid}`, 'offline', 'authorize');
        await updatePaymentStatus(order.insertId, 'algorand_pending', connection);
    });
    // An algorand order is "placed" when it is created — the money comes after
    // the order exists (like COD). Mandatory for order confirmation emails and
    // the `order_placed` event.
    hookAfter('createOrderFunc', async function AlgorandEmitOrderPlacedEvent(order) {
        if (order.payment_method !== 'algorand') {
            return;
        }
        try {
            await markOrderPlaced(order.insertId);
        }
        catch (e) {
            error(e);
        }
    });
};
