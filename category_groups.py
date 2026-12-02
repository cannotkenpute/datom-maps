"""Local, append-only category group overlay; source records are never edited.

Run `python3 category_groups.py seed PLACES EVENTS` once, then `report`.
The seed is a proposal: inspect it and append corrections with `set`.
"""
import argparse
from collections import Counter
from datetime import datetime, timezone
import fcntl
import json
import os
from pathlib import Path


def suggest(category):
    """Suggest a broad group for a source category, not a claim of fact."""
    if not category:
        return 'Other'
    c = category.lower()
    groups = [
        ('Food & Drink', ('restaurant', 'eatery', 'cafe', 'coffee', 'fast_food', 'food_truck', 'food_service', 'beverage_venue', 'amenity:bar', 'amenity:pub', 'biergarten', 'winery', 'smoothie', 'lounge', 'ice_cream', 'bar')),
        ('Groceries & Markets', ('food_and_beverage_store', 'farmers_market', 'farm', 'supermarket', 'butcher', 'greengrocer', 'seafood', 'grocery', 'bakery', 'pastry', 'cheese', 'chocolate', 'shop:deli', 'shop:tea', 'marketplace', 'convenience_store', 'shop:convenience')),
        ('Health & Wellness', ('health', 'medical', 'clinic', 'hospital', 'dental', 'medicine', 'pharmacy', 'diagnostics', 'rehabilitation', 'optician', 'herbalist', 'wellness', 'massage', 'senior_living')),
        ('Beauty & Personal Care', ('beauty', 'hairdresser', 'personal_or_beauty', 'tattoo')),
        ('Community & Government', ('community', 'civic_', 'government', 'police', 'fire_station', 'political', 'labor_union', 'worship', 'religious', 'social_', 'youth_', 'family_service', 'childcare', 'prison', 'post_office')),
        ('Education', ('education', 'school', 'college', 'university', 'learning', 'research_institute', 'campus')),
        ('Arts & Entertainment', ('art_', 'arts_', 'artwork', 'gallery', 'museum', 'music_venue', 'theatre', 'theater', 'cinema', 'comedy', 'nightclub', 'dance_club', 'event_venue', 'conference_centre', 'radio_station', 'arcade', 'entertainment', 'monument', 'historic_site', 'attraction')),
        ('Travel & Transport', ('parking', 'transit', 'train_station', 'transportation', 'bicycle_rental', 'car_sharing', 'gas_station', 'fuel', 'automotive', 'auto_dealer', 'travel_service', 'travel_agency', 'tourism:information')),
        ('Parks & Recreation', ('park', 'sport', 'fitness', 'gym', 'recreation', 'plaza')),
        ('Hotels & Lodging', ('hotel', 'lodging', 'tourism:apartment')),
        ('Shopping', ('store', 'shopping', 'shop:', 'mall', 'wholesaler')),
        ('Professional & Business Services', ('service', 'office', 'attorney', 'law_firm', 'bank', 'financial', 'atm', 'manufacturer', 'supplier', 'distributor', 'storage', 'utility_provider', 'photographer', 'condominium')),
    ]
    for name, terms in groups:
        if any(term in c for term in terms):
            return name
    return 'Other'


def propose_mapping(places):
    return {p.get('category'): suggest(p.get('category')) for p in places}


def group_place(place, mapping):
    return {**place, 'category_group': mapping.get(place.get('category'), 'Other')}


def _validate(category, group):
    if category is not None and (not isinstance(category, str) or not category.strip()):
        raise ValueError('category must be a nonempty string or null')
    if not isinstance(group, str) or not group.strip():
        raise ValueError('group must be a nonempty string')


def append_mapping(path, category, group):
    _validate(category, group)
    event = {'timestamp': datetime.now(timezone.utc).isoformat(timespec='microseconds').replace('+00:00', 'Z'),
             'category': category, 'group': group}
    # The lock serializes concurrent writers; O_APPEND never truncates old history.
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    with os.fdopen(fd, 'a', encoding='utf-8') as f:
        fcntl.flock(f, fcntl.LOCK_EX)
        f.write(json.dumps(event, ensure_ascii=False) + '\n')
        f.flush()
        os.fsync(f.fileno())
        fcntl.flock(f, fcntl.LOCK_UN)
    return event


def load_mapping(path):
    mapping = {}
    path = Path(path)
    if not path.exists():
        return mapping
    with path.open(encoding='utf-8') as f:
        for number, line in enumerate(f, 1):
            try:
                e = json.loads(line)
                _validate(e['category'], e['group'])
                datetime.fromisoformat(e['timestamp'].replace('Z', '+00:00'))
                mapping[e['category']] = e['group']
            except (ValueError, KeyError, TypeError) as exc:
                raise ValueError(f'invalid event at line {number}') from exc
    return mapping


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    for command in ('seed', 'report'):
        p = sub.add_parser(command)
        p.add_argument('places', type=Path)
        p.add_argument('events', type=Path)
    p = sub.add_parser('set')
    p.add_argument('events', type=Path)
    p.add_argument('category', help='source category, or --null for null')
    p.add_argument('group')
    p.add_argument('--null', action='store_true')
    args = parser.parse_args()
    if args.command == 'set':
        print(json.dumps(append_mapping(args.events, None if args.null else args.category, args.group)))
        return
    places = json.loads(args.places.read_text(encoding='utf-8'))
    if args.command == 'seed':
        # Exclusive creation prevents accidental reseeding or replacing history.
        fd = os.open(args.events, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        os.close(fd)
        for category, group in propose_mapping(places).items():
            append_mapping(args.events, category, group)
    mapping = load_mapping(args.events)
    counts = Counter(group_place(p, mapping)['category_group'] for p in places)
    print(json.dumps({'places': len(places), 'source_categories': len({p.get('category') for p in places}),
                      'mapped_categories': len(mapping), 'groups': dict(counts.most_common()),
                      'unmapped': sorted({str(p.get('category')) for p in places if p.get('category') not in mapping})}, indent=2))


if __name__ == '__main__':
    main()
