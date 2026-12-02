/* Wallet view inside #jolt-account-panel: QR code, ALGO balance, recent
   transactions, QR scanning, and an ALGO send flow (build -> Pera sign ->
   broadcast via JoltAccount). */
(function () {
  'use strict';

  var root, qrBox, addrEl, balanceEl, txList, scanBtn, sendBtn, sendForm, toInput, amountInput, noteInput, sendSubmit, sendStatus, resultEl;
  var overlay, videoEl, scanStatus, canvasEl, stream = null, scanTimer = null, scanning = false;
  var currentAddress = null, loadedAddress = null;

  function parseAddress(text) {
    if (!text) return null;
    var m = String(text).match(/[A-Z2-7]{58}/);
    return m ? m[0] : null;
  }

  function relativeTime(iso) {
    if (!iso) return '';
    var then = Date.parse(iso);
    if (isNaN(then)) return '';
    var diff = Math.max(0, (Date.now() - then) / 1000);
    if (diff < 60) return 'just now';
    if (diff < 3600) return Math.floor(diff / 60) + 'm ago';
    if (diff < 86400) return Math.floor(diff / 3600) + 'h ago';
    return Math.floor(diff / 86400) + 'd ago';
  }

  function renderQR(address) {
    if (typeof qrcode !== 'function') { qrBox.textContent = 'QR unavailable'; return; }
    try {
      var qr = qrcode(0, 'M');
      qr.addData(address);
      qr.make();
      qrBox.innerHTML = qr.createSvgTag({ cellSize: 4, margin: 12, scalable: true, alt: 'Algorand address QR code' });
    } catch (e) { qrBox.textContent = 'QR unavailable'; }
  }

  function renderTransactions(address, transactions) {
    txList.innerHTML = '';
    if (!transactions || !transactions.length) {
      var empty = document.createElement('li'); empty.className = 'ja-tx-empty'; empty.textContent = 'No recent transactions.';
      txList.appendChild(empty); return;
    }
    transactions.forEach(function (tx) {
      var li = document.createElement('li'); li.className = 'ja-tx';
      var direction = tx.sender === address ? 'Sent' : (tx.receiver === address ? 'Received' : tx.type);
      var arrow = tx.sender === address ? '−' : '+';
      var amountText = tx.type === 'pay' ? arrow + (Number(tx.amount || 0).toFixed(4)) + ' ALGO' : '';
      var head = document.createElement('div'); head.className = 'ja-tx-head';
      var type = document.createElement('span'); type.textContent = direction;
      var time = document.createElement('span'); time.className = 'ja-tx-time'; time.textContent = relativeTime(tx.timestamp_iso);
      head.append(type, time);
      var amount = document.createElement('div'); amount.className = 'ja-tx-amount'; amount.textContent = amountText || ('[' + tx.type + ']');
      li.append(head, amount);
      txList.appendChild(li);
    });
  }

  async function load(address) {
    loadedAddress = address;
    renderQR(address);
    balanceEl.textContent = 'Loading balance…';
    txList.innerHTML = '';
    var api = window.JoltAccount;
    if (!api || typeof api.walletAccount !== 'function') { balanceEl.textContent = 'Wallet view unavailable.'; return; }
    try {
      var data = await api.walletAccount();
      if (currentAddress !== address) return; // panel switched while loading
      balanceEl.textContent = Number(data.balance).toFixed(4) + ' ALGO';
      renderTransactions(address, data.transactions || []);
      if (data.warnings) console.warn('Wallet account warnings:', data.warnings);
    } catch (e) {
      if (currentAddress !== address) return;
      balanceEl.textContent = 'Could not load wallet.';
      renderTransactions(address, []);
      console.error(e);
    }
  }

  function show(address) {
    currentAddress = address;
    root.hidden = false;
    addrEl.textContent = address;
    if (loadedAddress !== address) load(address);
  }

  function hide() {
    currentAddress = null;
    root.hidden = true;
    stopScan();
  }

  function stopScan() {
    scanning = false;
    if (scanTimer) { clearInterval(scanTimer); scanTimer = null; }
    if (stream) { stream.getTracks().forEach(function (t) { t.stop(); }); stream = null; }
    if (videoEl) videoEl.srcObject = null;
    if (overlay && overlay.open) overlay.close();
  }

  function onScanResult(text) {
    var address = parseAddress(text);
    if (!address) { scanStatus.textContent = 'No Algorand address found in QR.'; return; }
    stopScan();
    toInput.value = address;
    sendForm.hidden = false;
    amountInput.focus();
  }

  async function startScanner() {
    overlay.showModal();
    scanStatus.textContent = 'Starting camera…';
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) { scanStatus.textContent = 'Camera not available in this browser.'; return; }
    try {
      stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment' } });
      videoEl.srcObject = stream;
      await videoEl.play();
      if (window.BarcodeDetector) return scanWithBarcodeDetector();
      if (window.jsQR) return scanWithJsQR();
      scanStatus.textContent = 'QR scanning not supported in this browser.';
    } catch (e) {
      scanStatus.textContent = 'Camera unavailable: ' + (e && e.name === 'NotAllowedError' ? 'permission denied.' : (e && e.message ? e.message : 'error'));
    }
  }

  function scanWithBarcodeDetector() {
    var detector = new window.BarcodeDetector({ formats: ['qr_code'] });
    scanStatus.textContent = 'Point at an Algorand address QR…';
    scanning = true;
    (function tick() {
      if (!scanning) return;
      detector.detect(videoEl).then(function (codes) {
        if (!scanning) return;
        if (codes && codes.length) { scanning = false; onScanResult(codes[0].rawValue); return; }
        requestAnimationFrame(tick);
      }).catch(function () { if (scanning) requestAnimationFrame(tick); });
    })();
  }

  function scanWithJsQR() {
    var canvas = canvasEl;
    var ctx = canvas.getContext('2d');
    scanStatus.textContent = 'Point at an Algorand address QR…';
    scanning = true;
    scanTimer = setInterval(function () {
      if (!scanning || !videoEl.videoWidth) return;
      canvas.width = videoEl.videoWidth; canvas.height = videoEl.videoHeight;
      ctx.drawImage(videoEl, 0, 0);
      var imageData = ctx.getImageData(0, 0, canvas.width, canvas.height);
      var code = window.jsQR(imageData.data, canvas.width, canvas.height);
      if (code && code.data) { onScanResult(code.data); }
    }, 250);
  }

  function init(panel) {
    root = document.createElement('section'); root.className = 'ja-wallet'; root.hidden = true;
    qrBox = document.createElement('div'); qrBox.className = 'ja-wallet-qrbox';
    addrEl = document.createElement('p'); addrEl.className = 'ja-wallet-addr';
    balanceEl = document.createElement('div'); balanceEl.className = 'ja-wallet-balance';
    var txHeading = document.createElement('h3'); txHeading.textContent = 'Recent activity';
    txList = document.createElement('ul'); txList.className = 'ja-wallet-tx';

    scanBtn = document.createElement('button'); scanBtn.type = 'button'; scanBtn.className = 'ja-secondary'; scanBtn.textContent = 'Scan QR code';
    sendBtn = document.createElement('button'); sendBtn.type = 'button'; sendBtn.className = 'ja-primary'; sendBtn.textContent = 'Send ALGO';
    var actions = document.createElement('div'); actions.className = 'ja-wallet-actions'; actions.append(scanBtn, sendBtn);

    sendForm = document.createElement('div'); sendForm.className = 'ja-send-form'; sendForm.hidden = true;
    toInput = document.createElement('input'); toInput.type = 'text'; toInput.placeholder = '58-char Algorand address'; toInput.autocomplete = 'off';
    amountInput = document.createElement('input'); amountInput.type = 'number'; amountInput.min = '0'; amountInput.step = 'any'; amountInput.placeholder = 'Amount (ALGO)'; amountInput.inputMode = 'decimal';
    noteInput = document.createElement('input'); noteInput.type = 'text'; noteInput.maxLength = 200; noteInput.placeholder = 'Note (optional)';
    sendSubmit = document.createElement('button'); sendSubmit.type = 'button'; sendSubmit.className = 'ja-primary'; sendSubmit.textContent = 'Send';
    sendStatus = document.createElement('p'); sendStatus.className = 'ja-status'; sendStatus.setAttribute('role', 'status');
    resultEl = document.createElement('div'); resultEl.className = 'ja-send-result';
    sendForm.append(toInput, amountInput, noteInput, sendSubmit, resultEl, sendStatus);

    root.append(qrBox, addrEl, balanceEl, txHeading, txList, actions, sendForm);

    overlay = document.createElement('dialog'); overlay.className = 'ja-scan';
    var closeBtn = document.createElement('button'); closeBtn.type = 'button'; closeBtn.className = 'ja-scan-close'; closeBtn.setAttribute('aria-label', 'Close scanner'); closeBtn.textContent = '×';
    videoEl = document.createElement('video'); videoEl.setAttribute('autoplay', ''); videoEl.setAttribute('playsinline', '');
    canvasEl = document.createElement('canvas'); canvasEl.hidden = true;
    scanStatus = document.createElement('p'); scanStatus.className = 'ja-scan-status';
    overlay.append(closeBtn, videoEl, canvasEl, scanStatus);

    panel.appendChild(root);
    panel.appendChild(overlay);

    scanBtn.addEventListener('click', startScanner);
    closeBtn.addEventListener('click', stopScan);
    overlay.addEventListener('cancel', stopScan);
    overlay.addEventListener('close', stopScan);
    sendBtn.addEventListener('click', function () { sendForm.hidden = !sendForm.hidden; if (!sendForm.hidden) toInput.focus(); });

    sendSubmit.addEventListener('click', async function () {
      if (!currentAddress) return;
      var to = toInput.value.trim(), amount = amountInput.value.trim(), note = noteInput.value.trim();
      var parsed = parseAddress(to);
      if (!parsed || parsed !== to) { sendStatus.textContent = 'Enter a valid 58-character Algorand address.'; return; }
      if (!(Number(amount) > 0)) { sendStatus.textContent = 'Enter a positive amount in ALGO.'; return; }
      var api = window.JoltAccount;
      if (!api || typeof api.sendPayment !== 'function') { sendStatus.textContent = 'Sending is not available.'; return; }
      sendSubmit.disabled = true; sendStatus.textContent = 'Building and signing…'; resultEl.innerHTML = '';
      try {
        var result = await api.sendPayment(to, amount, note || undefined);
        var link = document.createElement('a'); link.href = 'https://algoexplorer.io/tx/' + result.txid; link.target = '_blank'; link.rel = 'noopener';
        link.textContent = result.txid;
        resultEl.innerHTML = '';
        var label = document.createElement('span'); label.textContent = 'Sent. View on AlgoExplorer: ';
        resultEl.append(label, link);
        sendStatus.textContent = '';
        amountInput.value = ''; noteInput.value = '';
      } catch (e) { sendStatus.textContent = e && e.message ? e.message : 'Transaction failed.'; }
      finally { sendSubmit.disabled = false; }
    });
  }

  window.JoltWallet = { init: init, show: show, hide: hide };
})();
