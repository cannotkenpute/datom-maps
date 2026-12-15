import { Button } from '@components/common/ui/Button.js';
import { toast } from '@components/common/ui/Sonner.js';
import {
  useCheckout,
  useCheckoutDispatch
} from '@components/frontStore/checkout/CheckoutContext.js';
import { _ } from '@evershop/evershop/lib/locale/translate/_';
import React, { useEffect, useState } from 'react';

interface AlgorandMethodProps {
  setting: {
    algorandDisplayName: string;
    algorandMerchantAddress: string;
    algorandNetwork: string;
    algorandUsdcAssetId: string;
  };
  cart: {
    grandTotal: {
      value: number;
    };
    currency: string;
  };
  verifyApi: string;
}

const PERA_SDK_URL =
  'https://esm.sh/@perawallet/connect@1.10.2?bundle';
const ALGOSDK_URL = 'https://esm.sh/algosdk@2.9.0?bundle';
const USDC_DEFAULT_ASSET_ID = 31566704;

/** Micro units: ALGO and USDC on Algorand both use 6 decimals. */
function toMicro(amount: number): number {
  return Math.round(Number(amount) * 1_000_000);
}

interface PeraModule {
  PeraWalletConnect: new (opts?: Record<string, unknown>) => any;
}

/**
 * Algorand checkout — the shopper pays the merchant's address directly from
 * Pera Wallet (or any WalletConnect v1 Algorand wallet) in ALGO or USDC,
 * then the transaction id is posted to /algorand/verify which checks it
 * against the Algorand indexer and marks the order `algorand_paid`.
 */
export default function AlgorandMethod({
  setting,
  cart: { grandTotal, currency },
  verifyApi
}: AlgorandMethodProps) {
  const { registerPaymentComponent, checkout } = useCheckoutDispatch();
  const { loadingStates, orderPlaced, orderId, checkoutSuccessUrl } =
    useCheckout();

  const [busy, setBusy] = useState(false);
  const [accounts, setAccounts] = useState<string[]>([]);
  const [txId, setTxId] = useState('');
  const [verifyState, setVerifyState] = useState<
    'idle' | 'verifying' | 'verified' | 'failed'
  >('idle');
  const [message, setMessage] = useState('');

  const asset = (currency || '').toUpperCase() === 'USDC' ? 'USDC' : 'ALGO';
  const amountMicro = toMicro(grandTotal?.value ?? 0);
  const merchant = setting.algorandMerchantAddress || '';
  const display = `${(grandTotal?.value ?? 0).toFixed(6)} ${asset}`;

  useEffect(() => {
    registerPaymentComponent('algorand', {
      nameRenderer: () => (
        <div className="flex items-center justify-between w-full">
          <span>{setting.algorandDisplayName || 'Algorand (ALGO / USDC)'}</span>
          <span className="text-xs font-mono text-muted-foreground">
            {asset}
          </span>
        </div>
      ),
      formRenderer: () => (
        <div className="py-3 text-sm">
          <div className="mb-2">
            {_('Send')}{' '}
            <strong className="font-mono">{display}</strong> to the merchant's
            Algorand address from Pera Wallet. The payment is verified
            on-chain — no card is ever charged.
          </div>
          <div className="mb-2 break-all font-mono text-xs rounded border border-border p-2 bg-muted/40">
            {merchant || _('Merchant address is not configured')}
          </div>
          <div className="text-muted-foreground">
            {_('Amount due:')} {display}
          </div>
        </div>
      ),
      checkoutButtonRenderer: () => {
        const placeOrder = async (e: React.MouseEvent) => {
          e.preventDefault();
          try {
            await checkout();
          } catch (error) {
            toast.error(
              error instanceof Error
                ? error.message
                : _('Failed to place order')
            );
          }
        };

        // Step 2 — after the order exists: pay + verify.
        const pay = async (e: React.MouseEvent) => {
          e.preventDefault();
          if (!merchant) {
            toast.error(_('Merchant Algorand address is not configured'));
            return;
          }
          setBusy(true);
          setMessage('');
          try {
            const peraMod = (await import(
              /* @vite-ignore */ PERA_SDK_URL
            )) as PeraModule;
            const algoMod: any = await import(
              /* @vite-ignore */ ALGOSDK_URL
            );
            const algosdk = algoMod.default || algoMod;
            const pera = new peraMod.PeraWalletConnect({
              chainId: 416001,
              shouldShowSignTxnToast: true
            });
            let accts = await pera.reconnectSession().catch(() => []);
            if (!accts || accts.length === 0) {
              (window as any).__evershopPera = pera;
              accts = await pera.connect();
            }
            setAccounts(accts || []);
            const sender = accts[0];
            if (!sender) {
              throw new Error('No account');
            }
            const client = new algosdk.Algodv2('', 'https://mainnet-api.algonode.cloud', '');
            const params = await client.getTransactionParams().do();
            const assetId =
              asset === 'USDC'
                ? Number(setting.algorandUsdcAssetId || USDC_DEFAULT_ASSET_ID)
                : 0;
            const txn =
              asset === 'USDC'
                ? algosdk.makeAssetTransferTxnWithSuggestedParamsFromObject({
                    from: sender,
                    to: merchant,
                    amount: amountMicro,
                    assetIndex: assetId,
                    suggestedParams: params
                  })
                : algosdk.makePaymentTxnWithSuggestedParamsFromObject({
                    from: sender,
                    to: merchant,
                    amount: amountMicro,
                    suggestedParams: params
                  });
            const signed = await pera.signTransaction([[{ txn, signers: [sender] }]]);
            const raw = signed[0];
            const sent = await client.sendRawTransaction(raw).do();
            const id: string = sent?.txId || sent?.txid || txn.txID();
            setTxId(id);
            setVerifyState('verifying');
            await verify(id);
          } catch (error: any) {
            if (
              error?.message &&
              /cancel|close|reject/i.test(String(error.message)) === false
            ) {
              toast.error(error.message);
            }
            setVerifyState('idle');
          } finally {
            setBusy(false);
          }
        };

        const verify = async (id: string) => {
          setVerifyState('verifying');
          for (let attempt = 0; attempt < 10; attempt += 1) {
            try {
              const res = await fetch(verifyApi, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ order_id: orderId, tx_id: id })
              });
              const json = await res.json();
              if (res.ok && json?.data?.payment_status === 'algorand_paid') {
                setVerifyState('verified');
                setMessage(json.data.message || 'Payment verified');
                toast.success(_('Payment verified on-chain'));
                window.location.href = `${checkoutSuccessUrl}/${orderId}`;
                return;
              }
              const code = json?.error?.code;
              if (code && code !== 'TX_NOT_FOUND' && code !== 'TX_UNCONFIRMED') {
                setVerifyState('failed');
                setMessage(json.error.message);
                toast.error(json.error.message);
                return;
              }
              setMessage(json?.error?.message || 'Waiting for confirmation…');
            } catch (e) {
              setMessage('Waiting for confirmations…');
            }
            await new Promise((r) => setTimeout(r, 4000));
          }
          setVerifyState('failed');
          setMessage(
            _('Transaction was not confirmed in time. Check your wallet activity and verify again.')
          );
        };

        if (!orderPlaced) {
          return (
            <Button
              variant={'default'}
              size={'xl'}
              type="button"
              onClick={placeOrder}
              disabled={loadingStates.placingOrder}
              className="w-full"
            >
              {loadingStates.placingOrder
                ? _('Placing Order...')
                : _('Place Order & Pay with Algorand')}
            </Button>
          );
        }

        return (
          <div className="space-y-3">
            <Button
              variant={'default'}
              size={'xl'}
              type="button"
              onClick={pay}
              disabled={busy || verifyState === 'verifying'}
              className="w-full"
            >
              {busy || verifyState === 'verifying'
                ? _('Waiting for wallet…')
                : verifyState === 'verified'
                  ? _('Paid ✓')
                  : _('Pay {{amount}} with Pera Wallet', {
                      amount: display
                    })}
            </Button>
            <div className="text-xs text-muted-foreground">
              {message}
              {txId ? ` · tx ${txId.slice(0, 12)}…` : ''}
            </div>
          </div>
        );
      }
    });
  }, [
    registerPaymentComponent,
    setting.algorandDisplayName,
    setting.algorandMerchantAddress,
    setting.algorandUsdcAssetId,
    currency,
    grandTotal?.value,
    verifyApi,
    orderPlaced,
    orderId,
    checkoutSuccessUrl,
    busy,
    verifyState,
    txId,
    message,
    asset
  ]);

  return null;
}

export const layout = {
  areaId: 'checkoutFormAfter',
  sortOrder: 12
};

export const query = `
  query Query {
    setting {
      algorandDisplayName
      algorandMerchantAddress
      algorandNetwork
      algorandUsdcAssetId
    }
    cart: myCart {
      grandTotal {
        value
      }
      currency
    }
    verifyApi: url(routeId: "algorandVerify")
  }
`;
