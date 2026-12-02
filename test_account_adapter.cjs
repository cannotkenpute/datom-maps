const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = () => fs.readFileSync('public/account-adapter.js', 'utf8');
function setup() {
  const calls = [], data = new Map(); let valid = true;
  const wallet = { async connect(){ return ['ADDRESS']; }, async signData(items, address, flag){ assert.equal(new TextDecoder().decode(items[0].data), 'message'); assert.equal(address,'ADDRESS'); assert.equal(flag,false); return [new Uint8Array(64).fill(7)]; }, async disconnect(){ calls.push('wallet-disconnect'); } };
  const window = { PeraConnect: { PeraWalletConnect: function(){ return wallet; } }, sessionStorage: { getItem:k=>data.get(k)||null, setItem:(k,v)=>data.set(k,v), removeItem:k=>data.delete(k) } };
  const fetch = async (url, options={}) => { calls.push([url,options]); let body;
    if(url.endsWith('challenge')) body={challenge:'nonce',message:'message'};
    else if(url.endsWith('verify')) { assert.equal(JSON.parse(options.body).signature, Buffer.alloc(64,7).toString('base64')); body={token:'secret',address:'ADDRESS'}; }
    else if(url==='/v1/me' && options.method==='PATCH') body={address:'ADDRESS',name:JSON.parse(options.body).name};
    else if(url==='/v1/me') body={address:'ADDRESS',name:'Alice'};
    else body={ok:true};
    return {ok:valid,status:valid?200:401,json:async()=>body}; };
  vm.runInNewContext(source(), {window,fetch,TextEncoder,Uint8Array,btoa:s=>Buffer.from(s,'binary').toString('base64')});
  return {api:window.JoltAccount,calls,data, invalidate(){valid=false;}};
}
test('connect signs exact challenge, restores and logs out', async()=>{const {api,calls,data}=setup(); assert.equal(await api.getSession(),null); assert.equal((await api.connect()).name,'Alice'); assert.equal((await api.getSession()).address,'ADDRESS'); assert.equal((await api.updateProfile('Bob')).name,'Bob'); await api.disconnect(); assert.equal(await api.getSession(),null); assert.equal(data.size,0); assert.ok(calls.some(x=>x[0]==='/v1/logout' && x[1].headers.Authorization==='Bearer secret'));});
test('expired session is cleared', async()=>{const s=setup(); await s.api.connect(); s.invalidate(); assert.equal(await s.api.getSession(),null); assert.equal(s.data.size,0);});
