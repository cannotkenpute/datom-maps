# Local contribution backend

Dependency: Pillow (`python3 -m pip install Pillow` if missing). No server changes are made by this module. Keep server bound to `127.0.0.1:8786`; this is not designed for network deployment.

## Integration with serve.py

At module level, add `from contributions import ContributionStore, handle_http` and instantiate `contribution_store = ContributionStore()`. At the **start** of `Handler.do_GET`, add:

```python
if handle_http(self, contribution_store):
    return
```

Add `Handler.do_POST`:

```python
def do_POST(self):
    if handle_http(self, contribution_store):
        return
    self.send_error(404)
```

Adapter accepts `localhost` or a literal loopback IP with the explicitly configured port (default 8786), and POST Origin, if present, must exactly match the Host and http scheme. For a different server port, pass `port=YOUR_PORT` to both `handle_http` calls; configure this value server-side, never from a request. Bind the server to loopback only. Do not add permissive CORS. The handler uses peer IP (not forwarded headers) for the persistent rate limit: default 10 successful submissions per IP per hour; local users share the same quota. Invalid submissions are not counted. Rate limits are not an identity or abuse-prevention solution for deployment.

`GET /api/place-contributions?place=<encoded-exact-id>` returns `{"reviews":[{"id":...,"stars":5,"text":"..."}],"photos":[{"id":...,"photo":"data:image/jpeg;base64,..."}],"average":5.0,"count":1}`. Only approved entries appear. Count/average cover ratings only; average is null without ratings. Treat text as untrusted: render as text, never HTML. Images are embedded as data URIs, so ensure CSP allows `img-src data:` if applicable.

`POST /api/place-contributions` JSON accepts `{"place":"exact-id","stars":1..5,"text":"optional","photo":"optional data URI"}`. Rating may be omitted for photo-only submissions; text requires a rating. `201 {"id":"...","status":"pending"}` means received, not published. Errors are JSON `{"error":"..."}`, with 400/403/404/413/415/429 as applicable. Place IDs must match the current places.json exactly. Text max 2,000 characters. Body max 3,000,000 bytes; decoded image max 2,000,000 bytes, 16M pixels; JPEG/PNG/WebP only, no animation. Images are decoded, orientation corrected, resized to 1600px, metadata discarded and re-encoded as JPEG.

## Moderation and storage

Data lives outside served directories in `~/.local/share/jolt-map-contributions/contributions.sqlite3` (directory 0700, database 0600), not in public datoms. With server stopped or running, from this directory:

```sh
python3 contributions.py list
python3 contributions.py show ID
python3 contributions.py approve ID
python3 contributions.py reject ID
python3 contributions.py pending ID
python3 contributions.py history ID
```

`show` emits JSON including the pending image data URI for inspection; do not share its output. `list --status all` lists all statuses. `--private-dir` and `--places` precede the command if overriding defaults. Deletion is disabled; rejection hides the contribution while retaining its private record. Every submission and moderation action is atomically recorded in append-only audit events with UTC timestamps; `history ID` displays them in sequence order. For existing records created before audit support, initialization records a `legacy_snapshot` of the current status at migration time; earlier transitions cannot be recovered. SQLite triggers prevent ordinary deletion of contributions and modification or deletion of audit events, but a database owner can bypass these controls; this is not a tamper-proof audit system. Avoid storing secrets or sensitive data. SQLite and OS backups remain the operator's responsibility.

Run `python3 -m unittest -v test_contributions` from this directory. Integration into the existing HTTP server and UI is a separate step.
