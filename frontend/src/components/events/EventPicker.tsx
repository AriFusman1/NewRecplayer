import { useMemo, useRef, useState, type KeyboardEvent } from 'react';
import type { PcapEvent } from '../../api/types';
import { useI18n } from '../../i18n';
import { formatUs } from '../../util/time';
import { Icon } from '../common/Icon';
import { Popover } from '../common/Popover';

/** Text an event is found by: its name, description and Israel-time dates. */
function searchText(event: PcapEvent): string {
  return `${event.name} ${event.description} ${formatUs(event.fromUs)} ${formatUs(event.toUs)}`.toLowerCase();
}

/**
 * Chooses an event by typing: the list under the field keeps the events whose name, description or date contains
 * every typed word (newest first). Keys: ↓/↑ move, Enter takes the highlighted one, Esc closes. The × clears it.
 */
export function EventPicker({ events, value, onChange }: { events: PcapEvent[]; value: string; onChange: (eventId: string) => void }) {
  const { t } = useI18n();
  const wrapper = useRef<HTMLDivElement>(null);
  const [text, setText] = useState('');
  const [open, setOpen] = useState(false);
  const [highlight, setHighlight] = useState(0);
  const selected = events.find((event) => event.id === value) ?? null;

  const options = useMemo(() => {
    const words = text.toLowerCase().split(/\s+/).filter(Boolean);
    return [...events].sort((a, b) => b.fromUs - a.fromUs)
      .filter((event) => words.every((word) => searchText(event).includes(word)));
  }, [events, text]);

  const choose = (event: PcapEvent | null) => {
    onChange(event?.id ?? '');
    setText('');
    setOpen(false);
  };
  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setOpen(true);
      setHighlight((index) => Math.min(index + 1, options.length - 1));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setHighlight((index) => Math.max(index - 1, 0));
    } else if (e.key === 'Enter' && open && options[highlight]) {
      e.preventDefault();
      choose(options[highlight]);
    } else if (e.key === 'Escape') {
      setOpen(false);
      setText('');
    }
  };

  // closed, the field shows the chosen event; typing searches
  const shown = open ? text : selected ? `${selected.name} · ${formatUs(selected.fromUs)}` : '';

  return (
    <div ref={wrapper} className={`event-picker${selected ? ' active' : ''}`}>
      <Icon name="bolt" size={14} />
      <input className="input" value={shown} placeholder={selected ? '' : t('player.searchEvent')} aria-label={t('player.event')}
        role="combobox" aria-expanded={open} aria-autocomplete="list" title={selected?.name}
        onFocus={() => { setOpen(true); setHighlight(0); }} onBlur={() => { setOpen(false); setText(''); }} onKeyDown={onKeyDown}
        onChange={(e) => { setText(e.target.value); setOpen(true); setHighlight(0); }} />
      {selected && (
        <button className="filter-clear" aria-label={t('player.anyEvent')} title={t('player.anyEvent')}
          onMouseDown={(e) => e.preventDefault()} onClick={() => choose(null)}><Icon name="x" size={11} /></button>
      )}
      {open && (
        <Popover anchor={wrapper.current} onClose={() => setOpen(false)} className="suggestions event-options">
          <ul role="listbox" aria-label={t('player.event')}>
            {options.length === 0 && <li className="muted" aria-disabled="true">{t('player.noEventMatch')}</li>}
            {options.map((event, index) => (
              <li key={event.id} role="option" aria-selected={event.id === value}
                className={`${index === highlight ? 'highlighted' : ''}${event.id === value ? ' chosen' : ''}`}
                onMouseDown={(e) => e.preventDefault()} onMouseEnter={() => setHighlight(index)} onClick={() => choose(event)}>
                <span className="strong"><bdi>{event.name}</bdi></span>
                <span className="small muted">
                  <span className="mono ltr">{formatUs(event.fromUs)}</span> · {t('ev.recordCount', { n: event.recordIds.length })}
                </span>
              </li>
            ))}
          </ul>
        </Popover>
      )}
    </div>
  );
}
