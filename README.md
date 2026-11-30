# PCAP Player

Replays recorded network traffic to a service under test: the same application bytes, in the
same order, with the same timing.

You upload a capture (pcap / pcapng) taken on a service's host, choose which traffic and which
time range to keep, and save it as a **record**. Later you play the record to any IP:port. The
player acts as the original source over ordinary sockets (the OS builds new headers), and
replies from the service are read and discarded.

**Features**
- **Upload and cut**: a packets-over-time graph of the whole capture; drag across it to choose the
  start and end time. The ports you pick are highlighted on the graph, with a live preview of
  what the record will contain.
- **Play**: TCP to a server, UDP to a server, or listen and wait for the service to connect (TCP
  client mode). A live graph shows progress; **click or drag on it to jump** to another moment.
- **Playlists**: several records in order, with a pause between them. Pick records from a list,
  then reorder by dragging. **Save playlists by name**; everyone can load and play them.
- **Play together**: select 2 or more records and start them at the same moment, each to its own
  target. If some of them are TCP clients, nothing plays until all of those services have
  connected; then everything starts together. All or nothing: if one target can't be used, none
  start.
- **Global limit**: at most 10 replays (configurable) run at once, for all users together.
- **Now playing tab**: every running replay, live; replays started together share one card with a
  tab per record. Leaving the tab doesn't stop anything.
- **History**: the last runs, with a filter under each column (text with suggestions, a
  Grafana-style time range picker for times, number ranges); filtered views live in the URL and can be shared.
- **Remembers your targets**: each record pre-fills the IP and port it was last played to, and
  IP fields suggest your recent IPs. This is stored in your browser only.
- **Shared**: everyone sees every running replay live and can stop it or edit upcoming items.
- English and Hebrew (RTL) UI.

**Tech**: Java 17 + Vert.x backend, React 18 + TypeScript frontend, one S3 bucket for storage (no
database), shipped as one Docker image (OpenShift-friendly).

---

## Contents

- [Setting up a new computer](#setting-up-a-new-computer)
- [Quick start](#quick-start)
- [Using it](#using-it)
- [Configuration](#configuration)
- [Deploying](#deploying)
- [Code structure](#code-structure)
- [How it works](#how-it-works)
- [API](#api)
- [Testing](#testing)
- [Dependencies](#dependencies)

---

## Setting up a new computer

**1. Install the tools** (once):

| Tool | Version | macOS | Windows |
|---|---|---|---|
| Git | any recent | built in (Xcode command-line tools) | [git-scm.com](https://git-scm.com) |
| JDK | 17 | [Temurin 17 .pkg](https://adoptium.net/temurin/releases/?version=17) | Temurin 17 .msi |
| Maven | 3.9 | [download](https://maven.apache.org/download.cgi) the `-bin.tar.gz`, unpack it to `~/tools/` and add its `bin` to `PATH` | the `-bin.zip`, add `bin` to `PATH` |
| Node.js | 20 | [nodejs.org](https://nodejs.org/en/download) .pkg (choose v20) | .msi (v20) |
| libpcap | — | built in | [Npcap](https://npcap.com) |

Check with `java -version`, `mvn -v` and `node -v`.

**2. Get the code.** The current work is on the `yahali` branch (until it is merged into `main`):

```bash
git clone https://github.com/AriFusman1/NewRecplayer.git
cd NewRecplayer
git checkout yahali
```

**3. Signing in to GitHub (for `git push`).** When git asks for a password, GitHub does not accept
your account password: give a **personal access token** (github.com → Settings → Developer settings
→ Personal access tokens → Tokens (classic), with the `repo` scope). The operating system saves it
after the first push. Tokens expire (30 days by default): when a push says "Invalid username or
token", create a new token and push again. An SSH key avoids this.

**4. Build and run**: see [Option B](#option-b-run-on-your-machine) below. For daily work:

| You changed | Do |
|---|---|
| frontend code (`frontend/src`) | nothing: with `npm run dev` ([Option C](#option-c-frontend-development-hot-reload)) the page updates on save |
| backend code (`backend/src`) | stop the backend (Ctrl-C), `cd backend && mvn -q package -DskipTests`, start it again |
| configuration | restart the backend |

Don't rebuild the jar while the backend is running from it: replacing the file under a running Java
process can make it fail. Stop it first.

**5. Your data does not travel with the code.** With `STORAGE_TYPE=filesystem`, records, uploaded
captures and history are kept in `/tmp/pcap-player/store` on *that* computer. They are not in git,
and **macOS empties `/tmp` when it restarts**. To keep them, choose a folder of your own:

```bash
STORAGE_TYPE=filesystem STORAGE_FILESYSTEM_ROOT=$HOME/pcap-player-data java -jar backend/target/pcap-player.jar
```

To move them to another computer, copy that folder. With S3 storage the data is in the bucket and
every computer sees the same records.

**6. Known macOS limitation.** Apple's built-in libpcap (1.10.1) rejects pcapng files whose
interface records a snaplen of 0. Four unit tests use such files, so on macOS `mvn package` fails
in those tests: build with `-DskipTests` there, and run the full test suite on Linux or in Docker.
Real captures from dumpcap record a snaplen and read fine. Separately, pcapng files that mix link
types (for example Ethernet and Linux SLL2 interfaces in one file) are refused on every platform.

---

## Quick start

### Option A: Docker (nothing else to install)

```bash
docker compose up --build
```

Open **http://localhost:8080**. Data is kept in the `pcap-data` Docker volume.

Without Compose:

```bash
docker build -t pcap-player .
docker run -p 8080:8080 -e STORAGE_TYPE=filesystem -v pcap-data:/tmp/pcap-player/store pcap-player
```

### Option B: Run on your machine

**You need:** JDK 17+, Maven 3.9+, Node 20+, and the native **libpcap**:

| OS | libpcap |
|---|---|
| Windows | install [Npcap](https://npcap.com) (default options are fine) |
| Linux | `sudo apt install libpcap0.8` (Debian/Ubuntu) or `sudo dnf install libpcap` |
| macOS | built in |

**1. Build** (from the repository root):

<table><tr><th>Linux / macOS (bash)</th><th>Windows (PowerShell)</th></tr><tr><td>

```bash
cd frontend
npm ci
npm run build
cd ..
rm -rf backend/src/main/resources/webroot
cp -R frontend/dist backend/src/main/resources/webroot
cd backend
mvn -q package
cd ..
```

</td><td>

```powershell
cd frontend
npm ci
npm run build
cd ..
Remove-Item -Recurse -Force backend\src\main\resources\webroot -ErrorAction SilentlyContinue
Copy-Item -Recurse frontend\dist backend\src\main\resources\webroot
cd backend
mvn -q package
cd ..
```

</td></tr></table>

The build runs the unit tests. Add `-DskipTests` to `mvn` to skip them.

**2. Run** with local storage (no S3 needed):

<table><tr><th>Linux / macOS (bash)</th><th>Windows (PowerShell)</th></tr><tr><td>

```bash
STORAGE_TYPE=filesystem \
java -jar backend/target/pcap-player.jar
```

</td><td>

```powershell
$env:STORAGE_TYPE = "filesystem"
java -jar backend\target\pcap-player.jar
```

</td></tr></table>

Open **http://localhost:8080**.

- **Port 8080 already in use?** Set another port, for example `SERVER_PORT=8081` (PowerShell:
  `$env:SERVER_PORT = "8081"`).
- Local data goes to `/tmp/pcap-player/store`; on Windows that is `C:\tmp\pcap-player\store` on
  the current drive. Change it with `STORAGE_FILESYSTEM_ROOT`.

**3. Or use S3 / MinIO** instead of local storage. Put the S3 address and credentials in your
configuration file:

<table><tr><th>Linux / macOS (bash)</th><th>Windows (PowerShell)</th></tr><tr><td>

```bash
cp config/application.example.yml \
   config/application.yml
# edit config/application.yml
java -jar backend/target/pcap-player.jar
```

</td><td>

```powershell
Copy-Item config\application.example.yml `
          config\application.yml
# edit config\application.yml
java -jar backend\target\pcap-player.jar
```

</td></tr></table>

Start it from the repository root so `config/application.yml` is found; the log shows
`Configuration file: ...` when it is. Don't set `STORAGE_TYPE` in your shell, because environment
variables override the file. See [Configuration](#configuration). The bucket must already exist.
MinIO archived its open-source server in late 2025 and stopped publishing public images, so use
the image your internal registry mirrors; any S3-compatible server works the same way.

**Local MinIO for testing.** `docker-compose.minio.yml` starts MinIO (Bitnami's archived image) with
two buckets: `pcap-player` for storage, and `recordings` as the read-only archive. The archive gets
the `dummy/pcaps` captures under `demo-sensor/`, and a user `archive-reader` that can only list and
read it. `config/application.minio.yml` points the app at both buckets:

```bash
docker compose -f docker-compose.minio.yml up -d
CONFIG_FILE=config/application.minio.yml java -jar backend/target/pcap-player.jar
```

In PowerShell, set `$env:CONFIG_FILE = "config\application.minio.yml"` first. The console is at
http://localhost:9001 (minioadmin / minioadmin, for local use only). The archive objects'
*LastModified* is the time the init step uploaded them, not the pcaps' file dates. To start over, run
`docker compose -f docker-compose.minio.yml down -v`.

### Option C: Frontend development (hot reload)

Run the backend on port 8080 as in option B, then:

```bash
cd frontend
npm run dev
```

Open **http://localhost:5173**. Vite reloads the UI on every change and passes `/api` and `/ws`
through to the backend on port 8080.

---

## Using it

The bar at the bottom has **Player**, **Now playing**, **Upload** and **Events**, and two menus that open upward:
**Data** (Auto tagging, History) and **Settings** (ICDs, Categories & Tags). A menu shows the page
open from it. On the Player, search, category and event are always shown; the other filters (ICD, tracks,
connection mode, recorded time, matched rule, message count) fold under **More filters**, which says how
many of them are set and opens by itself when one is.

1. **Categories & Tags**: manage categories and tags (they can also be created in place while
   saving or editing a record, see below). A category's *connection mode* is fixed:
   - **TCP server**: the player connects to the service (the service is a TCP server).
   - **UDP server**: the player sends UDP datagrams to the service.
   - **TCP client**: the player listens and the service connects to it.

   Tags are global: create them here and put any tag on any record, whatever its category.
   Deleting a category that has records asks what to do with them: move them to another category
   with the same mode, or delete them with it. Renaming a tag to the name of another tag offers to
   merge the two (every record gets the remaining tag once).
2. **Upload**: drop a pcap/pcapng file. Then, in this order:
   - Drag across the summary graph to choose the time range (or drag its edges). Under each end of
     the graph is its time as `HH:MM:SS.mmm` with up/down arrows: click the hours, minutes, seconds
     or milliseconds to choose what the arrows move (↑ ↓ and ← → keys work too); cuts keep
     millisecond precision. Or set the start and end times: type
     them, or use the calendar button (a month calendar plus an HH:MM:SS clock; both fill the field,
     which stays editable). Only the recording's days can be picked; a date typed alone means from
     the recording's start (end field: to its end) on that day.
   - Pick the category and the ports (and optionally an IP). The **+** next to the category creates
     a new one (name + mode) and selects it. In the tags field, type to filter; Enter or **+**
     selects the tag with that name, or creates it. An existing name is selected, not duplicated.
   - Check the preview on the right, then **Save record**.
   - Or **Find relevant parts**: the parts of the capture with messages that are not keep-alives of the ICD
     (relevant messages closer than 30 s form one part, with 5 s added on each side; both adjustable). Use a
     part as the range, or **Save N records (one per part)**: the capture is stored once and each part is its own
     record. Most sensor data is keep-alives, so this keeps only what is worth playing.

   The upload and the form are kept while you visit other pages (a dot on **Upload** shows one is
   open), so you can create a category or check another record and come back. Closing or reloading
   the browser tab asks first.
3. **Player**: find records by search, category, mode, tags or recording time. Every time range in the app (the
   Player's recording time, History's Start and End, the event builder, the sensors timeline, an auto-tagging
   folder's span) is one **time range picker**, as in Grafana: a button naming the range ("Any time", "Last 6
   hours", or its two bounds) that opens one calendar for the whole range (click the first day, then the last;
   they start at 00:00:00 and end at 23:59:59 unless a time is typed), From and To fields (a date, a date and HH,
   HH:MM or HH:MM:SS, or relative to now: `now-6h`, `now/d`), the recently used ranges, and searchable quick
   ranges (last 5 minutes to 90 days, today, yesterday, this or the previous week or month). Filters may leave
   either side empty (**Clear** removes the range); relative ranges are resolved when picked. Where there is room,
   **‹ ›** move the range back or forward by its length and the magnifier zooms out. Then either:
   - **Play** a single record, giving its target IP:port (or the port to listen on).
   - A record with several ports (several sensors in one capture): **per port** next to its ports shows each port's
     packets over the record's range. Tick ports and **Split into N records**: one record per port on the same stored
     file (same range, category, tags and ICD, named "name [5001]"), each playing only its own port. *Delete this
     record* (ticked by default) replaces the original, also in its events.
   - **Add to playlist**, or open the playlist and use **Add records…**.
   - **Edit** a record: name, description, times, tags, and its category. The times are a cut of the
     whole recording, shown on the same graph with the same arrows as when uploading. The category can only
     change to one with the same connection mode, since the mode decides which ports and packets
     the record is built from.
   - **Select** several records (or all shown), then act on all of them from the bar that appears:
     - **Edit tags…** adds and removes tags on all of them at once.
     - **Play together** (2 or more records) asks for each one's target. After starting, the app
       switches to the **Now playing** tab. They all start at the same moment: once every record is
       ready (loaded, its time fixing prepared, a TCP server's connection made), the group picks one
       start instant 25 ms ahead and every record takes it as its time zero, so their first messages
       leave together (measured within about 0.3 ms for 10 records on one machine). If any target
       can't be used, none of them start. If some of them are **TCP clients**, nothing plays until every
       one of those services has connected ("Waiting for connection: 1/3 TCP clients connected");
       then all of them start together. A client that disconnects before the start is waited for
       again. Stop, a failed record, or the connect timeout (`replay.group-connect-timeout-ms`) ends
       the whole group. The server refuses a group of fewer than 2 with a 400.
   - **Speed**: Play, Play together and the playlist have a **Speed** choice: *Normal (as recorded)*, which is
     always the default, or ×2, ×5, ×10, ×20. Faster keeps every message, in order, with the same relative
     spacing (a message recorded at second 10 leaves at second 2 at ×5). Records played together share one
     speed, so they stay together. Pauses between playlist items keep their length. Time fixing still writes
     the real send time. Now Playing and History show the speed (×5) when it is not normal.
   - **Limit**: at most `replay.max-active-replays` (default 10) replays run at once, for all users
     together; a replay waiting for a connection counts, and a playlist counts as one. Now Playing
     shows "7/10 in use". When every slot is taken, **Play** (on the cards, in the Play dialog and in
     the playlist) is disabled and says the server is full, not broken; **Play together** is
     disabled while more records are selected than there are free slots, and says how many are free.
     There is no queue: a start that does not fit (two users pressing Play at the same moment) is
     refused at once and as a whole, with the same explanation (`ACTIVE_LIMIT`, HTTP 409).
4. **Now playing** (a tab of its own; the thin bar at the bottom shows usage and opens it): live
   progress for every running replay. Leaving the tab does not stop anything. Click or drag
   on the graph to jump. Stop a replay, or edit the upcoming items of a playlist. Records played
   together share one card: an **All** tab with everyone's progress, a tab per record with its
   full live view, and **Stop all**.
5. **History**: the last runs and how they ended, with a filter under each column header: text with
   suggestions (Record, Category, Target, Started by, Playlist), the time range picker for
   Start and End (relative ranges become exact times when picked), `100` / `>100` / `<50` /
   `100-500` for Messages, and the Result options. Filters live in the URL, so a filtered view can
   be shared.
6. **Time fixing** (optional): rewrite the time fields inside messages to the moment they are sent.
   - On the **ICDs** page, upload an ICD. The file is JSON, in the format
     described in [docs/icd-json-format.md](docs/icd-json-format.md), or in the annotation style
     (`"format": "annotations"`) that mirrors legacy annotated Java classes
     ([reference](skills/icd-from-annotations/reference/annotations.md)); an invalid file is rejected with
     every problem listed. Then choose the ICD in the category's dropdown.
   - Open the ICD's **Time fix** page (ICDs → Time fix, or the clock button next to a category). Open a message type,
     choose one **base** field and tick the fields to **fix**, giving each its time kind
     (Regular s/ms, LTime, GPS). Fields inside arrays are chosen once and fixed in every element.
     Save.
   - Every replay of a record of that ICD (its own, or its category's) now fixes those fields. The time kinds and the exact
     rules are in [docs/time-fix.md](docs/time-fix.md). To check an ICD against a real record, open
     `/api/records/{id}/decode`.
7. **Auto tagging** (optional, needs a category with an ICD): give a batch of pcaps (local files, a
   local folder, or the archive S3, optionally filtered by last-modified time) and rules such as
   "at least 10 Track messages where `targets[*].kind = AIR`". Every file is decoded and every message
   type counted; files that match a rule are saved as records with their message statistics, and the
   rule names become tags. **Evaluate only** tries rules without saving anything. The Player page can
   then filter by matched rule and by "message type ≥ N". Gzipped pcaps are accepted here and on the
   Upload page. Details: [docs/auto-tagging.md](docs/auto-tagging.md).
8. **ICDs** (their own page): upload, download and delete ICDs, and set each ICD's **default play target**
   (host and port that Play and Play together start with), its **keep-alive messages** and its **track ID field**
   (the Player can then filter records by how many distinct tracks they have). A record can
   have its **own ICD**, overriding its category's: set it in the record's Edit dialog, or with
   **Select → Set ICD**, which can also detect each record's ICD by trying every ICD.
9. **Events**: several recordings of the same moment (for example several sensors that saw one rocket).
   Pick a time range; the records that overlap it and have messages other than keep-alives are ticked.
   Optionally scan an archive S3 folder too: its relevant files are saved as records cut to that range.
   Name and save the event. It shows on its records, the Player can filter by it, and **Play event**
   plays its records together, each to its own target. Details: [docs/events.md](docs/events.md).
10. **From a script or CI job**: `tools/pcap_play.py` (Python 3 standard library only) plays records,
    an event, a tag or a category through the server (together, like Play together), waits, prints a JSON
    summary with each record's result from History and exits with 0 when every record completed, 1 when
    any failed or was stopped, 2 for a bad request (including not enough free slots).

    ```bash
    python3 tools/pcap_play.py --base http://pcap-player:8090 --event "Launch" --speed 5
    python3 tools/pcap_play.py --tag regression --category Radar --host 10.0.0.7 --port 6000
    python3 tools/pcap_play.py --event Launch --dry-run      # the records and targets, nothing played
    ```

    Each record plays to the event's remembered target, else its ICD's default target, else `--host` /
    `--port` (`--override` uses those for all). `--timeout S` stops the replays after S seconds; Ctrl+C
    stops them too. `python3 tools/pcap_play.py --help` lists every option. The replays show in Now Playing
    and History like ones started from the UI.

---

## Configuration

Settings come from three layers, each overriding the one before:

1. **Defaults**: `backend/src/main/resources/application.yml`, inside the jar. Don't edit it for
   your setup.
2. **Your configuration file**: the place for **the S3 address and secrets**. Copy
   `config/application.example.yml` to `config/application.yml` and fill it in. It is read
   automatically from the working directory (in Docker: `/app/config/application.yml`), or from
   any path set in `CONFIG_FILE`. If `CONFIG_FILE` is set and the file is missing, the app refuses
   to start rather than silently using defaults.
3. **Environment variables**: upper-case the key and replace `.` and `-` with `_`
   (`s3.secret-key` → `S3_SECRET_KEY`). Useful for one-off overrides.

```yaml
# config/application.yml
storage:
  type: s3
s3:
  endpoint: "http://minio.internal:9000"   # empty = AWS
  bucket: pcap-player
  access-key: "..."
  secret-key: "..."
  path-style: true
```

**Keeping secrets safe**:
- `config/application.yml` is ignored by git and by the Docker build, so it never ends up in the
  repository or in an image.
- The secret key is masked as `***` if the configuration is ever printed.
- In Kubernetes/OpenShift, create a Secret from the file and mount it at
  `/app/config/application.yml` (see [Deploying](#deploying)).

All keys:

| Key | Env var | Default | Meaning |
|---|---|---|---|
| server.host | SERVER_HOST | 0.0.0.0 | bind address |
| server.port | SERVER_PORT | 8080 | HTTP port (UI, API and WebSocket `/ws`) |
| storage.type | STORAGE_TYPE | s3 | `s3`, or `filesystem` for local use |
| storage.filesystem-root | STORAGE_FILESYSTEM_ROOT | /tmp/pcap-player/store | data folder for `filesystem` |
| s3.endpoint | S3_ENDPOINT | *(empty = AWS)* | e.g. `http://minio:9000` |
| s3.region | S3_REGION | us-east-1 | |
| s3.bucket | S3_BUCKET | pcap-player | must already exist |
| s3.access-key / s3.secret-key | S3_ACCESS_KEY / S3_SECRET_KEY | *(empty = AWS default chain)* | |
| s3.path-style | S3_PATH_STYLE | false | `true` for MinIO and most S3-compatible servers |
| s3.prefix | S3_PREFIX | *(empty)* | optional key prefix inside the bucket |
| work-dir | WORK_DIR | /tmp/pcap-player | uploads in progress and the local pcap cache |
| cache.max-bytes | CACHE_MAX_BYTES | 2 GiB | local disk cache of pcap files fetched from S3 |
| upload.expire-minutes | UPLOAD_EXPIRE_MINUTES | 120 | an uploaded but unsaved file is discarded after this |
| replay.connect-timeout-ms | REPLAY_CONNECT_TIMEOUT_MS | 5000 | TCP server mode connect timeout |
| replay.max-active-replays | REPLAY_MAX_ACTIVE_REPLAYS | 10 | replays running at once, all users together (waiting ones count) |
| replay.group-connect-timeout-ms | REPLAY_GROUP_CONNECT_TIMEOUT_MS | 300000 | records played together wait this long for all TCP clients to connect |
| replay.tcp-keep-trying | REPLAY_TCP_KEEP_TRYING | true | TCP server replays play without a connection and retry it; false = fail with CONNECT_FAILED / CONNECTION_LOST |
| replay.tcp-retry-interval-ms | REPLAY_TCP_RETRY_INTERVAL_MS | 1000 | how often such a replay retries the connection |
| extraction.fragment-timeout-ms | EXTRACTION_FRAGMENT_TIMEOUT_MS | 30000 | incomplete IPv4 fragment sets are dropped after this |
| extraction.tcp-gap-timeout-ms | EXTRACTION_TCP_GAP_TIMEOUT_MS | 2000 | a TCP hole not covered by an ACK becomes a gap after this |
| extraction.udp-duplicate-window-ms | EXTRACTION_UDP_DUPLICATE_WINDOW_MS | 5 | identical UDP datagrams within this window count once |
| extraction.cache-max-bytes | EXTRACTION_CACHE_MAX_BYTES | 256 MiB | parsed captures kept in memory (0 turns it off) |
| history.size | HISTORY_SIZE | 20 | runs kept in history |
| histogram.max-bins | HISTOGRAM_MAX_BINS | 120 | bars in a record's graph |
| archive-s3.endpoint / region / bucket | ARCHIVE_S3_ENDPOINT / _REGION / _BUCKET | *(empty bucket = off)* | the organization's archive of recordings, a **separate, read-only** S3 used as an auto-tagging source |
| archive-s3.access-key / secret-key | ARCHIVE_S3_ACCESS_KEY / ARCHIVE_S3_SECRET_KEY | *(empty = AWS default chain)* | never sent to the browser |
| archive-s3.path-style | ARCHIVE_S3_PATH_STYLE | false | `true` for MinIO and most S3-compatible servers |
| archive-s3.root-prefix | ARCHIVE_S3_ROOT_PREFIX | *(empty)* | the archive browser cannot go above it |
| archive-s3.file-name-time-pattern | ARCHIVE_S3_FILE_NAME_TIME_PATTERN | *(empty = LastModified)* | how capture times are written in file names (`yyyy-MM-dd_HH-mm-ss`); archive folders are then filtered by that time. A run can give its own |
| archive-s3.file-name-time-zone | ARCHIVE_S3_FILE_NAME_TIME_ZONE | Asia/Jerusalem | the time zone of times in file names |
| archive-s3.server-folder-prefix | ARCHIVE_S3_SERVER_FOLDER_PREFIX | paz-opr | the sensors timeline reads the folders under the root whose names start with this, one per server; a sensor is a server and a port |
| auto-tag.max-files-per-run | AUTO_TAG_MAX_FILES_PER_RUN | 500 | a bigger selection is refused before the run starts |
| auto-tag.workers | AUTO_TAG_WORKERS | 4 | files processed in parallel within one run |
| auto-tag.max-concurrent-jobs | AUTO_TAG_MAX_CONCURRENT_JOBS | 1 | runs at once; others wait in a queue |
| auto-tag.float-tolerance | AUTO_TAG_FLOAT_TOLERANCE | 0.000001 | float equality tolerance in rules |
| events.max-records | EVENTS_MAX_RECORDS | 200 | an event search checks at most this many overlapping records |
| events.archive-margin-minutes | EVENTS_ARCHIVE_MARGIN_MINUTES | 60 | an event's archive scan pre-selects objects last modified within the event range widened by this much |

**Memory**: JVM options go in `JAVA_OPTS` (the image uses `-XX:MaxRAMPercentage=75`). A running
replay holds its record's payload in memory, and up to `extraction.cache-max-bytes` of parsed
captures are kept for reuse. Size the container for the largest records you play at the same time
plus that cache (see [Resources and behavior under load](#resources-and-behavior-under-load)).

**Logging** uses `java.util.logging`. The AWS SDK logs through SLF4J, which has no binding here, so
SLF4J prints one "no providers" line at startup and the SDK stays quiet.

---

## Deploying

### The image

```bash
docker build -t pcap-player:1.0.0 .
```

The Dockerfile has three stages: build the UI, build the jar with the UI inside, then a small JRE
runtime with libpcap. The jar stage keeps the repository's layout, since the backend also compiles
`tools/icd-converter`'s sources (the ICDs page's converter) and its tests read the skill's examples.
Optional build arguments:

| Build arg | Use |
|---|---|
| `REGISTRY` | base-image registry prefix, e.g. `nexus.local/` |
| `NPM_REGISTRY` | npm mirror URL |
| `MAVEN_MIRROR_URL` | Maven mirror URL |
| `RUN_TESTS=true` | run the backend unit tests during the build |

Run it with your configuration file mounted:

```bash
docker run -p 8080:8080 -v "$PWD/config/application.yml:/app/config/application.yml:ro" pcap-player:1.0.0
```

### OpenShift / Kubernetes

- **Configuration**: keep the S3 address and secrets in a Secret made from your file, and mount it
  where the app looks:

  ```bash
  oc create secret generic pcap-player-config --from-file=application.yml=config/application.yml
  ```

  ```yaml
  # in the Deployment's pod spec
  containers:
    - name: pcap-player
      volumeMounts:
        - { name: config, mountPath: /app/config, readOnly: true }
  volumes:
    - name: config
      secret: { secretName: pcap-player-config }
  ```
- **Replicas:** one replica needs nothing more. **Several replicas need the PostgreSQL catalog**
  (`database.url`, see [Several pods](#several-pods)); without it, run exactly one, since the catalog
  and running replays then live in that pod's memory. Give each pod its IP so the others can reach it:

  ```yaml
  env:
    - name: POD_IP
      valueFrom: { fieldRef: { fieldPath: status.podIP } }
  ```

  The pods call each other on port 8080 (`/internal/...`, guarded by a secret they share through the
  database), so a NetworkPolicy must allow pod-to-pod traffic on 8080. No sticky sessions are needed.
- **Probes:** liveness `GET /health/live`. Readiness `GET /health/ready`: metadata loaded and the
  bucket reachable. On startup the app retries loading metadata every 5 s until S3 answers.
- **User:** runs as any non-root UID in group 0. `/app` and `/tmp/pcap-player` are group-0
  writable, and all temp files are under `/tmp`.
- **Ports:** expose 8080 (HTTP and WebSocket on the same port). TCP-client-mode replays also
  listen on the ports users choose, so those must be reachable from the service under test
  (Service/NodePort or pod networking).
- **No capture privileges** are needed: files are only read, never captured live.
- **Resources**: see below.

### Several pods

With `database.url` set, the catalog lives in PostgreSQL and any number of pods can share it (the
captures stay in S3). What each part does:

| Part | With several pods |
|---|---|
| Catalog | In `catalog_documents` (one row per document, the same JSON as before). Every pod keeps it in memory; a write anywhere reaches the others within milliseconds (`NOTIFY`, plus a poll every 2 s and a full check every minute). Rules such as unique names hold across pods (advisory lock). A lookup by id that misses checks the database first, so something created through one pod can be used through another at once. |
| Replay limit | `replay.max-active-replays` counts the replays of all pods (`replay_slots`). |
| Targets | One host:port (or listen port) is used by one replay in the whole cluster (`replay_targets`); `TARGET_BUSY` names the user. |
| Now Playing | Every pod shows every pod's replays (`live_sessions`, refreshed twice a second). Stop, jump and editing a playlist reach the pod that runs the replay. A replay stays on the pod that started it. |
| Uploads | A file stays on the pod that received it; saving it through another pod streams it from the first. |
| Auto tagging, event scans | A job runs on the pod that created it; uploads, Start and Cancel reaching another pod are sent there. Everyone sees its progress. |
| History | One shared list; entries from all pods are kept. |
| A pod dies | Its heartbeat stops; after 30 s its slots, targets, live replays and uploads stop counting and are cleaned up, and its unfinished jobs become *Failed: interrupted*. |

Moving an existing installation: set `database.url` and start; the first start with an empty database
copies the catalog from the bucket (the JSON objects stay where they are). To try it locally, start
`docker-compose.minio.yml` and `docker-compose.postgres.yml`, then two instances with
`CONFIG_FILE=config/application.cluster.yml` and different `SERVER_PORT` and `WORK_DIR`.

| Key | Env | Default | |
|---|---|---|---|
| database.url | DATABASE_URL | *(empty)* | JDBC URL, e.g. `jdbc:postgresql://db:5432/pcapplayer`; empty = catalog in the bucket, one pod |
| database.username / password | DATABASE_USERNAME / DATABASE_PASSWORD | | |
| database.pool-size | DATABASE_POOL_SIZE | 10 | connections per pod |
| cluster.pod-id | CLUSTER_POD_ID | host name:port | unique per pod |
| cluster.advertise-address | CLUSTER_ADVERTISE_ADDRESS | env `POD_IP`, else this host | where the other pods reach this one (the port is `server.port`) |

### Resources and behavior under load

The app runs as one pod, and at most `replay.max-active-replays` (default 10) replays run in it at
once. Each running replay is one thread. To keep send times precise, a thread parks until just
before a message is due and then **spin-waits** the last stretch (0.2–10 ms, adapted to how late
the OS wakes threads). Spinning keeps a core busy, so only *half the CPUs the JVM may use*
(rounded down) spin at the same time; the others park instead and are late by the OS wake-up time,
which is well under 1 ms on Linux. The JVM takes its CPU count from the container's CPU limit, so
a 1-CPU pod does not spin at all and a 2-CPU pod spins one thread at a time. Records started with
Play together are the exception: every member spins for the shared start instant.

Measured with `tools/load_test.py` (10 replays at once, 4 UDP + 3 TCP server + 3 TCP client, each
500 messages/s for 15 s, on a Windows laptop with the JVM pinned to the given CPUs; Windows wakes
parked threads much later than Linux, so on a Linux pod the timing is better):

| CPUs | Version | Server CPU | Arrival vs. due time: median / p99 / worst | `GET /health/live` median / p99 |
|---|---|---|---|---|
| 2 | before (every thread spins) | 187% (both CPUs full) | 45 / 233 / 345 ms | 39 / 830 ms |
| 2 | now | 50% | 5 / 25 / 53–112 ms | 2–6 / 135–150 ms |
| 1 | now, after JIT warm-up | 10% | 5 / 17 / 53 ms | 21 / 153 ms |

Every message arrived in every run, and an 11th replay was refused with `ACTIVE_LIMIT`. On an idle
server the probe's own p99 is ~30 ms. The heap held ~45 MB during the run (process ~150 MB):
the replay engine's own memory is small, the script payloads are what grows.

**Recommended pod resources** for the default limit of 10:

```yaml
resources:
  requests: { cpu: "1",  memory: 1Gi }
  limits:   { cpu: "2",  memory: 2Gi }   # 75% of it (MaxRAMPercentage) is the heap
```

- **CPU**: 1 CPU is enough for 10 replays; 2 lets one replay at a time spin for sub-millisecond
  precision and keeps the UI responsive while records are parsed. Do not set the limit far below
  the request: CFS throttling stalls every thread, the replays included.
- **Memory**: a replay holds its record's payload; add the largest records played at the same time
  to `extraction.cache-max-bytes` (default 256 MB) and ~300 MB for the JVM. Raise the limit for
  records of hundreds of MB.
- Thread priorities (replay threads run at maximum priority) are ignored by the JVM on Linux unless
  it runs as root with `-XX:ThreadPriorityPolicy=1`, so they do not starve anything; replays waiting
  for a connection or a group start block without using CPU.

To measure your own setup, run the server (pinning its CPUs if you like) and in another terminal:

```bash
python3 tools/load_test.py --base http://localhost:8080 --replays 10 --rate 500 --seconds 20 --pid <server pid>
```

It writes and uploads three captures, starts the replays against local sockets, tries one more,
probes `/health/live` (event loop) and `/api/sessions` (worker pool) every 100 ms, and prints, per
replay, how late each message arrived relative to the first, plus HTTP latencies and the server's
CPU (via `psutil` if installed, `/proc` on Linux, or the Windows API). Simulate a pod's CPU limit
with `taskset -c 0,1 java -XX:ActiveProcessorCount=2 -jar …` (Linux) or
`start "" /affinity 3 java -XX:ActiveProcessorCount=2 -jar …` (Windows).

---

## Code structure

```
backend/                          Maven project; all versions pinned in pom.xml <properties>
  src/main/java/com/pcapplayer/
    Main.java              wiring: config → storage → catalog → replay engine → HTTP server
    configuration/         AppConfig (typed settings), ConfigLoader (defaults → your config file → env)
    web/                   HTTP server wiring (ApiServer) and shared request/response helpers (Http)
      routes/              one *Routes class per area: parse the request, call a service
      live/                LiveHub: pushes running replays and change hints over the WebSocket
    pcapProcessing/        everything that reads packets, in pipeline order
      capture/             reading pcap/pcapng files through libpcap (pcap4j); PcapInputOpener (gzip and pcap detection)
      decode/              link-layer decoding, IPv4 fragment reassembly, TCP/UDP packets
      flow/                rebuilding flows: TCP stream reassembly, UDP de-duplication
      summary/             the upload summary: CaptureScanner, CaptureSummary, Timeline (graph data)
      extract/             packets → replay script: MessageExtractor, its filter/settings/result, CachingExtractor
      script/              the replay script itself: ReplayScript, ScriptStep, ScriptFlow, EConnectionMode, Histogram
      diagnostics/         Warning: problems found in a capture (truncation, gaps, duplicates, ...)
    icd/                   ICDs (interface control documents) for decoding messages; see docs/icd-json-format.md
      model/               the format-agnostic model: IcdDefinition, HeaderDef, MessageDef, FieldDef, ...
      annotations/         @Icd, @IcdMessage, @IcdField, ... for ICDs written as Java classes
      loading/             AnnotationIcdLoader, JsonIcdLoader, IcdModelValidator (rules shared by both), BuiltInIcds,
                           IcdRegistry (the ICDs the server knows)
        annotationJson/    AnnotationJsonIcdLoader: the annotation-style JSON ("format": "annotations"), translated
                           into the same model (ClassTranslator, BitGroup, JavaTypes)
      decode/              script → messages: ScriptDecoder, FlowFramer (per-flow message reassembly),
                           MessageDecoder (bytes → field values and positions), DecodedMessage, DecodeStats
      analysis/            MessageAnalyzer (consumer of decoded messages), MessageCountAnalyzer, DecodeReport,
                           RelevanceAnalyzer (keep-alive or not), IcdDetector (which ICD fits a recording),
                           TrackCountAnalyzer (distinct track IDs)
      timefix/             time fixing: ETimeKind, TimeCodec (value ↔ instant), TimeAnchoring, FieldWriter,
                           TimeFixPlanner (decoded messages + profile → PatchPlan), MessagePatch, StepCopies
      profile/             TimeFixProfile: per category, the base field and fields to fix of each message;
                           TimeFixProfileValidator
      tree/                IcdTree: an ICD's structure for the UI (paths, types, sizes, which fields hold numbers)
      versions/            one sub-package per ICD version written in Java
    autotag/               auto tagging; see docs/auto-tagging.md
      rules/               TagRule, RuleCondition, FieldPredicate, EOperator, EValueType, RuleValidator,
                           PredicateEvaluator (operator semantics), PathPattern ([*] = any element),
                           CompiledRules, RuleMatchAnalyzer (a MessageAnalyzer: one counter per condition)
      archive/             ArchiveStore (read-only interface), S3ArchiveStore, ArchiveService, ArchivePaths,
                           TimeSpan, ArchiveSelection (time filter), FileNameTime (capture time in a file name)
      job/                 TagJobService (create, uploads, queue, cancel, restart), TagJobRunner (worker pool),
                           FileTagger (one file: open → decode → evaluate → save), ServicePorts, PerPortAnalyzer
                           (one record per port), TagJob, FileResult
    sensorTimeline/        the Events page's sensors timeline over the archive's server folders: ArchiveTimelineService
                           (packets and message types per sensor, cutting a window into an event), ArchiveSummaries and
                           ArchiveMessageCounts (each archive file read and decoded once, kept), TimeBins
    recordManagement/
      service/             business rules: RecordService (preview, create, edit, delete), TaxonomyService
                           (categories, tags), PlaylistService, RecordScriptSource (records → replay
                           scripts), IcdService (ICDs, category and record → ICD, ICD settings),
                           TimeFixService (profiles), RecordDecodeService (debug decode, ICD detection),
                           TagRuleService (auto-tagging rules), EventService (event search and saved events),
                           TrackCountService (distinct tracks per record, cached),
                           SensorTimelineService (the sensors timeline over the catalog's recordings),
                           IcdSourcesService (ICDs from a GwMessenger sources jar, with the ICD converter),
                           CatalogService (entry point),
                           CatalogSupport (shared lock and helpers)
      model/               the stored data: Record, Category, Tag, PcapFile, SavedPlaylist, RecordStats, TaggingStats, Event
      repository/          CatalogRepository: all metadata in memory, written through a DocumentStore
                           (BlobDocumentStore: JSON objects in the bucket; or PostgreSQL);
                           TaggingIndex (records by matched rule and message count, for the list filters)
    uploadHandling/        UploadService: uploads in progress (hash and scan)
    playback/              the engine: ReplayEngine (sessions, target locks), ReplaySession (one thread
                           per session), ItemPlayer (timing and seeking), PreciseClock, Control
      model/               what other packages exchange with the engine: SessionView, HistoryEntry,
                           ItemRequest, Target, ScriptSource, ReplayListener
      transport/           TCP/UDP sockets for each connection mode
    persistence/           BlobStore (the storage interface), FileCache (local copies of pcap files)
      s3/                  S3BlobStore: AWS S3 and S3-compatible servers; S3Clients (shared with the archive)
      filesystem/          FileSystemBlobStore: a local folder (local use)
      postgres/            the optional PostgreSQL catalog: PostgresDocumentStore, PostgresChangeListener (other
                           pods' writes), CatalogImport (from the bucket, once), PostgresDatabase (pool, Flyway)
    cluster/               several pods: ClusterNode (pods, heartbeat, clean-up), ClusterReplayCoordination
                           (limit, targets), ClusterSessions (Now Playing, actions sent to the right pod),
                           ClusterUploads, ClusterJobs, ClusterForwarder (internal calls)
    errorHandling/         ApiException: the app's error type ({code, message, params} with an HTTP status)
    common/                Json, Strings, Secrets (masking)
  src/test/java/           unit tests (JUnit 5), in the same packages as the code they test

frontend/src/
  api/                     client.ts (one function per endpoint), types.ts (mirrors the backend JSON), live.ts (WebSocket)
  state/                   React contexts: catalog, live sessions, playlist draft, upload in progress, feedback (popups, toasts, useAction)
  pages/                   one folder per page: player/, upload/ (and its parts), catalog/, history/, playing/, timefix/, autotag/,
                           events/, icds/
  components/
    common/                small reusable pieces: Modal, Icon, Badges, Stat, TimeField, Sortable (drag-to-reorder)
    layout/                app frame: Header, BottomNav, FeedbackView (toasts, popups), NicknameDialog
    graphs/                BarGraph (live progress, seek), RangeGraph (choose a time range), graph math
    records/               RecordCard, EditRecordDialog, RecordPicker, BulkTagDialog, BulkIcdDialog, CategorySelect and TagInput (pick or create in place)
    playback/              NowPlaying, LiveView, PlayDialog, TargetFields
    playlist/              PlaylistDrawer
    icd/                   IcdsCard (upload, list, download, delete ICDs), IcdSettingsForm (default target, keep-alives),
                           IcdTreeView (a message's field tree, shared)
    events/                EventBuilder (time range, search, archive scan, save)
    timefix/               MessageTimeFixCard (one message's field tree with base / fix / kind)
    autotag/               RuleEditorDialog, RulesPicker, SourcePicker (the four sources), ArchiveBrowser, MessageCounts
  util/                    plain functions: time (date-fns), targets, record filters, browser storage,
                           timefix (editing a time-fix profile draft), tagRules (rule drafts and summaries),
                           localFiles (local folder filtering)
  i18n/                    i18next setup plus en.ts and he.ts (Hebrew must have every English key, or it does not compile)

docs/                             icd-json-format.md (ICD format), time-fix.md (time kinds and formulas),
                                  time-fix-plan.md (design of time fixing), auto-tagging.md (rules, sources,
                                  gzip, settings), auto-tagging-plan.md (design of auto tagging)
config/application.example.yml    template for your configuration (S3 address and secrets)
tools/gen_samples.py              generates test captures with known expected output
tools/gen_demo.py                 writes three plain demo captures (TCP server, TCP client, UDP) to try by hand
tools/peer.py                     a stand-in service on this machine that prints what a replay delivers
tools/load_test.py                10 replays at once against a running server: timing, HTTP latency, CPU
tools/icd-converter/              annotated Java classes (legacy @Ordinal, @Bits, ...) → annotation-style ICD JSON;
                                  its sources are also compiled into the backend (the ICDs page's converter)
skills/icd-from-annotations/      the same conversion as a skill for a language model (SKILL.md, examples, checker)
Dockerfile, docker-compose.yml
```

### Conventions

- **Names say what a value is**: `record`, `session`, `packet`, `tsNanos`, never `r`, `s`, `p`. The
  only short names are `i`/`j` for loop counters, `e` for a caught exception or UI event, and
  i18next's `t`/`tc`. JSON fields keep their API names (for example `by`).

- **Layers**: routes only parse requests and call a service. Business rules live in the
  services. Storage access goes only through `CatalogRepository`.
- **Errors**: throw `ApiException(status, code, params, message)`, or `ReplayFailure` in replay
  code (it picks its own HTTP status). The UI translates `code` with `err.<CODE>` in both i18n files.
- **Catalog writes** go through `CatalogSupport.mutate(...)`: it takes the shared lock and notifies
  every viewer. Slow work (parsing, uploading) is done before it, outside the lock.
- **Frontend server calls** go through `useAction().run(...)`, which handles the busy state, error
  popups and success toasts. Keep components free of try/catch boilerplate.
- **Times** are epoch microseconds everywhere in the API. The UI shows Israel time
  (`Asia/Jerusalem`, `DD/MM/YYYY HH:MM:SS`).
- **Prefer a library** over hand-written code whenever one does the job (for example Caffeine for
  caching, i18next for translations, date-fns for time zones, dnd-kit for drag-and-drop). Code is
  hand-written only where no library fits: the packet pipeline (IPv4 fragment reassembly, TCP stream
  rebuilding, UDP de-duplication), encapsulations pcap4j can't decode, and the precise replay clock.

### Adding things

- **A UI string**: add the key to `i18n/en.ts` and `i18n/he.ts`. Placeholders are written `{name}`.
- **A server error or warning**: use a new `code`, then add `err.<CODE>` / `warn.<CODE>` to both
  dictionaries.
- **A storage backend**: implement `persistence/BlobStore`.
- **A link type**: one case in `pcapProcessing/decode/LinkDecoder`.
- **An ICD**: write it in JSON ([format](docs/icd-json-format.md)), or as annotated Java classes in
  `icd/versions/<version>/` with the holder class listed in `icd/loading/BuiltInIcds`. For message
  classes written with the legacy annotations (`@Ordinal`, `@Bits`, `@Unsigned` ...), see
  [ICDs from legacy annotated classes](#icds-from-legacy-annotated-classes).
- **An endpoint**: add a method to the right service, a route in the matching `web/routes/*Routes` class, and a
  function in `frontend/src/api/client.ts`.

---

## How it works

### Reading captures

Files are opened with libpcap (`pcap_open_offline`, nanosecond precision) through pcap4j, so classic
pcap (both byte orders, µs and ns) and pcapng (`if_tsresol`, `if_tsoffset`) are handled by libpcap
itself. pcap4j decodes Ethernet, 802.1Q VLAN, Linux SLL, BSD loopback, raw IP, IPv4, TCP and UDP.
For encapsulations pcap4j 1.8 does not know (Linux SLL2, QinQ, `DLT_LOOP`, `DLT_IPV4`, big-endian
loopback), `LinkDecoder` finds the IPv4 header itself. **Only IPv4 TCP/UDP is used**; everything
else (including IPv6) is skipped.

**Limitation**: libpcap rejects a pcapng file whose interfaces have *different* link types (e.g.
dumpcap capturing `eth0` and `any` at once). Such an upload fails with "Unsupported capture".

Receive-side artifacts are handled:
- **IPv4 fragments** are reassembled (by src, dst, protocol, IP ID) **before** port filtering, even
  when they arrive out of order. A reassembled datagram is one message, timed at the fragment
  that completed it. Incomplete sets are dropped and reported.
- **GRO/LRO** super-packets: the IP total length is trusted only when it matches the captured bytes.
- **Snaplen truncation**: TCP keeps what was captured and the rest becomes a gap; truncated UDP
  datagrams are dropped. Both are reported.
- **Duplicates** (the same packet captured on two interfaces): TCP reassembly removes them; UDP
  drops an identical datagram (same 5-tuple, IP ID and payload) seen within 5 ms.
- Checksums are not validated.

### Building a record

- On upload, one pass builds the **summary**: packet counts, ports with their IPs, and the
  packets-over-time **timeline** for the graph. Timeline buckets start at 1 ms and double in width
  until the capture fits in 256 bars.
- The time range is applied after reassembly, so a range starting mid-connection starts the stream
  at the first in-range data.
- **TCP streams** are rebuilt by sequence number: retransmissions dropped, overlaps trimmed,
  out-of-order data held until the hole fills. Each time bytes become readable they form one
  message, timed when they became readable.
- **Gaps**: a hole is declared lost when the service's own ACK already covers it, after
  `tcp-gap-timeout-ms`, or at the end of the stream. It is skipped and reported.
- Consecutive connections become *close → reconnect* steps. Overlapping connections are merged in
  time order, with a warning.
- **Parsing is cached**: the result for a capture and filter is kept in memory (keyed by the file's
  SHA-256), so the live preview, saving, editing and every replay reuse it instead of re-reading
  the file.

### Replaying

- One thread per running session, at maximum priority. Every send time is `start + offset`, never
  relative to the previous send, so there is no drift.
- The clock parks, then spin-waits the last stretch. The spin margin adapts to how late the OS
  wakes threads, so it spins only as long as this host needs. On a laptop, sends on a 1 ms grid
  land within ~2 µs; with 20–200 ms gaps the worst case is ≈ 1 ms. Only half the CPUs spin at once
  (see [Resources and behavior under load](#resources-and-behavior-under-load)).
- **Slots**: a replay takes its slot before it starts (a group takes one per record, all or none)
  and gives it back exactly once, in its thread's last step, however it ends: completed, stopped,
  failed, a failed group member or connect timeout, or stopped before its thread ran. If its thread
  cannot even be created (`START_FAILED`, HTTP 503), the slot, target and port are given back at
  once, and in a group the members already running end with `GROUP_FAILED`. On shutdown the
  engine refuses new replays (`SHUTTING_DOWN`), stops all and waits up to 1 s for them. Giving back
  more slots than were taken is logged as a warning.
- **Jumping** (seek): playback continues from the chosen point at normal speed. Messages jumped
  over are not sent, and jumping back re-sends from that point. A TCP connection stays open across
  a jump.
- **TCP server mode**: connect; a failed or dropped connection fails the replay. `TCP_NODELAY`, one
  write per message.
- **UDP server mode**: datagrams from one local port.
- **TCP client mode**: listen; timing starts when the service connects. A recorded reconnect waits
  for the service to reconnect and shifts the rest of the schedule.
- Replies are read and discarded by a separate thread.
- Two replays can't use the same target IP:port or listen port; this is checked before anything starts.
- A replay runs to the end of the selected range, then reports "completed".
- **Playlists** run items in order with a pause after each. While one item plays, the next is
  prepared in the background. A failed item is recorded in history and the playlist continues.
- **Time fixing** (records whose ICD has a time-fix profile; see [docs/time-fix.md](docs/time-fix.md)):
  - While a record is prepared, its messages are decoded and a patch plan is built. The plan is
    cached, so replaying the record again does not decode again.
  - Right before a message's first packet is sent, its time fields get the real send time, written
    into copies of its packets. The cached script is never modified.
  - Packets without time fields are sent as they are, and records without a profile take the
    unchanged code path.
  - After a jump into the middle of a message, the message is patched at its first remaining packet.

### Decoding messages (ICD)

A category can have an ICD (see [docs/icd-json-format.md](docs/icd-json-format.md)). Its records can
then be cut into messages and decoded:

- The decoder reads the record's **replay script**: the same bytes playback sends, with IP fragments
  and TCP segments already reassembled. Each `Send` step remembers its recorded flow (a TCP
  connection, or a UDP source/destination pair).
- Per flow, the bytes are cut into messages using the header's opcode and length. A message may span
  several packets, and one packet may hold several messages. Each decoded message keeps its field
  values and, for every field, the packets and offsets its bytes came from.
- Problems never stop anything. The bytes involved are passed through untouched, counted, and logged
  at most once per 10 s per kind:
  - an unknown opcode: skipped by its length
  - an impossible length: resync at the next packet
  - a message cut by a capture gap or the end of the record
  - a message that does not match its definition
- `GET /api/records/{id}/decode` shows the result, to check an ICD against real traffic. Add
  `?icd=<id>` to try an ICD before assigning it to the category. A field with a fixed point shows its
  real value; one that is out of its valid range or holds its invalidity value says so
  (`360.5 (OUT_OF_RANGE)`).

### ICDs from legacy annotated classes

Legacy systems describe each message as a Java class whose fields carry annotations from the
`iaf.ofek.oryekarot.general.io` library (`@Ordinal`, `@Bits`, `@Unsigned`, `@Size`, `@LengthEncoded`,
`@FixedPoint`, `@Enumerable` ...). PCAP Player reads such an ICD as JSON in the **annotation style**:
the same classes and fields, one JSON property per annotation (`"format": "annotations"`,
[reference](skills/icd-from-annotations/reference/annotations.md)). The loader turns it into the usual
model: fields read by ordinal, consecutive `@Bits` cut from one chunk, sizes from the Java types and
`@Unsigned`, lengths in bytes or written before the array. Fields read by code (`@ExistenceEncoded`,
`@Custom`, `@Encoded`) end the decodable part of a message; the rest of its bytes are kept and sent as
they are.

There are three ways to write that JSON from the classes:

- **In the GUI** (ICDs page → *ICD from GwMessenger sources*): upload the GwMessenger sources jar (the `-sources.jar`,
  or a zip of the `.java` files; a compiled jar has no sources). The page lists its classes (with their Javadoc and
  fields); choose the header class, its opcode and length fields and the byte order, and type an opcode for each message
  class. **Convert** runs the converter below on the jar in the backend (read in place, nothing extracted; at most
  20,000 `.java` files and 200 MB) and checks the result with the ICD loader: its problems and the converter's notes
  are listed. **Save** stores it like an uploaded ICD (in the catalog, so in PostgreSQL when there is one; the same id
  replaces it), or **Download JSON**. For a new version of the jar, **Start from** a saved ICD: its id, name, header
  and opcodes are filled in (the config is part of the ICD JSON), and message classes the jar no longer has are listed.
  Each step is a separate request with nothing kept in between, so it works with several pods.

- **The converter** (Java 17): reads the `.java` files with JavaParser, so it needs neither the
  annotation library nor compiled classes. Give it the source folder and a small config naming the
  header class, its opcode and length fields, and each message's opcode (the annotations do not say):

  ```bash
  cd tools/icd-converter && mvn -q package
  java -jar tools/icd-converter/target/icd-converter.jar path/to/sources icd-config.json gw.icd.json
  ```

  It prints a warning for every field it skipped (no `@Ordinal`), every field read by code, and every
  annotation it does not know. A config looks like
  `skills/icd-from-annotations/examples/01-basic/input/icd-config.json`.
- **The skill** `skills/icd-from-annotations/` for a language model (for example Qwen): give it
  `SKILL.md` (and `reference/annotations.md`) with the classes and the config. It checks its own output
  with `scripts/check_icd.py`. To measure a model, give it each `examples/<name>/input`, save its answers
  as `OUT/<name>.icd.json`, and run `python3 skills/icd-from-annotations/scripts/score_outputs.py OUT`.

The examples under `skills/icd-from-annotations/examples/` are shared: the converter's tests convert
each one and compare with its `expected.icd.json`, the skill's tests check those files, and the backend
tests load them and decode real bytes with them. The open assumptions (bit order inside a chunk, `@LengthEncoded`
without a field, unsigned bits) are listed at the end of the reference; `@Unsigned` halving the Java
type (`@Unsigned int` = 2 bytes) is confirmed.

### Auto tagging

Each file of a run goes through `FileTagger` on one of `auto-tag.workers` threads. The steps:

1. `PcapInputOpener` removes a gzip layer (detected by `1F 8B`) and checks the pcap/pcapng magic
   number, streaming into a temp file while hashing it.
2. `ServicePorts` finds the server ports (TCP: from the SYNs; otherwise the lower port of each pair),
   and the whole capture is extracted with them.
3. `ScriptDecoder` decodes it **once**, feeding `MessageCountAnalyzer` (full statistics),
   `RuleMatchAnalyzer` (one counter per rule condition) and a port collector.
4. At the end the rules are evaluated. A matching file goes through `RecordService.saveTagged`: a new
   record through the normal create path, or, if this category already has a record of the same
   SHA-256, that record gets the new statistics. Saves take turns, so two copies of the same file in
   one run cannot both create a record.

Rule semantics (operators, float tolerance, `[*]` = any element, each predicate on its own) are in
[docs/auto-tagging.md](docs/auto-tagging.md).

### Storage layout (one bucket)

```
pcaps/{fileId}.pcap|pcapng   capture, stored once per SHA-256
pcaps/{fileId}.json          name, size, format, uploader, scan summary (with timeline)
records/{recordId}.json      name, description, category, tags, ports, IP filter, range, stats, own ICD
categories/{id}.json         name, connection mode and ICD id
icds/{icdId}.json            an uploaded ICD, exactly as uploaded
icdsettings/{icdId}.json     an ICD's default play target and keep-alive message types
events/{id}.json             an event: name, time range, records
timefix/{categoryId}.json    the category's time-fix profile
tagrules/{categoryId}.json   the category's auto-tagging rules (and the ICD they were saved for)
tagjobs/{jobId}.json         an auto-tagging run or an event's archive scan: source, rule snapshot, status, progress, per-file results
playlists/{id}.json          saved playlist: name and items (record, target, pause)
tags.json                    all tags
history.json                 the last runs, newest first
```

All metadata is loaded into memory at startup (fetched in parallel) and written through on every
change. The S3 client sends checksums only when required. AWS SDK 2.30+ otherwise sends
`aws-chunked` bodies, which some S3-compatible servers store as part of the object.

---

## API

REST under `/api` (JSON). Times are epoch microseconds. Errors are
`{"code": "...", "message": "...", "params": {...}}`.

| Endpoint | |
|---|---|
| `GET /api/catalog` | categories, tags, records, files, saved playlists, events |
| `POST /api/uploads?fileName=&uploadedBy=` | raw file body (streamed to disk; gzipped pcaps are decompressed) → upload id + summary |
| `DELETE /api/uploads/{id}` | discard an unsaved upload |
| `GET /api/files/{id}/summary` | a stored file's summary |
| `POST /api/preview` | what a draft record would contain (stats, warnings, errors) |
| `POST /api/records` | create; `409 DUPLICATE` unless `resolution: "NEW_NAME"` |
| `POST /api/records/tags` | add and remove tags on several records: `{recordIds, add, remove}` → `{updated}` |
| `PUT` / `DELETE /api/records/{id}`, `GET /api/records/{id}/download` | edit (name, description, times, `categoryId` with the same mode or `422 CATEGORY_MODE_MISMATCH`, `tagIds`), delete, download the capture |
| `POST` / `PUT` / `DELETE /api/categories[/{id}]`, `GET /api/categories/{id}/usage` | categories; `DELETE ?moveTo={id}` moves the records to a category with the same mode instead of deleting them |
| `POST` / `PUT` / `DELETE /api/tags[/{id}]`, `POST /api/tags/{id}/merge` | tags; merge replaces the tag with `{intoId}` on every record, then deletes it |
| `GET /api/icds`, `GET /api/icds/{id}/tree`, `GET /api/icds/{id}/json` | ICDs (Java and uploaded), one ICD's structure, an uploaded ICD's file |
| `POST /api/icds` (body: the ICD JSON file, `content-type: application/json`), `DELETE /api/icds/{id}` | upload or replace an ICD (`422 ICD_INVALID` lists every problem with its JSON path); delete one no category uses |
| `POST /api/icds/sources/inspect` (body: a sources jar), `POST /api/icds/sources/convert` `{sources (base64), config}` | a GwMessenger sources jar's classes and fields; the ICD JSON the converter makes with that config, with `problems` (empty = can be saved), `warnings` and `replaces`, not stored (`SOURCES_NOT_A_JAR`, `SOURCES_NO_JAVA`, `SOURCES_TOO_LARGE`, `ICD_CONFIG_INVALID`) |
| `PUT /api/categories/{id}/icd` | `{icdId}` (null to clear): the ICD the category's messages follow |
| `GET` / `PUT /api/icds/{id}/timefix` | the category's time-fix profile with its ICD tree and warnings / save `{messages: [{opcode, base: {path, kind}, fields: [...]}]}` |
| `GET /api/records/{id}/decode?limit=&opcode=&icd=` | debug: the record decoded with its ICD (its own, else its category's; or `icd`): counts per opcode, decode problems, the first `limit` messages (default 100) with fields and byte locations |
| `GET /api/records/search?categoryId=&rule=&opcode=&minCount=` | ids of records with that matched rule and/or at least `minCount` messages of `opcode` (auto-tagging statistics) |
| `GET` / `POST /api/categories/{id}/tag-rules`, `PUT` / `DELETE /api/categories/{id}/tag-rules/{ruleId}` | auto-tagging rules: list (with the ICD tree and warnings), create, edit, delete; `422` lists every problem |
| `GET /api/auto-tag/capabilities` | `{archiveConfigured, maxFilesPerRun}` |
| `GET /api/archive/browse?prefix=`, `POST /api/archive/preview` | browse the archive S3 / count the files (and bytes) a selection holds |
| `GET` / `POST /api/tag-jobs`, `GET /api/tag-jobs/{id}?status=` | auto-tagging runs: list (`?purpose=EVENT_SCAN` for event scans), create (`422 TAGJOB_TOO_MANY_FILES` above the limit; `purpose: "EVENT_SCAN"` with `eventFromUs`/`eventToUs` for an event's archive scan; `matchRanges: {beforeSeconds, afterSeconds, gapSeconds}` saves one record per stretch where the rules matched, `400 INVALID_MATCH_RANGES`; `perPort: true` saves records per port, `400 INVALID_PER_PORT`), one run with its per-file results |
| `POST /api/tag-jobs/{id}/files/{index}` (raw body), `POST /api/tag-jobs/{id}/start`, `POST /api/tag-jobs/{id}/cancel` | upload a local file of an `UPLOADING` run, queue it once uploaded, cancel |
| `POST /api/events/search`, `POST /api/events/suggestions`, `POST /api/events`, `PUT` / `DELETE /api/events/{id}` | events: records overlapping a range with their relevance, suggested events, save, edit, delete (see [docs/events.md](docs/events.md)) |
| `GET` / `PUT /api/icds/{id}/settings` | an ICD's `{defaultHost, defaultPort, keepAliveOpcodes, trackOpcode, trackIdPath}` |
| `POST /api/relevant-parts` | `{draft: {uploadId or fileId, categoryId, ports, ip, startUs, endUs}, icdId?, gapSeconds?, marginSeconds?, minSeconds?}` → the parts with relevant data |
| `GET /api/records/track-counts` | record id → distinct tracks (values of the ICD's track ID field), stored with each record |
| `POST /api/archive-timeline`, `POST /api/archive-timeline/messages`, `POST /api/archive-timeline/cut` | packets per archive sensor (server folder and port) over a range, read from the pcaps, or decoded messages per sensor and type (the sensor's category ICD; `icdId` filter); cut a window into stored records and an event, remembering each sensor's category |
| `POST /api/sensor-timeline`, `POST /api/sensor-timeline/messages`, `POST /api/sensor-timeline/cut` | packets per sensor (category and port) over a range from the stored summaries, or decoded messages per sensor and message type (`icdId` keeps one ICD's recordings); cut a window into new records per ticked sensor and an event (see [docs/events.md](docs/events.md#sensors-timeline)) |
| `POST /api/records/{id}/split-ports` | `{ports, deleteOriginal, createdBy}` → one record per port on the same file (`422 SPLIT_ONE_PORT`, `400 SPLIT_UNKNOWN_PORT`, `422 SPLIT_PORT_EMPTY`) |
| `GET /api/records/{id}/tracks-timeline`, `GET /api/records/{id}/busiest` | distinct tracks per time bin; the N-minute window with the most tracks |
| `POST /api/records/icd`, `POST /api/records/detect-icd` | give records an ICD (`{recordIds, icdId}`, null = the category's) / find each record's ICD (`{recordIds, apply}`) |
| `POST` / `PUT` / `DELETE /api/playlists[/{id}]` | saved playlists |
| `GET /api/history` | recent runs |
| `GET` / `POST /api/sessions` | running replays / start one (a single replay or a playlist; optional `playlistName` is recorded in History; optional `speed`, default 1 = as recorded, 0.1 to 100, else `400 INVALID_SPEED`) |
| `POST /api/sessions/group` | play 2 or more records together (one replay each, common start, all or nothing; waits for TCP clients; optional `speed` for all of them); fewer than 2 → 400 `GROUP_TOO_SMALL` |
| `POST /api/sessions/{id}/stop` | stop |
| `POST /api/sessions/{id}/seek` | jump the current item to `positionUs` |
| `PUT /api/sessions/{id}/upcoming` | replace a running playlist's upcoming items |
| `GET /health/live`, `GET /health/ready` | probes |

WebSocket `/ws` (server → client): `sessions` (on every change and 5 times a second while playing,
with `active`/`max` for the global limit),
`notice` (failure popups), `catalog` and `history` (hints to refetch).

---

## Testing

```bash
cd backend && mvn test                   # backend unit tests
cd frontend && npx tsc --noEmit -p .     # frontend type check (also part of npm run build)
cd frontend && npm test                  # frontend unit tests (Node's built-in test runner, no extra packages)
python3 -m unittest discover -s tools/tests   # tools/pcap_play.py, against a fake server
```

Frontend unit tests are `src/**/*.test.ts`; `npm test` compiles them with `tsconfig.test.json` and runs
them with `node --test`. They cover the History filters (`src/util/historyFilters.ts`) and the
calendar arithmetic (`src/util/dateRange.ts`).

Tests that read real capture files need libpcap; they are skipped when it is missing. On macOS
four pcapng tests fail because of Apple's libpcap (see
[Setting up a new computer](#setting-up-a-new-computer), step 6); everything else passes.

`tools/gen_samples.py OUT_DIR` (Python 3, standard library only) writes test captures plus
`expected.json`, which describes exactly what must be replayed. The captures cover:
- **UDP**: out-of-order fragments, a duplicate captured on a VLAN interface, an incomplete fragment
  set, snaplen truncation, Ethernet padding, ARP/IPv6 noise.
- **TCP**: out-of-order, retransmitted and overlapping segments, an ACK-confirmed gap, a 30 KB GRO
  super-packet with IP length 0, a closed connection followed by a new one.
- **TCP client mode**: sequence wrap-around, and a range starting mid-connection.
- **Formats**: big- and little-endian, pcap and pcapng, µs and ns resolution.

`tools/gen_samples.py` writes `tcp_server.pcapng` with two link types on purpose; libpcap rejects
it. To try the player by hand use `tools/gen_demo.py OUT_DIR` instead: `tcp_server_demo.pcap`
(port 6000), `tcp_client_demo.pcap` (port 7000) and `udp_demo.pcap` (ports 5000 and 5001), every
message a readable text line. To watch a replay arrive locally, run `tools/peer.py`:

| Record mode | Start first | Then |
|---|---|---|
| TCP server | `python tools/peer.py tcp-listen 6000` | play to `127.0.0.1:6000` |
| TCP client | play, listening on port 7000 | `python tools/peer.py tcp-connect 127.0.0.1 7000` |
| UDP server | `python tools/peer.py udp-listen 5000` | play to `127.0.0.1:5000` |

A TCP server replay plays even when nothing listens on the target: it keeps its schedule, retries
the connection every second (`replay.tcp-retry-interval-ms`), and the messages due while there is
no connection are not delivered ("8 not delivered" in Now playing and History; the log says
"Cannot connect … — playing anyway"). Start `peer.py tcp-listen` in the middle of a replay and it
gets the messages from that moment on; a connection that drops is retried the same way. With
`replay.tcp-keep-trying: false` it fails instead (`CONNECT_FAILED` / `CONNECTION_LOST`). UDP needs no
listener (datagrams are just sent), and a TCP client replay waits for the service to connect.

`tools/load_test.py` plays 10 replays at once against a running server and reports timing, HTTP
latency and CPU; see [Resources and behavior under load](#resources-and-behavior-under-load).

---

## Dependencies

Check these against your internal mirrors.

### Backend (all inside the fat jar)

| Artifact | Version |
|---|---|
| io.vertx:vertx-core, vertx-web | 4.5.21 |
| com.fasterxml.jackson.core:jackson-databind, jackson-dataformat-yaml | 2.18.4 |
| software.amazon.awssdk:s3 (netty-nio-client and apache-client **excluded**), url-connection-client | 2.31.30 |
| org.yaml:snakeyaml (pinned; Vert.x would otherwise force 2.0) | 2.3 |
| org.pcap4j:pcap4j-core, pcap4j-packetfactory-static | 1.8.2 |
| net.java.dev.jna:jna (pinned; pcap4j asks for 5.3.1) | 5.14.0 |
| com.github.ben-manes.caffeine:caffeine (in-memory cache of parsed captures) | 3.1.8 |
| org.junit.jupiter (tests only) | 5.11.4 |

Full runtime tree: `mvn dependency:list -DincludeScope=runtime`. Build plugins:
maven-compiler-plugin 3.13.0, maven-resources-plugin 3.3.1, maven-jar-plugin 3.4.1,
maven-shade-plugin 3.6.0, maven-surefire-plugin 3.5.2. Maven 3.9.9, JDK 17.

### Frontend

| Package | Version | Kind |
|---|---|---|
| react, react-dom | 18.3.1 | runtime |
| react-router-dom | 6.28.0 | runtime |
| i18next / react-i18next | 24.2.3 / 15.7.4 | runtime: translations |
| date-fns / @date-fns/tz | 4.4.0 / 1.5.0 | runtime: Israel-time formatting and parsing |
| @dnd-kit/core / sortable / utilities | 6.3.1 / 10.0.0 / 3.2.2 | runtime: drag-to-reorder (mouse, touch, keyboard) |
| use-debounce | 10.1.1 | runtime: upload preview delay |
| reconnecting-websocket | 4.4.0 | runtime: live connection auto-reconnect |
| pretty-bytes | 6.1.1 | runtime: file sizes |
| vite | 5.4.11 | build |
| @vitejs/plugin-react | 4.3.4 | build |
| typescript | 5.6.3 | build |
| @types/react / @types/react-dom | 18.3.12 / 18.3.1 | build |

Node 20.18.1. The full tree is pinned in `frontend/package-lock.json`.

### Docker base images

`node:20.18.1-alpine3.20`, `maven:3.9.9-eclipse-temurin-17`, `eclipse-temurin:17.0.13_11-jre-jammy`.
