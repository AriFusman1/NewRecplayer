// Time ranges as Grafana writes them: each bound is an absolute Israel time ("DD/MM/YYYY HH:MM:SS", see time.ts)
// or relative to now: "now", "now-6h", "now/d" (start of today, or its end for a "to" bound), "now-1w/w".

import { TZDate } from '@date-fns/tz';
import { endOfDay, endOfMonth, endOfWeek, endOfYear, startOfDay, startOfMonth, startOfWeek, startOfYear, sub } from 'date-fns';
import { compareDays, formatUs, parseBoundUs, readDateTime, writeDateTime, type DateTimeParts } from './time.js';

const TZ = 'Asia/Jerusalem';
const US_PER_MS = 1000;
const RELATIVE = /^now(?:-(\d+)([smhdwMy]))?(?:\/([dwMy]))?$/;

const DURATION_KEYS = { s: 'seconds', m: 'minutes', h: 'hours', d: 'days', w: 'weeks', M: 'months', y: 'years' } as const;

/** A range as typed or picked: both bounds as text. */
export interface TimeRange {
  from: string;
  to: string;
}

export function isRelative(text: string): boolean {
  return RELATIVE.test(text.trim());
}

/**
 * A bound as epoch µs: a relative one against `nowMs`, rounded to the start of its unit (or its end for a "to"
 * bound); an absolute one as {@link parseBoundUs} reads it. Null if it is neither.
 */
export function resolveBound(text: string, isEnd: boolean, nowMs: number = Date.now()): number | null {
  const match = RELATIVE.exec(text.trim());
  if (!match) return parseBoundUs(text, isEnd);
  const [, amount, unit, round] = match;
  let date = new TZDate(nowMs, TZ);
  if (amount) date = sub(date, { [DURATION_KEYS[unit as keyof typeof DURATION_KEYS]]: Number(amount) });
  if (!round) return date.getTime() * US_PER_MS;
  const rounded = round === 'd' ? (isEnd ? endOfDay(date) : startOfDay(date))
    : round === 'w' ? (isEnd ? endOfWeek(date, { weekStartsOn: 0 }) : startOfWeek(date, { weekStartsOn: 0 }))
      : round === 'M' ? (isEnd ? endOfMonth(date) : startOfMonth(date))
        : (isEnd ? endOfYear(date) : startOfYear(date));
  return rounded.getTime() * US_PER_MS + (isEnd ? US_PER_MS - 1 : 0);
}

/** Both bounds as epoch µs, or null when one is invalid or the start is not before the end. */
export function resolveRange(range: TimeRange, nowMs: number = Date.now()): { fromUs: number; toUs: number } | null {
  const fromUs = resolveBound(range.from, false, nowMs);
  const toUs = resolveBound(range.to, true, nowMs);
  return fromUs !== null && toUs !== null && fromUs < toUs ? { fromUs, toUs } : null;
}

/** An absolute range of epoch µs as text bounds. */
export function absoluteRange(fromUs: number, toUs: number): TimeRange {
  return { from: formatUs(fromUs), to: formatUs(toUs) };
}

/** The same length of time just before (-1) or just after (+1) the range, as absolute bounds. */
export function shiftRange(range: TimeRange, direction: -1 | 1, nowMs: number = Date.now()): TimeRange | null {
  const resolved = resolveRange(range, nowMs);
  if (!resolved) return null;
  const length = resolved.toUs - resolved.fromUs + 1;
  return absoluteRange(resolved.fromUs + direction * length, resolved.toUs + direction * length);
}

/** Twice as long around the same middle (Grafana's zoom out), as absolute bounds. */
export function zoomOutRange(range: TimeRange, nowMs: number = Date.now()): TimeRange | null {
  const resolved = resolveRange(range, nowMs);
  if (!resolved) return null;
  const half = Math.floor((resolved.toUs - resolved.fromUs + 1) / 2);
  return absoluteRange(resolved.fromUs - half, resolved.toUs + half);
}

/** A quick range of the picker; `label` is an i18n key, with `n` for its count. */
export interface QuickRange extends TimeRange {
  label: 'tr.lastMinutes' | 'tr.lastHour' | 'tr.lastHours' | 'tr.lastDays' | 'tr.today' | 'tr.todaySoFar' | 'tr.yesterday'
    | 'tr.thisWeek' | 'tr.thisWeekSoFar' | 'tr.previousWeek' | 'tr.thisMonth' | 'tr.previousMonth';
  n?: number;
}

const last = (n: number, unit: 'm' | 'h' | 'd', label: QuickRange['label']): QuickRange => ({ from: `now-${n}${unit}`, to: 'now', label, n });

export const QUICK_RANGES: QuickRange[] = [
  last(5, 'm', 'tr.lastMinutes'), last(15, 'm', 'tr.lastMinutes'), last(30, 'm', 'tr.lastMinutes'),
  { from: 'now-1h', to: 'now', label: 'tr.lastHour' },
  last(3, 'h', 'tr.lastHours'), last(6, 'h', 'tr.lastHours'), last(12, 'h', 'tr.lastHours'), last(24, 'h', 'tr.lastHours'),
  last(2, 'd', 'tr.lastDays'), last(7, 'd', 'tr.lastDays'), last(30, 'd', 'tr.lastDays'), last(90, 'd', 'tr.lastDays'),
  { from: 'now/d', to: 'now/d', label: 'tr.today' },
  { from: 'now/d', to: 'now', label: 'tr.todaySoFar' },
  { from: 'now-1d/d', to: 'now-1d/d', label: 'tr.yesterday' },
  { from: 'now/w', to: 'now/w', label: 'tr.thisWeek' },
  { from: 'now/w', to: 'now', label: 'tr.thisWeekSoFar' },
  { from: 'now-1w/w', to: 'now-1w/w', label: 'tr.previousWeek' },
  { from: 'now/M', to: 'now/M', label: 'tr.thisMonth' },
  { from: 'now-1M/M', to: 'now-1M/M', label: 'tr.previousMonth' },
];

/** The quick range with exactly these bounds, if any. */
export function quickRangeOf(range: TimeRange): QuickRange | undefined {
  return QUICK_RANGES.find((quick) => quick.from === range.from.trim() && quick.to === range.to.trim());
}

const START_OF_DAY = { hour: 0, minute: 0, second: 0 };
const END_OF_DAY = { hour: 23, minute: 59, second: 59 };

/**
 * One click on the range calendar, as in Grafana: the first click starts a range on that day (start and end on the
 * same day), the second ends it there (or starts it there, when the day is before the start). Each bound keeps its
 * typed time, else gets 00:00:00 / 23:59:59.
 *
 * @param pickingEnd true when the next click ends the range
 */
export function pickRangeDay(range: TimeRange, day: DateTimeParts, pickingEnd: boolean): { range: TimeRange; pickingEnd: boolean } {
  const fromParts = readDateTime(range.from);
  const fromTime = fromParts?.time ?? START_OF_DAY;
  const toTime = readDateTime(range.to)?.time ?? END_OF_DAY;
  const at = (parts: DateTimeParts, time: typeof START_OF_DAY) => writeDateTime({ ...parts, time });

  if (!pickingEnd || !fromParts) {
    return { range: { from: at(day, fromTime), to: at(day, toTime) }, pickingEnd: true };
  }
  if (compareDays(day, fromParts) < 0) {
    return { range: { from: at(day, fromTime), to: at(fromParts, toTime) }, pickingEnd: false };
  }
  return { range: { from: range.from, to: at(day, toTime) }, pickingEnd: false };
}

/** A range whose bounds may be empty (no limit on that side), resolved to epoch µs (null = no limit). */
export interface OpenRange {
  fromUs: number | null;
  toUs: number | null;
}

/** Each non-empty bound resolved; null when one is invalid or the start is after the end. */
export function resolveOpenRange(range: TimeRange, nowMs: number = Date.now()): OpenRange | null {
  const fromUs = range.from.trim() ? resolveBound(range.from, false, nowMs) : null;
  const toUs = range.to.trim() ? resolveBound(range.to, true, nowMs) : null;
  if ((range.from.trim() && fromUs === null) || (range.to.trim() && toUs === null)) return null;
  return fromUs !== null && toUs !== null && fromUs > toUs ? null : { fromUs, toUs };
}

export const EMPTY_RANGE: TimeRange = { from: '', to: '' };
