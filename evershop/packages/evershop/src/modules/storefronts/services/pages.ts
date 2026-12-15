/**
 * Server-rendered pages (no React/webpack build required) for the
 * wallet-auth + storefronts module:
 *   renderHomePage(wallet, published)          GET /
 *   renderStorefrontPage(sf, opts)             GET /s/:slug
 *   renderAccountPage(wallet)                  GET /account/storefronts
 *
 * Client-side code is a few KB of vanilla JS; Pera WalletConnect + algosdk
 * are loaded from esm.sh at click time (no build-time dependency):
 *   https://esm.sh/@perawallet/connect@1.10.2?bundle
 *   https://esm.sh/algosdk@3.5.2?bundle (same v3 as Pera 1.10.2's signTransaction)
 * Algorand mainnet API: https://mainnet-api.algonode.cloud
 */
import type { Storefront } from './storefrontRepo.js';

export function esc(s: any): string {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export function fmtMicro(v: number): string {
  const n = Number(v || 0) / 1_000_000;
  return n.toFixed(n >= 1 ? 2 : 6).replace(/0+$/, '').replace(/\.$/, '');
}

const BASE_CSS = `
:root{--bg:#f3f5f7;--panel:#fff;--ink:#151a20;--muted:#5f6b78;--line:#e2e7ec;--accent:#0a5cd1;--accent-soft:#e7f0fd;--ok:#1a7f37;--danger:#c5221f;--radius:10px;--mono:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace}
*{box-sizing:border-box}html,body{margin:0;padding:0;font-family:"Inter",system-ui,-apple-system,"Segoe UI",Roboto,Arial,sans-serif;font-size:14px;color:var(--ink);background:var(--bg)}
a{color:var(--accent);text-decoration:none}a:hover{text-decoration:underline}
button{font:inherit;cursor:pointer;border:0;background:none;color:inherit}
input,select,textarea{font:inherit;color:inherit}
.top{display:flex;align-items:center;gap:12px;padding:10px 18px;background:var(--panel);border-bottom:1px solid var(--line);position:sticky;top:0;z-index:50}
.top .brand{font-weight:700;font-size:15px}.top .grow{flex:1}
.wrap{max-width:960px;margin:0 auto;padding:22px 18px 60px}
.card{background:var(--panel);border:1px solid var(--line);border-radius:var(--radius);padding:16px;margin-bottom:14px}
.btn{display:inline-flex;align-items:center;gap:6px;padding:8px 14px;border-radius:8px;border:1px solid var(--line);background:#fff;font-weight:600;font-size:13px}
.btn:hover{background:#f4f7fa}.btn.primary{background:var(--accent);color:#fff;border-color:transparent}.btn.primary:hover{background:#094fae}
.btn.danger{color:var(--danger)}.btn:disabled{opacity:.5;cursor:default}
.btn.sm{padding:4px 9px;font-size:12px}
.pill{display:inline-block;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;background:#eef1f4;color:var(--muted)}
.pill.published{background:#e8f5ec;color:var(--ok)}.pill.draft{background:#fff4d6;color:#8a5a00}
.row{display:flex;align-items:center;gap:8px;flex-wrap:wrap}.grow{flex:1}
.muted{color:var(--muted);font-size:12.5px}.mono{font-family:var(--mono);font-size:12px;word-break:break-all}
.err{color:var(--danger);font-size:12.5px;margin-top:4px}.ok{color:var(--ok);font-size:12.5px}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(220px,1fr));gap:12px}
.field{display:flex;flex-direction:column;gap:4px;margin-bottom:10px}.field label{font-size:12px;font-weight:600;color:var(--muted)}
.field input,.field select,.field textarea{padding:8px 10px;border:1px solid var(--line);border-radius:8px;background:#fff}
.item{border:1px solid var(--line);border-radius:10px;padding:12px;background:#fff;display:flex;flex-direction:column;gap:4px}
.item .name{font-weight:700;font-size:14px}.item .grp{font-size:11px;color:var(--muted);text-transform:uppercase;letter-spacing:.04em}
.item .desc{font-size:12.5px;color:var(--muted)}
.price{font-family:var(--mono);font-weight:700;color:var(--accent)}
.empty{padding:28px;text-align:center;color:var(--muted)}
.toast{position:fixed;left:50%;bottom:22px;transform:translateX(-50%);background:#171b20;color:#fff;padding:9px 16px;border-radius:9px;font-size:13px;opacity:0;transition:opacity .18s;pointer-events:none;z-index:999}
.toast.show{opacity:1}
`;

/** Shared wallet widget client JS: Pera sign-in (nonce + signData) + logout. */
function walletClientJs(): string {
  return `
const PERA_SDK_URL='https://esm.sh/@perawallet/connect@1.10.2?bundle';
const ALGOSDK_URL='https://esm.sh/algosdk@3.5.2?bundle';
window.__pera=window.__pera||null;
function b64(u8){let s='';for(let i=0;i<u8.length;i++)s+=String.fromCharCode(u8[i]);return btoa(s);}
window.DatomWallet={
  async pera(){
    const m=await import(PERA_SDK_URL);
    if(!window.__pera){window.__pera=new m.PeraWalletConnect({chainId:416001,shouldShowSignTxnToast:true});}
    return window.__pera;
  },
  async signIn(){
    const pera=await this.pera();
    let accts=await pera.reconnectSession().catch(()=>[]);
    if(!accts||!accts.length){accts=await pera.connect();}
    const address=accts[0]; if(!address) throw new Error('No account');
    const nr=await fetch('/api/wallet/nonce',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({address})});
    const nj=await nr.json(); if(!nr.ok) throw new Error(nj?.error?.message||'nonce failed');
    const msg=new TextEncoder().encode(nj.nonce);
    let sig;
    if(pera.signData){ sig=await pera.signData([{address:address,data:msg}],address); if(Array.isArray(sig)) sig=sig[0]; if(sig&&sig.signature) sig=sig.signature; }
    else { throw new Error('Wallet does not support signData'); }
    let sigStr;
    if(typeof sig==='string'){ sigStr=sig; }
    else if(sig instanceof Uint8Array){ sigStr=b64(sig); }
    else if(sig&&sig.buffer){ sigStr=b64(new Uint8Array(sig.buffer)); }
    else if(sig&&sig.length){ sigStr=b64(Uint8Array.from(sig)); }
    else { throw new Error('Unexpected signature format'); }
    const vr=await fetch('/api/wallet/verify',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({address:address,signature:sigStr,nonce:nj.nonce})});
    const vj=await vr.json(); if(!vr.ok) throw new Error(vj?.error?.message||'verify failed');
    return address;
  },
  async signOut(){ await fetch('/api/wallet/logout',{method:'POST'}); location.reload(); }
};
window.toast=function(msg,ms){let el=document.getElementById('toast'); if(!el){el=document.createElement('div');el.id='toast';el.className='toast';document.body.appendChild(el);} el.textContent=msg; el.classList.add('show'); clearTimeout(window.__tt); window.__tt=setTimeout(()=>el.classList.remove('show'),ms||2200);};
`;
}

export function renderHomePage(wallet: string, published: Storefront[]): string {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>datom.maps — Storefronts</title><style>${BASE_CSS}</style></head><body>
<div class="top"><span class="brand">datom.maps</span><span class="pill">storefronts</span><span class="grow"></span>
${wallet ? `<span class="mono">${esc(wallet.slice(0, 6))}…${esc(wallet.slice(-6))}</span><a class="btn" href="/account/storefronts">My storefronts</a><button class="btn" onclick="DatomWallet.signOut()">Log out</button>` : `<button class="btn primary" onclick="signIn()">Sign in with Pera Wallet</button>`}
</div>
<div class="wrap">
<h1 style="font-size:22px;margin:0 0 4px">Storefronts</h1>
<p class="muted" style="margin-bottom:16px">One-click shops owned by Algorand wallets — every record is a datom.</p>
<div id="list">${published.length ? published.map((s) => `<div class="card"><div class="row"><b><a href="/s/${esc(s.slug)}">${esc(s.name)}</a></b><span class="pill published">published</span><span class="grow"></span><a class="btn sm" href="/s/${esc(s.slug)}">Open ↗</a></div><div class="muted">${esc(s.blurb || '')} · /s/${esc(s.slug)}</div></div>`).join('') : '<div class="empty">No published storefronts yet.</div>'}</div>
</div>
<script type="module">${walletClientJs()}
window.signIn=async()=>{try{await DatomWallet.signIn(); location.reload();}catch(e){toast(e.message||'Sign in failed');}};
</script></body></html>`;
}

export function renderStorefrontPage(
  sf: Storefront,
  opts: { isOwner: boolean; preview: boolean; wallet: string }
): string {
  const list = JSON.stringify(sf.items);
  const itemsHtml = sf.items
    .map(
      (it) => `<div class="item" data-id="${esc(it.id)}">
        <div class="grp">${esc(it.group || 'Menu')}</div>
        <div class="name">${esc(it.name)}</div>
        <div class="desc">${esc(it.desc || '')}</div>
        <div class="row"><span class="price">${it.price_algo ? `${fmtMicro(it.price_algo)} ALGO` : ''}${it.price_algo && it.price_usdc ? ' · ' : ''}${it.price_usdc ? `${fmtMicro(it.price_usdc)} USDC` : ''}</span><span class="grow"></span>
        <button class="btn sm" onclick="addToCart('${esc(it.id)}')">Add</button></div>
      </div>`
    )
    .join('');
  const assets = (sf.payments.assets || [0]).map((a) => `<option value="${a}">${a === 0 ? 'ALGO' : a === 31566704 ? 'USDC' : 'ATLS'}</option>`).join('');
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(sf.name)} — datom.maps</title><style>${BASE_CSS}
:root{--accent:${esc(sf.branding.accent || '#0a5cd1')}}
body{background:${sf.branding.bg === 'dark' ? '#12161b' : '#f3f5f7'};${sf.branding.bg === 'dark' ? '--panel:#1b2129;--ink:#eef2f6;--muted:#9aa7b5;--line:#2c3540;' : ''}}
.hero{padding:26px 18px 18px;border-bottom:1px solid var(--line);background:var(--panel);text-align:${sf.branding.align === 'center' ? 'center' : 'left'}}
.hero h1{margin:0;font-size:26px}.hero .blurb{color:var(--muted);margin-top:4px}
.tpl-${esc(sf.template)} .grid{grid-template-columns:repeat(auto-fill,minmax(240px,1fr))}
.cartbar{position:sticky;bottom:0;background:var(--panel);border-top:1px solid var(--line);padding:12px 18px;display:flex;gap:12px;align-items:center;z-index:40}
.qr-back{position:fixed;inset:0;background:rgba(16,20,25,.55);display:none;align-items:flex-start;justify-content:center;padding:32px 14px;overflow:auto;z-index:80}
.qr-back.open{display:flex}
.qr-card{width:100%;max-width:420px;background:var(--panel);color:var(--ink);border:1px solid var(--line);border-radius:14px;padding:18px;box-shadow:0 18px 50px rgba(0,0,0,.25)}
.qr-card h2{margin:0 0 2px;font-size:18px}.qr-card .sub{color:var(--muted);font-size:12.5px;margin-bottom:10px}
.qr-box{display:flex;justify-content:center;background:#fff;border:1px solid var(--line);border-radius:12px;padding:10px;margin:6px 0 10px}
.qr-box svg{width:240px;height:240px;display:block}
.qr-row{display:flex;align-items:center;gap:8px;font-size:12.5px;margin:6px 0;flex-wrap:wrap}
.qr-addr{font-family:var(--mono);font-size:11.5px;word-break:break-all;flex:1;min-width:0}
.qr-amt{font-family:var(--mono);font-weight:700;font-size:15px}
.qr-note{font-family:var(--mono);font-size:11.5px}
.qr-state{margin-top:10px;font-size:13px;min-height:20px}
.qr-state.ok{color:var(--ok);font-weight:700}.qr-state.err{color:var(--danger)}
</style></head><body>
<div class="top"><a class="brand" href="/">datom.maps</a><span class="pill">/s/${esc(sf.slug)}</span><span class="grow"></span>
${opts.isOwner ? `<span class="pill">owner preview</span><a class="btn" href="/account/storefronts">Console</a>` : ''}
</div>
<div class="hero tpl-${esc(sf.template)}"><h1>${esc(sf.name)}</h1><div class="blurb">${esc(sf.blurb || '')}</div>
${opts.preview ? '<div class="err">Draft preview — publish from the console to open this page to the public.</div>' : ''}
<div class="muted" style="margin-top:6px">Scan to pay with <b>any Algorand wallet</b> — no login, no account · ${(sf.payments.assets || []).map((a) => (a === 0 ? 'ALGO' : a === 31566704 ? 'USDC' : 'ATLS')).join(' / ')}</div></div>
<div class="wrap">
<div class="grid" id="items">${itemsHtml || '<div class="empty">No items yet.</div>'}</div>
</div>
<div class="cartbar"><div id="cartSummary" class="grow muted">Cart empty</div>
<select id="assetSel" class="field" style="width:auto;border:1px solid var(--line);border-radius:8px;padding:8px">${assets}</select>
<button class="btn primary" id="checkoutBtn" onclick="checkout()">Pay</button></div>

<div class="qr-back" id="qrBack" onclick="if(event.target===this) closeQr()">
  <div class="qr-card">
    <div class="row"><h2 id="qrTitle">Pay this order</h2><span class="grow"></span><button class="btn sm" onclick="closeQr()">Close</button></div>
    <div class="sub" id="qrSub">Scan the QR with your Algorand wallet, or send to the address below.</div>
    <div class="qr-box" id="qrBox"></div>
    <div class="qr-row"><span class="qr-amt" id="qrAmt"></span><span class="grow"></span><a class="btn sm" id="qrOpen" href="#">Open in wallet</a></div>
    <div class="qr-row"><span class="muted">Send to</span><span class="qr-addr" id="qrAddr"></span><button class="btn sm" onclick="copyAddr()">Copy</button></div>
    <div class="qr-row"><span class="muted">Note (keep this — it matches your payment)</span><span class="qr-note" id="qrNote"></span><button class="btn sm" onclick="copyNote()">Copy</button></div>
    <div class="qr-state" id="qrState"></div>
    <div class="muted" style="margin-top:8px">Payment is detected automatically on-chain — you can close this and come back to this page.</div>
  </div>
</div>

<script type="module">
const SHOP=${JSON.stringify({ slug: sf.slug, payments: sf.payments, owner: sf.owner })};
const ITEMS=${list};
const ASSET_NAMES={0:'ALGO',31566704:'USDC',3804567837:'ATLS'};
let cart={};
function escHtml(s){return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');}
function fmtAmt(v){const n=Number(v||0)/1e6; return n.toFixed(n>=1?2:6).replace(/\.?0+$/,'');}
window.addToCart=function(id){cart[id]=(cart[id]||0)+1; renderCart();};
window.removeFromCart=function(id){delete cart[id]; renderCart();};
function renderCart(){const entries=Object.entries(cart).filter(([,q])=>q>0); const el=document.getElementById('cartSummary'); if(!entries.length){el.textContent='Cart empty';return;} el.innerHTML=entries.map(([id,q])=>{const it=ITEMS.find(i=>i.id===id);return '<span style="margin-right:10px">'+escHtml(q)+'× '+escHtml(it?it.name:id)+' <a href="#" onclick="removeFromCart(\\''+escHtml(id)+'\\');return false">×</a></span>';}).join('');}
window.renderCart=renderCart; window.removeFromCart=removeFromCart;

// ---- QR direct-pay checkout (no login) ----------------------------------
let currentOrder=null; let pollTimer=null;
window.closeQr=function(){ document.getElementById('qrBack').classList.remove('open'); };
window.copyAddr=function(){ const a=document.getElementById('qrAddr').textContent; navigator.clipboard && navigator.clipboard.writeText(a); };
window.copyNote=function(){ const a=document.getElementById('qrNote').textContent; navigator.clipboard && navigator.clipboard.writeText(a); };

async function qrSvg(text){
  const mod=await import('https://esm.sh/qrcode-generator@1.4.4?bundle');
  const qrcode=mod.default||mod;
  const qr=qrcode(0,'M');
  qr.addData(text);
  qr.make();
  return qr.createSvgTag({cellSize:6, margin:2});
}
function setState(msg, cls){ const el=document.getElementById('qrState'); el.className='qr-state'+(cls?' '+cls:''); el.innerHTML=msg; }

window.checkout=async function(){
  const btn=document.getElementById('checkoutBtn');
  const entries=Object.entries(cart).filter(([,q])=>q>0);
  if(!entries.length){ alert('Add an item first'); return; }
  const asset=Number(document.getElementById('assetSel').value);
  btn.disabled=true;
  try{
    const or=await fetch('/api/storefronts/'+encodeURIComponent(SHOP.slug)+'/orders',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({items:entries.map(([id,q])=>[id,q]),asset:asset})});
    const txt=await or.text(); let oj=null; try{oj=JSON.parse(txt);}catch(e){ throw new Error('order: HTTP '+or.status+' '+txt.slice(0,120)); }
    if(!or.ok) throw new Error((oj&&oj.error&&oj.error.message)||('order failed: HTTP '+or.status));
    const order=oj.order; currentOrder=order;
    const assetName=ASSET_NAMES[asset]||String(asset);
    const qty=order.items.reduce((a,[,q])=>a+q,0);
    document.getElementById('qrTitle').textContent='Pay '+fmtAmt(order.total)+' '+assetName;
    document.getElementById('qrSub').textContent=(qty)+' item'+(qty===1?'':'s')+' · order '+order.id;
    document.getElementById('qrAmt').textContent=fmtAmt(order.total)+' '+assetName;
    document.getElementById('qrAddr').textContent=order.pay_to;
    document.getElementById('qrNote').textContent=order.id;
    // Algorand URI (ARC-26 / BIP-21 style): amount in micro units, asset omitted for ALGO, xnote = order id
    const uri='algorand://'+order.pay_to+'?amount='+order.total+(asset===0?'':'&asset='+asset)+'&xnote='+encodeURIComponent(order.id);
    document.getElementById('qrOpen').href=uri;
    document.getElementById('qrBox').innerHTML=await qrSvg(uri);
    setState('Waiting for payment…');
    document.getElementById('qrBack').classList.add('open');
    startPolling(order);
  }catch(e){ alert(e.message||'Checkout failed'); }
  finally{ btn.disabled=false; }
};
function startPolling(order){
  if(pollTimer) clearInterval(pollTimer);
  let attempts=0;
  const tick=async()=>{
    attempts++;
    try{
      const r=await fetch('/api/storefronts/'+encodeURIComponent(SHOP.slug)+'/orders/'+encodeURIComponent(order.id)+'/check',{method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
      const j=await r.json().catch(()=>({}));
      if(r.ok && j.payment_status==='paid'){
        clearInterval(pollTimer); pollTimer=null;
        setState('Paid ✓ tx '+String(j.tx_id||'').slice(0,16)+'…','ok');
        cart={}; renderCart();
        return;
      }
      if(r.ok && j.pending){ if(attempts>40) setState('Still waiting for the payment to confirm on-chain…'); }
    }catch(e){}
  };
  tick();
  pollTimer=setInterval(tick, 3000);
}
</script></body></html>`;
}

/** Client JS for /account/storefronts (kept out of template literals). */
const ACCOUNT_CLIENT_JS = String.raw`
const WALLET=document.getElementById('acRoot').dataset.wallet||'';
let SFS=[]; let CUR=null; let TAB='items';
function esc(s){return String(s??'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');}
function money(v){const n=Number(v||0)/1e6; return n.toFixed(n>=1?2:6).replace(/0+$/,'').replace(/\.$/,'');}
function escJs(s){return String(s).replace(/\\/g,'\\\\').replace(/'/g,"\\'");}
async function api(path,opts){const r=await fetch(path,opts); const j=await r.json().catch(()=>({})); if(!r.ok) throw new Error(j?.error?.message||('HTTP '+r.status)); return j;}
async function loadList(){ const j=await api('/api/storefronts?owner='+encodeURIComponent(WALLET)); SFS=j.storefronts||[]; renderList(); }
function renderList(){ const el=document.getElementById('sfList'); el.innerHTML=SFS.length?SFS.map(s=>'<div class="sf-item '+(CUR&&CUR.slug===s.slug?'active':'')+'" onclick="openSf(\''+escJs(s.slug)+'\')"><div class="row"><b>'+esc(s.name)+'</b><span class="pill '+(s.status||'draft')+'">'+esc(s.status||'draft')+'</span></div><div class="muted">/s/'+esc(s.slug)+' · '+((s.items||[]).length)+' items</div></div>').join(''):'<div class="muted">No storefronts yet. Click + New.</div>'; }
window.openSf=async(slug)=>{ CUR=SFS.find(s=>s.slug===slug); TAB='items'; await refresh(); };
window.newStorefront=()=>{ CUR={ slug:'', name:'', blurb:'', template:'counter', branding:{accent:'#0a5cd1',bg:'light',align:'left'}, payments:{merchant:WALLET,assets:[0,31566704],network:'mainnet'}, items:[], status:'draft', __new:true }; TAB='settings'; renderEditor(); clearOrders(); };
async function refresh(){ if(CUR&&!CUR.__new){ const j=await api('/api/storefronts/'+encodeURIComponent(CUR.slug)); CUR=j.storefront; } renderList(); renderEditor(); if(TAB==='orders') loadOrders(); }
window.setTab=(t)=>{ TAB=t; renderEditor(); if(t==='orders') loadOrders(); else clearOrders(); };
function clearOrders(){ const el=document.getElementById('orders'); if(el) el.innerHTML=''; }
async function loadOrders(){ const el=document.getElementById('orders'); if(!CUR||CUR.__new){ el.innerHTML=''; return; } try{ const j=await api('/api/storefronts/'+encodeURIComponent(CUR.slug)+'/orders'); el.innerHTML='<div class="card"><b>Orders ('+(j.orders||[]).length+')</b>'+(j.orders||[]).map(o=>orderCard(o)).join('')+'</div>'; }catch(e){ el.innerHTML='<div class="card err">'+esc(e.message)+'</div>'; } }
function orderCard(o){ const next={cart:['paying','cancelled'],paying:['paid','cancelled'],paid:['preparing','cancelled'],preparing:['ready','cancelled'],ready:['done'],done:[],cancelled:[]}[o.status]||[]; return '<div class="order-card"><div class="row"><b>'+esc(o.id)+'</b><span class="pill">'+esc(o.status)+'</span><span class="muted">'+money(o.total)+' '+({0:'ALGO',31566704:'USDC',3804567837:'ATLS'}[o.pay_asset]||o.pay_asset)+'</span><span class="grow"></span>'+next.map(s=>'<button class="btn sm" onclick="advance(\''+escJs(o.id)+'\',\''+s+'\')">'+s+'</button>').join('')+'</div><div class="muted">items '+esc(JSON.stringify(o.items))+(o.tx_id?' · tx '+esc(o.tx_id.slice(0,16))+'…':'')+'</div></div>'; }
window.advance=async(id,status)=>{ try{ await api('/api/storefronts/'+encodeURIComponent(CUR.slug)+'/orders/'+encodeURIComponent(id)+'/status',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({status})}); toast('Order '+id+' → '+status); loadOrders(); }catch(e){ toast(e.message); } };
function renderEditor(){
  const el=document.getElementById('editor'); if(!CUR){ el.innerHTML='<div class="empty">Pick a storefront or create a new one.</div>'; return; }
  const s=CUR; const tabs=[['items','Items '+(s.items?s.items.length:'')],['settings','Settings'],['payments','Payments'],['publish','Publish & share'],['orders','Orders']];
  let body='';
  const head='<div class="row" style="margin-bottom:10px"><b>'+esc(s.name||'(new storefront)')+'</b><span class="pill '+(s.status||'draft')+'">'+esc(s.status||'draft')+'</span>'+(s.__new?'':'<a class="btn sm" href="/s/'+esc(s.slug)+'" target="_blank" rel="noopener">Open /s/'+esc(s.slug)+' ↗</a>')+'</div>'+
    '<div class="tabs">'+tabs.map(t=>'<div class="tab '+(TAB===t[0]?'active':'')+'" onclick="setTab(\''+t[0]+'\')">'+t[1]+'</div>').join('')+'</div>';
  if(TAB==='items'){ body=itemsView(s); }
  else if(TAB==='settings'){ body=settingsView(s); }
  else if(TAB==='payments'){ body=paymentsView(s); }
  else if(TAB==='publish'){ body=publishView(s); }
  else if(TAB==='orders'){ body='<div class="muted">Orders load below…</div>'; }
  el.innerHTML=head+body;
}
function itemsView(s){
  const list=(s.items||[]).map(it=>'<div class="order-card"><div class="row"><b>'+esc(it.name)+'</b><span class="muted">'+esc(it.group||'')+'</span><span class="grow"></span><span class="price">'+(it.price_algo?money(it.price_algo)+' ALGO':'')+(it.price_algo&&it.price_usdc?' · ':'')+(it.price_usdc?money(it.price_usdc)+' USDC':'')+'</span>'+(s.__new?'':'<button class="btn sm" onclick="editItem(\''+escJs(it.id)+'\')">Edit</button><button class="btn sm danger" onclick="delItem(\''+escJs(it.id)+'\')">Delete</button>')+'</div><div class="muted">'+esc(it.desc||'')+'</div></div>').join('');
  return '<div id="itemList">'+(list||'<div class="muted" style="margin-bottom:10px">No items yet.</div>')+'</div><div id="itemEditorHost">'+itemEditor(s)+'</div>';
}
function itemEditor(s,it){
  it=it||{};
  return '<div class="card" style="background:var(--bg)"><b>'+(it.id?'Edit item':'Add item')+'</b>'+
    '<div class="field"><label>Name *</label><input id="itName" value="'+esc(it.name||'')+'" maxlength="80" placeholder="Pho Special"></div>'+
    '<div class="field"><label>Group</label><input id="itGroup" value="'+esc(it.group||'Menu')+'" maxlength="40"></div>'+
    '<div class="field"><label>Description</label><input id="itDesc" value="'+esc(it.desc||'')+'" maxlength="200"></div>'+
    '<div class="row"><div class="field" style="flex:1"><label>ALGO price (decimal)</label><input id="itAlgo" value="'+(it.price_algo?money(it.price_algo):'')+'" inputmode="decimal" placeholder="0.12"></div>'+
    '<div class="field" style="flex:1"><label>USDC price (decimal)</label><input id="itUsdc" value="'+(it.price_usdc?money(it.price_usdc):'')+'" inputmode="decimal" placeholder="0.10"></div></div>'+
    '<input type="hidden" id="itId" value="'+esc(it.id||'')+'"><div class="row"><button class="btn primary" id="itSaveBtn" onclick="saveItem()">'+(it.id?'Save item':'Add item')+'</button><span class="muted">Prices stored in micro units (1 ALGO = 1,000,000).</span></div><div id="itErr" class="err"></div></div>';
}
function toMicro(v){const t=String(v||'').trim(); if(!t) return 0; const n=Number(t); if(!Number.isFinite(n)||n<0) return NaN; return Math.round(n*1e6);}
window.editItem=(id)=>{ const it=(CUR.items||[]).find(i=>i.id===id); const host=document.getElementById('itemEditorHost'); if(host) host.innerHTML=itemEditor(CUR,it); };
window.saveItem=async()=>{
  const err=document.getElementById('itErr'); err.textContent='';
  const name=document.getElementById('itName').value.trim(); const pa=toMicro(document.getElementById('itAlgo').value); const pu=toMicro(document.getElementById('itUsdc').value);
  if(!name){err.textContent='Name is required';return;} if(Number.isNaN(pa)||Number.isNaN(pu)){err.textContent='Enter decimal numbers like 0.12';return;} if(!pa&&!pu){err.textContent='Set at least one price > 0';return;}
  const it={id:document.getElementById('itId').value||undefined,name,group:document.getElementById('itGroup').value.trim(),desc:document.getElementById('itDesc').value.trim(),price_algo:pa,price_usdc:pu};
  try{
    if(CUR.__new){ const j0=await api('/api/storefronts',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({slug:CUR.slug||undefined,name:CUR.name||'Untitled storefront',blurb:CUR.blurb,template:CUR.template,branding:CUR.branding,payments:CUR.payments})}); CUR=j0.storefront; CUR.__new=false; }
    const j2=await api('/api/storefronts/'+encodeURIComponent(CUR.slug)+'/items',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(it)}); CUR=j2.storefront; await loadList(); renderEditor(); toast('Item saved');
  }catch(e){ err.textContent=e.message; }
};
window.delItem=async(id)=>{ try{ const j=await api('/api/storefronts/'+encodeURIComponent(CUR.slug)+'/items/'+encodeURIComponent(id),{method:'DELETE'}); CUR=j.storefront; await loadList(); renderEditor(); toast('Item deleted'); }catch(e){ toast(e.message); } };
function settingsView(s){
  const br=s.branding||{}; const tpls=['counter','menu-board','shelf','makers','events-tickets'];
  return '<div class="field"><label>Name *</label><input id="sfName" value="'+esc(s.name||'')+'" maxlength="80"></div>'+
    '<div class="field"><label>Slug (public URL /s/&lt;slug&gt;)</label><input id="sfSlug" value="'+esc(s.slug||'')+'" maxlength="40" placeholder="pho-lee" '+(s.__new?'':'disabled')+'></div>'+
    '<div class="field"><label>Blurb</label><input id="sfBlurb" value="'+esc(s.blurb||'')+'" maxlength="120"></div>'+
    '<div class="field"><label>Template</label><select id="sfTemplate">'+tpls.map(t=>'<option value="'+t+'" '+(s.template===t?'selected':'')+'>'+t+'</option>').join('')+'</select></div>'+
    '<div class="row"><div class="field" style="flex:1"><label>Accent color</label><div class="row"><input type="color" id="sfAccent" value="'+esc(br.accent||'#0a5cd1')+'" style="width:44px;height:36px;padding:0;border:0"><input id="sfAccentTxt" value="'+esc(br.accent||'#0a5cd1')+'" style="flex:1"></div></div>'+
    '<div class="field"><label>Background</label><select id="sfBg"><option value="light" '+(br.bg!=='dark'?'selected':'')+'>Light</option><option value="dark" '+(br.bg==='dark'?'selected':'')+'>Dark</option></select></div>'+
    '<div class="field"><label>Header align</label><select id="sfAlign"><option value="left" '+(br.align!=='center'?'selected':'')+'>Left</option><option value="center" '+(br.align==='center'?'selected':'')+'>Center</option></select></div></div>'+
    '<div class="row"><button class="btn primary" onclick="saveSettings()">Save storefront</button><span id="sfErr" class="err"></span></div>';
}
window.saveSettings=async()=>{
  const body={slug:document.getElementById('sfSlug').value.trim()||undefined,name:document.getElementById('sfName').value.trim(),blurb:document.getElementById('sfBlurb').value.trim(),template:document.getElementById('sfTemplate').value,branding:{accent:document.getElementById('sfAccentTxt').value.trim(),bg:document.getElementById('sfBg').value,align:document.getElementById('sfAlign').value},payments:CUR.payments};
  if(!body.name){ document.getElementById('sfErr').textContent='Name is required'; return; }
  try{ const j=await api('/api/storefronts',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}); CUR=j.storefront; CUR.__new=false; await loadList(); renderEditor(); toast('Storefront saved'); }catch(e){ document.getElementById('sfErr').textContent=e.message; }
};
function paymentsView(s){
  const p=s.payments||{}; const assets=Array.isArray(p.assets)?p.assets:[0,31566704];
  return '<div class="field"><label>Merchant wallet (Algorand address that receives orders)</label><input id="payMerchant" value="'+esc(p.merchant||s.owner||'')+'" placeholder="58-character address"><div class="muted">Defaults to your signed-in wallet <span class="mono">'+esc((s.owner||WALLET).slice(0,8))+'…</span></div></div>'+
    '<div class="field"><label>Accepted assets</label><div class="row"><label><input type="checkbox" id="payAlgo" '+(assets.includes(0)?'checked':'')+'> ALGO</label><label><input type="checkbox" id="payUsdc" '+(assets.includes(31566704)?'checked':'')+'> USDC</label><label><input type="checkbox" id="payAtls" '+(assets.includes(3804567837)?'checked':'')+'> ATLS</label></div></div>'+
    '<div class="field"><label>Network</label><select id="payNet"><option value="mainnet" '+(p.network!=='testnet'?'selected':'')+'>mainnet</option><option value="testnet" '+(p.network==='testnet'?'selected':'')+'>testnet</option></select></div>'+
    '<div class="row"><button class="btn primary" onclick="savePayments()">Save payments</button><span id="payErr" class="err"></span></div>';
}
window.savePayments=async()=>{
  const assets=[]; if(document.getElementById('payAlgo').checked) assets.push(0); if(document.getElementById('payUsdc').checked) assets.push(31566704); if(document.getElementById('payAtls').checked) assets.push(3804567837);
  const payments={merchant:document.getElementById('payMerchant').value.trim(),assets,network:document.getElementById('payNet').value};
  try{ const j=await api('/api/storefronts',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({slug:CUR.slug,name:CUR.name||'Untitled storefront',payments})}); CUR=j.storefront; await loadList(); renderEditor(); toast('Payments saved'); }catch(e){ document.getElementById('payErr').textContent=e.message; }
};
function publishView(s){
  const url=location.origin+'/s/'+(s.slug||''); const pub=s.status==='published';
  return '<div class="row" style="margin-bottom:8px"><span class="pill '+(pub?'published':'draft')+'">'+esc(s.status||'draft')+'</span><span class="mono grow">'+esc(url)+'</span>'+(s.__new?'':'<button class="btn sm" onclick="copyLink(\''+escJs(url)+'\')">Copy link</button><a class="btn sm" href="/s/'+esc(s.slug)+'" target="_blank" rel="noopener">Open ↗</a>')+'</div>'+
    '<div class="row">'+(s.__new?'<span class="muted">Save the storefront first.</span>':(pub?'<button class="btn" onclick="setPublish(false)">Unpublish</button>':'<button class="btn primary" onclick="setPublish(true)">Publish</button>'))+'<span id="pubErr" class="err"></span></div>'+
    '<div class="muted" style="margin-top:8px">'+(pub?'Live on /s/'+esc(s.slug)+'. Anyone with the link can browse and pay with Pera Wallet.':'Not published yet — publish to open the public page (owner preview works now).')+'</div>';
}
window.setPublish=async(v)=>{ try{ const j=await api('/api/storefronts/'+encodeURIComponent(CUR.slug)+'/publish',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({publish:v})}); CUR=j.storefront; await loadList(); renderEditor(); toast(v?'Published':'Unpublished'); }catch(e){ document.getElementById('pubErr').textContent=e.message; } };
window.copyLink=async(url)=>{ try{ await navigator.clipboard.writeText(url); toast('Link copied'); }catch(e){ toast(url); } };
window.signIn=async()=>{try{await DatomWallet.signIn(); location.reload();}catch(e){toast(e.message||'Sign in failed');}};
window.toggleAccent=()=>{};
await loadList();
if(SFS.length){ CUR=SFS[0]; await refresh(); }
`;

export function renderAccountPage(wallet: string): string {
  const shell = `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>My storefronts — datom.maps</title><style>${BASE_CSS}
.tabs{display:flex;gap:4px;border-bottom:1px solid var(--line);margin-bottom:14px}
.tab{padding:8px 12px;border-bottom:2px solid transparent;font-weight:600;color:var(--muted);font-size:13px;cursor:pointer}
.tab.active{color:var(--accent);border-bottom-color:var(--accent)}
.two{display:grid;grid-template-columns:300px 1fr;gap:16px}
@media(max-width:760px){.two{grid-template-columns:1fr}}
.sf-item{padding:10px;border:1px solid var(--line);border-radius:8px;cursor:pointer;margin-bottom:6px;background:#fff}
.sf-item.active{border-color:var(--accent);background:var(--accent-soft)}
.order-card{border:1px solid var(--line);border-radius:10px;padding:12px;margin-bottom:8px;background:#fff}
</style></head><body>
<div class="top"><a class="brand" href="/">datom.maps</a><span class="pill">merchant console</span><span class="grow"></span>
${wallet ? `<span class="mono" title="${esc(wallet)}">${esc(wallet.slice(0, 6))}…${esc(wallet.slice(-6))}</span><button class="btn" onclick="DatomWallet.signOut()">Log out</button>` : `<button class="btn primary" id="signinBtn" onclick="signIn()">Sign in with Pera Wallet</button>`}
</div>
<div class="wrap" id="acRoot" data-wallet="${esc(wallet)}">
${wallet ? `<h1 style="font-size:22px;margin:0 0 4px">My storefronts</h1>
<p class="muted" style="margin-bottom:16px">Signed in as <span class="mono">${esc(wallet)}</span> · every change is a datom in the datom store.</p>
<div class="two">
  <div>
    <div class="card"><div class="row" style="margin-bottom:8px"><b>Your storefronts</b><span class="grow"></span><button class="btn sm primary" onclick="newStorefront()">+ New</button></div>
      <div id="sfList"><div class="muted">Loading…</div></div></div>
  </div>
  <div>
    <div id="editor" class="card"><div class="empty">Pick a storefront or create a new one.</div></div>
    <div id="orders"></div>
  </div>
</div>
<script type="module">${walletClientJs()}
${ACCOUNT_CLIENT_JS}
</script>` : `<div class="card"><b>Sign in required</b><div class="muted">Connect your Algorand wallet with Pera to manage your storefronts. You will sign a one-time message (no transaction, no fee).</div></div>
<script type="module">${walletClientJs()}
window.signIn=async()=>{try{await DatomWallet.signIn(); location.reload();}catch(e){toast(e.message||'Sign in failed');}};
</script>`}
</div></body></html>`;
  return shell;
}
