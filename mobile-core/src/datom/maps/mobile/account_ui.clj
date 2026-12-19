(ns datom.maps.mobile.account-ui
  "HTML management page for the API account system (`/account`).

  A single self-contained document: sign in with an Algorand address by
  signing the server's nonce (WebCrypto Ed25519 when the browser supports it,
  otherwise paste a signature made with Pera or any wallet), then create,
  list and revoke API keys, and delete the account.

  It only talks to the `/api/account/*` JSON endpoints; no server state
  lives here. `account-page` returns the HTML string."
  (:require [clojure.string :as str]))

(defn- esc [s]
  (-> (str (or s ""))
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")))

(def ^:private css
":root{--bg:#f3f5f7;--panel:#fff;--ink:#151a20;--muted:#5f6b78;--faint:#8b95a1;--line:#e2e7ec;--line-2:#d0d7de;--accent:#0a5cd1;--accent-soft:#e7f0fd;--accent-ink:#0a4cab;--ok:#1a7f37;--ok-soft:#e8f5ec;--danger:#c5221f;--danger-soft:#fcecea;--warn:#8a5a00;--warn-soft:#fff4d6;--mono:ui-monospace,SFMono-Regular,\"SF Mono\",Menlo,Consolas,monospace;--radius:10px;--shadow-sm:0 1px 2px rgba(16,24,40,.06),0 1px 3px rgba(16,24,40,.08)}
*{box-sizing:border-box}html,body{margin:0;padding:0;background:var(--bg);color:var(--ink);font:14px/1.55 system-ui,-apple-system,\"Segoe UI\",Roboto,Inter,Arial,sans-serif;-webkit-font-smoothing:antialiased}
a{color:var(--accent);text-decoration:none}a:hover{text-decoration:underline}
code,pre,kbd{font-family:var(--mono)}code{background:#eef1f4;border:1px solid var(--line);border-radius:5px;padding:1px 5px;font-size:12.5px}
pre{background:#0d1a2d;color:#e6edf3;border-radius:var(--radius);padding:14px 16px;overflow:auto;font-size:12.5px;line-height:1.5;margin:12px 0}
pre code{background:none;border:0;padding:0;color:inherit;font-size:inherit}
.wrap{max-width:860px;margin:0 auto;padding:22px 20px 80px}
.top{display:flex;align-items:center;gap:12px;padding:12px 0 16px}
.brand{display:flex;align-items:center;gap:9px;font-weight:700;font-size:15.5px}
.brand .mark{width:26px;height:26px;border-radius:7px;background:var(--accent);color:#fff;display:grid;place-items:center;font-size:14px;font-weight:800}
.top .grow{flex:1}
.top a{font:600 12.5px var(--mono);color:var(--muted)}
h1{font-size:26px;font-weight:800;letter-spacing:-.4px;margin:8px 0 6px}
.lede{font-size:15px;color:var(--muted);max-width:680px;margin:0 0 18px}
.card{background:var(--panel);border:1px solid var(--line);border-radius:var(--radius);padding:16px 18px;margin:14px 0;box-shadow:var(--shadow-sm)}
.card h2{font-size:15.5px;font-weight:750;margin:0 0 4px}
.muted{color:var(--muted);font-size:12.5px}
.row{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.grow{flex:1}
label{display:block;font:600 11.5px var(--mono);letter-spacing:.03em;text-transform:uppercase;color:var(--muted);margin:12px 0 4px}
input[type=text],input[type=password],textarea{width:100%;font:inherit;color:var(--ink);background:#fff;border:1px solid var(--line-2);border-radius:8px;padding:9px 11px;outline:0}
input:focus,textarea:focus{border-color:var(--accent);box-shadow:0 0 0 3px rgba(10,92,209,.12)}
textarea{min-height:70px;font:12px var(--mono)}
button{font:inherit;cursor:pointer;border:1px solid var(--line-2);background:#fff;color:var(--ink);border-radius:8px;padding:8px 14px;font-weight:600;font-size:13px}
button:hover{background:#f4f7fa}
button.primary{background:var(--accent);color:#fff;border-color:transparent}button.primary:hover{background:#094fae}
button.danger{color:var(--danger);border-color:#f0c3c0}button.danger:hover{background:var(--danger-soft)}
button.sm{padding:4px 9px;font-size:12px}
button:disabled{opacity:.5;cursor:default}
.pill{display:inline-flex;align-items:center;gap:6px;background:var(--ok-soft);color:var(--ok);border-radius:999px;padding:3px 11px;font:600 12px var(--mono)}
.pill.off{background:#eef1f4;color:var(--muted)}
.pill.warnbg{background:var(--warn-soft);color:var(--warn)}
.msg{margin-top:10px;font-size:13px;border-radius:8px;padding:9px 12px;display:none}
.msg.show{display:block}
.msg.err{background:var(--danger-soft);color:var(--danger)}
.msg.ok{background:var(--ok-soft);color:var(--ok)}
.msg.info{background:var(--accent-soft);color:var(--accent-ink)}
.hide{display:none!important}
.key{display:flex;align-items:center;gap:10px;padding:10px 0;border-bottom:1px solid var(--line);flex-wrap:wrap}
.key:last-child{border-bottom:0}
.key .k-main{flex:1;min-width:180px}
.key .k-name{font-weight:600;font-size:13.5px}
.key .k-meta{font:12px var(--mono);color:var(--muted);overflow-wrap:anywhere}
.secret{background:#0d1a2d;color:#9ecbff;border-radius:8px;padding:10px 12px;font:12.5px var(--mono);overflow-wrap:anywhere;user-select:all}
.warn{border-left:4px solid #e0a01a;background:var(--warn-soft);color:var(--warn);border-radius:0 8px 8px 0;padding:10px 14px;margin:10px 0;font-size:13px}
.note{border-left:4px solid var(--accent);background:var(--accent-soft);border-radius:0 8px 8px 0;padding:10px 14px;margin:10px 0;font-size:13px}
code.k{background:none;border:0;padding:0;font:12.5px var(--mono);color:var(--muted)}
.foot{margin-top:36px;padding-top:16px;border-top:1px solid var(--line);color:var(--muted);font-size:12.5px}
details summary{cursor:pointer;font-weight:600;font-size:13px;margin:6px 0}")

(def ^:private js
"const $ = (id) => document.getElementById(id);
let state = { address: null, keys: [], nonce: null };

function showMsg(el, kind, text) {
  el.className = 'msg show ' + kind;
  el.textContent = text;
}
function hideMsg(el) { el.className = 'msg'; el.textContent = ''; }

async function api(path, opts) {
  const r = await fetch(path, Object.assign({ credentials: 'same-origin' }, opts || {}));
  let b = null;
  try { b = await r.json(); } catch (e) {}
  return { status: r.status, body: b || {} };
}

/* ---------- sign in ---------- */

function setSignedIn(me) {
  state.address = me.account.address;
  state.keys = me.keys || [];
  $('signinCard').classList.add('hide');
  $('acctCard').classList.remove('hide');
  $('keysCard').classList.remove('hide');
  $('dangerCard').classList.remove('hide');
  $('acctAddr').textContent = me.account.address;
  $('acctAddrShort').textContent = me.account.address.slice(0,10) + '…' + me.account.address.slice(-8);
  renderKeys();
}

function setSignedOut() {
  state = { address: null, keys: [], nonce: null };
  $('signinCard').classList.remove('hide');
  $('acctCard').classList.add('hide');
  $('keysCard').classList.add('hide');
  $('dangerCard').classList.add('hide');
  $('signatureWrap').classList.add('hide');
  $('verifyWrap').classList.add('hide');
}

async function startSignIn() {
  const addr = $('addrInput').value.trim();
  const msg = $('signinMsg');
  hideMsg(msg);
  if (!/^[A-Z2-7]{58}$/.test(addr)) {
    showMsg(msg, 'err', 'Enter a 58-character Algorand address (base32, A–Z and 2–7).');
    return;
  }
  const r = await api('/api/account/nonce?address=' + encodeURIComponent(addr));
  if (r.status !== 200) {
    showMsg(msg, 'err', (r.body && r.body.error) || ('nonce failed (' + r.status + ')'));
    return;
  }
  state.nonce = r.body;
  state.address = addr;
  $('msgText').textContent = r.body.message;
  $('signatureWrap').classList.add('hide');
  $('verifyWrap').classList.add('hide');
  $('nonceWrap').classList.remove('hide');
  showMsg(msg, 'info', 'Nonce issued (expires in ' + (r.body.expires_in || 300) + 's). Now sign the message below.');
}

async function signWithWebCrypto() {
  const msg = $('signinMsg');
  if (!state.nonce) { showMsg(msg, 'err', 'Request a nonce first.'); return; }
  let key;
  try {
    key = await crypto.subtle.generateKey({ name: 'Ed25519' }, false, ['sign', 'verify']);
  } catch (e) {
    showMsg(msg, 'err', 'This browser cannot generate Ed25519 keys (WebCrypto Ed25519 unsupported). Use the paste-signature path below.');
    return;
  }
  const raw = await crypto.subtle.exportKey('raw', key.publicKey);
  const addr = base32(raw);
  if (addr !== state.address) {
    showMsg(msg, 'warn', 'The key generated in this browser has address ' + addr + ', not the one you entered. WebCrypto cannot import an existing wallet key — sign with your wallet and paste the signature below instead.');
    $('signatureWrap').classList.remove('hide');
    return;
  }
  const sig = await crypto.subtle.sign('Ed25519', key.privateKey, new TextEncoder().encode(state.nonce.message));
  await submitSignature(b64url(sig));
}

function base32(buf) {
  const A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  let out = '', bits = 0, val = 0;
  const bytes = new Uint8Array(buf);
  for (const b of bytes) { val = (val << 8) | b; bits += 8; while (bits >= 5) { out += A[(val >>> (bits - 5)) & 31]; bits -= 5; } }
  if (bits > 0) out += A[(val << (5 - bits)) & 31];
  return out;
}
function b64url(buf) {
  const bytes = new Uint8Array(buf);
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\\+/g, '-').replace(/\\//g, '_').replace(/=+$/, '');
}

async function submitSignature(sigB64) {
  const msg = $('signinMsg');
  if (!state.nonce) { showMsg(msg, 'err', 'Request a nonce first.'); return; }
  const r = await api('/api/account/verify', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ address: state.address, nonce: state.nonce.nonce, signature: sigB64 }),
  });
  if (r.status !== 200) {
    showMsg(msg, 'err', (r.body && r.body.error) || ('sign-in failed (' + r.status + ')'));
    return;
  }
  state.nonce = null;
  showMsg(msg, 'ok', 'Signed in.');
  await refreshMe();
}

async function submitPastedSignature() {
  const sig = $('sigInput').value.trim();
  const parts = sig.split('::');
  await submitSignature(parts.length > 1 ? parts[1] : sig);
}

/* ---------- me / keys ---------- */

async function refreshMe() {
  const r = await api('/api/account/me');
  if (r.status !== 200) { setSignedOut(); return; }
  setSignedIn({ account: r.body.account, keys: r.body.keys || [] });
}

function renderKeys() {
  const el = $('keysList');
  const keys = state.keys || [];
  if (!keys.length) {
    el.innerHTML = '<div class=\"muted\" style=\"padding:6px 0\">No API keys yet. Create one below.</div>';
    return;
  }
  el.innerHTML = keys.map(k => {
    const created = k.created_at ? new Date(k.created_at * 1000).toISOString().slice(0,10) : '—';
    const used = k.last_used_at ? new Date(k.last_used_at * 1000).toISOString().slice(0,10) : 'never';
    const pfx = (k.prefix || '') + '…';
    return '<div class=\"key\" data-id=\"' + escapeHtml(k.id) + '\">' +
      '<div class=\"k-main\"><div class=\"k-name\">' + escapeHtml(k.name || 'unnamed') + '</div>' +
      '<div class=\"k-meta\">' + escapeHtml(pfx) + ' · created ' + created + ' · last used ' + used + '</div></div>' +
      '<button class=\"sm danger\" onclick=\"revokeKey(\\'' + escapeHtml(k.id) + '\\')\">Revoke</button></div>';
  }).join('');
}

function escapeHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>\"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '\"': '&quot;', \"'\": '&#39;' }[c]));
}

async function createKey() {
  const msg = $('keysMsg');
  hideMsg(msg);
  const name = $('keyName').value.trim() || 'default';
  const r = await api('/api/account/keys', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ name }),
  });
  if (r.status !== 201 && r.status !== 200) {
    showMsg(msg, 'err', (r.body && r.body.error) || ('create failed (' + r.status + ')'));
    return;
  }
  const secret = r.body.key.secret;
  $('newSecret').textContent = secret;
  $('secretWrap').classList.remove('hide');
  $('keyName').value = '';
  $('newSecret').scrollIntoView({ behavior: 'smooth', block: 'center' });
  showMsg(msg, 'ok', 'Key created. Copy the secret now — it is shown only once.');
  await refreshMe();
}

function copySecret() {
  const s = $('newSecret').textContent;
  if (navigator.clipboard && navigator.clipboard.writeText) navigator.clipboard.writeText(s);
  showMsg($('keysMsg'), 'ok', 'Secret copied to clipboard.');
}

async function revokeKey(id) {
  const msg = $('keysMsg');
  hideMsg(msg);
  const r = await api('/api/account/keys/' + encodeURIComponent(id) + '/revoke', { method: 'POST' });
  if (r.status !== 200) {
    showMsg(msg, 'err', (r.body && r.body.error) || ('revoke failed (' + r.status + ')'));
    return;
  }
  showMsg(msg, 'ok', 'Key revoked.');
  await refreshMe();
}

/* ---------- sign out / delete ---------- */

async function signOut() {
  // Clearing the session cookie is done client-side; the server keeps the
  // session until it expires, so this only forgets it in this browser.
  document.cookie = 'dm_session=; Path=/; Max-Age=0';
  setSignedOut();
}

async function deleteAccount() {
  const msg = $('dangerMsg');
  hideMsg(msg);
  if (!$('confirmDelete').checked) {
    showMsg(msg, 'err', 'Tick the confirmation box first.');
    return;
  }
  if (!confirm('Delete this account and all its API keys? This cannot be undone.')) return;
  const r = await api('/api/account/delete', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ confirm: 'delete' }),
  });
  if (r.status !== 200) {
    showMsg(msg, 'err', (r.body && r.body.error) || ('delete failed (' + r.status + ')'));
    return;
  }
  setSignedOut();
  showMsg($('signinMsg'), 'ok', 'Account deleted.');
}

/* ---------- boot ---------- */

(async function () {
  const t = await api('/api/account/me');
  if (t.status === 200) setSignedIn({ account: t.body.account, keys: t.body.keys || [] });
  else setSignedOut();
})();")

(defn account-page
  "HTML document for the `/account` API management page."
  []
  (str
   "<!doctype html>\n<html lang=\"en\">\n<head>\n"
   "<meta charset=\"utf-8\">\n"
   "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
   "<title>datom.maps — Account & API keys</title>\n"
   "<meta name=\"description\" content=\"Manage your datom.maps API account: sign in with an Algorand address, create and revoke API keys, delete your account.\">\n"
   "<style>" css "</style>\n"
   "</head>\n<body>\n<div class=\"wrap\">\n"
   "<div class=\"top\"><div class=\"brand\"><span class=\"mark\">d</span>datom.maps</div>"
   "<div class=\"grow\"></div>"
   "<a href=\"/\">map</a><a href=\"/docs\">docs</a></div>\n"
   "<h1>Account &amp; API keys</h1>\n"
   "<p class=\"lede\">Sign in with your Algorand address (self-custodied — no passwords, no email). Create API keys for the datom.maps HTTP API, revoke them, or delete your account.</p>\n"

   ;; ---- signed out: sign in ----
   "<div class=\"card\" id=\"signinCard\">\n"
   "<h2>Sign in</h2>\n"
   "<p class=\"muted\">Enter a 58-character Algorand address. The server returns a nonce; sign its message with your wallet (Pera or any Algorand wallet) and submit the signature.</p>\n"
   "<label for=\"addrInput\">Algorand address</label>\n"
   "<input id=\"addrInput\" type=\"text\" placeholder=\"e.g. ZNRTWZPI…W6F2AM\" spellcheck=\"false\" autocomplete=\"off\">\n"
   "<div class=\"row\" style=\"margin-top:10px\"><button class=\"primary\" onclick=\"startSignIn()\">Request nonce</button></div>\n"
   "<div id=\"nonceWrap\" class=\"hide\">\n"
   "<label>Message to sign</label>\n"
   "<pre><code id=\"msgText\"></code></pre>\n"
   "<div class=\"row\">\n"
   "<button onclick=\"signWithWebCrypto()\" title=\"Works only for a fresh browser-generated key\">Sign in this browser</button>\n"
   "<button onclick=\"document.getElementById('signatureWrap').classList.remove('hide')\">Paste a signature</button>\n"
   "</div>\n"
   "<div class=\"note\">Sign the exact message above with your Algorand wallet, then paste the base64url signature (or <code>address::signature</code>). The server verifies the Ed25519 signature against the address — your key never leaves your wallet.</div>\n"
   "</div>\n"
   "<div id=\"signatureWrap\" class=\"hide\">\n"
   "<label for=\"sigInput\">Signature</label>\n"
   "<textarea id=\"sigInput\" placeholder=\"base64url Ed25519 signature of the message above\"></textarea>\n"
   "<div class=\"row\" style=\"margin-top:8px\"><button class=\"primary\" onclick=\"submitPastedSignature()\">Verify &amp; sign in</button></div>\n"
   "</div>\n"
   "<div id=\"verifyWrap\" class=\"hide\"></div>\n"
   "<div id=\"signinMsg\" class=\"msg\"></div>\n"
   "</div>\n"

   ;; ---- signed in: account ----
   "<div class=\"card hide\" id=\"acctCard\">\n"
   "<h2>Signed in</h2>\n"
   "<div class=\"row\" style=\"margin-top:8px\"><span class=\"pill\">● signed in</span><span class=\"muted\" id=\"acctAddrShort\"></span></div>\n"
   "<label>Algorand address</label>\n"
   "<div class=\"secret\" id=\"acctAddr\" style=\"background:#f7f9fb;color:var(--ink);border:1px solid var(--line)\"></div>\n"
   "<div class=\"row\" style=\"margin-top:10px\"><button onclick=\"location.reload()\">Refresh</button><button class=\"danger\" onclick=\"signOut()\">Sign out</button></div>\n"
   "</div>\n"

   ;; ---- signed in: keys ----
   "<div class=\"card hide\" id=\"keysCard\">\n"
   "<h2>API keys</h2>\n"
   "<p class=\"muted\">Use a key with <code>X-API-Key: dm_…</code> (or <code>Authorization: Bearer dm_…</code>) on API calls, e.g. <code>GET /api/account/whoami</code>.</p>\n"
   "<label for=\"keyName\">New key name</label>\n"
   "<div class=\"row\"><input id=\"keyName\" type=\"text\" placeholder=\"e.g. laptop / ci\" style=\"flex:1;min-width:180px\" onkeydown=\"if(event.key==='Enter')createKey()\"><button class=\"primary\" onclick=\"createKey()\">Create key</button></div>\n"
   "<div id=\"secretWrap\" class=\"hide\">\n"
   "<label>New key secret (shown once)</label>\n"
   "<div class=\"secret\" id=\"newSecret\"></div>\n"
   "<div class=\"row\" style=\"margin-top:8px\"><button class=\"sm\" onclick=\"copySecret()\">Copy secret</button></div>\n"
   "</div>\n"
   "<div id=\"keysMsg\" class=\"msg\"></div>\n"
   "<label style=\"margin-top:16px\">Your keys</label>\n"
   "<div id=\"keysList\"></div>\n"
   "</div>\n"

   ;; ---- signed in: danger zone ----
   "<div class=\"card hide\" id=\"dangerCard\">\n"
   "<h2>Delete account</h2>\n"
   "<div class=\"warn\"><b>This is irreversible.</b> Deleting the account also revokes every API key and ends every session for this address.</div>\n"
   "<label><input type=\"checkbox\" id=\"confirmDelete\" style=\"margin-right:6px;width:auto\"> I understand this cannot be undone</label>\n"
   "<div class=\"row\" style=\"margin-top:10px\"><button class=\"danger\" onclick=\"deleteAccount()\">Delete account</button></div>\n"
   "<div id=\"dangerMsg\" class=\"msg\"></div>\n"
   "</div>\n"

   "<div class=\"foot\">datom.maps · built on datom.world · <a href=\"/\">open the map</a> · <a href=\"/docs\">documentation</a></div>\n"
   "</div>\n<script>\n" js "\n</script>\n</body>\n</html>\n"))
