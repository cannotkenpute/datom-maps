import { InputField } from '@components/common/form/InputField.js';
import { ToggleField } from '@components/common/form/ToggleField.js';
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle
} from '@components/common/ui/Card.js';
import { _ } from '@evershop/evershop/lib/locale/translate/_';
import React from 'react';

interface AlgorandPaymentProps {
  setting: {
    algorandPaymentStatus: true | false | 0 | 1;
    algorandDisplayName: string;
    algorandMerchantAddress: string;
    algorandNetwork: string;
    algorandUsdcAssetId: string;
  };
}

export default function AlgorandPayment({
  setting: {
    algorandPaymentStatus,
    algorandDisplayName,
    algorandMerchantAddress,
    algorandNetwork,
    algorandUsdcAssetId
  }
}: AlgorandPaymentProps) {
  return (
    <Card>
      <CardHeader>
        <CardTitle>{_('Algorand Payment (ALGO / USDC)')}</CardTitle>
        <CardDescription>
          {_(
            'Accept ALGO and USDC directly to your own Algorand wallet. No card processor, no Stripe — shoppers pay from Pera Wallet and the transaction is verified on-chain.'
          )}
        </CardDescription>
      </CardHeader>
      <CardContent>
        <div className="grid grid-cols-3 gap-5">
          <div className="col-span-1 items-center flex">
            <h4>{_('Enable?')}</h4>
          </div>
          <div className="col-span-2 flex justify-start">
            <ToggleField
              name="algorandPaymentStatus"
              defaultValue={algorandPaymentStatus}
              trueValue={1}
              falseValue={0}
            />
          </div>
        </div>
      </CardContent>
      <CardContent className="pt-4 border-t border-border">
        <div className="grid grid-cols-3 gap-5">
          <div className="col-span-1 items-center flex">
            <h4>{_('Display Name')}</h4>
          </div>
          <div className="col-span-2">
            <InputField
              name="algorandDisplayName"
              placeholder={_('Algorand (ALGO / USDC)')}
              defaultValue={algorandDisplayName}
            />
          </div>
        </div>
      </CardContent>
      <CardContent className="pt-4 border-t border-border">
        <div className="grid grid-cols-3 gap-5">
          <div className="col-span-1 items-center flex">
            <h4>{_('Merchant Address')}</h4>
          </div>
          <div className="col-span-2">
            <InputField
              name="algorandMerchantAddress"
              placeholder={_('Your 58-character Algorand address')}
              defaultValue={algorandMerchantAddress}
            />
          </div>
        </div>
      </CardContent>
      <CardContent className="pt-4 border-t border-border">
        <div className="grid grid-cols-3 gap-5">
          <div className="col-span-1 items-center flex">
            <h4>{_('Network')}</h4>
          </div>
          <div className="col-span-2">
            <InputField
              name="algorandNetwork"
              placeholder={_('mainnet')}
              defaultValue={algorandNetwork || 'mainnet'}
            />
          </div>
        </div>
      </CardContent>
      <CardContent className="pt-4 border-t border-border">
        <div className="grid grid-cols-3 gap-5">
          <div className="col-span-1 items-center flex">
            <h4>{_('USDC Asset ID')}</h4>
          </div>
          <div className="col-span-2">
            <InputField
              name="algorandUsdcAssetId"
              placeholder={_('31566704')}
              defaultValue={algorandUsdcAssetId || '31566704'}
            />
          </div>
        </div>
      </CardContent>
    </Card>
  );
}

export const layout = {
  areaId: 'paymentSetting',
  sortOrder: 25
};

export const query = `
  query Query {
    setting {
      algorandPaymentStatus
      algorandDisplayName
      algorandMerchantAddress
      algorandNetwork
      algorandUsdcAssetId
    }
  }
`;
