import unittest
from local_support import project_hours, inject_preview

class SupportTests(unittest.TestCase):
    def test_projection_exact_ids_latest_retraction_and_provenance(self):
        places = [{'id': 'place:osm:1'}, {'id': 'place:overture:1'}]
        snap = {'protocol': 'datom.world/d5', 'version': 1, 'datoms': [
            ['place:osm:1', 'opening_hours', 'old', 1, {}],
            ['place:osm:1', 'opening_hours', 'new', 2, {'source': 'x'}]]}
        result = project_hours(places, snap)
        self.assertEqual(result[0]['opening_hours'], 'new')
        self.assertEqual(result[0]['opening_hours_metadata'], {'source': 'x'})
        self.assertNotIn('opening_hours', result[1])
        self.assertNotIn('opening_hours', places[0])
        snap['datoms'].append(['place:osm:1', 'opening_hours', 'new', 3, {'op': 'retract'}])
        self.assertNotIn('opening_hours', project_hours(places, snap)[0])

    def test_preview_escapes_values_and_has_encoded_url(self):
        shell = '<html><head><title>datom.maps — Philadelphia Chinatown</title></head></html>'
        p = {'id': 'place:osm:node1', 'name': 'A & <B>', 'opening_hours': 'Mo 10:00', 'address': '9th St'}
        page = inject_preview(shell, p, 'https://example.org', '/maps/')
        self.assertIn('A &amp; &lt;B&gt;', page)
        self.assertIn('https://example.org/maps/place%3Aosm%3Anode1', page)
        self.assertIn('property="og:description"', page)
        self.assertIn('Hours: Mo 10:00', page)
        self.assertIn('name="twitter:card"', page)
        self.assertEqual(page.count('</head>'), 1)

    def test_snapshot_validation(self):
        with self.assertRaises(ValueError): project_hours([], {'protocol':'bad'})
        with self.assertRaises(ValueError): project_hours([], {'protocol':'datom.world/d5','version':1,'datoms':[['bad']]})

if __name__ == '__main__': unittest.main()
