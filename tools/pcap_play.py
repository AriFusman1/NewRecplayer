#!/usr/bin/env python3
"""Plays records of a running PCAP Player from a script or CI job, waits, and reports what happened.

Usage examples (stdlib only, Python 3.8+):
  python3 tools/pcap_play.py --base http://pcap-player:8090 --event "Launch 2026-11-03"
  python3 tools/pcap_play.py --tag regression --category Radar --batch-size 5 --speed 5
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
  --batch-size N  records per batch (default: the server's replay limit); batches play one after another
  --spread-ports  records of one batch that share a target get the next free ports
  --speed X       1 = as recorded (default), up to 100
  --name, --by    the run's name and who started it (shown in Now Playing and History)
  --no-wait       start and print the run, do not wait
  --timeout S     stop the run after S seconds (exit code 1)

Output: a JSON summary on stdout (run id, status, counts, and per record its target, status, failure code
and messages sent). Exit code 0 when every record completed, 1 when any failed, was stopped or skipped,
2 for a bad request (unknown record, no target, server error).
"""
import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

POLL_SECONDS = 1.0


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


def summarize(run):
    """The JSON printed at the end."""
    return {
        'id': run['id'], 'name': run['name'], 'status': run['status'], 'summary': run['summary'],
        'batchSize': run['batchSize'], 'batchCount': run['batchCount'], 'speed': run['speed'],
        'records': [{
            'record': item['recordName'], 'batch': item['batch'] + 1,
            'target': ('%s:%s' % (item['host'], item['port'])) if item['host'] else ':%s' % item['port'],
            'status': item['status'], 'failureCode': item['failureCode'],
            'messagesSent': item['messagesSent'], 'totalMessages': item['totalMessages'],
        } for item in run['items']],
    }


def exit_code(run):
    return 0 if run['summary']['completed'] == run['summary']['total'] else 1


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
    parser.add_argument('--batch-size', type=int)
    parser.add_argument('--spread-ports', action='store_true')
    parser.add_argument('--speed', type=float, default=1.0)
    parser.add_argument('--name')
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
            'spreadPorts': args.spread_ports, 'name': args.name or (event['name'] if event else 'pcap_play'),
            'startedBy': args.by, 'speed': args.speed}
    if args.batch_size:
        body['batchSize'] = args.batch_size
    started = call(args.base, 'POST', '/api/batches', body)
    path = '/api/batches/' + urllib.parse.quote(started['id'])
    if args.no_wait:
        json.dump(summarize(started), out, indent=2)
        out.write('\n')
        return 0
    deadline = None if args.timeout is None else now() + args.timeout
    current = started
    try:
        while current['status'] == 'RUNNING':
            if deadline is not None and now() >= deadline:
                call(args.base, 'POST', path + '/stop', {'by': args.by + ' (timeout)'})
                deadline = None
            sleep(POLL_SECONDS)
            current = call(args.base, 'GET', path)
    except KeyboardInterrupt:
        call(args.base, 'POST', path + '/stop', {'by': args.by + ' (interrupted)'})
        current = call(args.base, 'GET', path)
    json.dump(summarize(current), out, indent=2)
    out.write('\n')
    return exit_code(current)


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
