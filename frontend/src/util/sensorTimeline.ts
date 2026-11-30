import type { SensorTimeline } from '../api/types';

/** A chosen stretch of the graph, in bins (both inclusive, any order). */
export interface BinSpan {
  fromBin: number;
  toBin: number;
}

/** The time window (epoch µs, both inclusive) a span of bins covers, kept inside the timeline's range. */
export function windowOf(timeline: Pick<SensorTimeline, 'fromUs' | 'toUs' | 'binUs'>, span: BinSpan): { fromUs: number; toUs: number } {
  const first = Math.min(span.fromBin, span.toBin);
  const last = Math.max(span.fromBin, span.toBin);
  const fromUs = timeline.fromUs + first * timeline.binUs;
  const toUs = Math.min(timeline.toUs, timeline.fromUs + (last + 1) * timeline.binUs - 1);
  return { fromUs, toUs: Math.max(fromUs, toUs) };
}

/** The bin under a fraction (0-1) of the graph's width. */
export function binAt(fraction: number, bins: number): number {
  return Math.min(bins - 1, Math.max(0, Math.floor(fraction * bins)));
}

/** The sensors' lines grouped by category, in the timeline's order. */
export function byCategory<T extends { categoryId: string; categoryName: string }>(lines: T[]): { categoryId: string; name: string; lines: T[] }[] {
  const groups: { categoryId: string; name: string; lines: T[] }[] = [];

  for (const line of lines) {
    const group = groups.find((candidate) => candidate.categoryId === line.categoryId);
    if (group) group.lines.push(line);
    else groups.push({ categoryId: line.categoryId, name: line.categoryName, lines: [line] });
  }
  return groups;
}

/** A sensor's key, for ticking: "categoryId:port". */
export function sensorKey(line: { categoryId: string; port: number }): string {
  return `${line.categoryId}:${line.port}`;
}

/**
 * One line of the sensors graph, whatever its source. `group` is the server (archive), the category (catalog), or the
 * sensor (message types: a line per type); `sensor` is what ticking it picks; `label` is shown next to it.
 */
export interface ViewLine {
  key: string;
  sensor: string;
  label: string;
  group: string;
  groupLabel: string;
  port: number;
  packets: number;
  counts: number[];
  categoryId: string | null;
  categoryName: string | null;
}

/** The lines grouped by their group, in order. */
export function groupLines(lines: ViewLine[]): { key: string; label: string; lines: ViewLine[] }[] {
  const groups: { key: string; label: string; lines: ViewLine[] }[] = [];

  for (const line of lines) {
    const group = groups.find((candidate) => candidate.key === line.group);
    if (group) group.lines.push(line);
    else groups.push({ key: line.group, label: line.groupLabel, lines: [line] });
  }
  return groups;
}
