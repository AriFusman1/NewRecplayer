# Events

An **event** groups recordings of several sources from the same time. Example: a rocket is launched and
three sensors see it. Each sensor records its own pcap. The event "Rocket 24/11" holds the three records,
so you can find them together and play them together, each to its own server, all starting at the same
moment.

## Sensors timeline

**Events → Sensors timeline** shows what every sensor recorded in a time range, and makes an event from a window of it.
It has two sources:

- **Archive (server folders)**, the default when `archive-s3` is configured. The archive holds one folder per server
  (names starting with `archive-s3.server-folder-prefix`, `paz-opr` by default: `paz-opr01/`, `paz-opr02/`, ...), and
  any pcaps below it, each with several sensors on different ports. **A sensor is a server and a port**
  (`paz-opr03:5001`). Every pcap of those folders whose time is in the range is read: its time comes from its file
  name (`archive-s3.file-name-time-pattern`, see [auto-tagging](auto-tagging.md#time-in-file-names)), else S3
  LastModified, and files from `events.archive-margin-minutes` before the range are included, since a file named by
  its start can reach into the range. Each file is read once for its packets per port; the result is kept (in memory
  and under `WORK_DIR/archive-summaries/`, per pod) by the object's key, size and LastModified. More files than
  `auto-tag.max-files-per-run` is refused (`TIMELINE_TOO_MANY_FILES`): choose a shorter range. Nothing is added to the
  catalog until an event is created.
- **Catalog records**: a sensor is a category's port, from the catalog's recordings (their stored summaries).

1. Choose the range with the time range picker (as in Grafana) and the timeline loads; **Show** loads it again. The
   picker has quick ranges (last 5 minutes to 90 days, today, yesterday, this or the previous week or month), an
   one calendar for the whole range (click the first day, then the last; typed times are kept, else 00:00:00 and
   23:59:59), an absolute range whose bounds are a date and time or relative to now (`now-6h`, `now-2d`, `now/d` = start of today,
   or its end in *To*; `now-1w/w` = the previous week), and the recently used ranges. **‹ ›** move the range back or
   forward by its own length and the magnifier zooms out (twice as long). Every sensor gets a line of its packets,
   grouped by server (archive) or category.
   **Packets / Message types**: *Message types* decodes each sensor's data in the range with its ICD and draws a line
   per message type under each sensor (each line scaled to itself, the count next to it).
   - Catalog: each sensor's recordings, with their ICD (the record's own, else its category's); recordings without an
     ICD are left out and counted. More stretches to decode than `events.max-records` is refused
     (`TIMELINE_TOO_MANY_RECORDS`).
   - Archive: each pcap is decoded per sensor with the ICD of the category remembered for it (choose one in *Packets*
     when cutting an event); sensors without such a category are left out and counted. Each file is decoded once per
     port and ICD and the counts per message type are kept in 100 ms slots (in memory and under
     `WORK_DIR/archive-messages/`, per pod, keyed by the object's key, size and LastModified, the port and the ICD's
     content), so zooming and other ranges read no file again.

   **ICD** keeps the sensors of one ICD: catalog recordings with that ICD, or archive sensors whose remembered
   category has it.
2. Drag across the lines to choose a window. **Zoom into the window** draws it with finer bins; **Back** returns.
3. Untick the sensors you do not want. From the archive, each ticked sensor needs a **category**, which sets how it
   plays (connection mode and ICD): pick it once and it is **remembered** for that sensor (stored on the category as
   `sensors`), shown next to the sensor and chosen already next time.
4. Give a **name** (unique among events, ignoring case) and optionally a description, and **Create event**:
   - Archive: each pcap of a ticked sensor's server with data in the window is stored once (a file already stored, same
     SHA-256, is reused) and gives a record per ticked port, named "name · server [port]", cut to the window, playing
     only that port.
   - Catalog: each ticked sensor's records in the window (joined per file where they touch) become new records named
     "name · category [port]" on the same stored files, with the source record's tags, IP filter and ICD.
   - A part with no messages of the port in the window is left out. The event holds all the new records; open it in
     the Player and **Play event** plays each sensor to its own target.

API: `POST /api/archive-timeline {fromUs, toUs, bins}`, `POST /api/archive-timeline/messages {fromUs, toUs, bins, icdId}` (lines of `{server, port, sensor, categoryId, icdId, opcode, name, messages, counts}`), `POST /api/archive-timeline/cut {name, description, fromUs,
toUs, sensors: [{server, port, categoryId}], createdBy}`, and for the catalog `POST /api/sensor-timeline {fromUs, toUs, bins, icdId}`, `POST /api/sensor-timeline/messages` (same body: lines of `{categoryId, port, icdId, opcode, name, messages, counts}`) and
`POST /api/sensor-timeline/cut {..., sensors: [{categoryId, port}]}`. Bins default to 300, at most 2000.

## Building an event

Open **Events** in the bottom bar.

1. **Time range** (Israel time, `DD/MM/YYYY HH:MM:SS`). Both ends are included.
2. **Find records**. Every catalog record whose range overlaps the event's range is decoded in the
   overlap only, with its ICD:
   - The record's ICD is its own (see [ICD on a record](#icd-on-a-record)), else its category's.
   - A record with neither is decoded with every ICD, and the one that decodes it best is proposed
     (*detected*). Tick *save it* to keep it as the record's ICD when the event is saved.
   - Each row gets a status:

     | Status | Meaning |
     |---|---|
     | Relevant | at least one message that is not one of the ICD's keep-alive types |
     | Only keep-alives | messages, but all of them keep-alives |
     | No ICD | no ICD of its own or of its category, and none decodes it (at least 90% of its bytes and 3 messages) |
     | No messages in range | nothing decoded between the event's start and end |

   Relevant records are ticked. Open a row to see the count of every message type.
3. **Also search the archive S3** (when `archive-s3` is configured). Choose a folder (its subfolders are
   included) and a category for the new records (it sets the connection mode), then **Scan the archive**:
   - The folder's objects whose time is within the event's range widened by
     `events.archive-margin-minutes` (60 by default) are downloaded. The time is the one in the file name
     when *Time in file names* has a pattern (see [auto-tagging](auto-tagging.md#time-in-file-names)),
     else S3 *LastModified*: a capture file is written when its capture ends, so its LastModified is a
     little after the event.
   - Each file's capture times then decide: a file that does not overlap the event is *Outside the
     event's time*.
   - The overlap is decoded with the category's ICD, or, without one, with the ICD that fits best.
   - A file with relevant data is saved as a record cut to the event's range, with its ICD. A file
     already stored for that category (same SHA-256) reuses its record.
   - When the scan ends, the search runs again, and the new records join the table. *details* opens the
     scan's per-file results.

   The scan is a job on the auto-tagging engine (same queue, workers, cancel and clean-up). It is listed
   under its own purpose, not with the auto-tagging runs.
4. **Name** the event (unique, ignoring case), optionally describe it, and **Save event**.

## Suggested events

**Events → Suggested events → Find suggestions** lists moments when at least N records (default 2) have relevant
data together, that are not saved as an event yet:

1. Each record with an ICD (its own or its category's) is split into its relevant parts: relevant messages (not
   keep-alives of the ICD) closer than the gap (default 30 s) form one part, with a margin (default 5 s) on each side.
   Records without an ICD are left out (the summary counts them).
2. A sweep over all parts finds where at least N different records overlap. A suggestion runs from the moment the
   N-th record joins until fewer than N remain, and lists every record that had relevant data in it.
3. A suggestion is left out when an event overlapping it already holds all its records.

The parts are stored with each record (`relevance` on the record) and found again only when the record's ICD, the
ICD's keep-alive types, the record's range or the gap and margin change, so only the first search decodes every
record. **Use** fills the builder above with the moment (to the second), a name and the suggested records ticked.

## Using an event

- Every record of an event shows the event as a chip. Click it to filter the Player by that event.
- **Player → Event** filter: shows the event's records and a bar with its time and **Play event (N)**.
- **Play event** opens *Play together* with the event's records. Each row starts at the record's ICD
  default target (see below), marked *target from its ICD*. Records of the same ICD therefore start at the
  same target and are flagged: give each its own port or host, then **Play all**. The records start
  together, as in any *Play together*. When there are fewer free replay slots than records, only the first
  ones are offered, and the bar says so.
- The targets used by **Play event** are saved with the event: the next Play event starts with them (marked
  *target from the last play of this event*), before the ICD default.
- **Edit** an event (Events page, pencil): rename it, change its description, remove records, or add records that
  overlap its time (the same search as when building it).
- Deleting an event keeps its records. Deleting a record takes it out of its events.

## ICD on a record

A record can have its **own ICD**, which overrides its category's. Records without one use the category's
ICD as before.

- Set it in the record's **Edit** dialog, or for several records with **Select → Set ICD**. That dialog can
  also **detect** each record's ICD: every ICD is tried, and the one that decodes at least 90% of the bytes
  is saved.
- The record card shows the ICD, marked *from the category* when inherited.
- The Player has an **ICD** filter (including *No ICD*).
- The record's ICD is used for event relevance, the debug decode, and time fixing. The time-fix profile
  stays per category and applies only when it was made for the record's ICD. Otherwise the record plays
  without time fixing, and the server logs why.
- Auto-tagging saves records with the category's ICD as their own.

## ICD settings

**ICDs** has its own page in the bottom bar (no longer under Categories & Tags). Each ICD has
**Settings**:

- **Default play target**: host and port. Play and Play together start with them for records of this
  ICD, and they stay editable. A TCP client record only listens on the port.
- **Keep-alive messages**: the message types that carry no information (heartbeats, periodic status).
  They decide whether a record is relevant to an event.
- **Track ID field**: a field of one message type that identifies a track, for example
  `targets[*].targetId` in TargetReport. A record's **track count** is the number of distinct values of that
  field in its range; a report of 3 targets counts each of them.

## Searching by tracks

On the Player, **Tracks: at least / at most** keeps the records with that many distinct tracks (both ends
included, either may be left empty). It appears once some ICD has a track ID field. While it is on:

- records whose ICD has no track field are hidden;
- each record card shows its track count;
- the counts come from `GET /api/records/track-counts`. Counting decodes each record once and stores the count
  with the record (`trackStats`), so it survives restarts and every pod sees it. A record is counted again (4 at a
  time) only when its ICD, the ICD's track field or its range changed.

**Tracks over time**: next to a card's track count, **over time** shows distinct tracks per bin over the record
(60 bars; hover for the time and count). In the record's **Edit** dialog, **Cut to the busiest window** sets the
times to the window of N minutes (default 5) of the saved record with the most distinct tracks (the earliest of
equal windows, always inside the record). Save to keep the cut.

An ICD that is the own ICD of any record cannot be deleted (`409 ICD_IN_USE_BY_RECORDS`).

## Trying it with the demo

`dummy/event/` has four sensors that recorded 24/11/2026 12:10:00-12:11:00 (Israel time). Three of them
see a target between seconds 20 and 40, and the fourth sends only Heartbeats and SystemStatus.

```bash
python dummy/setup_event.py            # ICD settings, the four records, the event "Rocket demo"
```

It sets Heartbeat and SystemStatus as keep-alives and 127.0.0.1:5100 as the default target, then prints the
search: three *Relevant*, one *Only keep-alives*. With the local MinIO (`docker-compose.minio.yml`), the
same four files are in the archive under `events/2026-11-24/`, to try **Scan the archive**.

## Configuration

```yaml
events:
  max-records: 200            # an event search checks at most this many overlapping records
  archive-margin-minutes: 60  # archive pre-selection: LastModified within the range widened by this much
```

Environment variables: `EVENTS_MAX_RECORDS`, `EVENTS_ARCHIVE_MARGIN_MINUTES`.

## API

| Endpoint | |
|---|---|
| `POST /api/events/search` | `{fromUs, toUs}` → overlapping records with relevance, ICD (detected or not), counts per type |
| `POST /api/events/suggestions` | `{minRecords?, gapSeconds?, marginSeconds?, fromUs?, toUs?}` → `{suggestions: [{fromUs, toUs, records}], recordsChecked, withoutIcd, unreadable, truncated}` |
| `POST /api/events` | `{name, description, fromUs, toUs, recordIds, assignIcds: {recordId: icdId}, createdBy}` |
| `PUT` / `DELETE /api/events/{id}` | rename, describe, change records (`{name?, description?, recordIds?}`) / delete |
| `PUT /api/events/{id}/targets` | `{targets: {recordId: {host, port}}}`: where the records were played |
| `GET` / `PUT /api/icds/{id}/settings` | `{defaultHost, defaultPort, keepAliveOpcodes, trackOpcode, trackIdPath}` |
| `GET /api/records/track-counts` | record id → distinct tracks, for the records whose ICD has a track ID field |
| `GET /api/records/{id}/tracks-timeline?bins=60` | `{totalTracks, bins: [{startUs, endUs, tracks, reports}]}` (`422 NO_TRACK_FIELD` without a track field) |
| `GET /api/records/{id}/busiest?minutes=5` | `{startUs, endUs, tracks, totalTracks}`: the window with the most distinct tracks |
| `POST /api/records/icd` | `{recordIds, icdId}` (null = back to the category's) → `{updated}` |
| `POST /api/records/detect-icd` | `{recordIds, apply}` → per record the best ICD, every candidate's score, and whether it was saved |
| `POST /api/tag-jobs` with `purpose: "EVENT_SCAN"` | an archive scan: `kind` ARCHIVE_FOLDER or ARCHIVE_FILES, `categoryId`, `eventFromUs`, `eventToUs` |
| `GET /api/tag-jobs?purpose=EVENT_SCAN` | the event scans (without `purpose`: the auto-tagging runs) |

Events are part of `GET /api/catalog` (`events`), so every viewer sees changes live.
