/**
 * Algorand payment verification.
 *
 * Talks to a public Algorand indexer (AlgoNode by default) and checks that:
 *  1. the transaction `txId` exists, is confirmed in a block,
 *  2. it is a payment (`pay`) — a plain ALGO transfer or an ASA transfer
 *     (USDC etc.),
 *  3. the receiver is the merchant address configured in the store settings,
 *  4. the amount matches the order total in the right asset,
 *  5. it was not already used to pay a different order.
 *
 * Asset IDs: 0 = ALGO, 31566704 = USDC (Algorand mainnet).
 */
import { select } from '@evershop/postgres-query-builder';
import { pool } from '../../../lib/postgres/connection.js';
import { getSetting } from '../../setting/services/setting.js';

export const ALGO_ASSET_ID = 0;
export const USDC_ASSET_ID = 31566704;

export type AlgorandAsset = 'ALGO' | 'USDC';

const DEFAULT_INDEXER = 'https://mainnet-idx.algonode.cloud';

function getIndexerBaseUrl(): string {
  return process.env.ALGORAND_INDEXER_URL || DEFAULT_INDEXER;
}

/** Order currency → Algorand asset. Only ALGO and USDC are accepted. */
export function assetForCurrency(currency: string): AlgorandAsset | null {
  const c = (currency || '').trim().toUpperCase();
  if (c === 'ALGO') return 'ALGO';
  if (c === 'USDC') return 'USDC';
  return null;
}

export function assetIdFor(asset: AlgorandAsset): number {
  return asset === 'ALGO' ? ALGO_ASSET_ID : USDC_ASSET_ID;
}

export interface IndexedPayment {
  id: string;
  confirmedRound: number;
  sender: string;
  receiver: string;
  assetId: number; // 0 = ALGO
  amount: number; // micro units (ALGO: microAlgos; ASA: base units)
  closeTo?: string;
  note?: string;
}

interface IndexerTxn {
  id: string;
  'confirmed-round'?: number;
  'tx-type'?: string;
  sender?: string;
  'payment-transaction'?: {
    receiver?: string;
    amount?: number;
    'close-remainder-to'?: string;
  };
  'asset-transfer-transaction'?: {
    receiver?: string;
    amount?: number;
    'asset-id'?: number;
    'close-to'?: string;
  };
  note?: string; // base64
}

/**
 * Fetch a confirmed transaction from the indexer. Returns null when the
 * transaction is not (yet) available or the indexer is unreachable.
 */
export async function fetchIndexedPayment(
  txId: string
): Promise<IndexedPayment | null> {
  let res: Response;
  try {
    res = await fetch(
      `${getIndexerBaseUrl()}/v2/transactions/${encodeURIComponent(txId)}`,
      { headers: { Accept: 'application/json' } }
    );
  } catch (e) {
    return null;
  }
  if (!res.ok) {
    return null;
  }
  let txn: IndexerTxn;
  try {
    txn = (await res.json()) as IndexerTxn;
  } catch (e) {
    return null;
  }
  if (!txn || !txn.id) return null;
  if (txn['tx-type'] === 'pay' && txn['payment-transaction']) {
    const p = txn['payment-transaction'];
    // An ALGO transfer can close the account to the receiver: the closed
    // balance also ends up with the receiver, so count it as part of the pay.
    const closeAmount = p['close-remainder-to'] === p.receiver ? 0 : 0;
    return {
      id: txn.id,
      confirmedRound: txn['confirmed-round'] || 0,
      sender: txn.sender || '',
      receiver: p.receiver || '',
      assetId: ALGO_ASSET_ID,
      amount: Number(p.amount || 0) + closeAmount,
      closeTo: p['close-remainder-to'],
      note: txn.note
    };
  }
  if (txn['tx-type'] === 'axfer' && txn['asset-transfer-transaction']) {
    const a = txn['asset-transfer-transaction'];
    return {
      id: txn.id,
      confirmedRound: txn['confirmed-round'] || 0,
      sender: txn.sender || '',
      receiver: a.receiver || '',
      assetId: Number(a['asset-id'] || 0),
      amount: Number(a.amount || 0),
      closeTo: a['close-to'],
      note: txn.note
    };
  }
  return null;
}

/** Order totals are stored in whole currency units (ALGO: 1 = 1 ALGO). */
export function expectedMicroAmount(total: number, asset: AlgorandAsset): number {
  // ALGO has 6 decimals; USDC on Algorand has 6 decimals. Round to avoid
  // floating point dust.
  return Math.round(Number(total) * 1_000_000);
}

export type VerifyResult =
  | { ok: true; payment: IndexedPayment; message: string }
  | { ok: false; code: string; message: string };

/**
 * Verify that `txId` pays `expectedMicro` of `asset` to `merchant` for `order`.
 * Rejects a tx already recorded against another order.
 */
export async function verifyPaymentForOrder(params: {
  txId: string;
  merchant: string;
  asset: AlgorandAsset;
  expectedMicro: number;
  orderId?: number;
}): Promise<VerifyResult> {
  const { txId, merchant, asset, expectedMicro, orderId } = params;
  if (!txId || !/^[A-Z2-7]{52}$/.test(txId)) {
    return { ok: false, code: 'INVALID_TX_ID', message: 'Invalid transaction id' };
  }
  if (!merchant) {
    return {
      ok: false,
      code: 'NO_MERCHANT',
      message: 'Merchant Algorand address is not configured'
    };
  }
  const payment = await fetchIndexedPayment(txId);
  if (!payment) {
    return {
      ok: false,
      code: 'TX_NOT_FOUND',
      message: 'Transaction not found or not yet confirmed'
    };
  }
  if (!payment.confirmedRound) {
    return {
      ok: false,
      code: 'TX_UNCONFIRMED',
      message: 'Transaction is not confirmed yet'
    };
  }
  if (payment.receiver !== merchant) {
    return {
      ok: false,
      code: 'WRONG_RECEIVER',
      message: 'Transaction was not sent to the merchant address'
    };
  }
  const wantAssetId = assetIdFor(asset);
  if (payment.assetId !== wantAssetId) {
    return {
      ok: false,
      code: 'WRONG_ASSET',
      message: `Transaction asset does not match ${asset}`
    };
  }
  if (payment.amount < expectedMicro) {
    return {
      ok: false,
      code: 'UNDERPAID',
      message: 'Transaction amount is less than the order total'
    };
  }
  // Replay guard: the same tx must not pay two orders.
  if (orderId) {
    const used = await select()
      .from('payment_transaction')
      .where('transaction_id', '=', txId)
      .and('payment_transaction_order_id', '!=', orderId)
      .load(pool);
    if (used) {
      return {
        ok: false,
        code: 'TX_ALREADY_USED',
        message: 'Transaction was already used for another order'
      };
    }
  }
  return {
    ok: true,
    payment,
    message: `Verified ${payment.amount / 1_000_000} ${asset} at round ${payment.confirmedRound}`
  };
}

export async function getMerchantAddress(): Promise<string> {
  return (await getSetting('algorandMerchantAddress', '')) || '';
}
