import json
from pathlib import Path
import tempfile
import unittest

from ios.catalog import build_catalog


class IOSCatalogTest(unittest.TestCase):
    def test_preserves_exact_ids_and_uses_web_search_normalization(self):
        with tempfile.TemporaryDirectory() as directory:
            out = Path(directory)
            place = {'id': 'place:osm:42', 'name': 'Đồ Ăn', 'category': 'restaurant',
                     'lat': 39.95, 'lon': -75.15, 'status': 'open', 'source': 'osm',
                     'internal_test_field': 'not for the app'}
            build_catalog([place], {'restaurant': 'Food & Drink'}, out)
            catalog = json.loads((out / 'places.json').read_text())
            rows = (out / 'search.edn').read_text()
            self.assertEqual(catalog[0]['id'], place['id'])
            self.assertEqual(catalog[0]['category_group'], 'Food & Drink')
            self.assertNotIn('internal_test_field', catalog[0])
            self.assertEqual(rows, '[["do an restaurant" "Food & Drink" "datom.maps" "open" "place:osm:42"]]\n')

    def test_rejects_duplicate_place_ids(self):
        with tempfile.TemporaryDirectory() as directory:
            place = {'id': 'duplicate', 'name': 'A', 'lat': 0, 'lon': 0}
            with self.assertRaisesRegex(ValueError, 'Duplicate'):
                build_catalog([place, place], {}, Path(directory))
