window.datomJoltSearch = async (places, q, cat, src, st) => {
  const response = await fetch('/api/search?' + new URLSearchParams({q, cat, src, st}));
  if (!response.ok || response.headers.get('X-Datom-Search-Engine') !== 'jolt') throw new Error('Jolt search unavailable');
  const indices = await response.json();
  return indices.map(i => places[i]);
};
