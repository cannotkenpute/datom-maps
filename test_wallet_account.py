import base64
import hashlib
import json
import os
import socket
import subprocess
import tempfile
import time
import unittest
import urllib.error
import urllib.request

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

from wallet_auth import WalletStore, AuthError
from wallet_account import build_payment, broadcast, fetch_account, _micro_from_algo

KNOWN_ADDRESS = 'I3345FUQQ2GRBHFZQPLYQQX5HJMMRZMABCHRLWV6RCJYC6OO4MOLEUBEGU'


def wallet():
    key = Ed25519PrivateKey.generate()
    pub = key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    address = base64.b32encode(pub + hashlib.new('sha512_256', pub).digest()[-4:]).decode().rstrip('=')
    return key, address


class WalletAccountUnitTest(unittest.TestCase):
    def test_micro_from_algo_validation(self):
        self.assertEqual(_micro_from_algo('1'), 1_000_000)
        self.assertEqual(_micro_from_algo(0.5), 500_000)
        self.assertEqual(_micro_from_algo('1.234567'), 1_234_567)
        for bad in ('0', 0, -1, 'abc', True, None, ''):
            with self.assertRaises(AuthError):
                _micro_from_algo(bad)

    def test_build_payment_validates_to_and_amount(self):
        _, address = wallet()
        with self.assertRaises(AuthError):
            build_payment(address, 'not-an-address', 1)
        with self.assertRaises(AuthError):
            build_payment(address, KNOWN_ADDRESS, 0)
        with self.assertRaises(AuthError):
            build_payment(address, KNOWN_ADDRESS, -5)
        with self.assertRaises(AuthError):
            build_payment(address, KNOWN_ADDRESS, 1, note='x' * 1001)

    def test_build_payment_returns_unsigned_and_txid(self):
        _, address = wallet()
        result = build_payment(address, KNOWN_ADDRESS, 0.001, note='hello')
        self.assertIn('unsigned', result)
        self.assertIn('txid', result)
        self.assertEqual(len(result['txid']), 52)
        raw = base64.b64decode(result['unsigned'])
        self.assertTrue(len(raw) > 100)

    def test_broadcast_rejects_bad_payload(self):
        with self.assertRaises(AuthError):
            broadcast('not base64!!')
        with self.assertRaises(AuthError):
            broadcast(12345)


class WalletAccountHttpTest(unittest.TestCase):
    def test_wallet_endpoints_over_http(self):
        with tempfile.TemporaryDirectory() as directory, socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
            sock.close()
            env = dict(os.environ, DATOM_MAPS_PORT=str(port), DATOM_MAPS_WALLET_DIR=directory, DATOM_MAPS_CONTRIBUTIONS_DIR=directory + '/contributions')
            process = subprocess.Popen(['python3', '-u', 'serve.py'], cwd=os.path.dirname(os.path.abspath(__file__)), env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
            try:
                for _ in range(100):
                    try:
                        urllib.request.urlopen(f'http://127.0.0.1:{port}/v1/wallet/account', timeout=0.3)
                    except urllib.error.HTTPError as e:
                        if e.code == 401:
                            break
                    except OSError:
                        if process.poll() is not None:
                            self.fail(process.stderr.read().decode())
                        time.sleep(0.1)
                else:
                    self.fail('Server unavailable')

                key, address = wallet()
                def call(path, data=None, token=None, method=None):
                    headers = {'Content-Type': 'application/json'}
                    if token:
                        headers['Authorization'] = 'Bearer ' + token
                    request = urllib.request.Request(f'http://127.0.0.1:{port}' + path, data=json.dumps(data).encode() if data is not None else None, headers=headers, method=method)
                    with urllib.request.urlopen(request) as response:
                        return json.load(response)

                def call_raw(path, data=None, token=None, method=None):
                    headers = {'Content-Type': 'application/json'}
                    if token:
                        headers['Authorization'] = 'Bearer ' + token
                    request = urllib.request.Request(f'http://127.0.0.1:{port}' + path, data=json.dumps(data).encode() if data is not None else None, headers=headers, method=method)
                    try:
                        with urllib.request.urlopen(request) as response:
                            return response.status, json.load(response)
                    except urllib.error.HTTPError as e:
                        return e.code, json.loads(e.read())

                # Sign in.
                challenge = call('/v1/auth/algorand/challenge', {'address': address})
                sig = base64.b64encode(key.sign(b'MX' + challenge['message'].encode())).decode()
                token = call('/v1/auth/algorand/verify', {'address': address, 'challenge': challenge['challenge'], 'signature': sig})['token']

                # Account endpoint (fresh address -> empty tx list, numeric balance).
                account = call('/v1/wallet/account', token=token)
                self.assertEqual(account['address'], address)
                self.assertIn('balance', account)
                self.assertIn('transactions', account)
                self.assertIsInstance(account['balance'], (int, float))
                self.assertIsInstance(account['transactions'], list)

                # build-payment.
                built = call('/v1/wallet/build-payment', {'to': KNOWN_ADDRESS, 'amount': 0.001, 'note': 'hi'}, token)
                self.assertIn('unsigned', built)
                self.assertIn('txid', built)
                self.assertEqual(built['to'], KNOWN_ADDRESS)
                self.assertEqual(built['amount'], 0.001)

                # build-payment validation -> 400.
                status, body = call_raw('/v1/wallet/build-payment', {'to': 'bad', 'amount': 1}, token)
                self.assertEqual(status, 400)
                self.assertIn('error', body)

                # broadcast with garbage -> clear error (400 invalid base64).
                status, body = call_raw('/v1/wallet/broadcast', {'signed': '!!!'}, token)
                self.assertEqual(status, 400)
                self.assertIn('error', body)

                # broadcast valid-base64 garbage bytes -> 502 from algod (clear error).
                status, body = call_raw('/v1/wallet/broadcast', {'signed': base64.b64encode(b'garbage').decode()}, token)
                self.assertIn(status, (400, 502))
                self.assertIn('error', body)

                # Unauthenticated -> 401.
                status, _ = call_raw('/v1/wallet/account')
                self.assertEqual(status, 401)
            finally:
                process.terminate()
                process.wait(timeout=5)
                process.stderr.close()

    def test_fetch_account_real_mainnet(self):
        data = fetch_account(KNOWN_ADDRESS)
        self.assertEqual(data['address'], KNOWN_ADDRESS)
        self.assertIsInstance(data['balance'], (int, float))
        self.assertIsInstance(data['transactions'], list)
        if data['transactions']:
            tx = data['transactions'][0]
            for field in ('id', 'type', 'amount', 'sender', 'receiver', 'timestamp_iso'):
                self.assertIn(field, tx)


if __name__ == '__main__':
    unittest.main()
