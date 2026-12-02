"""Authenticated Algorand mainnet wallet view and payments.

GET  /v1/wallet/account        -> balance + recent transactions (Algonode, cached)
POST /v1/wallet/build-payment  -> unsigned payment txn (algosdk)
POST /v1/wallet/broadcast      -> submit signed txn to the network

All routes are Bearer-authenticated against the existing WalletStore sessions
and enforce the same Host/Origin checks as wallet_auth.handle_wallet_http.
Network/upstream failures surface as a clear 502 error JSON, never a crash.
"""
import base64
import binascii
import json
import threading
import time
import urllib.error
import urllib.request
from urllib.parse import urlsplit

from algosdk import encoding, transaction
from algosdk.v2client import algod

from wallet_auth import AuthError, public_key

ALGOD_BASE = 'https://mainnet-api.algonode.cloud/v2'
ALGOD_HOST = 'https://mainnet-api.algonode.cloud'
INDEXER_BASE = 'https://mainnet-idx.algonode.cloud/v2'
TIMEOUT_SECONDS = 6
CACHE_TTL_SECONDS = 30.0
MICRO_ALGO = 1_000_000.0
MAX_NOTE_BYTES = 1000

_cache = {}
_cache_lock = threading.Lock()
_client = None
_client_lock = threading.Lock()


def _algod_client():
    global _client
    with _client_lock:
        if _client is None:
            _client = algod.AlgodClient('', ALGOD_HOST, headers={'User-Agent': 'datom-maps-jolt/1.0'})
        return _client


def _get_json(url):
    request = urllib.request.Request(url, headers={'User-Agent': 'datom-maps-jolt/1.0'})
    with urllib.request.urlopen(request, timeout=TIMEOUT_SECONDS) as response:
        return json.loads(response.read())


def _micro_to_algo(value):
    try:
        return value / MICRO_ALGO
    except (TypeError, ValueError):
        return 0.0


def _tx_type(tx):
    return tx.get('tx-type') or 'unknown'


def _tx_amount_algo(tx):
    if _tx_type(tx) == 'pay':
        return _micro_to_algo((tx.get('payment-transaction') or {}).get('amount', 0))
    return 0.0


def _tx_receiver(tx):
    if _tx_type(tx) == 'pay':
        return (tx.get('payment-transaction') or {}).get('receiver')
    if _tx_type(tx) == 'axfer':
        return (tx.get('asset-transfer-transaction') or {}).get('receiver')
    return None


def _round_time_iso(value):
    try:
        return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime(int(value)))
    except (TypeError, ValueError, OSError):
        return None


def fetch_account(address):
    """Return {'address', 'balance', 'transactions'} for a mainnet address.

    Cached per address for CACHE_TTL_SECONDS. Balance and transactions are
    fetched independently so one failing upstream call does not discard the
    other; a total failure raises RuntimeError with a readable message.
    """
    now = time.time()
    with _cache_lock:
        cached = _cache.get(address)
        if cached and now - cached[0] < CACHE_TTL_SECONDS:
            return cached[1]

    balance = 0.0
    transactions = []
    errors = []

    try:
        account = _get_json(f'{ALGOD_BASE}/accounts/{address}')
        balance = _micro_to_algo(account.get('amount', 0))
    except (OSError, ValueError) as exc:
        errors.append(f'balance: {exc}')

    try:
        data = _get_json(f'{INDEXER_BASE}/accounts/{address}/transactions?limit=10')
        for tx in data.get('transactions') or []:
            transactions.append({
                'id': tx.get('id'),
                'type': _tx_type(tx),
                'amount': _tx_amount_algo(tx),
                'sender': tx.get('sender'),
                'receiver': _tx_receiver(tx),
                'timestamp_iso': _round_time_iso(tx.get('round-time')),
            })
    except (OSError, ValueError) as exc:
        errors.append(f'transactions: {exc}')

    if errors and not transactions:
        raise RuntimeError('; '.join(errors))

    result = {'address': address, 'balance': balance, 'transactions': transactions}
    if errors:
        result['warnings'] = errors

    with _cache_lock:
        _cache[address] = (now, result)
    return result


def _micro_from_algo(amount):
    if isinstance(amount, bool):
        raise AuthError('Invalid amount', 400)
    try:
        value = float(amount)
    except (TypeError, ValueError):
        raise AuthError('Invalid amount', 400) from None
    if not 0 < value:
        raise AuthError('Amount must be positive', 400)
    micro = int(round(value * MICRO_ALGO))
    if micro <= 0:
        raise AuthError('Amount is too small', 400)
    return micro


def build_payment(sender, to, amount, note=None):
    """Build an unsigned Algorand payment txn; returns {unsigned, txid, to, amount}."""
    if not isinstance(to, str):
        raise AuthError('Invalid recipient', 400)
    public_key(to)  # reuse base32 + checksum validation
    micro = _micro_from_algo(amount)
    note_bytes = b''
    if note is not None:
        if not isinstance(note, str):
            raise AuthError('Invalid note', 400)
        note_bytes = note.encode('utf-8')
        if len(note_bytes) > MAX_NOTE_BYTES:
            raise AuthError('Note is too long', 400)
    try:
        suggested = _algod_client().suggested_params()
        txn = transaction.PaymentTxn(sender, suggested, to, micro, note=note_bytes)
        unsigned = encoding.msgpack_encode(txn)  # base64 str in algosdk 2.x
        if isinstance(unsigned, (bytes, bytearray)):
            unsigned = base64.b64encode(unsigned).decode('ascii')
        return {
            'unsigned': unsigned,
            'txid': txn.get_txid(),
            'to': to,
            'amount': micro / MICRO_ALGO,
        }
    except AuthError:
        raise
    except Exception as exc:
        raise RuntimeError('Could not build payment: ' + str(exc)) from None


def broadcast(signed):
    """Submit a signed transaction; returns {'txid'} or raises RuntimeError."""
    if not isinstance(signed, str):
        raise AuthError('Invalid signed transaction', 400)
    try:
        raw = base64.b64decode(signed, validate=True)
    except (ValueError, binascii.Error):
        raise AuthError('Invalid signed transaction', 400) from None
    if not raw:
        raise AuthError('Invalid signed transaction', 400)
    request = urllib.request.Request(
        f'{ALGOD_BASE}/transactions',
        data=raw,
        method='POST',
        headers={'Content-Type': 'application/x-binary', 'User-Agent': 'datom-maps-jolt/1.0'},
    )
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT_SECONDS) as response:
            body = response.read()
    except urllib.error.HTTPError as exc:
        detail = ''
        try:
            detail = exc.read().decode('utf-8', 'replace')
        except Exception:
            pass
        raise RuntimeError(f'Broadcast rejected ({exc.code}): {detail}') from None
    except (urllib.error.URLError, OSError) as exc:
        raise RuntimeError('Could not reach the network: ' + str(exc)) from None
    try:
        result = json.loads(body)
    except ValueError:
        raise RuntimeError('Unexpected broadcast response') from None
    if not isinstance(result, dict) or not result.get('txid'):
        raise RuntimeError('Broadcast response missing txid')
    return {'txid': result['txid']}


def _authenticate(handler, store):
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
    return store.authenticate(token)


def _read_json_body(handler):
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
    return data


def handle_wallet_account_http(handler, store):
    """Route the wallet endpoints (GET account, POST build-payment/broadcast).

    Returns True when the request was handled (including error responses),
    False otherwise."""
    route = (handler.command, urlsplit(handler.path).path)
    if route == ('GET', '/v1/wallet/account'):
        action = 'account'
    elif route == ('POST', '/v1/wallet/build-payment'):
        action = 'build'
    elif route == ('POST', '/v1/wallet/broadcast'):
        action = 'broadcast'
    else:
        return False
    try:
        address = _authenticate(handler, store)
        if action == 'account':
            result = fetch_account(address)
        else:
            data = _read_json_body(handler)
            if action == 'build':
                result = build_payment(address, data.get('to'), data.get('amount'), data.get('note'))
            else:
                result = broadcast(data.get('signed'))
        status = 200
    except AuthError as exc:
        status, result = exc.status, {'error': str(exc)}
    except Exception as exc:  # upstream/network failures must not crash the handler
        status, result = 502, {'error': 'Wallet request failed: ' + str(exc)}
    body = json.dumps(result).encode()
    handler.send_response(status)
    handler.send_header('Content-Type', 'application/json; charset=utf-8')
    handler.send_header('Cache-Control', 'no-store')
    handler.send_header('X-Content-Type-Options', 'nosniff')
    handler.send_header('Content-Length', str(len(body)))
    handler.end_headers()
    handler.wfile.write(body)
    return True
