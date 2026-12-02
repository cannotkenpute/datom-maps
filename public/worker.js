globalThis.joltQueue = [];
let active = null;
const pending = [];
let ready = false;
function next() {
  if (!ready || active || !pending.length) return;
  active = pending.shift();
  joltQueue.push(active.code);
}
globalThis.submitJolt = data => { pending.push(data); next(); };
globalThis.joltOut = (kind, text) => {
  if (kind === 'ready') { ready = true; next(); }
  else if ((kind === 'result' || kind === 'error') && active) {
    globalThis.receiveJolt({data: {id: active.id, kind, text}});
    active = null;
    next();
  }
};
const joltScript = document.createElement('script');
joltScript.async = false;
joltScript.src = '/maps/jolt-web.js';
if (document.readyState !== 'loading') {
  joltScript.onload = () => { if (!ready && typeof globalThis._program_start === 'function') globalThis._program_start(); };
} else {
  joltScript.onload = () => { if (!ready && document.readyState === 'complete' && typeof globalThis._program_start === 'function') globalThis._program_start(); };
}
document.head.append(joltScript);
