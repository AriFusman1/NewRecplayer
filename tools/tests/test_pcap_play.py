"""Tests of tools/pcap_play.py: choosing records and targets, and a whole run against a fake server.

Run: python3 -m unittest discover -s tools/tests
"""
import io
import json
import os
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
import pcap_play  # noqa: E402

CATALOG = {
    'categories': [
        {'id': 'c-radar', 'name': 'Radar', 'mode': 'UDP_SERVER', 'icdId': 'radar-v1'},
        {'id': 'c-gw', 'name': 'Gateway', 'mode': 'TCP_CLIENT', 'icdId': None},
    ],
    'tags': [{'id': 't-reg', 'name': 'regression'}, {'id': 't-night', 'name': 'night'}],
    'records': [
        {'id': 'r1', 'name': 'North', 'categoryId': 'c-radar', 'tagIds': ['t-reg'], 'icdId': None},
        {'id': 'r2', 'name': 'south', 'categoryId': 'c-radar', 'tagIds': ['t-reg', 't-night'], 'icdId': None},
        {'id': 'r3', 'name': 'Gate', 'categoryId': 'c-gw', 'tagIds': ['t-night'], 'icdId': None},
    ],
    'events': [
        {'id': 'e1', 'name': 'Launch', 'recordIds': ['r3', 'r1', 'gone'], 'targets': {'r1': {'host': '10.0.0.9', 'port': 7100}}},
    ],
}
ICDS = [{'id': 'radar-v1', 'settings': {'defaultHost': '10.0.0.1', 'defaultPort': 6000}}]


class SelectTest(unittest.TestCase):

    def names(self, records):
        return [record['name'] for record in records]

    def test_named_records_in_their_order_by_name_or_id(self):
        self.assertEqual(['south', 'North'], self.names(pcap_play.select_records(CATALOG, ['SOUTH', 'r1'])))

    def test_an_event_keeps_its_order_and_skips_deleted_records(self):
        self.assertEqual(['Gate', 'North'], self.names(pcap_play.select_records(CATALOG, event=CATALOG['events'][0])))

    def test_tags_must_all_match_and_categories_any(self):
        self.assertEqual(['south'], self.names(pcap_play.select_records(CATALOG, tags=['regression', 'night'])))
        self.assertEqual(['North', 'south'], self.names(pcap_play.select_records(CATALOG, categories=['radar'])))
        self.assertEqual(['Gate', 'North', 'south'], self.names(pcap_play.select_records(CATALOG, everything=True)))

    def test_nothing_chosen_or_unknown_names_are_refused(self):
        with self.assertRaisesRegex(pcap_play.PlayError, 'choose records'):
            pcap_play.select_records(CATALOG)
        with self.assertRaisesRegex(pcap_play.PlayError, "no tag named 'nope'"):
            pcap_play.select_records(CATALOG, tags=['nope'])
        with self.assertRaisesRegex(pcap_play.PlayError, 'no record matches'):
            pcap_play.select_records(CATALOG, event=CATALOG['events'][0], tags=['regression', 'night'])

    def test_two_records_with_one_name_need_the_id(self):
        catalog = dict(CATALOG, records=CATALOG['records'] + [{'id': 'r9', 'name': 'north', 'categoryId': 'c-radar', 'tagIds': []}])
        with self.assertRaisesRegex(pcap_play.PlayError, 'use the id'):
            pcap_play.select_records(catalog, ['North'])


class PlanTest(unittest.TestCase):

    def test_event_target_then_icd_default_then_command_line(self):
        records = pcap_play.select_records(CATALOG, ['North', 'south', 'Gate'])
        items = pcap_play.plan(records, CATALOG, ICDS, CATALOG['events'][0], host='127.0.0.1', port=5000)

        self.assertEqual([('10.0.0.9', 7100, 'event'), ('10.0.0.1', 6000, 'icd'), (None, 5000, 'command line')],
                         [(item['host'], item['port'], item['from']) for item in items])
        self.assertEqual({'recordId', 'host', 'port', 'sleepAfterMs', 'name', 'from'}, set(items[0]))

    def test_override_plays_everything_to_the_command_line_target(self):
        records = pcap_play.select_records(CATALOG, everything=True)
        items = pcap_play.plan(records, CATALOG, ICDS, CATALOG['events'][0], host='127.0.0.1', port=5000, override=True)

        self.assertEqual({('127.0.0.1', 5000), (None, 5000)}, {(item['host'], item['port']) for item in items})

    def test_a_record_without_target_is_named(self):
        with self.assertRaisesRegex(pcap_play.PlayError, 'no target for Gate'):
            pcap_play.plan(pcap_play.select_records(CATALOG, ['Gate', 'North']), CATALOG, ICDS)


def batch(status, statuses):
    items = [{'index': i, 'batch': i // 2, 'recordId': 'r%d' % i, 'recordName': 'rec%d' % i, 'host': '10.0.0.1', 'port': 6000 + i,
              'sessionId': 's%d' % i, 'status': s, 'failureCode': 'TARGET_UNREACHABLE' if s == 'FAILED' else None,
              'failureParams': None, 'messagesSent': 3, 'totalMessages': 3} for i, s in enumerate(statuses)]
    summary = {key: sum(1 for s in statuses if s == key.upper()) for key in ('pending', 'playing', 'completed', 'failed', 'stopped', 'skipped')}
    summary['total'] = len(statuses)
    return {'id': 'b1', 'name': 'Launch', 'status': status, 'summary': summary, 'batchSize': 2, 'batchCount': 1, 'speed': 1.0,
            'items': items}


class FakeServer(BaseHTTPRequestHandler):
    """Answers like the PCAP Player: the run plays for two polls, then ends as `final`."""

    posted = []
    polls = 0
    final = None

    def log_message(self, *args):
        pass

    def answer(self, value, status=200):
        body = json.dumps(value).encode('utf-8')
        self.send_response(status)
        self.send_header('content-type', 'application/json')
        self.send_header('content-length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == '/api/catalog':
            self.answer(CATALOG)
        elif self.path == '/api/icds':
            self.answer(ICDS)
        elif self.path == '/api/batches/b1':
            FakeServer.polls += 1
            self.answer(batch('RUNNING', ['PLAYING', 'PLAYING']) if FakeServer.polls < 2 else FakeServer.final)
        else:
            self.answer({'code': 'NOT_FOUND', 'message': 'No such endpoint'}, 404)

    def do_POST(self):
        length = int(self.headers.get('content-length', 0))
        FakeServer.posted.append((self.path, json.loads(self.rfile.read(length) or b'null')))
        if self.path == '/api/batches':
            self.answer(batch('RUNNING', ['PENDING', 'PENDING']), 201)
        else:
            self.answer(None, 204)


class RunTest(unittest.TestCase):

    def setUp(self):
        FakeServer.posted, FakeServer.polls = [], 0
        self.server = HTTPServer(('127.0.0.1', 0), FakeServer)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.base = 'http://127.0.0.1:%d' % self.server.server_port

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def play(self, *argv):
        out = io.StringIO()
        code = pcap_play.run(pcap_play.parse(['--base', self.base] + list(argv)), out=out, sleep=lambda seconds: None)
        return code, json.loads(out.getvalue())

    def test_a_run_that_completes_exits_0(self):
        FakeServer.final = batch('DONE', ['COMPLETED', 'COMPLETED'])

        code, summary = self.play('--event', 'launch', '--host', '127.0.0.1', '--port', '5000', '--batch-size', '2', '--speed', '5')

        self.assertEqual(0, code)
        self.assertEqual('DONE', summary['status'])
        self.assertEqual(['10.0.0.1:6000', '10.0.0.1:6001'], [record['target'] for record in summary['records']])
        path, body = FakeServer.posted[0]
        self.assertEqual('/api/batches', path)
        self.assertEqual(2, body['batchSize'])
        self.assertEqual(5.0, body['speed'])
        self.assertEqual('Launch', body['name'])
        self.assertEqual([{'recordId': 'r3', 'host': None, 'port': 5000, 'sleepAfterMs': 0},
                          {'recordId': 'r1', 'host': '10.0.0.9', 'port': 7100, 'sleepAfterMs': 0}], body['items'])

    def test_a_failed_record_exits_1(self):
        FakeServer.final = batch('DONE', ['COMPLETED', 'FAILED'])

        code, summary = self.play('--category', 'Radar')

        self.assertEqual(1, code)
        self.assertEqual('TARGET_UNREACHABLE', summary['records'][1]['failureCode'])

    def test_a_timeout_stops_the_run(self):
        FakeServer.final = batch('STOPPED', ['STOPPED', 'SKIPPED'])

        code, _ = self.play('--category', 'Radar', '--timeout', '0')

        self.assertEqual(1, code)
        self.assertEqual('/api/batches/b1/stop', FakeServer.posted[1][0])

    def test_dry_run_and_no_wait(self):
        code, plan = self.play('--tag', 'regression', '--dry-run')
        self.assertEqual(0, code)
        self.assertEqual([{'record': 'North', 'target': '10.0.0.1:6000', 'from': 'icd'}, {'record': 'south', 'target': '10.0.0.1:6000', 'from': 'icd'}],
                         plan['records'])
        self.assertEqual([], FakeServer.posted, 'nothing played')

        code, started = self.play('--tag', 'regression', '--no-wait')
        self.assertEqual(0, code)
        self.assertEqual('RUNNING', started['status'])
        self.assertEqual(0, FakeServer.polls)

    def test_server_errors_exit_2(self):
        out = io.StringIO()
        sys_stderr, sys.stderr = sys.stderr, io.StringIO()
        try:
            code = pcap_play.main(['--base', self.base, '--record', 'nobody'])
            error = json.loads(sys.stderr.getvalue())
        finally:
            sys.stderr = sys_stderr
        self.assertEqual(2, code)
        self.assertIn("no record named 'nobody'", error['error'])
        self.assertEqual('', out.getvalue())


if __name__ == '__main__':
    unittest.main()
