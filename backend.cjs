const readline = require('node:readline');
const fs = require('node:fs');
const norm = s => s.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replaceAll('đ', 'd');
const literal = x => JSON.stringify(String(x ?? ''));
const places = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
const rows = places.map(p => '[' + [norm([p.name,p.brand,p.category,p.canonical,p.address].filter(Boolean).join(' ')),p.category,'datom.maps',p.status].map(literal).join(' ') + ']').join('\n');
global.joltQueue = [];
global.joltOut = (kind, text) => {
  if (kind === 'ready') {
    const lines = rows.split('\n');
    const init = [fs.readFileSync(__dirname + '/public/search.clj','utf8'), '(def rows [])'];
    for (let i = 0; i < lines.length; i += 40) init.push('(do (def rows (into rows [' + lines.slice(i,i+40).join('\n') + '])) nil)');
    init.push('"loaded"');
    joltQueue.unshift(...init);
  }
  else if (kind === 'error' || kind === 'result') console.log('DATOM ' + JSON.stringify({kind,text}));
};
readline.createInterface({input: process.stdin}).on('line', line => {
  const [q, cat, source, status] = JSON.parse(line);
  joltQueue.push('(matching-indices rows ' + [norm(q),cat,source,status].map(literal).join(' ') + ')');
});
require('./public/jolt-web.js');
