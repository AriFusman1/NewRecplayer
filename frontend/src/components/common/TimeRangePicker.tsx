import { useEffect, useMemo, useRef, useState, type RefObject } from 'react';
import { createPortal } from 'react-dom';
import { DayPicker, type DateRange } from 'react-day-picker';
import { enUS, he } from 'react-day-picker/locale';
import 'react-day-picker/style.css';
import { useI18n } from '../../i18n';
import { loadJson, saveJson } from '../../util/prefs';
import { readDateTime, todayParts, type DateTimeParts } from '../../util/time';
import { EMPTY_RANGE, isRelative, pickRangeDay, QUICK_RANGES, quickRangeOf, resolveBound, resolveOpenRange, resolveRange, shiftRange,
  zoomOutRange, type QuickRange, type TimeRange } from '../../util/timeRange';
import { DateTimeField } from './DateTimeField';
import { Icon } from './Icon';
import { usePopupPosition } from './usePopupPosition';

const RECENT_KEY = 'timeRange.recent';
const RECENT_MAX = 4;

interface Props {
  value: TimeRange;
  onChange: (range: TimeRange) => void;
  disabled?: boolean;
  /** Either bound may be empty (no limit on that side); the popup gets Clear. */
  optional?: boolean;
  /** The button's text when both bounds are empty (optional only); default "Any time". */
  placeholder?: string;
  /** Without the ‹ › and zoom out buttons, for tight rows (a table's filter row). */
  compact?: boolean;
  invalid?: boolean;
}

/**
 * A time range picker like Grafana's: a button naming the range ("Last 6 hours", or its two bounds), ‹ › to move it
 * back or forward by its own length, and zoom out (twice as long). Its popup has one calendar for the whole range, the
 * absolute bounds (each a date and time, or relative: "now-6h", "now/d"), the recently used ranges, and a searchable
 * list of quick ranges. Picking or applying a range calls `onChange` with it.
 */
export function TimeRangePicker({ value, onChange, disabled, optional, placeholder, compact, invalid }: Props) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const popup = useRef<HTMLDivElement>(null);
  const complete = resolveRange(value) !== null;

  // close on a click outside; the popup and the date fields' calendars are rendered in <body>
  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => {
      const target = e.target as Element;
      if (!root.current?.contains(target) && !popup.current?.contains(target) && !target.closest?.('.dtf-popup')) setOpen(false);
    };
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, [open]);

  const apply = (range: TimeRange) => {
    const trimmed = { from: range.from.trim(), to: range.to.trim() };
    const recent = loadJson<TimeRange[]>(RECENT_KEY, []).filter((other) => other.from !== trimmed.from || other.to !== trimmed.to);
    if (!quickRangeOf(trimmed) && (trimmed.from || trimmed.to)) saveJson(RECENT_KEY, [trimmed, ...recent].slice(0, RECENT_MAX));
    setOpen(false);
    onChange(trimmed);
  };

  const move = (next: TimeRange | null) => next && onChange(next);
  const close = () => setOpen(false);

  return (
    <div className={`trp${compact ? ' compact' : ''}`} ref={root} onKeyDown={(e) => {
      if (e.key === 'Escape' && open) {
        e.stopPropagation();
        close();
      }
    }}>
      <div className="trp-bar">
        {!compact && (
          <button type="button" className="btn sm trp-nav" title={t('tr.back')} aria-label={t('tr.back')} disabled={disabled || !complete}
            onClick={() => move(shiftRange(value, -1))}><Icon name="chevronLeft" size={14} /></button>
        )}
        <button type="button" className={`btn sm trp-toggle${open ? ' open' : ''}${invalid ? ' invalid' : ''}`} aria-expanded={open}
          disabled={disabled} onClick={() => setOpen(!open)}>
          <Icon name="clock" size={14} />
          <RangeLabel range={value} placeholder={placeholder} />
          <Icon name="chevronDown" size={13} />
        </button>
        {!compact && <>
          <button type="button" className="btn sm trp-nav" title={t('tr.forward')} aria-label={t('tr.forward')} disabled={disabled || !complete}
            onClick={() => move(shiftRange(value, 1))}><Icon name="chevronRight" size={14} /></button>
          <button type="button" className="btn sm trp-nav" title={t('tr.zoomOut')} aria-label={t('tr.zoomOut')} disabled={disabled || !complete}
            onClick={() => move(zoomOutRange(value))}><Icon name="zoomOut" size={14} /></button>
        </>}
      </div>
      {open && createPortal(<Popup anchor={root} box={popup} value={value} optional={!!optional} onApply={apply} />, document.body)}
    </div>
  );
}

/** "Last 6 hours" for a quick range, "from to to", "From …" / "Until …" with one bound, the placeholder with none. */
function RangeLabel({ range, placeholder }: { range: TimeRange; placeholder?: string }) {
  const { t } = useI18n();
  const quick = quickRangeOf(range);
  if (quick) return <span>{quickLabel(quick, t)}</span>;
  if (!range.from && !range.to) return <span className="muted">{placeholder ?? t('tr.anyTime')}</span>;
  if (!range.to) return <span className="trp-bounds"><span className="muted">{t('tr.since')}</span> <span className="mono ltr">{range.from}</span></span>;
  if (!range.from) return <span className="trp-bounds"><span className="muted">{t('tr.until')}</span> <span className="mono ltr">{range.to}</span></span>;
  return <span className="mono ltr trp-bounds">{range.from} <span className="muted">{t('tr.to')}</span> {range.to}</span>;
}

function quickLabel(quick: QuickRange, t: ReturnType<typeof useI18n>['t']): string {
  return t(quick.label, { n: quick.n ?? 0 });
}

function Popup({ anchor, box, value, optional, onApply }: {
  anchor: RefObject<HTMLElement>; box: RefObject<HTMLDivElement>; value: TimeRange; optional: boolean; onApply: (range: TimeRange) => void;
}) {
  const { t, dir } = useI18n();
  const position = usePopupPosition(anchor, box, dir);
  const [from, setFrom] = useState(value.from);
  const [to, setTo] = useState(value.to);
  const [search, setSearch] = useState('');
  const recent = useMemo(() => loadJson<TimeRange[]>(RECENT_KEY, []), []);
  const fromOk = (optional && !from.trim()) || resolveBound(from, false) !== null;
  const toOk = (optional && !to.trim()) || resolveBound(to, true) !== null;
  const rangeOk = optional ? resolveOpenRange({ from, to }) !== null : resolveRange({ from, to }) !== null;
  const quick = QUICK_RANGES.filter((range) => quickLabel(range, t).toLowerCase().includes(search.trim().toLowerCase())
    || range.from.includes(search.trim()));
  const active = quickRangeOf(value);
  /** The calendar limits only apply between two absolute bounds. */
  const absoluteDay = (text: string) => (isRelative(text) ? null : readDateTime(text));

  return (
    <div className="trp-popup" ref={box} style={position} role="dialog" aria-label={t('tr.title')}>
      <RangeCalendar from={from} to={to} onChange={(range) => {
        setFrom(range.from);
        setTo(range.to);
      }} />
      <div className="trp-absolute">
        <span className="strong">{t('tr.absolute')}</span>
        <label className="col trp-field">
          <span className="small muted">{t('tr.from')}</span>
          <DateTimeField value={from} onChange={setFrom} invalid={!fromOk} dayTime="start" placeholder={optional ? t('tr.noLimit') : 'now-6h'}
            maxDay={absoluteDay(to)} />
        </label>
        <label className="col trp-field">
          <span className="small muted">{t('tr.toField')}</span>
          <DateTimeField value={to} onChange={setTo} invalid={!toOk || (fromOk && !rangeOk)} dayTime="end"
            placeholder={optional ? t('tr.noLimit') : 'now'} minDay={absoluteDay(from)} />
        </label>
        {fromOk && toOk && !rangeOk && (from.trim() || !optional) && (to.trim() || !optional)
          && <span className="small trp-error">{t('err.INVALID_RANGE')}</span>}
        <span className="hint small muted">{t('tr.relativeHelp')}</span>
        <div className="row" style={{ gap: 6 }}>
          <button type="button" className="btn primary sm grow" disabled={!rangeOk} onClick={() => onApply({ from, to })}>{t('tr.apply')}</button>
          {optional && <button type="button" className="btn ghost sm" disabled={!value.from && !value.to}
            onClick={() => onApply(EMPTY_RANGE)}>{t('dtp.clear')}</button>}
        </div>
        {recent.length > 0 && (
          <div className="col trp-recent">
            <span className="small strong">{t('tr.recent')}</span>
            {recent.filter((range) => optional || (range.from && range.to)).map((range) => (
              <button key={`${range.from}|${range.to}`} type="button" className="trp-item" onClick={() => onApply(range)}>
                <RangeLabel range={range} />
              </button>
            ))}
          </div>
        )}
      </div>
      <div className="trp-quick">
        <input className="input trp-search" placeholder={t('tr.search')} value={search} onChange={(e) => setSearch(e.target.value)} autoFocus />
        <div className="trp-list">
          {quick.map((range) => (
            <button key={`${range.from}|${range.to}`} type="button" className={`trp-item${range === active ? ' active' : ''}`}
              onClick={() => onApply(range)}>{quickLabel(range, t)}</button>
          ))}
          {quick.length === 0 && <span className="small muted">{t('tr.noMatch')}</span>}
        </div>
      </div>
    </div>
  );
}

function toDate(parts: DateTimeParts): Date {
  return new Date(parts.year, parts.month - 1, parts.day);
}

/**
 * One calendar for both bounds, as in Grafana: click the first day, then the last (while choosing the last, the range
 * follows the pointer). Each bound keeps a time typed in its field, else the day starts at 00:00:00 and ends at 23:59:59.
 */
function RangeCalendar({ from, to, onChange }: { from: string; to: string; onChange: (range: TimeRange) => void }) {
  const { t, lang, dir } = useI18n();
  const fromParts = readDateTime(from);
  const toParts = readDateTime(to);
  const [pickingEnd, setPickingEnd] = useState(false);
  const [hover, setHover] = useState<Date | null>(null);
  const start = fromParts ?? todayParts();
  const [month, setMonth] = useState(new Date(start.year, start.month - 1, 1));

  // typing a From date in another month turns the calendar to it
  useEffect(() => {
    if (fromParts) setMonth(new Date(fromParts.year, fromParts.month - 1, 1));
  }, [fromParts?.year, fromParts?.month]); // eslint-disable-line react-hooks/exhaustive-deps

  const startDate = fromParts ? toDate(fromParts) : undefined;
  let selected: DateRange | undefined;

  if (startDate && pickingEnd) {
    selected = hover && hover < startDate ? { from: hover, to: startDate } : { from: startDate, to: hover ?? startDate };
  } else if (startDate) {
    selected = { from: startDate, to: toParts ? toDate(toParts) : startDate };
  }

  const click = (date: Date) => {
    const picked = pickRangeDay({ from, to }, { year: date.getFullYear(), month: date.getMonth() + 1, day: date.getDate(), time: null },
      pickingEnd);
    setPickingEnd(picked.pickingEnd);
    setHover(null);
    onChange(picked.range);
  };

  return (
    <div className="trp-calendar">
      <DayPicker mode="range" selected={selected} onSelect={() => undefined} onDayClick={click}
        onDayMouseEnter={(date) => pickingEnd && setHover(date)} month={month} onMonthChange={setMonth}
        locale={lang === 'he' ? he : enUS} dir={dir} weekStartsOn={0} showOutsideDays fixedWeeks />
      <span className="hint small muted">{t(pickingEnd ? 'tr.pickEnd' : 'tr.pickStart')}</span>
    </div>
  );
}
