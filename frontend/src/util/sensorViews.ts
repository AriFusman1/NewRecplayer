import type { ArchiveMessageTimeline, ArchiveTimeline, MessageTimeline, SensorTimeline } from '../api/types';
import type { MessageKey } from '../i18n/en';
import type { ViewLine } from './sensorTimeline';

export type Source = 'archive' | 'catalog';
/** What a line counts: packets per sensor, or decoded messages per sensor and message type. */
export type Kind = 'packets' | 'messages';

/** What the sensors graph shows, whatever its source and kind. */
export interface SensorView {
  source: Source;
  kind: Kind;
  fromUs: number;
  toUs: number;
  binUs: number;
  lines: ViewLine[];
  /** "N sensors in M files/recordings", as an i18n key and its values. */
  summary: { key: MessageKey; params: Record<string, number> };
  /** Message types: recordings (catalog) or sensors (archive) left out because they have no ICD. */
  withoutIcd: number;
}

const sensorOf = (categoryId: string, port: number) => `${categoryId}:${port}`;

/**
 * Archive packets: a line per server and port. The archive knows a sensor's ICD only through the category remembered
 * for it, so the ICD filter keeps the sensors whose category has that ICD.
 */
export function archivePacketsView(timeline: ArchiveTimeline, icdId: string, icdOfCategory: (categoryId: string | null) => string | null): SensorView {
  const lines = timeline.lines.filter((line) => !icdId || icdOfCategory(line.categoryId) === icdId);
  return {
    source: 'archive', kind: 'packets', fromUs: timeline.fromUs, toUs: timeline.toUs, binUs: timeline.binUs, withoutIcd: 0,
    lines: lines.map((line) => ({ key: line.sensor, sensor: line.sensor, label: String(line.port), group: line.server, groupLabel: line.server,
      port: line.port, packets: line.packets, counts: line.counts, categoryId: line.categoryId, categoryName: line.categoryName })),
    summary: { key: 'stl.archiveSummary', params: { lines: lines.length, files: timeline.files, servers: timeline.servers.length } },
  };
}

/** Archive message types: under each sensor (server, port and its category), a line per message type. */
export function archiveMessagesView(timeline: ArchiveMessageTimeline): SensorView {
  const sensors = new Set(timeline.lines.map((line) => line.sensor));
  return {
    source: 'archive', kind: 'messages', fromUs: timeline.fromUs, toUs: timeline.toUs, binUs: timeline.binUs, withoutIcd: timeline.withoutIcd,
    lines: timeline.lines.map((line) => ({ key: `${line.sensor}|${line.opcode}`, sensor: line.sensor, label: line.name, group: line.sensor,
      groupLabel: `${line.server} [${line.port}] · ${line.categoryName}`, port: line.port, packets: line.messages, counts: line.counts,
      categoryId: line.categoryId, categoryName: line.categoryName })),
    summary: { key: 'stl.archiveMessagesSummary', params: { types: timeline.lines.length, sensors: sensors.size, files: timeline.decoded } },
  };
}

/** Catalog packets: a line per category and port, grouped by category. */
export function catalogPacketsView(timeline: SensorTimeline): SensorView {
  return {
    source: 'catalog', kind: 'packets', fromUs: timeline.fromUs, toUs: timeline.toUs, binUs: timeline.binUs, withoutIcd: 0,
    lines: timeline.lines.map((line) => {
      const sensor = sensorOf(line.categoryId, line.port);
      return { key: sensor, sensor, label: String(line.port), group: line.categoryId, groupLabel: line.categoryName, port: line.port,
        packets: line.packets, counts: line.counts, categoryId: line.categoryId, categoryName: line.categoryName };
    }),
    summary: { key: 'stl.summary', params: { lines: timeline.lines.length, records: timeline.records } },
  };
}

/** Catalog message types: under each sensor (category and port), a line per message type (and ICD, when its records differ). */
export function catalogMessagesView(timeline: MessageTimeline): SensorView {
  const sensors = new Set(timeline.lines.map((line) => sensorOf(line.categoryId, line.port)));
  return {
    source: 'catalog', kind: 'messages', fromUs: timeline.fromUs, toUs: timeline.toUs, binUs: timeline.binUs, withoutIcd: timeline.withoutIcd,
    lines: timeline.lines.map((line) => {
      const sensor = sensorOf(line.categoryId, line.port);
      return { key: `${sensor}|${line.icdId}|${line.opcode}`, sensor, label: line.name, group: sensor,
        groupLabel: `${line.categoryName} [${line.port}]`, port: line.port, packets: line.messages, counts: line.counts,
        categoryId: line.categoryId, categoryName: line.categoryName };
    }),
    summary: { key: 'stl.messagesSummary', params: { types: timeline.lines.length, sensors: sensors.size, decoded: timeline.decoded } },
  };
}

/** One line per ticked sensor (message types have several lines per sensor), in graph order. */
export function tickedSensorLines(lines: ViewLine[], ticked: string[]): ViewLine[] {
  return lines.filter((line, i) => ticked.includes(line.sensor) && lines.findIndex((other) => other.sensor === line.sensor) === i);
}

/** The archive sensor's server: "paz-opr03:5001" → "paz-opr03". */
export function serverOfSensor(sensor: string): string {
  return sensor.slice(0, sensor.lastIndexOf(':'));
}
