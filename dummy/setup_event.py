"""Sets up the event demo: four sensors that recorded the same minute (event/), saved as records and grouped as an event.

1. Uploads the demo ICD and creates the category "Demo sensor" (as setup_and_try.py does).
2. ICD settings: Heartbeat (0x01) and SystemStatus (0x20) are keep-alives; default play target 127.0.0.1:5100;
   the track ID is targets[*].targetId of TargetReport (so the Player can filter by tracks).
3. Uploads each pcap in event/ and saves it as a record (records with the same name are kept as they are).
4. Searches 24/11/2026 12:10:00-12:11:00 Israel time and prints how each record looks there.
5. Saves the relevant records as the event "Rocket demo" (if no event has that name yet).

Run: python setup_event.py [base URL, default http://localhost:8090]
Then: Player -> Event "Rocket demo" -> Play event. Each record starts at 127.0.0.1:5100; give each its own port.
"""
import os
import urllib.parse

from setup_and_try import call, ensure_category, ensure_icd, ICD_ID, SYSTEM_STATUS, TARGET_REPORT

HERE = os.path.dirname(os.path.abspath(__file__))
EVENT_DIR = os.path.join(HERE, 'event')
HEARTBEAT = 0x01
EVENT_NAME = 'Rocket demo'
EVENT_FROM_US = (1_795_514_400 + 600) * 1_000_000   # 24/11/2026 12:10:00 Israel time
EVENT_TO_US = EVENT_FROM_US + 60 * 1_000_000 - 1     # 12:10:59.999999
PORT = 5100


def ensure_settings():
    call('PUT', f'/api/icds/{ICD_ID}/settings', {'defaultHost': '127.0.0.1', 'defaultPort': PORT,
                                                  'keepAliveOpcodes': [HEARTBEAT, SYSTEM_STATUS],
                                                  'trackOpcode': TARGET_REPORT, 'trackIdPath': 'targets[*].targetId'})
    print('ICD settings: keep-alives Heartbeat + SystemStatus, default target 127.0.0.1:5100, track ID targets[*].targetId')


def ensure_records(category_id):
    existing = {record['name'] for record in call('GET', '/api/catalog')['records']}
    for file_name in sorted(os.listdir(EVENT_DIR)):
        name = os.path.splitext(file_name)[0]
        if name in existing:
            continue
        with open(os.path.join(EVENT_DIR, file_name), 'rb') as pcap:
            query = urllib.parse.urlencode({'fileName': file_name, 'uploadedBy': 'dummy script'})
            upload = call('POST', f'/api/uploads?{query}', raw=pcap.read())
        summary = upload['summary']
        call('POST', '/api/records', {'uploadId': upload['uploadId'], 'fileId': None, 'name': name, 'description': 'Event demo',
                                      'categoryId': category_id, 'tagIds': [], 'ports': [PORT], 'ip': None,
                                      'startUs': summary['startUs'], 'endUs': summary['endUs'], 'createdBy': 'dummy script',
                                      'resolution': 'NEW_NAME'})
        print('saved record', name)


def main():
    ensure_icd()
    category_id = ensure_category()
    ensure_settings()
    ensure_records(category_id)
    found = call('POST', '/api/events/search', {'fromUs': EVENT_FROM_US, 'toUs': EVENT_TO_US})
    print(f'\n{len(found["rows"])} records overlap 24/11/2026 12:10:00-12:11:00:')
    for row in found['rows']:
        print(f'  {row["recordName"]:24} {row["relevance"]:16} relevant {row["relevantCount"]:3} / keep-alive {row["keepAliveCount"]:3}')
    relevant = [row['recordId'] for row in found['rows'] if row['relevance'] == 'RELEVANT']
    if any(event['name'] == EVENT_NAME for event in call('GET', '/api/catalog')['events']):
        print(f'\nthe event "{EVENT_NAME}" already exists')
        return
    event = call('POST', '/api/events', {'name': EVENT_NAME, 'description': 'Three sensors saw the same target',
                                          'fromUs': EVENT_FROM_US, 'toUs': EVENT_TO_US, 'recordIds': relevant,
                                          'assignIcds': {}, 'createdBy': 'dummy script'})
    print(f'\nsaved the event "{event["name"]}" with {len(event["recordIds"])} records')


if __name__ == '__main__':
    main()
