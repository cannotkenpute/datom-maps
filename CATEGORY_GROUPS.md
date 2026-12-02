# Local category-group overlay

This is a proposed display grouping, not a change to the original category or canonical fields. `category_group_events.jsonl` is an append-only local history: each line records a UTC timestamp, exact original category (JSON null is supported), and group. Later events override earlier events during replay. Keep the file with the local data and back it up; do not edit or truncate existing lines. The proposal is heuristic and should be reviewed before display.

To inspect counts or unmapped source categories:

```sh
cd ~/Downloads/datom-maps-jolt
python3 category_groups.py report ~/Downloads/chinatown-maps-data/webapp/places.json category_group_events.jsonl
```

To correct a category, append a new timestamped event:

```sh
python3 category_groups.py set category_group_events.jsonl restaurant 'Food & Drink'
# For the null source category, use any placeholder plus --null:
python3 category_groups.py set category_group_events.jsonl ignored Other --null
```

A new category defaults to `Other` until explicitly assigned. To initialize a new, separate history, run `python3 category_groups.py seed PLACES NEW_EVENTS`; it refuses to overwrite an existing file. Seed writes one event per observed source category; it is not a transaction, so interruption can leave a partial history, detectable using `report`'s `unmapped` list. Append missing entries with `set` rather than overwriting it.

## Integration (not applied)

In the local server, import `load_mapping` and `group_place` from `category_groups`. Load the event log and apply `group_place(place, mapping)` to each response record before serializing; the returned copy retains all original fields and adds `category_group`. Reload the log on each request or invalidate a cached mapping when it changes so appended events take effect. In the UI, use `category_group` for the compact filter/legend, keeping the original `category` and `canonical` available for details and compatibility. Decide explicitly how filter URLs and counts should use the new field. Neither server nor UI has been changed by this module. This is local-only; no deployment is implied.

Run `python3 -m unittest test_category_groups -v` to verify the overlay. The dataset test runs against the local places file when available.
