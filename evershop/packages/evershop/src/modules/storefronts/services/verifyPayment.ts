/**
 * Algorand payment verification (indexer) — shared with the storefronts
 * order flow. Ported from modules/algorand/services/verifyPayment.ts but
 * WITHOUT any SQL: the replay guard lives in the datom store (`tx:<txid>`).
 *
 * Checks that the tx (from https://mainnet-idx.algonode.cloud or
 * ALGORAND_INDEXER_URL):
 *   1. exists and is confirmed (confirmed-round > 0),
 *   2. is a pay (ALGO) or axfer (ASA) transfer,
 *   3. receiver == order pay_to (storefront merchant wallet),
 *   4. asset-id matches the order's pay_asset (0 ALGO, 31566704 USDC,
 *      3804567837 ATLS),
 *   5. amount >= order total in micro units,
 *   6. not already used by another order.
 */
export const ALGO_ASSET_ID = 0;
export const USDC_ASSET_ID = 31566704;
export const ATLS_ASSET_ID = 3804567837;

export interface IndexedPayment {
  id: string;
  confirmedRound: number;
  sender: string;
  receiver: string;
  assetId: number;
  amount: number; // micro units
  note?: string;
}

interface IndexerTxn {
  id: string;
  'confirmed-round'?: number;
  'tx-type'?: string;
  sender?: string;
  'payment-transaction'?: { receiver?: string; amount?: number };
  'asset-transfer-transaction'?: { receiver?: string; amount?: number; 'asset-id'?: number };
  note?: string;
}

function indexerBaseUrl(): string {
  return process.env.ALGORAND_INDEXER_URL || 'https://mainnet-idx.algonode.cloud';
}

export async function fetchIndexedPayment(txId: string): Promise<IndexedPayment | null> {
  let res: Response;
  try {
    res = await fetch(`${indexerBaseUrl()}/v2/transactions/${encodeURIComponent(txId)}`, {
      headers: { Accept: 'application/json' }
    });
  } catch (e) {
    return null;
  }
  if (!res.ok) return null;
  let txn: IndexerTxn;
  try {
    txn = (await res.json()) as IndexerTxn;
  } catch (e) {
    return null;
  }
  if (!txn || !txn.id) return null;
  if (txn['tx-type'] === 'pay' && txn['payment-transaction']) {
    const p = txn['payment-transaction'];
    return {
      id: txn.id,
      confirmedRound: txn['confirmed-round'] || 0,
      sender: txn.sender || '',
      receiver: p.receiver || '',
      assetId: ALGO_ASSET_ID,
      amount: Number(p.amount || 0),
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
      note: txn.note
    };
  }
  return null;
}

export type VerifyResult =
  | { ok: true; payment: IndexedPayment; message: string }
  | { ok: false; code: string; message: string };

export async function verifyPaymentForOrder(params: {
  txId: string;
  merchant: string;
  assetId: number;
  expectedMicro: number;
  txUsedByOtherOrder?: (txId: string) => Promise<boolean>;
}): Promise<VerifyResult> {
  const { txId, merchant, assetId, expectedMicro, txUsedByOtherOrder } = params;
  if (!txId || !/^[A-Z2-7]{52}$/.test(txId)) {
    return { ok: false, code: 'INVALID_TX_ID', message: 'Invalid transaction id' };
  }
  if (!merchant) {
    return { ok: false, code: 'NO_MERCHANT', message: 'Merchant Algorand address is not configured' };
  }
  const payment = await fetchIndexedPayment(txId);
  if (!payment) {
    return { ok: false, code: 'TX_NOT_FOUND', message: 'Transaction not found or not yet confirmed' };
  }
  if (!payment.confirmedRound) {
    return { ok: false, code: 'TX_UNCONFIRMED', message: 'Transaction is not confirmed yet' };
  }
  if (payment.receiver !== merchant) {
    return { ok: false, code: 'WRONG_RECEIVER', message: 'Transaction was not sent to the merchant address' };
  }
  if (payment.assetId !== assetId) {
    return { ok: false, code: 'WRONG_ASSET', message: 'Transaction asset does not match the order asset' };
  }
  if (payment.amount < expectedMicro) {
    return { ok: false, code: 'UNDERPAID', message: 'Transaction amount is less than the order total' };
  }
  if (txUsedByOtherOrder && (await txUsedByOtherOrder(txId))) {
    return { ok: false, code: 'TX_ALREADY_USED', message: 'Transaction was already used for another order' };
  }
  return {
    ok: true,
    payment,
    message: `Verified ${payment.amount / 1_000_000} ${assetId === 0 ? 'ALGO' : `asset ${assetId}`} at round ${payment.confirmedRound}`
  };
}

function txnToPayment(txn: IndexerTxn): IndexedPayment | null {
  if (!txn || !txn.id) return null;
  if (txn['tx-type'] === 'pay' && txn['payment-transaction']) {
    const p = txn['payment-transaction'];
    return {
      id: txn.id,
      confirmedRound: txn['confirmed-round'] || 0,
      sender: txn.sender || '',
      receiver: p.receiver || '',
      assetId: ALGO_ASSET_ID,
      amount: Number(p.amount || 0),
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
      note: txn.note
    };
  }
  return null;
}

/**
 * QR direct-pay: find a confirmed payment to `merchant` carrying `notePrefix`
 * in the note (the order id) — the shopper scanned the order QR and paid
 * with any wallet. Queries the indexer's account-transactions endpoint with
 * note-prefix. Returns the newest matching payment, or null.
 */
export async function findPaymentByNote(params: {
  merchant: string;
  notePrefix: string;
  assetId: number;
  expectedMicro: number;
}): Promise<IndexedPayment | null> {
  const { merchant, notePrefix, assetId, expectedMicro } = params;
  if (!merchant || !notePrefix) return null;
  const b64 = Buffer.from(notePrefix, 'utf8').toString('base64').replace(/=+$/, '');
  const qs = new URLSearchParams({
    'note-prefix': b64,
    limit: '20'
  });
  if (assetId !== ALGO_ASSET_ID) {
    qs.set('tx-type', 'axfer');
    qs.set('asset-id', String(assetId));
  } else {
    qs.set('tx-type', 'pay');
  }
  let res: Response;
  try {
    res = await fetch(`${indexerBaseUrl()}/v2/accounts/${encodeURIComponent(merchant)}/transactions?${qs.toString()}`, {
      headers: { Accept: 'application/json' }
    });
  } catch (e) {
    return null;
  }
  if (!res.ok) return null;
  let body: { transactions?: IndexerTxn[] };
  try {
    body = (await res.json()) as { transactions?: IndexerTxn[] };
  } catch (e) {
    return null;
  }
  const txns = Array.isArray(body?.transactions) ? body.transactions : [];
  for (const t of txns) {
    const p = txnToPayment(t);
    if (!p) continue;
    if (!p.confirmedRound) continue;
    if (p.receiver !== merchant) continue;
    if (p.assetId !== assetId) continue;
    if (p.amount < expectedMicro) continue;
    return p;
  }
  return null;
}

export function receiptBaseAmount(total: number): number {
  return Math.round(Number(total) * 1_000_000);
}
