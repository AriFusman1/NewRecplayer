#!/usr/bin/env python3
"""Plays records of a running PCAP Player from a script or CI job, waits, and reports what happened.

Usage examples (stdlib only, Python 3.8+):
  python3 tools/pcap_play.py --base http://pcap-player:8090 --event "Launch 2026-11-03"
  python3 tools/pcap_play.py --tag regression --category Radar --speed 5
  python3 tools/pcap_play.py --record "north radar" --record "south radar" --host 10.0.0.7 --port 6000
  python3 tools/pcap_play.py --event Launch --dry-run          # print the plan, play nothing

Which records (names or ids; names are matched without case):
  --record R      these records, in this order (repeatable); the filters below are then ignored
  --event E       the event's records, in the event's order
  --tag T         records with this tag (repeat: records with all of them)
  --category C    records of this category (repeat: any of them)
  --all           every record (needed when no selector is given)

Where each record plays, first match wins:
  1. the event's remembered target for the record (with --event; set by "Play event" in the UI);
  2. the default target of the record's ICD (ICDs page);
  3. --host / --port.
  --override plays every record to --host / --port. A TCP client record (the service connects to us) only
  takes the port. Records without a target stop the run before it starts (exit code 2).

How:
  The records start together ("Play together"; one record is a plain Play), so there must be a free slot for
  each of them (the server's replay limit, 10 by default) and each needs its own target.
  --speed X       1 = as recorded (default), up to 100
  --by NAME       who started it (shown in Now Playing and History)
  --no-wait       start and print the replays, do not wait
  --timeout S     stop the replays after S seconds (exit code 1)

Output: a JSON summary on stdout (counts, and per record its target, result, failure code and messages
sent, from History). Exit code 0 when every record completed, 1 when any failed or was stopped, 2 for a
bad request (unknown record, no target, not enough free slots, server error).
"""
import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

POLL_SECONDS = 1.0
#: after the replays end, how long to wait for their History entries
HISTORY_WAIT_SECONDS = 15


class PlayError(Exception):
    """A request that cannot be played (exit code 2)."""


# ----------------------------------------------------------------------------- HTTP

def call(base, method, path, body=None):
    data = None if body is None else json.dumps(body).encode('utf-8')
    request = urllib.request.Request(base.rstrip('/') + path, data=data, method=method,
                                     headers={'content-type': 'application/json', 'accept': 'application/json'})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            text = response.read().decode('utf-8')
            return json.loads(text) if text else None
    except urllib.error.HTTPError as e:
        text = e.read().decode('utf-8', 'replace')
        try:
            answer = json.loads(text)
        except ValueError:
            answer = {'message': text}
        raise PlayError('%s %s: %s %s' % (method, path, answer.get('code', e.code), answer.get('message', ''))) from e
    except urllib.error.URLError as e:
        raise PlayError('cannot reach %s: %s' % (base, e.reason)) from e


# ----------------------------------------------------------------------------- choosing records and targets

def find(items, wanted, what):
    """The item whose id is `wanted`, else the one whose name matches without case."""
    for item in items:
        if item['id'] == wanted:
            return item
    matches = [item for item in items if item['name'].strip().lower() == wanted.strip().lower()]
    if not matches:
        raise PlayError('no %s named %r' % (what, wanted))
    if len(matches) > 1:
        raise PlayError('%d %ss are named %r: use the id' % (len(matches), what, wanted))
    return matches[0]


def select_records(catalog, records=(), event=None, tags=(), categories=(), everything=False):
    """The records to play, in order: the named ones, else the event's / all, filtered by tags and categories."""
    by_id = {record['id']: record for record in catalog['records']}
    if records:
        return [find(catalog['records'], wanted, 'record') for wanted in records]
    if event is None and not tags and not categories and not everything:
        raise PlayError('choose records: --record, --event, --tag, --category or --all')
    if event is not None:
        chosen = [by_id[record_id] for record_id in event['recordIds'] if record_id in by_id]
    else:
        chosen = sorted(catalog['records'], key=lambda record: record['name'].lower())
    tag_ids = {find(catalog['tags'], tag, 'tag')['id'] for tag in tags}
    category_ids = {find(catalog['categories'], category, 'category')['id'] for category in categories}
    chosen = [record for record in chosen if tag_ids.issubset(record['tagIds'])]
    if category_ids:
        chosen = [record for record in chosen if record['categoryId'] in category_ids]
    if not chosen:
        raise PlayError('no record matches')
    return chosen


def plan(records, catalog, icds, event=None, host=None, port=None, override=False):
    """One item per record: {recordId, host, port, sleepAfterMs} plus 'name' and 'from' (where the target came from)."""
    categories = {category['id']: category for category in catalog['categories']}
    settings = {icd['id']: icd.get('settings') or {} for icd in icds}
    saved = (event or {}).get('targets') or {}
    items, missing = [], []
    for record in records:
        category = categories.get(record['categoryId']) or {}
        listens = category.get('mode') == 'TCP_CLIENT'
        icd = settings.get(record.get('icdId') or category.get('icdId') or '', {})
        candidates = [] if override else [
            ('event', saved.get(record['id'], {}).get('host'), saved.get(record['id'], {}).get('port')),
            ('icd', icd.get('defaultHost'), icd.get('defaultPort')),
        ]
        candidates.append(('command line', host, port))
        chosen = next(((source, h, p) for source, h, p in candidates if p and (listens or h)), None)
        if chosen is None:
            missing.append(record['name'])
            continue
        source, target_host, target_port = chosen
        items.append({'recordId': record['id'], 'host': None if listens else target_host, 'port': int(target_port),
                      'sleepAfterMs': 0, 'name': record['name'], 'from': source})
    if missing:
        raise PlayError('no target for %s: give --host and --port' % ', '.join(missing))
    return items


def summarize(items, entries, status):
    """The JSON printed at the end: one row per record, its result from History (PENDING when not there yet)."""
    by_session = {entry.get('sessionId'): entry for entry in entries}
    records, counts = [], {'total': len(items), 'completed': 0, 'failed': 0, 'stopped': 0, 'pending': 0}
    for item in items:
        entry = by_session.get(item.get('sessionId'))
        result = entry['result'] if entry else 'PENDING'
        counts[result.lower()] = counts.get(result.lower(), 0) + 1
        records.append({
            'record': item['name'],
            'target': ('%s:%s' % (item['host'], item['port'])) if item['host'] else ':%s' % item['port'],
            'sessionId': item.get('sessionId'), 'result': result,
            'failureCode': entry.get('failureCode') if entry else None,
            'messagesSent': entry.get('messagesSent', 0) if entry else 0,
            'totalMessages': entry.get('totalMessages', 0) if entry else 0,
        })
    return {'status': status, 'summary': counts, 'records': records}


def exit_code(summary):
    return 0 if summary['summary']['completed'] == summary['summary']['total'] else 1


# ----------------------------------------------------------------------------- main

def parse(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--base', default='http://localhost:8090', help='the PCAP Player URL')
    parser.add_argument('--record', action='append', default=[])
    parser.add_argument('--event')
    parser.add_argument('--tag', action='append', default=[])
    parser.add_argument('--category', action='append', default=[])
    parser.add_argument('--all', action='store_true')
    parser.add_argument('--host')
    parser.add_argument('--port', type=int)
    parser.add_argument('--override', action='store_true')
    parser.add_argument('--speed', type=float, default=1.0)
    parser.add_argument('--by', default='pcap_play')
    parser.add_argument('--no-wait', action='store_true')
    parser.add_argument('--timeout', type=float)
    parser.add_argument('--dry-run', action='store_true')
    args = parser.parse_args(argv)
    if args.override and (args.port is None or (args.host is None and not args.dry_run)):
        parser.error('--override needs --host and --port')
    return args


def run(args, out=sys.stdout, sleep=time.sleep, now=time.monotonic):
    catalog = call(args.base, 'GET', '/api/catalog')
    icds = call(args.base, 'GET', '/api/icds')
    event = find(catalog['events'], args.event, 'event') if args.event else None
    records = select_records(catalog, args.record, event, args.tag, args.category, args.all)
    items = plan(records, catalog, icds, event, args.host, args.port, args.override)
    if args.dry_run:
        json.dump({'records': [{'record': item['name'], 'target': '%s:%s' % (item['host'] or '', item['port']), 'from': item['from']}
                               for item in items]}, out, indent=2)
        out.write('\n')
        return 0
    body = {'items': [{key: item[key] for key in ('recordId', 'host', 'port', 'sleepAfterMs')} for item in items],
            'startedBy': args.by, 'speed': args.speed}
    if len(items) == 1:
        views = [call(args.base, 'POST', '/api/sessions', dict(body, playlist=False))]
    else:
        views = call(args.base, 'POST', '/api/sessions/group', body)
    for item, view in zip(items, views):
        item['sessionId'] = view['id']
    ids = {item['sessionId'] for item in items}
    if args.no_wait:
        dump(summarize(items, [], 'RUNNING'), out)
        return 0
    deadline = None if args.timeout is None else now() + args.timeout
    status = 'DONE'

    def stop(by):
        for session_id in ids:
            try:
                call(args.base, 'POST', '/api/sessions/%s/stop' % urllib.parse.quote(session_id), {'by': by})
            except PlayError:
                pass  # it ended meanwhile

    try:
        while ids & {view['id'] for view in call(args.base, 'GET', '/api/sessions')}:
            if deadline is not None and now() >= deadline:
                stop(args.by + ' (timeout)')
                status, deadline = 'STOPPED', None
            sleep(POLL_SECONDS)
    except KeyboardInterrupt:
        stop(args.by + ' (interrupted)')
        status = 'STOPPED'
    entries = []
    history_deadline = now() + HISTORY_WAIT_SECONDS
    while True:
        entries = [entry for entry in call(args.base, 'GET', '/api/history') if entry.get('sessionId') in ids]
        if len(entries) >= len(ids) or now() >= history_deadline:
            break
        sleep(POLL_SECONDS)
    summary = summarize(items, entries, status)
    dump(summary, out)
    return exit_code(summary)


def dump(value, out):
    json.dump(value, out, indent=2)
    out.write('\n')


def main(argv=None):
    args = parse(sys.argv[1:] if argv is None else argv)
    try:
        return run(args)
    except PlayError as e:
        json.dump({'error': str(e)}, sys.stderr)
        sys.stderr.write('\n')
        return 2


if __name__ == '__main__':
    sys.exit(main())
