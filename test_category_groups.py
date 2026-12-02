import json
import tempfile
import unittest
from pathlib import Path

import category_groups as cg


class CategoryGroupTests(unittest.TestCase):
    def test_append_replays_without_changing_original(self):
        with tempfile.TemporaryDirectory() as d:
            log = Path(d) / 'events.jsonl'
            place = {'category': 'restaurant', 'name': 'A'}
            cg.append_mapping(log, 'restaurant', 'Food & Drink')
            cg.append_mapping(log, 'restaurant', 'Shopping')
            events = [json.loads(line) for line in log.read_text().splitlines()]
            self.assertEqual(len(events), 2)
            self.assertTrue(all(e['timestamp'].endswith('Z') for e in events))
            self.assertEqual(cg.group_place(place, cg.load_mapping(log))['category_group'], 'Shopping')
            self.assertEqual(place, {'category': 'restaurant', 'name': 'A'})

    def test_actual_data_is_preserved_and_fully_accounted_for(self):
        path = Path.home() / 'Downloads/chinatown-maps-data/webapp/places.json'
        if not path.exists():
            self.skipTest('local dataset unavailable')
        places = json.loads(path.read_text())
        mapping = cg.propose_mapping(places)
        grouped = [cg.group_place(p, mapping) for p in places]
        self.assertEqual(len(grouped), len(places))
        self.assertTrue(all({k: p.get(k) for k in p} == p for p in grouped))
        self.assertEqual(set(mapping), {p.get('category') for p in places})
        self.assertLess(len(set(mapping.values())), len(mapping))

    def test_unknown_and_null_are_safe(self):
        self.assertEqual(cg.group_place({'category': 'new'}, {})['category_group'], 'Other')
        self.assertEqual(cg.group_place({'category': None}, {None: 'Other'})['category_group'], 'Other')

    def test_invalid_events_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            log = Path(d) / 'events.jsonl'
            with self.assertRaises(ValueError):
                cg.append_mapping(log, 'restaurant', '')
            self.assertFalse(log.exists())

if __name__ == '__main__':
    unittest.main()
