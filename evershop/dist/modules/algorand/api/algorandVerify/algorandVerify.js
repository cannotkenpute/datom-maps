import { select } from '@evershop/postgres-query-builder';
import { commit, rollback, startTransaction } from '@evershop/postgres-query-builder';
import { error } from '../../../../lib/log/logger.js';
import { getConnection, pool } from '../../../../lib/postgres/connection.js';
import { INTERNAL_SERVER_ERROR, INVALID_PAYLOAD, NOT_FOUND, OK } from '../../../../lib/util/httpStatus.js';
import addOrderActivityLog from '../../../oms/services/addOrderActivityLog.js';
import { updatePaymentStatus } from '../../../oms/services/updatePaymentStatus.js';
import { assetForCurrency, expectedMicroAmount, getMerchantAddress, verifyPaymentForOrder } from '../../services/verifyPayment.js';
/**
 * POST /algorand/verify { order_id, tx_id }
 *
 * Verifies an Algorand payment for an order and, on success, records the
 * payment transaction and moves the order to `algorand_paid`. Safe to call
 * repeatedly: an already-paid order returns ok without re-verifying.
 */
export default async (request, response, next) => {
    const { order_id: orderUuid, tx_id: txId } = (request.body || {});
    if (!orderUuid || !txId) {
        response.status(INVALID_PAYLOAD);
        response.json({
            error: {
                status: INVALID_PAYLOAD,
                message: 'order_id and tx_id are required'
            }
        });
        return;
    }
    let connection = null;
    try {
        const order = await select()
            .from('order')
            .where('uuid', '=', orderUuid)
            .and('payment_method', '=', 'algorand')
            .load(pool);
        if (!order) {
            response.status(NOT_FOUND);
            response.json({
                error: { status: NOT_FOUND, message: 'Order not found' }
            });
            return;
        }
        if (order.payment_status === 'algorand_paid') {
            response.status(OK);
            response.json({
                data: {
                    order_id: order.uuid,
                    payment_status: order.payment_status,
                    message: 'Order is already paid'
                }
            });
            return;
        }
        if (order.payment_status !== 'algorand_pending' &&
            order.payment_status !== 'algorand_failed') {
            response.status(INVALID_PAYLOAD);
            response.json({
                error: {
                    status: INVALID_PAYLOAD,
                    message: `Order cannot be paid in status ${order.payment_status}`
                }
            });
            return;
        }
        const asset = assetForCurrency(order.currency);
        if (!asset) {
            response.status(INVALID_PAYLOAD);
            response.json({
                error: {
                    status: INVALID_PAYLOAD,
                    message: `Currency ${order.currency} is not supported for Algorand payments (use ALGO or USDC)`
                }
            });
            return;
        }
        const merchant = await getMerchantAddress();
        const expectedMicro = expectedMicroAmount(Number(order.grand_total), asset);
        const result = await verifyPaymentForOrder({
            txId,
            merchant,
            asset,
            expectedMicro,
            orderId: order.order_id
        });
        if (!result.ok) {
            response.status(INVALID_PAYLOAD);
            response.json({
                error: {
                    status: INVALID_PAYLOAD,
                    code: result.code,
                    message: result.message
                }
            });
            return;
        }
        // Record the payment and flip the status in one transaction, locking the
        // order row so two concurrent verifications cannot both record it.
        connection = await getConnection();
        await startTransaction(connection);
        const { rows } = await connection.query('SELECT "order_id", "payment_status" FROM "order" WHERE "order_id" = $1 FOR UPDATE', [order.order_id]);
        if (rows[0]?.payment_status === 'algorand_paid') {
            await commit(connection);
            response.status(OK);
            response.json({
                data: {
                    order_id: order.uuid,
                    payment_status: 'algorand_paid',
                    message: 'Order is already paid'
                }
            });
            return;
        }
        await connection.query(`INSERT INTO "payment_transaction"
         ("payment_transaction_order_id", "transaction_id", "amount", "transaction_type", "payment_action", "additional_information")
       VALUES ($1, $2, $3, 'online', 'capture', $4)
       ON CONFLICT ("transaction_id", "payment_transaction_order_id") DO NOTHING`, [
            order.order_id,
            txId,
            Number(order.grand_total),
            `Algorand ${asset} tx ${txId} at round ${result.payment.confirmedRound} from ${result.payment.sender}`
        ]);
        await updatePaymentStatus(order.order_id, 'algorand_paid', connection);
        await addOrderActivityLog(order.order_id, `Algorand payment verified: ${result.message} (tx ${txId})`, false, connection);
        await commit(connection);
        response.status(OK);
        response.json({
            data: {
                order_id: order.uuid,
                payment_status: 'algorand_paid',
                tx_id: txId,
                confirmed_round: result.payment.confirmedRound,
                asset: asset,
                amount_micro: result.payment.amount,
                sender: result.payment.sender,
                message: result.message
            }
        });
    }
    catch (e) {
        if (connection) {
            try {
                await rollback(connection);
            }
            catch (rollbackError) {
                error(rollbackError);
            }
        }
        error(e);
        response.status(INTERNAL_SERVER_ERROR);
        response.json({
            error: {
                status: INTERNAL_SERVER_ERROR,
                message: 'Could not verify the Algorand payment'
            }
        });
    }
    finally {
        if (connection) {
            connection.release();
        }
        next();
    }
};
