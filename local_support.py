"""Pure helpers for a future local Jolt integration; no server or files changed."""
import html
from urllib.parse import quote, urlsplit


def project_hours(places, snapshot):
    if not isinstance(places, list) or any(not isinstance(p, dict) or not isinstance(p.get('id'), str) for p in places):
        raise ValueError('invalid places')
    if not isinstance(snapshot, dict) or snapshot.get('protocol') != 'datom.world/d5' or snapshot.get('version') != 1 or not isinstance(snapshot.get('datoms'), list):
        raise ValueError('invalid snapshot')
    latest = {}
    for i, d in enumerate(snapshot['datoms']):
        if not isinstance(d, list) or len(d) != 5:
            raise ValueError('invalid datom')
        entity, attr, value, tx, meta = d
        if attr != 'opening_hours':
            continue
        if not isinstance(entity, str) or type(tx) is not int or not isinstance(meta, dict):
            raise ValueError('invalid hours datom')
        if entity not in latest or (tx, i) > latest[entity][0]:
            latest[entity] = ((tx, i), value, meta)
    result = []
    for original in places:
        p = dict(original)
        record = latest.get(p['id'])
        if record:
            p.pop('opening_hours', None)
            p.pop('opening_hours_metadata', None)
            _, value, meta = record
            if meta.get('op') != 'retract' and value is not None:
                p['opening_hours'], p['opening_hours_metadata'] = value, dict(meta)
        result.append(p)
    return result


def inject_preview(shell, place, origin, route='/maps/'):
    """Return crawler-readable page for a known exact place, not a JS mutation."""
    parsed = urlsplit(origin)
    if parsed.scheme not in ('http', 'https') or not parsed.netloc or parsed.path not in ('', '/') or parsed.query or parsed.fragment:
        raise ValueError('origin must be an HTTP(S) origin')
    if route not in ('/maps/', '/maps/mobile/') or not isinstance(place.get('id'), str) or not place['id']:
        raise ValueError('invalid route or ID')
    if shell.count('</head>') != 1:
        raise ValueError('invalid shell')
    origin = origin.rstrip('/')
    url = origin + route + quote(place['id'], safe='')
    title = str(place.get('name') or 'Location') + ' | datom.maps'
    parts = []
    for key, label in [('category', ''), ('address', ''), ('phone', 'Phone: '), ('opening_hours', 'Hours: '), ('website', 'Website: ')]:
        val = place.get(key)
        if isinstance(val, str) and val.strip():
            parts.append(label + ' '.join(val.split()))
    description = ' · '.join(parts) or 'Explore this location on datom.maps.'
    def tag(key, value, attr='property'):
        return '<meta ' + attr + '="' + html.escape(key, quote=True) + '" content="' + html.escape(value, quote=True) + '">'
    image = origin + '/maps/logo.png'
    tags = [tag('description', description, 'name'), tag('og:type', 'website'), tag('og:site_name', 'datom.maps'), tag('og:title', title), tag('og:description', description), tag('og:url', url), tag('og:image', image), tag('twitter:card', 'summary_large_image', 'name'), tag('twitter:title', title, 'name'), tag('twitter:description', description, 'name'), tag('twitter:image', image, 'name'), '<link rel="canonical" href="' + html.escape(url, quote=True) + '">']
    shell = shell.replace('<title>datom.maps — Philadelphia Chinatown</title>', '<title>' + html.escape(title) + '</title>', 1)
    return shell.replace('</head>', '\n'.join(tags) + '\n</head>', 1)
