import base64
import hashlib
import tempfile
import unittest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from wallet_auth import WalletStore, AuthError


def wallet():
    key = Ed25519PrivateKey.generate()
    pub = key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    address = base64.b32encode(pub + hashlib.new('sha512_256', pub).digest()[-4:]).decode().rstrip('=')
    return key, address


class WalletAuthTest(unittest.TestCase):
    def test_http_origin_and_host_validation_and_binding(self):
        import http.client, json, threading
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        from wallet_auth import handle_wallet_http
        with tempfile.TemporaryDirectory() as directory:
            store = WalletStore(directory)
            class Handler(BaseHTTPRequestHandler):
                def do_POST(self):
                    handle_wallet_http(self, store)
                def log_message(self, *args):
                    pass
            server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            port = server.server_address[1]
            def call(path, data, host, origin=None):
                conn = http.client.HTTPConnection('127.0.0.1', port)
                headers = {'Host': host, 'Content-Type': 'application/json'}
                if origin is not None: headers['Origin'] = origin
                conn.request('POST', path, json.dumps(data), headers)
                response = conn.getresponse()
                result = response.status, json.loads(response.read())
                conn.close()
                return result
            try:
                key, address = wallet()
                path = '/v1/auth/algorand/challenge'
                host = f'127.0.0.1:{port}'
                origin = 'http://' + host
                self.assertEqual(call(path, {'address': address}, f'evil.example:{port}', 'http://evil.example')[0], 403)
                self.assertEqual(call(path, {'address': address}, host, 'http://evil.example')[0], 403)
                status, challenge = call(path, {'address': address}, host, origin)
                self.assertEqual(status, 200)
                self.assertIn(origin, challenge['message'])
                signature = base64.b64encode(key.sign(b'MX' + challenge['message'].encode())).decode()
                verify = '/v1/auth/algorand/verify'
                payload = {'address': address, 'challenge': challenge['challenge'], 'signature': signature}
                localhost = f'localhost:{port}'
                self.assertNotEqual(call(verify, payload, localhost, 'http://' + localhost)[0], 200)
                self.assertEqual(call(verify, payload, host, origin)[0], 200)
            finally:
                server.shutdown()
                server.server_close()
                thread.join()

    def test_login_profile_and_logout(self):
        with tempfile.TemporaryDirectory() as directory:
            store = WalletStore(directory)
            key, address = wallet()
            challenge = store.challenge(address)
            signature = base64.b64encode(key.sign(b'MX' + challenge['message'].encode())).decode()
            token = store.verify(address, challenge['challenge'], signature)['token']
            self.assertEqual(store.me(token)['address'], address)
            self.assertEqual(store.update_profile(token, {'name': 'Alice'})['name'], 'Alice')
            with self.assertRaises(AuthError):
                store.verify(address, challenge['challenge'], signature)
            store.logout(token)
            with self.assertRaises(AuthError):
                store.me(token)

    def test_invalid_signature_and_profile_isolation(self):
        with tempfile.TemporaryDirectory() as directory:
            store = WalletStore(directory)
            key, address = wallet()
            other, other_address = wallet()
            c = store.challenge(address)
            bad = base64.b64encode(other.sign(b'MX' + c['message'].encode())).decode()
            with self.assertRaises(AuthError):
                store.verify(address, c['challenge'], bad)
            sig = base64.b64encode(key.sign(b'MX' + c['message'].encode())).decode()
            token = store.verify(address, c['challenge'], sig)['token']
            store.update_profile(token, {'name': 'Alice'})
            c2 = store.challenge(other_address)
            sig2 = base64.b64encode(other.sign(b'MX' + c2['message'].encode())).decode()
            token2 = store.verify(other_address, c2['challenge'], sig2)['token']
            self.assertEqual(store.me(token2)['name'], '')
            with self.assertRaises(AuthError):
                store.challenge(address[:-1] + ('A' if address[-1] != 'A' else 'B'))

    def test_http_route_is_exposed_by_map_server(self):
        import os, socket, subprocess, time, urllib.request, urllib.error
        with tempfile.TemporaryDirectory() as directory, socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
            sock.close()
            env = dict(os.environ, DATOM_MAPS_PORT=str(port), DATOM_MAPS_WALLET_DIR=directory, DATOM_MAPS_CONTRIBUTIONS_DIR=directory + '/contributions')
            process = subprocess.Popen(['python3', '-u', 'serve.py'], cwd=os.path.dirname(__file__), env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
            try:
                for _ in range(100):
                    try:
                        request = urllib.request.Request(f'http://127.0.0.1:{port}/v1/me')
                        urllib.request.urlopen(request, timeout=.3)
                    except urllib.error.HTTPError as e:
                        self.assertEqual(e.code, 401)
                        break
                    except OSError:
                        if process.poll() is not None:
                            self.fail(process.stderr.read().decode())
                        time.sleep(.1)
                else:
                    self.fail('Server unavailable')
                import json
                key, address = wallet()
                def call(path, data=None, token=None, method=None):
                    headers = {'Content-Type': 'application/json'}
                    if token: headers['Authorization'] = 'Bearer ' + token
                    request = urllib.request.Request(f'http://127.0.0.1:{port}' + path, data=json.dumps(data).encode() if data is not None else None, headers=headers, method=method)
                    with urllib.request.urlopen(request) as response:
                        return json.load(response)
                c = call('/v1/auth/algorand/challenge', {'address': address})
                sig = base64.b64encode(key.sign(b'MX' + c['message'].encode())).decode()
                token = call('/v1/auth/algorand/verify', {'address': address, 'challenge': c['challenge'], 'signature': sig})['token']
                call('/v1/me', {'name': 'Alice'}, token, 'PATCH')
                self.assertEqual(call('/v1/me', token=token)['name'], 'Alice')
                call('/v1/logout', {}, token)
                with self.assertRaises(urllib.error.HTTPError):
                    call('/v1/me', token=token)
            finally:
                process.terminate()
                process.wait(timeout=5)
                process.stderr.close()

    def test_challenge_limit(self):
        with tempfile.TemporaryDirectory() as directory:
            store = WalletStore(directory)
            _, address = wallet()
            for _ in range(10):
                store.challenge(address)
            with self.assertRaises(AuthError):
                store.challenge(address)

if __name__ == '__main__':
    unittest.main()
