/* Pera signs the server's exact UTF-8 challenge; the bearer stays in this tab.
   Also drives wallet account lookups and ALGO payments (build -> sign -> broadcast). */
(function () {
  'use strict';
  var key = 'jolt.account.token', wallet;
  function token() { return window.sessionStorage.getItem(key); }
  async function request(path, method, body, authenticated) {
    var headers = {};
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (authenticated && token()) headers.Authorization = 'Bearer ' + token();
    var response = await fetch(path, { method: method, headers: headers, body: body === undefined ? undefined : JSON.stringify(body), cache: 'no-store', credentials: 'same-origin' });
    var result = await response.json().catch(function () { return {}; });
    if (!response.ok) { var error = new Error(result.error || 'Account request failed.'); error.status = response.status; throw error; }
    return result;
  }
  function b64ToBytes(b64) { return Uint8Array.from(atob(b64), function (c) { return c.charCodeAt(0); }); }
  function bytesToB64(bytes) { return btoa(Array.from(bytes, function (b) { return String.fromCharCode(b); }).join('')); }
  async function getSession() {
    if (!token()) return null;
    try { return await request('/v1/me', 'GET', undefined, true); }
    catch (error) { if (error.status === 401) { window.sessionStorage.removeItem(key); return null; } throw error; }
  }
  async function connect() {
    if (!window.PeraConnect || !window.PeraConnect.PeraWalletConnect) throw new Error('Pera Connect did not load. Refresh and try again.');
    wallet = new window.PeraConnect.PeraWalletConnect({ chainId: 416001 });
    try {
      var accounts = await wallet.connect(), address = accounts && accounts[0];
      if (!address) throw new Error('Pera did not return an account.');
      var challenge = await request('/v1/auth/algorand/challenge', 'POST', { address: address });
      var signed = await wallet.signData([{ data: new TextEncoder().encode(challenge.message), message: 'Sign in to datom.maps' }], address, false);
      var signature = signed && signed[0];
      if (!signature || signature.length !== 64) throw new Error('Pera did not return a valid signature.');
      var binary = Array.from(signature, function (b) { return String.fromCharCode(b); }).join('');
      var result = await request('/v1/auth/algorand/verify', 'POST', { address: address, challenge: challenge.challenge, signature: btoa(binary) });
      if (!result.token || result.address !== address) throw new Error('Invalid authentication response.');
      window.sessionStorage.setItem(key, result.token);
      return await getSession();
    } catch (error) { if (wallet) { try { await wallet.disconnect(); } catch (_) {} wallet = null; } throw error; }
  }
  async function disconnect() {
    if (token()) {
      try { await request('/v1/logout', 'POST', undefined, true); }
      catch (error) { if (error.status !== 401) throw error; }
      window.sessionStorage.removeItem(key);
    }
    if (wallet) { try { await wallet.disconnect(); } catch (_) {} wallet = null; }
  }
  async function updateProfile(name) { return request('/v1/me', 'PATCH', { name: name }, true); }
  async function walletAccount() { return request('/v1/wallet/account', 'GET', undefined, true); }
  async function buildPayment(to, amount, note) { return request('/v1/wallet/build-payment', 'POST', { to: to, amount: amount, note: note || undefined }, true); }
  async function broadcast(signed) { return request('/v1/wallet/broadcast', 'POST', { signed: signed }, true); }
  async function sendPayment(to, amount, note) {
    var session = await getSession();
    if (!session || !session.address) throw new Error('Sign in to send ALGO.');
    var build = await buildPayment(to, amount, note);
    if (!window.algosdk || typeof window.algosdk.decodeUnsignedTransaction !== 'function') throw new Error('Transaction builder did not load.');
    var txn = window.algosdk.decodeUnsignedTransaction(b64ToBytes(build.unsigned));
    if (!wallet) throw new Error('Reconnect your Pera wallet to sign.');
    var signed;
    try {
      signed = await wallet.signTransaction([[{ txn: txn, signers: [session.address] }]], session.address);
    } catch (error) {
      throw new Error('Pera rejected the transaction. ' + (error && error.message ? error.message : ''));
    }
    var blob = signed && signed[0];
    if (!blob || !blob.length) throw new Error('Pera returned no signed transaction.');
    return broadcast(bytesToB64(blob));
  }
  window.JoltAccount = { getSession: getSession, connect: connect, disconnect: disconnect, updateProfile: updateProfile, walletAccount: walletAccount, buildPayment: buildPayment, broadcast: broadcast, sendPayment: sendPayment };
})();
