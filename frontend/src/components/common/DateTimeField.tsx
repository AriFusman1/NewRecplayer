import { useEffect, useRef, useState, type KeyboardEvent, type RefObject } from 'react';
import { createPortal } from 'react-dom';
import { DayPicker } from 'react-day-picker';
import { enUS, he } from 'react-day-picker/locale';
import 'react-day-picker/style.css';
import { useI18n } from '../../i18n';
import { readTime, typeDigit } from '../../util/clockInput';
import { clockParts, compareDays, readDateTime, todayParts, writeDateTime, type DateTimeParts } from '../../util/time';
import { Icon } from './Icon';
import { usePopupPosition } from './usePopupPosition';

type Time = NonNullable<DateTimeParts['time']>;

const START_OF_DAY: Time = { hour: 0, minute: 0, second: 0 };
const END_OF_DAY: Time = { hour: 23, minute: 59, second: 59 };

interface Props {
  value: string;
  onChange: (text: string) => void;
  placeholder?: string;
  invalid?: boolean;
  /** The time is part of the value: picking a day keeps the time already there, and there is no Clear. */
  requireTime?: boolean;
  /**
   * The time a picked day gets when the field has none: 'start' = 00:00:00 (a "from" field),
   * 'end' = 23:59:59 (a "to" field). The clock also starts from it.
   */
  dayTime?: 'start' | 'end';
  /** Days before this one are disabled (time ignored). */
  minDay?: DateTimeParts | null;
  /** Days after this one are disabled (time ignored). */
  maxDay?: DateTimeParts | null;
}

/**
 * A date/time text field (DD/MM/YYYY or DD/MM/YYYY HH:MM:SS) with a calendar button. The popup
 * has a month calendar and a digital HH:MM:SS clock; both write into the text, and typing in the
 * text moves them. The text stays the value, so the field can always be edited by hand.
 */
export function DateTimeField({ value, onChange, placeholder, invalid, requireTime, dayTime = 'start', minDay, maxDay }: Props) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const popup = useRef<HTMLDivElement>(null);

  // close on a click outside the field and the popup (which is rendered elsewhere, see below)
  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => {
      const target = e.target as Node;
      if (!root.current?.contains(target) && !popup.current?.contains(target)) setOpen(false);
    };
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, [open]);

  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'Escape' && open) {
      e.stopPropagation(); // close the popup, not the dialog around it
      setOpen(false);
    }
  };

  return (
    <div className="dtf" ref={root} onKeyDown={onKeyDown}>
      <div className={`dtf-box${invalid ? ' invalid' : ''}${open ? ' open' : ''}`}>
        <input className={`dtf-input${value ? ' filled' : ''}`} value={value} placeholder={placeholder} aria-label={placeholder}
          spellCheck={false} onChange={(e) => onChange(e.target.value)} />
        <button type="button" className="dtf-toggle" title={t('dtp.open')} aria-label={t('dtp.open')} aria-expanded={open}
          onClick={() => setOpen(!open)}><Icon name="calendar" size={15} /></button>
      </div>
      {/* in <body>, not here: inside a table (History's filter row) the table's styles would reach the calendar's own table */}
      {open && createPortal(
        <Popup anchor={root} box={popup} value={value} onChange={onChange} requireTime={requireTime} dayTime={dayTime}
          minDay={minDay ?? null} maxDay={maxDay ?? null} onClose={() => setOpen(false)} />,
        document.body)}
    </div>
  );
}

/** The day closest to `day` inside [minDay, maxDay]. */
function clampDay(day: DateTimeParts, minDay: DateTimeParts | null, maxDay: DateTimeParts | null): DateTimeParts {
  if (minDay && compareDays(day, minDay) < 0) return { ...minDay, time: null };
  if (maxDay && compareDays(day, maxDay) > 0) return { ...maxDay, time: null };
  return day;
}

function toDate(day: DateTimeParts): Date {
  return new Date(day.year, day.month - 1, day.day);
}

function fromDate(date: Date): DateTimeParts {
  return { year: date.getFullYear(), month: date.getMonth() + 1, day: date.getDate(), time: null };
}

function Popup({ anchor, box, value, onChange, requireTime, dayTime, minDay, maxDay, onClose }: {
  anchor: RefObject<HTMLElement>; box: RefObject<HTMLDivElement>; value: string; onChange: (text: string) => void; requireTime?: boolean;
  dayTime: 'start' | 'end'; minDay: DateTimeParts | null; maxDay: DateTimeParts | null; onClose: () => void;
}) {
  const { t, lang, dir } = useI18n();
  const position = usePopupPosition(anchor, box, dir);
  const parts = readDateTime(value);
  const defaultTime = dayTime === 'end' ? END_OF_DAY : START_OF_DAY;
  const today = todayParts();
  const todayAllowed = compareDays(clampDay(today, minDay, maxDay), today) === 0;
  /** The day the calendar and clock work on: the typed one, else today kept inside the allowed days. */
  const shown = parts ?? clampDay(today, minDay, maxDay);
  const [month, setMonth] = useState(new Date(shown.year, shown.month - 1, 1));

  // typing a date in another month turns the calendar to it
  useEffect(() => {
    if (parts) setMonth(new Date(parts.year, parts.month - 1, 1));
  }, [parts?.year, parts?.month]); // eslint-disable-line react-hooks/exhaustive-deps

  /** A picked day keeps the time already typed, else gets the field's default (00:00:00 or 23:59:59). */
  const pickDay = (date: Date | undefined) => {
    if (date) onChange(writeDateTime({ ...fromDate(date), time: parts?.time ?? defaultTime }));
  };

  /** A clock change; without a date yet, it applies to the shown day. */
  const setTime = (time: Time) => onChange(writeDateTime({ ...shown, time }));

  const outside = (date: Date) => {
    const day = fromDate(date);
    return (minDay !== null && compareDays(day, minDay) < 0) || (maxDay !== null && compareDays(day, maxDay) > 0);
  };

  return (
    <div className="dtf-popup" ref={box} style={position} role="dialog" aria-label={t('dtp.title')}>
      <DayPicker mode="single" required={false} selected={parts ? toDate(parts) : undefined}
        onSelect={pickDay} month={month} onMonthChange={setMonth} locale={lang === 'he' ? he : enUS} dir={dir}
        weekStartsOn={0} showOutsideDays fixedWeeks disabled={outside} />
      <Clock time={parts?.time ?? null} base={defaultTime} onChange={setTime} />
      <div className="dtf-foot">
        {!requireTime && <button type="button" className="btn ghost sm" disabled={!value} onClick={() => onChange('')}>{t('dtp.clear')}</button>}
        <div className="grow" />
        {todayAllowed && <button type="button" className="btn ghost sm" onClick={() => pickDay(toDate(today))}>{t('dtp.today')}</button>}
        <button type="button" className="btn sm" onClick={onClose}>{t('common.close')}</button>
      </div>
    </div>
  );
}

const UNITS = [
  { key: 'hour', max: 23, label: 'dtp.hours' },
  { key: 'minute', max: 59, label: 'dtp.minutes' },
  { key: 'second', max: 59, label: 'dtp.seconds' },
] as const;

/** The clock button's quick times; "now" is the current Israel time. */
const QUICK_TIMES: (Time | 'now')[] = ['now', { hour: 0, minute: 0, second: 0 }, { hour: 6, minute: 0, second: 0 },
  { hour: 8, minute: 0, second: 0 }, { hour: 12, minute: 0, second: 0 }, { hour: 18, minute: 0, second: 0 }, END_OF_DAY];

type UnitKey = typeof UNITS[number]['key'];

function nowTime(): Time {
  const [hour, minute, second] = clockParts(Date.now() * 1000).map(Number);
  return { hour, minute, second };
}

/**
 * HH : MM : SS, always left-to-right. Typing replaces a box and moves to the next one after two digits (or ":");
 * arrows, the up/down buttons and the mouse wheel step a box (wrapping around); pasting "14:30:00" fills all three.
 * The clock button shows quick times (now, round hours, end of day). With no time yet the boxes show "--" and the
 * first step starts from `base`.
 */
function Clock({ time, base, onChange }: { time: Time | null; base: Time; onChange: (time: Time) => void }) {
  const { t } = useI18n();
  const [quick, setQuick] = useState(false);
  const inputs = useRef<(HTMLInputElement | null)[]>([]);
  const units = useRef<HTMLDivElement>(null);
  /** The digits typed into the focused box since it got focus. */
  const buffer = useRef('');
  const current = time ?? base;
  const pad = (value: number) => String(value).padStart(2, '0');

  const step = (key: UnitKey, max: number, delta: number) =>
    onChange(time ? { ...time, [key]: (time[key] + delta + max + 1) % (max + 1) } : base);

  const focusUnit = (index: number) => inputs.current[Math.max(0, Math.min(UNITS.length - 1, index))]?.focus();

  // the wheel steps the box under the pointer; a native listener, since React's wheel listener cannot stop the page scrolling
  const stepRef = useRef(step);
  stepRef.current = step;

  useEffect(() => {
    const element = units.current;
    if (!element) return;
    const wheel = (e: WheelEvent) => {
      const index = inputs.current.findIndex((input) => input?.parentElement?.contains(e.target as Node));
      if (index < 0 || e.deltaY === 0) return;
      e.preventDefault();
      stepRef.current(UNITS[index].key, UNITS[index].max, e.deltaY < 0 ? 1 : -1);
    };
    element.addEventListener('wheel', wheel, { passive: false });
    return () => element.removeEventListener('wheel', wheel);
  }, []);

  /**
   * Typed text (keyboard, IME, on-screen keyboard: all fire beforeinput). Digits fill the box and move on; ":" moves on.
   * Several characters at once are handled one by one, carrying over into the next boxes.
   */
  const typeText = (index: number, text: string) => {
    let unit = index;
    let time = current;

    for (const character of text) {
      if (/\d/.test(character)) {
        const typed = typeDigit(buffer.current, Number(character), UNITS[unit].max);
        buffer.current = typed.buffer;
        time = { ...time, [UNITS[unit].key]: typed.value };
        if (typed.advance && unit < UNITS.length - 1) {
          unit++;
          buffer.current = '';
        }
      } else if ((character === ':' || character === '.' || character === ' ') && unit < UNITS.length - 1) {
        unit++;
        buffer.current = '';
      }
    }
    onChange(time);
    if (unit !== index) {
      const carried = buffer.current; // focusing clears it; keep a digit already typed into the new box
      focusUnit(unit);
      buffer.current = carried;
    }
  };

  const keyDown = (index: number, e: KeyboardEvent<HTMLInputElement>) => {
    const { key, max } = UNITS[index];

    if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
      e.preventDefault();
      step(key, max, e.key === 'ArrowUp' ? 1 : -1);
    } else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      focusUnit(index + (e.key === 'ArrowRight' ? 1 : -1));
    } else if (e.key === 'Backspace' || e.key === 'Delete') {
      e.preventDefault();
      buffer.current = '';
      onChange({ ...current, [key]: 0 });
      if (e.key === 'Backspace' && time && time[key] === 0) focusUnit(index - 1);
    }
  };

  const pickQuick = (choice: Time | 'now') => {
    onChange(choice === 'now' ? nowTime() : choice);
    setQuick(false);
  };

  return (
    <div className="dtf-clock-wrap">
      <div className={`dtf-clock${time ? '' : ' unset'}`} dir="ltr" ref={units}>
        <button type="button" className={`dtf-quick-toggle${quick ? ' open' : ''}`} title={t('dtp.quick')} aria-label={t('dtp.quick')}
          aria-expanded={quick} onClick={() => setQuick(!quick)}><Icon name="clock" size={15} /></button>
        {UNITS.map(({ key, max, label }, i) => (
          <div key={key} className="dtf-unit-wrap">
            {i > 0 && <span className="dtf-colon">:</span>}
            <div className="dtf-unit">
              <button type="button" tabIndex={-1} aria-label={`${t(label)} +1`} onClick={() => step(key, max, 1)}><Icon name="chevronUp" size={14} /></button>
              <input ref={(input) => { inputs.current[i] = input; }} value={time ? pad(current[key]) : '--'} inputMode="numeric"
                aria-label={t(label)} onFocus={(e) => { buffer.current = ''; e.target.select(); }}
                onMouseUp={(e) => e.preventDefault()} onChange={() => undefined} onKeyDown={(e) => keyDown(i, e)}
                onBeforeInput={(e) => {
                  e.preventDefault();
                  typeText(i, (e.nativeEvent as InputEvent).data ?? '');
                }}
                onPaste={(e) => {
                  const pasted = readTime(e.clipboardData.getData('text'));
                  if (!pasted) return;
                  e.preventDefault();
                  onChange(pasted);
                }} />
              <button type="button" tabIndex={-1} aria-label={`${t(label)} −1`} onClick={() => step(key, max, -1)}><Icon name="chevronDown" size={14} /></button>
            </div>
          </div>
        ))}
      </div>
      {quick && (
        <div className="dtf-quick" dir="ltr" role="group" aria-label={t('dtp.quick')}>
          {QUICK_TIMES.map((choice) => (
            <button key={choice === 'now' ? 'now' : `${choice.hour}:${choice.minute}`} type="button" className="btn ghost sm"
              onClick={() => pickQuick(choice)}>
              {choice === 'now' ? t('dtp.now') : `${pad(choice.hour)}:${pad(choice.minute)}${choice.second ? `:${pad(choice.second)}` : ''}`}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
