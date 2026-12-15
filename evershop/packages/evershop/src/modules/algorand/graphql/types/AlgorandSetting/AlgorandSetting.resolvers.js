import { getConfig } from '../../../../../lib/util/getConfig.js';

function settingValue(setting, name, fallback) {
  const row = setting.find((s) => s.name === name);
  return row ? row.value : fallback;
}

export default {
  Setting: {
    algorandPaymentStatus: (setting) => {
      const algoConfig = getConfig('system.algorand', {});
      if (algoConfig.status) {
        return algoConfig.status;
      }
      const value = settingValue(setting, 'algorandPaymentStatus', 0);
      return parseInt(value, 10) || 0;
    },
    algorandDisplayName: (setting) =>
      settingValue(setting, 'algorandDisplayName', 'Algorand (ALGO / USDC)'),
    algorandMerchantAddress: (setting) => {
      const algoConfig = getConfig('system.algorand', {});
      if (algoConfig.merchantAddress) {
        return algoConfig.merchantAddress;
      }
      return settingValue(setting, 'algorandMerchantAddress', '');
    },
    algorandNetwork: (setting) => {
      const algoConfig = getConfig('system.algorand', {});
      if (algoConfig.network) {
        return algoConfig.network;
      }
      return settingValue(setting, 'algorandNetwork', 'mainnet');
    },
    algorandUsdcAssetId: (setting) => {
      const algoConfig = getConfig('system.algorand', {});
      if (algoConfig.usdcAssetId) {
        return String(algoConfig.usdcAssetId);
      }
      return settingValue(setting, 'algorandUsdcAssetId', '31566704');
    }
  }
};
