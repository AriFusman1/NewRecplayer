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


class FakeServer(BaseHTTPRequestHandler):
    """Answers like the PCAP Player: the replays run for two polls, then their History entries end as `results`."""

    posted = []
    polls = 0
    results = []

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
        elif self.path == '/api/sessions':
            FakeServer.polls += 1
            self.answer([{'id': 's0'}, {'id': 's1'}, {'id': 'someone-else'}] if FakeServer.polls < 2 else [{'id': 'someone-else'}])
        elif self.path == '/api/history':
            self.answer([{'sessionId': 's%d' % i, 'result': result, 'failureCode': 'TARGET_UNREACHABLE' if result == 'FAILED' else None,
                          'messagesSent': 3, 'totalMessages': 3} for i, result in enumerate(FakeServer.results)]
                        + [{'sessionId': 'old', 'result': 'FAILED'}])
        else:
            self.answer({'code': 'NOT_FOUND', 'message': 'No such endpoint'}, 404)

    def do_POST(self):
        length = int(self.headers.get('content-length', 0))
        body = json.loads(self.rfile.read(length) or b'null')
        FakeServer.posted.append((self.path, body))
        if self.path == '/api/sessions/group':
            self.answer([{'id': 's%d' % i} for i in range(len(body['items']))], 201)
        elif self.path == '/api/sessions':
            self.answer({'id': 's0'}, 201)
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

    def test_records_play_together_and_completing_exits_0(self):
        FakeServer.results = ['COMPLETED', 'COMPLETED']

        code, summary = self.play('--event', 'launch', '--host', '127.0.0.1', '--port', '5000', '--speed', '5')

        self.assertEqual(0, code)
        self.assertEqual('DONE', summary['status'])
        self.assertEqual({'total': 2, 'completed': 2, 'failed': 0, 'stopped': 0, 'pending': 0}, summary['summary'])
        self.assertEqual([':5000', '10.0.0.9:7100'], [record['target'] for record in summary['records']])
        path, body = FakeServer.posted[0]
        self.assertEqual('/api/sessions/group', path)
        self.assertEqual(5.0, body['speed'])
        self.assertEqual([{'recordId': 'r3', 'host': None, 'port': 5000, 'sleepAfterMs': 0},
                          {'recordId': 'r1', 'host': '10.0.0.9', 'port': 7100, 'sleepAfterMs': 0}], body['items'])

    def test_one_record_is_a_plain_play(self):
        FakeServer.results = ['COMPLETED']

        code, _ = self.play('--record', 'North')

        self.assertEqual(0, code)
        self.assertEqual('/api/sessions', FakeServer.posted[0][0])
        self.assertFalse(FakeServer.posted[0][1]['playlist'])

    def test_a_failed_record_exits_1(self):
        FakeServer.results = ['COMPLETED', 'FAILED']

        code, summary = self.play('--category', 'Radar')

        self.assertEqual(1, code)
        self.assertEqual('TARGET_UNREACHABLE', summary['records'][1]['failureCode'])

    def test_a_timeout_stops_the_replays(self):
        FakeServer.results = ['STOPPED', 'STOPPED']

        code, summary = self.play('--category', 'Radar', '--timeout', '0')

        self.assertEqual(1, code)
        self.assertEqual('STOPPED', summary['status'])
        self.assertEqual({'/api/sessions/s0/stop', '/api/sessions/s1/stop'}, {path for path, _ in FakeServer.posted[1:]})

    def test_dry_run_and_no_wait(self):
        code, plan = self.play('--tag', 'regression', '--dry-run')
        self.assertEqual(0, code)
        self.assertEqual([{'record': 'North', 'target': '10.0.0.1:6000', 'from': 'icd'}, {'record': 'south', 'target': '10.0.0.1:6000', 'from': 'icd'}],
                         plan['records'])
        self.assertEqual([], FakeServer.posted, 'nothing played')

        code, started = self.play('--category', 'Radar', '--no-wait')
        self.assertEqual(0, code)
        self.assertEqual('RUNNING', started['status'])
        self.assertEqual(0, FakeServer.polls)

    def test_server_errors_exit_2(self):
        sys_stderr, sys.stderr = sys.stderr, io.StringIO()
        try:
            code = pcap_play.main(['--base', self.base, '--record', 'nobody'])
            error = json.loads(sys.stderr.getvalue())
        finally:
            sys.stderr = sys_stderr
        self.assertEqual(2, code)
        self.assertIn("no record named 'nobody'", error['error'])


if __name__ == '__main__':
    unittest.main()
