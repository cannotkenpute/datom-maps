"""Export the public catalog and matching Jolt index; never mutate the source datoms."""
import argparse
import json
from pathlib import Path
import unicodedata

from category_groups import group_place, load_mapping
from local_support import project_hours

DISPLAY = ('id', 'name', 'lat', 'lon', 'category', 'category_group', 'address',
           'status', 'phone', 'website', 'opening_hours', 'source')
SEARCH = ('name', 'brand', 'category', 'canonical', 'address')


def build_catalog(places, mapping, output):
    catalog, rows, ids = [], [], set()
    for raw in places:
        place = group_place(raw, mapping)
        identifier = place['id']
        if not isinstance(identifier, str) or not identifier:
            raise ValueError('Expected a nonempty string place ID')
        if identifier in ids:
            raise ValueError(f'Duplicate place ID: {identifier}')
        ids.add(identifier)
        if not (-90 <= place['lat'] <= 90 and -180 <= place['lon'] <= 180):
            raise ValueError(f'Invalid coordinates: {identifier}')
        catalog.append({key: place[key] for key in DISPLAY if key in place})
        hay = ' '.join(str(place[key]) for key in SEARCH if place.get(key))
        normalized = ''.join(c for c in unicodedata.normalize('NFD', hay.lower()) if not unicodedata.combining(c))
        rows.append([normalized.replace('đ', 'd'), place['category_group'], 'datom.maps', place.get('status') or '', identifier])
    output.mkdir(parents=True, exist_ok=True)
    for name, data in [('places.json', catalog), ('search.edn', rows)]:
        if name.endswith('.edn'):
            payload = '[' + '\n'.join('[' + ' '.join(json.dumps(s, ensure_ascii=False) for s in row) + ']' for row in data) + ']\n'
        else:
            payload = json.dumps(data, ensure_ascii=False, separators=(',', ':'), allow_nan=False) + '\n'
        (output / name).write_text(payload, encoding='utf-8')


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--places', required=True, type=Path)
    parser.add_argument('--snapshot', type=Path)
    parser.add_argument('--output', type=Path, default=root / 'ios/resources')
    args = parser.parse_args()
    places = json.loads(args.places.read_text(encoding='utf-8'))
    if args.snapshot:
        places = project_hours(places, json.loads(args.snapshot.read_text(encoding='utf-8')))
    build_catalog(places, load_mapping(root / 'category_group_events.jsonl'), args.output)
    print(f'Projected {len(places)} places to {args.output}')


if __name__ == '__main__':
    main()
