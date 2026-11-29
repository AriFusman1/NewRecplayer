// Mirrors the backend JSON. All times are epoch microseconds unless named *Ms.

export type Mode = 'TCP_SERVER' | 'UDP_SERVER' | 'TCP_CLIENT';
export const MODES: Mode[] = ['TCP_SERVER', 'TCP_CLIENT', 'UDP_SERVER'];

export interface Problem {
  code: string;
  params: Record<string, unknown>;
}

export interface Category {
  id: string;
  name: string;
  mode: Mode;
  createdAtMs: number;
  /** The ICD its messages follow; null when none is set. */
  icdId: string | null;
}

export interface Tag {
  id: string;
  name: string;
}

export interface RecordStats {
  protocol: 'TCP' | 'UDP';
  messageCount: number;
  bytes: number;
  durationUs: number;
  connections: number;
  firstMessageUs: number;
  lastMessageUs: number;
  warnings: Problem[];
  binUs: number;
  histogram: number[];
}

export interface PcapRecord {
  id: string;
  fileId: string;
  name: string;
  description: string;
  categoryId: string;
  tagIds: string[];
  ports: number[];
  ip: string | null;
  startUs: number;
  endUs: number;
  stats: RecordStats;
  createdBy: string;
  createdAtMs: number;
  updatedAtMs: number;
  /** Message statistics and matched rules from auto-tagging; null for records made by hand. */
  tagging: TaggingStats | null;
  /** The record's own ICD; null = its category's. */
  icdId: string | null;
}

export interface MessageTypeCount {
  opcode: number;
  name: string;
  count: number;
}

/** Statistics of the whole file, decoded with the category's ICD by an auto-tagging run. */
export interface TaggingStats {
  icdId: string;
  totalMessages: number;
  counts: MessageTypeCount[];
  parseErrors: number;
  unknownOpcodes: number;
  matchedRules: string[];
  jobId: string;
  taggedAtMs: number;
}

export interface FileView {
  id: string;
  sha256: string;
  originalName: string;
  size: number;
  format: string;
  uploadedBy: string;
  uploadedAtMs: number;
  startUs: number;
  endUs: number;
}

/** A saved playlist item has the same shape as an item to play. */
export type SavedPlaylistItem = ItemRequest;

/** A named playlist stored on the server, shared by everyone. */
export interface SavedPlaylist {
  id: string;
  name: string;
  items: SavedPlaylistItem[];
  createdBy: string;
  createdAtMs: number;
  updatedBy: string;
  updatedAtMs: number;
}

export interface Catalog {
  categories: Category[];
  tags: Tag[];
  records: PcapRecord[];
  files: FileView[];
  playlists: SavedPlaylist[];
  events: PcapEvent[];
}

/** Records of several sources from the same time (for example several sensors that saw one rocket). */
export interface PcapEvent {
  id: string;
  name: string;
  description: string;
  fromUs: number;
  toUs: number;
  recordIds: string[];
  createdBy: string;
  createdAtMs: number;
  updatedAtMs: number;
  /** Where each record was last played as part of the event (record id → target). */
  targets: Record<string, { host: string | null; port: number }>;
}

export type Relevance = 'RELEVANT' | 'ONLY_KEEPALIVE' | 'NO_ICD' | 'NO_DATA_IN_RANGE';

export interface TypeCount {
  opcode: number;
  name: string;
  count: number;
  keepAlive: boolean;
}

/** One record that overlaps an event search's range. */
export interface EventSearchRow {
  recordId: string;
  recordName: string;
  categoryId: string;
  /** The ICD it was judged with; null for NO_ICD. */
  icdId: string | null;
  /** True when icdId was detected (the record and its category have none). */
  icdDetected: boolean;
  detectedScore: number;
  relevance: Relevance;
  relevantCount: number;
  keepAliveCount: number;
  firstRelevantUs: number | null;
  lastRelevantUs: number | null;
  overlapStartUs: number;
  overlapEndUs: number;
  counts: TypeCount[];
}

/** A moment when several records have relevant data together, proposed as an event. */
/** Distinct tracks per time bin over a record. */
export interface TrackTimeline {
  recordId: string;
  icdId: string;
  startUs: number;
  endUs: number;
  totalTracks: number;
  bins: { startUs: number; endUs: number; tracks: number; reports: number }[];
}

/** The window of a record with the most distinct tracks. */
export interface BusiestWindow {
  recordId: string;
  startUs: number;
  endUs: number;
  tracks: number;
  totalTracks: number;
}

/** A batch run: records played as "Play together" groups of up to batchSize, one group after another. */
export interface BatchRun {
  id: string;
  name: string;
  startedBy: string;
  startedAtMs: number;
  endedAtMs: number | null;
  status: 'RUNNING' | 'DONE' | 'STOPPED';
  batchSize: number;
  speed: number;
  currentBatch: number;
  batchCount: number;
  /** While a batch waits to start: ACTIVE_LIMIT or TARGET_BUSY. */
  waitingFor: string | null;
  stoppedBy: string | null;
  items: {
    index: number;
    batch: number;
    recordId: string;
    recordName: string;
    host: string | null;
    port: number;
    sessionId: string | null;
    status: 'PENDING' | 'PLAYING' | 'COMPLETED' | 'FAILED' | 'STOPPED' | 'SKIPPED';
    failureCode: string | null;
    failureParams: Record<string, unknown> | null;
    messagesSent: number;
    totalMessages: number;
  }[];
  summary: { total: number; pending: number; playing: number; completed: number; failed: number; stopped: number; skipped: number };
  pod: string | null;
}

export interface EventSuggestion {
  fromUs: number;
  toUs: number;
  records: { recordId: string; recordName: string; categoryId: string; relevantCount: number }[];
}

export interface EventSuggestions {
  suggestions: EventSuggestion[];
  recordsChecked: number;
  withoutIcd: number;
  unreadable: number;
  truncated: boolean;
}

export interface EventSearchResult {
  fromUs: number;
  toUs: number;
  rows: EventSearchRow[];
  truncated: boolean;
  maxRecords: number;
}

export interface CreateEvent {
  name: string;
  description: string;
  fromUs: number;
  toUs: number;
  recordIds: string[];
  /** Record id → ICD id: the detected ICDs to save on the records. */
  assignIcds: Record<string, string>;
  createdBy: string;
}

/** The parts of an upload that hold relevant data. */
export interface RelevantPartsResult {
  icdId: string;
  icdDetected: boolean;
  parts: { startUs: number; endUs: number; relevantCount: number }[];
  relevantCount: number;
  keepAliveCount: number;
}

export interface IcdCandidate {
  icdId: string;
  icdName: string;
  score: number;
  messages: number;
}

export interface RecordDetection {
  recordId: string;
  recordName: string;
  detection: { best: IcdCandidate | null; candidates: IcdCandidate[] };
  applied: boolean;
}

export interface Endpoint {
  protocol: 'TCP' | 'UDP';
  role: 'dst' | 'src';
  port: number;
  packets: number;
  bytes: number;
  ips: string[];
  /** First timeline bucket with packets; absent on summaries stored before timelines existed. */
  binFrom?: number;
  /** Payload packets per bucket from binFrom. */
  counts?: number[];
}

export interface CaptureSummary {
  format: string;
  frames: number;
  startUs: number;
  endUs: number;
  tcpPackets: number;
  udpPackets: number;
  endpoints: Endpoint[];
  warnings: Problem[];
  /** Width of a timeline bucket; absent/0 on older summaries. */
  binUs?: number;
  /** TCP/UDP packets per bucket from startUs. */
  timeline?: number[];
}

export interface SameFile {
  fileId: string;
  originalName: string;
  records: string[];
}

export interface UploadResult {
  uploadId: string;
  fileName: string;
  size: number;
  sha256: string;
  summary: CaptureSummary;
  sameFile: SameFile | null;
}

export interface Preview {
  stats: RecordStats | null;
  errors: Problem[];
}

export interface SessionItem {
  itemId: string;
  recordId: string;
  recordName: string;
  categoryName: string;
  mode: Mode;
  host: string | null;
  port: number;
  sleepAfterMs: number;
  status: 'PENDING' | 'PLAYING' | 'COMPLETED' | 'FAILED' | 'STOPPED';
}

export interface SessionProgress {
  rangeStartUs: number;
  durationUs: number;
  positionUs: number;
  sentMessages: number;
  /** Not delivered: a TCP server replay had no connection when they were due (it keeps retrying). */
  missedMessages: number;
  totalMessages: number;
  sentBytes: number;
  binUs: number;
  histogram: number[];
}

export interface LogLine {
  tsMs: number;
  level: 'info' | 'warning' | 'error';
  code: string;
  params: Record<string, unknown>;
}

export type SessionState = 'PREPARING' | 'WAITING_FOR_GROUP' | 'CONNECTING' | 'WAITING_FOR_CONNECTION' | 'PLAYING' | 'SLEEPING';

/** Sessions started together ("Play together") share a group; `size` counts all of them. */
export interface SessionGroup {
  id: string;
  size: number;
  /** How many members are TCP clients: the group waits until all of them are connected. */
  tcpClients: number;
  connectedClients: number;
  /** False while waiting; true once every member started playing. */
  started: boolean;
}

/** The global limit on running replays (all users together). */
export interface Usage {
  active: number;
  max: number;
}

export interface Session {
  id: string;
  playlist: boolean;
  startedBy: string;
  startedAtMs: number;
  version: number;
  state: SessionState;
  currentIndex: number;
  items: SessionItem[];
  progress: SessionProgress | null;
  sleepRemainingMs: number;
  log: LogLine[];
  group: SessionGroup | null;
  /** Recorded time played per real time: 1 = as recorded. */
  speed: number;
}

export interface HistoryEntry {
  id: string;
  recordId: string;
  recordName: string;
  categoryName: string;
  mode: Mode;
  target: string;
  startedBy: string;
  startedAtMs: number;
  endedAtMs: number;
  messagesSent: number;
  /** Not delivered for want of a connection (TCP server replays that keep trying); 0 or absent otherwise. */
  missedMessages?: number;
  totalMessages: number;
  bytesSent: number;
  result: 'COMPLETED' | 'STOPPED' | 'FAILED';
  stoppedBy: string | null;
  failureCode: string | null;
  failureParams: Record<string, unknown> | null;
  /** `name` is the saved playlist's name; null for an unsaved draft (and runs from before names were recorded). */
  playlist: { sessionId: string; index: number; total: number; name?: string | null } | null;
  /** How fast it played; null in entries from before speeds existed (they played as recorded). */
  speed?: number | null;
}

/** One item to play (single replay = one item). */
export interface ItemRequest {
  recordId: string;
  host: string | null;
  port: number;
  sleepAfterMs: number;
}

// ------------------------------------------------------------------ ICDs and time fixing

export type TimeKind = 'REGULAR_SECONDS' | 'REGULAR_MILLIS' | 'LTIME' | 'GPS';
export const TIME_KINDS: TimeKind[] = ['REGULAR_SECONDS', 'REGULAR_MILLIS', 'LTIME', 'GPS'];

export interface IcdSummary {
  id: string;
  name: string;
  /** JAVA ICDs are read-only. */
  source: 'JAVA' | 'JSON';
  messageCount: number;
  /** Ids of the categories using it. */
  usedBy: string[];
  /** Records that have it as their own ICD. */
  recordCount: number;
  settings: IcdSettings;
}

/** Per ICD: where its records play by default, and its keep-alive message types. */
export interface IcdSettings {
  icdId: string;
  defaultHost: string | null;
  defaultPort: number | null;
  keepAliveOpcodes: number[];
  /** The message that reports tracks, with the field that identifies a track (e.g. targets[*].targetId). */
  trackOpcode: number | null;
  trackIdPath: string | null;
}

export type TreeNodeKind = 'HEADER' | 'STRUCT' | 'PRIMITIVE' | 'ENUM' | 'STRING' | 'BITFIELD' | 'BIT' | 'PADDING';

export interface IcdTreeNode {
  name: string;
  /** Array elements are written [*], e.g. targets[*].seenGps. */
  path: string;
  kind: TreeNodeKind;
  type: string;
  storageType: string | null;
  bitWidth: number;
  /** Bytes of one element; null when it depends on a count. */
  size: number | null;
  /** Array length (a number or the count field), or null. */
  array: string | null;
  /** Can hold a time. */
  numeric: boolean;
  inArray: boolean;
  children: IcdTreeNode[];
  /** For an enum: its values and names. */
  enumValues: { value: number; name: string }[];
}

export interface IcdTreeMessage {
  opcode: number;
  name: string;
  size: number | null;
  /** The header first. */
  fields: IcdTreeNode[];
}

export interface IcdTree {
  id: string;
  name: string;
  byteOrder: 'BIG_ENDIAN' | 'LITTLE_ENDIAN';
  messages: IcdTreeMessage[];
}

export interface TimeFieldRef {
  path: string;
  kind: TimeKind;
}

export interface MessageTimeFix {
  opcode: number;
  base: TimeFieldRef | null;
  fields: TimeFieldRef[];
}

export interface TimeFixProfile {
  categoryId: string;
  icdId: string;
  updatedAtMs: number;
  messages: MessageTimeFix[];
}

export interface TimeFixView {
  icdId: string;
  profile: TimeFixProfile | null;
  tree: IcdTree | null;
  warnings: Problem[];
}

export interface TimeFixSaveResult {
  profile: TimeFixProfile;
  warnings: Problem[];
}

/** Debug output of GET /api/records/{id}/decode. */
export interface DecodeReport {
  icdId: string;
  scriptSteps: number;
  stats: { messages: number; problems: Record<string, number>; skippedBytes: number };
  counts: { opcode: number; name: string; count: number }[];
  messages: {
    opcode: number;
    name: string;
    flow: string;
    captureTsUs: number;
    firstStep: number;
    lastStep: number;
    length: number;
    trailingBytes: number;
    fields: Record<string, unknown>;
    locations: Record<string, { step: number; offset: number; length: number }[]>;
  }[];
}

// ------------------------------------------------------------------ auto-tagging

export type Operator = 'EQ' | 'NE' | 'GT' | 'GE' | 'LT' | 'LE' | 'BETWEEN' | 'IN' | 'NOT_IN' | 'CONTAINS' | 'STARTS_WITH';
export type ValueType = 'INTEGER' | 'FLOAT' | 'ENUM' | 'BOOL' | 'STRING';

/** One value of a predicate: number (integers, floats), name + number (enum), bool, or text. */
export interface RuleValue {
  /** Sent as a string so 64-bit integers keep every digit. */
  number?: string | number | null;
  name?: string | null;
  bool?: boolean | null;
  text?: string | null;
}

export interface FieldPredicate {
  path: string;
  op: Operator;
  values: RuleValue[];
}

export interface RuleCondition {
  kind: 'COUNT' | 'FIELDS';
  opcode: number;
  minCount: number;
  predicates: FieldPredicate[];
}

export interface TagRule {
  id: string | null;
  name: string;
  conditions: RuleCondition[];
}

export interface TagRulesView {
  categoryId: string;
  icdId: string | null;
  rules: TagRule[];
  tree: IcdTree | null;
  warnings: Problem[];
}

export type SourceKind = 'LOCAL_FILES' | 'LOCAL_FOLDER' | 'ARCHIVE_FILES' | 'ARCHIVE_FOLDER';
export type JobStatus = 'PENDING' | 'UPLOADING' | 'RUNNING' | 'DONE' | 'CANCELLED' | 'FAILED';
export type FileStatus = 'MATCHED_SAVED' | 'MATCHED_EXISTING_UPDATED' | 'MATCHED' | 'NOT_MATCHED' | 'OUT_OF_RANGE' | 'NO_ICD'
  | 'NOT_A_PCAP' | 'FAILED';

/** TAG: auto-tagging by rules. EVENT_SCAN: archive files checked for relevant data in an event's range. */
export type JobPurpose = 'TAG' | 'EVENT_SCAN';

export interface EventScan {
  fromUs: number;
  toUs: number;
}
export const FILE_STATUSES: FileStatus[] = ['MATCHED_SAVED', 'MATCHED_EXISTING_UPDATED', 'MATCHED', 'NOT_MATCHED', 'OUT_OF_RANGE', 'NO_ICD',
  'NOT_A_PCAP', 'FAILED'];

export interface TagJobSource {
  kind: SourceKind;
  folder: string | null;
  recursive: boolean;
  fromUs: number | null;
  toUs: number | null;
}

export interface JobInput {
  name: string;
  path: string;
  size: number;
}

export interface FileResult {
  index: number;
  name: string;
  path: string;
  size: number;
  gzipped: boolean;
  status: FileStatus;
  totalMessages: number;
  counts: MessageTypeCount[];
  parseErrors: number;
  unknownOpcodes: number;
  matchedRules: string[];
  recordIds: string[];
  error: string | null;
  /** The ICD the file was decoded with (detected in an event scan whose category has none). */
  icdId: string | null;
}

export interface TagJob {
  id: string;
  categoryId: string;
  categoryName: string;
  /** Null only for an event scan whose category has no ICD. */
  icdId: string | null;
  source: TagJobSource;
  rules: TagRule[];
  evaluateOnly: boolean;
  createdBy: string;
  status: JobStatus;
  failureReason: string | null;
  filesDone: number;
  bytesTotal: number;
  bytesDone: number;
  createdAtMs: number;
  startedAtMs: number;
  endedAtMs: number;
  inputs: JobInput[];
  results: FileResult[];
  purpose: JobPurpose;
  eventScan: EventScan | null;
}

export interface TagJobSummary {
  id: string;
  categoryId: string;
  categoryName: string;
  source: TagJobSource;
  ruleNames: string[];
  evaluateOnly: boolean;
  createdBy: string;
  status: JobStatus;
  failureReason: string | null;
  filesTotal: number;
  filesDone: number;
  bytesTotal: number;
  bytesDone: number;
  createdAtMs: number;
  startedAtMs: number;
  endedAtMs: number;
  statusCounts: Partial<Record<FileStatus, number>>;
  purpose: JobPurpose;
  eventScan: EventScan | null;
}

export interface CreateTagJob {
  categoryId: string;
  ruleIds: string[];
  evaluateOnly: boolean;
  kind: SourceKind;
  files?: JobInput[];
  keys?: string[];
  folder?: string | null;
  recursive?: boolean;
  fromUs?: number | null;
  toUs?: number | null;
  createdBy: string;
  purpose?: JobPurpose;
  eventFromUs?: number;
  eventToUs?: number;
  /** Save each matched file as one record per part with relevant data. */
  relevantPartsOnly?: boolean;
  /** Archive folder: how capture times are written in file names; undefined = the configured one, '' = S3 LastModified. */
  fileNameTimePattern?: string;
}

export interface ArchiveObject {
  key: string;
  size: number;
  lastModifiedUs: number;
}

export interface ArchiveFolder {
  prefix: string;
  folders: string[];
  files: ArchiveObject[];
}

export interface ArchivePreview {
  count: number;
  totalBytes: number;
  maxFiles: number;
  overLimit: boolean;
  sample: ArchiveObject[];
  /** Files timed by the time in their name (the others by LastModified). */
  namedCount: number;
}

export interface AutoTagCapabilities {
  archiveConfigured: boolean;
  maxFilesPerRun: number;
  /** The archive's configured file-name time pattern; null = files are timed by LastModified. */
  fileNameTimePattern: string | null;
  fileNameTimeZone: string;
}
