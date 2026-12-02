"""Local-only, private moderated contributions. See CONTRIBUTIONS.md."""
import argparse
import base64
import binascii
import io
from contextlib import contextmanager
import ipaddress
from datetime import datetime, timezone
import json
import os
import sqlite3
import time
import uuid
import warnings
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from PIL import Image, ImageOps, UnidentifiedImageError

MAX_BODY = 3_000_000
MAX_IMAGE = 2_000_000
MAX_PIXELS = 16_000_000
MAX_TEXT = 2000
DEFAULT_PLACES = Path.home() / 'Downloads/chinatown-maps-data/webapp/places.json'
DEFAULT_PRIVATE = Path.home() / '.local/share/jolt-map-contributions'


def utc_now():
    return datetime.now(timezone.utc).isoformat(timespec='microseconds').replace('+00:00', 'Z')


class ContributionError(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def clean_photo(value):
    if not isinstance(value, str) or len(value) > MAX_BODY:
        raise ContributionError('Invalid photo')
    try:
        header, encoded = value.split(',', 1)
        if header not in ('data:image/jpeg;base64', 'data:image/png;base64', 'data:image/webp;base64'):
            raise ValueError()
        raw = base64.b64decode(encoded, validate=True)
        if len(raw) > MAX_IMAGE:
            raise ValueError()
        with warnings.catch_warnings():
            warnings.simplefilter('error', Image.DecompressionBombWarning)
            with Image.open(io.BytesIO(raw)) as im:
                if im.format not in ('JPEG', 'PNG', 'WEBP') or im.width * im.height > MAX_PIXELS or getattr(im, 'n_frames', 1) != 1:
                    raise ValueError()
                im = ImageOps.exif_transpose(im)
                im.thumbnail((1600, 1600))
                if im.mode in ('RGBA', 'LA') or (im.mode == 'P' and 'transparency' in im.info):
                    rgba = im.convert('RGBA')
                    out = Image.new('RGB', rgba.size, 'white')
                    out.paste(rgba, mask=rgba.getchannel('A'))
                else:
                    out = im.convert('RGB')
                buf = io.BytesIO()
                out.save(buf, 'JPEG', quality=85, optimize=True)
                return buf.getvalue()
    except (ValueError, TypeError, binascii.Error, OSError, UnidentifiedImageError, Image.DecompressionBombError, Image.DecompressionBombWarning):
        raise ContributionError('Invalid photo') from None


class ContributionStore:
    def __init__(self, private_dir=DEFAULT_PRIVATE, places_file=DEFAULT_PLACES, rate_limit=10, rate_window=3600):
        self.private_dir = Path(private_dir)
        self.private_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
        os.chmod(self.private_dir, 0o700)
        self.db = self.private_dir / 'contributions.sqlite3'
        self.places_file = Path(places_file)
        self.rate_limit, self.rate_window = rate_limit, rate_window
        fd = os.open(self.db, os.O_CREAT | os.O_WRONLY, 0o600)
        os.close(fd)
        os.chmod(self.db, 0o600)
        with self._connect() as db:
            db.executescript('''CREATE TABLE IF NOT EXISTS contributions
              (id TEXT PRIMARY KEY, place TEXT NOT NULL, stars INTEGER, text TEXT NOT NULL,
               photo BLOB, status TEXT NOT NULL, created REAL NOT NULL);
              CREATE TABLE IF NOT EXISTS rate_events (client TEXT NOT NULL, created REAL NOT NULL);
              CREATE INDEX IF NOT EXISTS rate_idx ON rate_events(client, created);
              CREATE TABLE IF NOT EXISTS audit_events
                (sequence INTEGER PRIMARY KEY AUTOINCREMENT, contribution_id TEXT NOT NULL,
                 event TEXT NOT NULL, status TEXT NOT NULL, timestamp TEXT NOT NULL);
              CREATE INDEX IF NOT EXISTS audit_contribution_idx ON audit_events(contribution_id, sequence);
              CREATE TRIGGER IF NOT EXISTS audit_no_update BEFORE UPDATE ON audit_events
                BEGIN SELECT RAISE(ABORT, 'audit events are append-only'); END;
              CREATE TRIGGER IF NOT EXISTS audit_no_delete BEFORE DELETE ON audit_events
                BEGIN SELECT RAISE(ABORT, 'audit events are append-only'); END;
              CREATE TRIGGER IF NOT EXISTS contribution_no_delete BEFORE DELETE ON contributions
                BEGIN SELECT RAISE(ABORT, 'contributions cannot be deleted'); END;''')
            db.execute('BEGIN IMMEDIATE')
            db.execute('''INSERT INTO audit_events(contribution_id, event, status, timestamp)
                SELECT id, 'legacy_snapshot', status, ? FROM contributions c
                WHERE NOT EXISTS (SELECT 1 FROM audit_events a WHERE a.contribution_id=c.id)''', (utc_now(),))
        os.chmod(self.db, 0o600)

    @contextmanager
    def _connect(self):
        db = sqlite3.connect(self.db, timeout=10)
        try:
            db.row_factory = sqlite3.Row
            with db:
                yield db
        finally:
            db.close()

    def _place(self, place):
        if not isinstance(place, str) or not any(p.get('id') == place for p in json.loads(self.places_file.read_text())):
            raise ContributionError('Unknown place', 404)

    def submit(self, data, client):
        if not isinstance(data, dict) or set(data) - {'place', 'stars', 'text', 'photo'}:
            raise ContributionError('Invalid submission')
        place = data.get('place')
        self._place(place)
        stars = data.get('stars')
        if stars is not None and (type(stars) is not int or not 1 <= stars <= 5):
            raise ContributionError('Stars must be an integer from 1 to 5')
        text = data.get('text', '')
        if not isinstance(text, str) or len(text) > MAX_TEXT:
            raise ContributionError('Invalid text')
        text = text.strip()
        photo = clean_photo(data['photo']) if data.get('photo') else None
        if (text and stars is None) or (stars is None and photo is None):
            raise ContributionError('Provide a rating or photo; text requires a rating')
        if not isinstance(client, str) or not client or len(client) > 256:
            raise ContributionError('Invalid client')
        now = time.time()
        ident = uuid.uuid4().hex
        with self._connect() as db:
            db.execute('BEGIN IMMEDIATE')
            count = db.execute('SELECT count(*) FROM rate_events WHERE client=? AND created >= ?', (client, now - self.rate_window)).fetchone()[0]
            if count >= self.rate_limit:
                raise ContributionError('Rate limit exceeded', 429)
            db.execute('INSERT INTO rate_events VALUES (?, ?)', (client, now))
            db.execute('INSERT INTO contributions VALUES (?, ?, ?, ?, ?, ?, ?)', (ident, place, stars, text, photo, 'pending', now))
            db.execute('INSERT INTO audit_events(contribution_id,event,status,timestamp) VALUES (?,?,?,?)', (ident, 'submitted', 'pending', utc_now()))
        return {'id': ident, 'status': 'pending'}

    def project(self, place):
        self._place(place)
        with self._connect() as db:
            rows = db.execute("SELECT id, stars, text, photo, created FROM contributions WHERE place=? AND status='approved' ORDER BY created DESC, id", (place,)).fetchall()
        reviews = [{'id': r['id'], 'stars': r['stars'], 'text': r['text'], 'created_at': r['created']} for r in rows if r['stars'] is not None]
        photos = [{'id': r['id'], 'photo': 'data:image/jpeg;base64,' + base64.b64encode(r['photo']).decode('ascii'), 'created_at': r['created']} for r in rows if r['photo'] is not None]
        return {'reviews': reviews, 'photos': photos, 'average': sum(r['stars'] for r in reviews) / len(reviews) if reviews else None, 'count': len(reviews)}

    def list(self, status='pending'):
        if status not in ('pending', 'approved', 'rejected', 'all'):
            raise ContributionError('Invalid status')
        with self._connect() as db:
            q = 'SELECT id, place, stars, text, status, created, photo IS NOT NULL AS has_photo FROM contributions'
            rows = db.execute(q + ('' if status == 'all' else ' WHERE status=?') + ' ORDER BY created', () if status == 'all' else (status,)).fetchall()
        return [dict(r) for r in rows]

    def inspect(self, ident):
        with self._connect() as db:
            row = db.execute('SELECT * FROM contributions WHERE id=?', (ident,)).fetchone()
        if row is None:
            raise ContributionError('Not found', 404)
        result = dict(row)
        result['photo'] = ('data:image/jpeg;base64,' + base64.b64encode(result['photo']).decode('ascii')) if result['photo'] else None
        return result

    def history(self, ident):
        with self._connect() as db:
            if not db.execute('SELECT 1 FROM contributions WHERE id=?', (ident,)).fetchone():
                raise ContributionError('Not found', 404)
            rows = db.execute('SELECT sequence,event,status,timestamp FROM audit_events WHERE contribution_id=? ORDER BY sequence', (ident,)).fetchall()
        return [dict(row) for row in rows]

    def moderate(self, ident, status):
        if status not in ('approved', 'rejected', 'pending'):
            raise ContributionError('Invalid status')
        with self._connect() as db:
            db.execute('BEGIN IMMEDIATE')
            if not db.execute('UPDATE contributions SET status=? WHERE id=?', (status, ident)).rowcount:
                raise ContributionError('Not found', 404)
            db.execute('INSERT INTO audit_events(contribution_id,event,status,timestamp) VALUES (?,?,?,?)', (ident, 'moderated', status, utc_now()))

    def delete(self, ident):
        raise ContributionError('Deletion is disabled', 405)


def handle_http(handler, store, *, port=8786):
    """Handle matched path; return True if handled. No CORS; same-origin POST only."""
    request = urlsplit(handler.path)
    if request.path != '/api/place-contributions':
        return False
    try:
        host = handler.headers.get('Host', '')
        try:
            parsed = urlsplit('http://' + host)
            hostname = parsed.hostname
            loopback = hostname == 'localhost'
            if not loopback:
                loopback = ipaddress.ip_address(hostname).is_loopback
            valid = (loopback and type(port) is int and 1 <= port <= 65535
                     and parsed.port == port and parsed.username is None and parsed.password is None
                     and not parsed.path and not parsed.query and not parsed.fragment
                     and parsed.netloc == host and '%' not in host)
        except (ValueError, TypeError):
            valid = False
        if not valid:
            raise ContributionError('Forbidden host', 403)
        if handler.command == 'GET':
            args = parse_qs(request.query, keep_blank_values=True)
            if set(args) != {'place'} or len(args['place']) != 1:
                raise ContributionError('Exactly one place is required')
            result, status = store.project(args['place'][0]), 200
        elif handler.command == 'POST':
            origin = handler.headers.get('Origin')
            host = handler.headers.get('Host', '')
            if origin and origin != 'http://' + host:
                raise ContributionError('Forbidden origin or host', 403)
            if handler.headers.get_content_type() != 'application/json':
                raise ContributionError('Expected application/json', 415)
            length = handler.headers.get('Content-Length', '')
            if not length.isascii() or not length.isdigit() or int(length) > MAX_BODY:
                raise ContributionError('Invalid content length', 413)
            raw = handler.rfile.read(int(length))
            if len(raw) != int(length):
                raise ContributionError('Incomplete body')
            try:
                data = json.loads(raw)
            except (ValueError, UnicodeDecodeError):
                raise ContributionError('Invalid JSON') from None
            result, status = store.submit(data, handler.client_address[0]), 201
        else:
            raise ContributionError('Method not allowed', 405)
    except ContributionError as e:
        result, status = {'error': str(e)}, e.status
    payload = json.dumps(result, ensure_ascii=False).encode('utf-8')
    handler.send_response(status)
    handler.send_header('Content-Type', 'application/json; charset=utf-8')
    handler.send_header('Content-Length', str(len(payload)))
    handler.send_header('Cache-Control', 'no-store')
    handler.send_header('X-Content-Type-Options', 'nosniff')
    handler.end_headers()
    handler.wfile.write(payload)
    return True


def main():
    parser = argparse.ArgumentParser(description='Local moderation of private map contributions')
    parser.add_argument('--private-dir', default=str(DEFAULT_PRIVATE))
    parser.add_argument('--places', default=str(DEFAULT_PLACES))
    sub = parser.add_subparsers(dest='command', required=True)
    ls = sub.add_parser('list')
    ls.add_argument('--status', default='pending', choices=['pending', 'approved', 'rejected', 'all'])
    for name in ('show', 'history', 'approve', 'reject', 'pending'):
        p = sub.add_parser(name)
        p.add_argument('id')
    args = parser.parse_args()
    store = ContributionStore(args.private_dir, args.places)
    try:
        if args.command == 'list':
            print(json.dumps(store.list(args.status), ensure_ascii=False, indent=2))
        elif args.command == 'show':
            print(json.dumps(store.inspect(args.id), ensure_ascii=False, indent=2))
        elif args.command == 'history':
            print(json.dumps(store.history(args.id), ensure_ascii=False, indent=2))
        else:
            store.moderate(args.id, {'approve':'approved', 'reject':'rejected', 'pending':'pending'}[args.command])
    except ContributionError as e:
        parser.exit(1, str(e) + '\n')


if __name__ == '__main__':
    main()
