import base64
import io
import json
import tempfile
import unittest
import subprocess
import sqlite3
from email.message import Message
from contributions import handle_http
from pathlib import Path
from PIL import Image

from contributions import ContributionStore, ContributionError


def image_uri():
    b = io.BytesIO()
    Image.new('RGB', (12, 8), 'red').save(b, format='PNG', pnginfo=None)
    return 'data:image/png;base64,' + base64.b64encode(b.getvalue()).decode()


class ContributionsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.places = self.root / 'places.json'
        self.places.write_text(json.dumps([{'id': 'place:one'}, {'id': 'place:two'}]))
        self.store = ContributionStore(self.root / 'private', self.places, rate_limit=2)

    def test_pending_approval_persistence_delete(self):
        record = self.store.submit({'place':'place:one', 'stars':5, 'text':'Nice'}, 'client')
        self.assertEqual(record['status'], 'pending')
        self.assertEqual(self.store.project('place:one')['count'], 0)
        self.store.moderate(record['id'], 'approved')
        store = ContributionStore(self.root / 'private', self.places)
        p = store.project('place:one')
        self.assertEqual((p['count'], p['average'], p['reviews'][0]['text']), (1, 5, 'Nice'))
        with self.assertRaises(ContributionError):
            store.delete(record['id'])
        self.assertEqual(store.project('place:one')['count'], 1)
        events = store.history(record['id'])
        self.assertEqual([e['status'] for e in events], ['pending', 'approved'])
        self.assertTrue(all(e['timestamp'].endswith('Z') for e in events))

    def test_photo_only_and_reencoded(self):
        r = self.store.submit({'place':'place:one', 'photo':image_uri()}, 'client')
        self.store.moderate(r['id'], 'approved')
        p = self.store.project('place:one')
        self.assertEqual(p['count'], 0)
        self.assertEqual(len(p['photos']), 1)
        self.assertTrue(p['photos'][0]['photo'].startswith('data:image/jpeg;base64,'))

    def test_moderator_can_inspect_pending_photo(self):
        record = self.store.submit({'place': 'place:one', 'photo': image_uri()}, 'client')
        detail = self.store.inspect(record['id'])
        self.assertEqual(detail['status'], 'pending')
        self.assertTrue(detail['photo'].startswith('data:image/jpeg;base64,'))

    def test_http_adapter_and_origin(self):
        class Handler:
            def __init__(self, method, path, data=b'', origin=None):
                self.command, self.path = method, path
                self.headers = Message()
                self.headers['Host'] = '127.0.0.1:8786'
                self.headers['Content-Type'] = 'application/json'
                self.headers['Content-Length'] = str(len(data))
                if origin: self.headers['Origin'] = origin
                self.rfile, self.wfile = io.BytesIO(data), io.BytesIO()
                self.client_address = ('127.0.0.1', 1234)
            def send_response(self, status): self.status = status
            def send_header(self, *args): pass
            def end_headers(self): pass
        payload = json.dumps({'place':'place:one', 'stars':4}).encode()
        h = Handler('POST', '/api/place-contributions', payload, 'https://evil.test')
        self.assertTrue(handle_http(h, self.store))
        self.assertEqual(h.status, 403)
        h = Handler('POST', '/api/place-contributions', payload, 'http://127.0.0.1:8786')
        handle_http(h, self.store)
        self.assertEqual(h.status, 201)
        self.assertEqual(json.loads(h.wfile.getvalue())['status'], 'pending')
        h = Handler('GET', '/api/place-contributions?place=place%3Aone')
        h.headers.replace_header('Host', 'evil.test:8786')
        handle_http(h, self.store)
        self.assertEqual(h.status, 403)
        h = Handler('GET', '/api/place-contributions?place=place%3Aone')
        handle_http(h, self.store)
        self.assertEqual(json.loads(h.wfile.getvalue())['count'], 0)

    def test_configured_loopback_port(self):
        class Handler:
            command = 'GET'
            path = '/api/place-contributions?place=place%3Aone'
            client_address = ('127.0.0.1', 1234)
            def __init__(self, host):
                self.headers = Message()
                self.headers['Host'] = host
                self.wfile = io.BytesIO()
            def send_response(self, status): self.status = status
            def send_header(self, *args): pass
            def end_headers(self): pass
        for host, status in [('localhost:9000', 200), ('127.0.0.1:9000', 200), ('[::1]:9000', 200), ('evil.test:9000', 403), ('127.0.0.1:8786', 403), ('localhost:9000@evil.test:9000', 403)]:
            h = Handler(host)
            handle_http(h, self.store, port=9000)
            self.assertEqual(h.status, status, host)

    def test_connections_closed_and_audit_is_append_only(self):
        with self.store._connect() as connection:
            pass
        with self.assertRaises(sqlite3.ProgrammingError):
            connection.execute('SELECT 1')
        r = self.store.submit({'place':'place:one', 'stars':2}, 'client')
        self.store.moderate(r['id'], 'rejected')
        self.store.moderate(r['id'], 'approved')
        self.assertEqual([x['status'] for x in self.store.history(r['id'])], ['pending', 'rejected', 'approved'])
        for query in ['DELETE FROM audit_events', "UPDATE audit_events SET status='approved'", 'DELETE FROM contributions']:
            with self.assertRaises(sqlite3.IntegrityError):
                with self.store._connect() as db:
                    db.execute(query)

    def test_legacy_migration_snapshot_is_idempotent(self):
        with self.store._connect() as db:
            db.execute("INSERT INTO contributions VALUES ('old','place:one',4,'old',NULL,'approved',1)")
        migrated = ContributionStore(self.root / 'private', self.places)
        self.assertEqual([e['event'] for e in migrated.history('old')], ['legacy_snapshot'])
        ContributionStore(self.root / 'private', self.places)
        self.assertEqual(len(migrated.history('old')), 1)
        self.assertEqual(migrated.project('place:one')['count'], 1)

    def test_cli_approves_pending(self):
        record = self.store.submit({'place':'place:one', 'stars':3}, 'client')
        subprocess.run(['python3', 'contributions.py', '--private-dir', str(self.root / 'private'), '--places', str(self.places), 'approve', record['id']], check=True)
        self.assertEqual(self.store.project('place:one')['count'], 1)

    def test_validation_and_rate_limit(self):
        for payload in [{'place':'place:one ' , 'stars':4}, {'place':'place:one','stars':True}, {'place':'place:one','stars':6}, {'place':'place:one','text':'abc'}, {'place':'place:one','photo':'data:image/png;base64,AAAA'}]:
            with self.assertRaises(ContributionError): self.store.submit(payload, 'bad')
        self.store.submit({'place':'place:one','stars':1}, 'client')
        self.store.submit({'place':'place:one','stars':2}, 'client')
        with self.assertRaises(ContributionError) as e: self.store.submit({'place':'place:one','stars':3}, 'client')
        self.assertEqual(e.exception.status, 429)

if __name__ == '__main__': unittest.main()
