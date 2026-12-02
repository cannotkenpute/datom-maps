"""Pera signData authentication and private per-wallet profiles."""
import base64
import binascii
import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey


class AuthError(Exception):
    def __init__(self, message, status=401):
        super().__init__(message)
        self.status = status


def public_key(address):
    if not isinstance(address, str) or not re.fullmatch(r'[A-Z2-7]{58}', address):
        raise AuthError('Invalid address', 400)
    try:
        raw = base64.b32decode(address + '======', casefold=False)
        if base64.b32encode(raw).decode().rstrip('=') != address or len(raw) != 36 or not hmac.compare_digest(raw[32:], hashlib.new('sha512_256', raw[:32]).digest()[-4:]):
            raise ValueError()
        return raw[:32]
    except (ValueError, binascii.Error):
        raise AuthError('Invalid address', 400) from None


class WalletStore:
    def __init__(self, directory):
        directory = Path(directory)
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        os.chmod(directory, 0o700)
        self.db = directory / 'wallets.sqlite3'
        fd = os.open(self.db, os.O_CREAT | os.O_WRONLY, 0o600)
        os.close(fd)
        os.chmod(self.db, 0o600)
        with self.connect() as db:
            db.executescript('''CREATE TABLE IF NOT EXISTS challenges (nonce TEXT PRIMARY KEY, address TEXT NOT NULL, message TEXT NOT NULL, expires REAL NOT NULL);
                CREATE TABLE IF NOT EXISTS profiles (address TEXT PRIMARY KEY, name TEXT NOT NULL DEFAULT '');
                CREATE TABLE IF NOT EXISTS sessions (token_hash TEXT PRIMARY KEY, address TEXT NOT NULL, expires REAL NOT NULL);''')

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.db, timeout=10)
        try:
            with db:
                yield db
        finally:
            db.close()

    def challenge(self, address, origin='http://127.0.0.1:8786'):
        public_key(address)
        nonce = secrets.token_hex(32)
        message = 'Sign in to datom.maps as ' + address + '\nOrigin: ' + origin + '\n\n' + nonce
        with self.connect() as db:
            db.execute('BEGIN IMMEDIATE')
            db.execute('DELETE FROM challenges WHERE expires <= ?', (time.time(),))
            if db.execute('SELECT count(*) FROM challenges WHERE address=?', (address,)).fetchone()[0] >= 10:
                raise AuthError('Too many challenges', 429)
            if db.execute('SELECT count(*) FROM challenges').fetchone()[0] >= 10000:
                raise AuthError('Too many challenges', 429)
            db.execute('INSERT INTO challenges VALUES (?,?,?,?)', (nonce, address, message, time.time() + 300))
        return {'challenge': nonce, 'message': message}

    def verify(self, address, challenge, signature, origin='http://127.0.0.1:8786'):
        pub = public_key(address)
        if not isinstance(challenge, str) or not re.fullmatch('[0-9a-f]{64}', challenge) or not isinstance(signature, str) or len(signature) > 128:
            raise AuthError('Invalid challenge or signature')
        try:
            sig = base64.b64decode(signature, validate=True)
            if len(sig) != 64:
                raise ValueError()
        except (ValueError, binascii.Error):
            raise AuthError('Invalid signature') from None
        with self.connect() as db:
            db.execute('BEGIN IMMEDIATE')
            row = db.execute('SELECT address,message,expires FROM challenges WHERE nonce=?', (challenge,)).fetchone()
            expected = 'Sign in to datom.maps as ' + address + '\nOrigin: ' + origin + '\n\n' + challenge
            if not row or row[0] != address or row[2] <= time.time() or row[1] != expected:
                raise AuthError('Challenge expired or unknown')
            try:
                Ed25519PublicKey.from_public_bytes(pub).verify(sig, b'MX' + row[1].encode('utf-8'))
            except InvalidSignature:
                raise AuthError('Invalid signature') from None
            db.execute('DELETE FROM challenges WHERE nonce=?', (challenge,))
            db.execute('INSERT OR IGNORE INTO profiles(address) VALUES (?)', (address,))
            token = secrets.token_urlsafe(32)
            db.execute('DELETE FROM sessions WHERE expires <= ?', (time.time(),))
            db.execute('INSERT INTO sessions VALUES (?,?,?)', (hashlib.sha256(token.encode()).hexdigest(), address, time.time() + 86400 * 7))
        return {'token': token, 'address': address}

    def _address(self, db, token):
        if not isinstance(token, str) or not re.fullmatch(r'[A-Za-z0-9_-]{43}', token):
            raise AuthError('Unauthorized')
        row = db.execute('SELECT address FROM sessions WHERE token_hash=? AND expires>?', (hashlib.sha256(token.encode()).hexdigest(), time.time())).fetchone()
        if not row:
            raise AuthError('Unauthorized')
        return row[0]

    def authenticate(self, token):
        """Resolve a session token to its address (public wrapper around _address)."""
        with self.connect() as db:
            return self._address(db, token)

    def me(self, token):
        with self.connect() as db:
            address = self._address(db, token)
            row = db.execute('SELECT name FROM profiles WHERE address=?', (address,)).fetchone()
            return {'address': address, 'name': row[0]}

    def update_profile(self, token, data):
        if not isinstance(data, dict) or set(data) != {'name'} or not isinstance(data['name'], str) or len(data['name']) > 100:
            raise AuthError('Invalid profile', 400)
        with self.connect() as db:
            address = self._address(db, token)
            db.execute('UPDATE profiles SET name=? WHERE address=?', (data['name'].strip(), address))
            return {'address': address, 'name': data['name'].strip()}

    def logout(self, token):
        with self.connect() as db:
            self._address(db, token)
            db.execute('DELETE FROM sessions WHERE token_hash=?', (hashlib.sha256(token.encode()).hexdigest(),))


def handle_wallet_http(handler, store):
    path = urlsplit(handler.path).path
    routes = {('POST', '/v1/auth/algorand/challenge'), ('POST', '/v1/auth/algorand/verify'), ('GET', '/v1/me'), ('PATCH', '/v1/me'), ('POST', '/v1/logout')}
    if (handler.command, path) not in routes:
        return False
    try:
        port = handler.server.server_address[1]
        hosts = {f'127.0.0.1:{port}', f'localhost:{port}'}
        host_headers = handler.headers.get_all('Host', [])
        origin_headers = handler.headers.get_all('Origin', [])
        if len(host_headers) != 1 or host_headers[0] not in hosts or len(origin_headers) > 1:
            raise AuthError('Invalid host or origin', 403)
        origin = 'http://' + host_headers[0]
        if origin_headers and origin_headers[0] != origin:
            raise AuthError('Invalid host or origin', 403)
        token_header = handler.headers.get('Authorization', '')
        token = token_header[7:] if token_header.startswith('Bearer ') else ''
        data = {}
        if handler.command in ('POST', 'PATCH') and path != '/v1/logout':
            if handler.headers.get_content_type() != 'application/json':
                raise AuthError('JSON required', 415)
            length = handler.headers.get('Content-Length', '')
            if not length.isdigit() or not 0 < int(length) <= 4096:
                raise AuthError('Invalid body length', 400)
            try:
                data = json.loads(handler.rfile.read(int(length)))
            except (ValueError, UnicodeDecodeError):
                raise AuthError('Invalid JSON', 400) from None
            if not isinstance(data, dict):
                raise AuthError('Invalid JSON', 400)
        if path.endswith('/challenge'):
            result = store.challenge(data.get('address'), origin)
        elif path.endswith('/verify'):
            result = store.verify(data.get('address'), data.get('challenge'), data.get('signature'), origin)
        elif path == '/v1/logout':
            store.logout(token)
            result = {'ok': True}
        elif handler.command == 'PATCH':
            result = store.update_profile(token, data)
        else:
            result = store.me(token)
        status = 200
    except AuthError as e:
        status, result = e.status, {'error': str(e)}
    body = json.dumps(result).encode()
    handler.send_response(status)
    handler.send_header('Content-Type', 'application/json; charset=utf-8')
    handler.send_header('Cache-Control', 'no-store')
    handler.send_header('X-Content-Type-Options', 'nosniff')
    handler.send_header('Content-Length', str(len(body)))
    handler.end_headers()
    handler.wfile.write(body)
    return True
