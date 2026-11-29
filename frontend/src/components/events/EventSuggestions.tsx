import { useState } from 'react';
import { api } from '../../api/client';
import type { EventSuggestion, EventSuggestions as Suggestions } from '../../api/types';
import { useI18n } from '../../i18n';
import { useCatalog } from '../../state/catalog';
import { useAction } from '../../state/feedback';
import { formatDuration, formatUs } from '../../util/time';
import { Icon } from '../common/Icon';

/**
 * Suggested events: moments when at least N records (default 2) have relevant data together (messages that are not
 * keep-alives of their ICD), not yet saved as an event. "Use" fills the event builder with the moment and its records.
 */
export function EventSuggestions({ onUse }: { onUse: (suggestion: EventSuggestion) => void }) {
  const { t } = useI18n();
  const { catalog } = useCatalog();
  const { run, busy } = useAction();
  const [minRecords, setMinRecords] = useState('2');
  const [gap, setGap] = useState('30');
  const [margin, setMargin] = useState('5');
  const [result, setResult] = useState<Suggestions | null>(null);
  const categoryName = (id: string) => catalog.categories.find((category) => category.id === id)?.name ?? '';

  const find = () => run(async () => {
    setResult(await api.suggestEvents(Math.max(2, Number(minRecords) || 2), Number(gap) || 30, Math.max(0, Number(margin) || 0)));
  });

  return (
    <section className="card">
      <div className="card-title">
        <h2>{t('sug.title')}</h2>
        {result && <span className="badge neutral">{result.suggestions.length}</span>}
      </div>
      <div className="col" style={{ gap: 8 }}>
        <span className="hint small muted">{t('sug.help')}</span>
        <div className="row wrap" style={{ gap: 8 }}>
          <label className="small">{t('sug.minRecords')} <input className="input" type="number" min={2} style={{ width: 70 }} value={minRecords}
            onChange={(e) => setMinRecords(e.target.value)} /></label>
          <label className="small">{t('parts.gap')} <input className="input" type="number" min={1} style={{ width: 70 }} value={gap}
            onChange={(e) => setGap(e.target.value)} /></label>
          <label className="small">{t('parts.margin')} <input className="input" type="number" min={0} style={{ width: 70 }} value={margin}
            onChange={(e) => setMargin(e.target.value)} /></label>
          <button className="btn" disabled={busy} onClick={() => void find()}><Icon name="search" size={14} />{t('sug.find')}</button>
        </div>
        {result && (
          <span className="small muted">
            {t('sug.summary', { checked: result.recordsChecked, n: result.suggestions.length })}
            {result.withoutIcd > 0 && <> · {t('sug.withoutIcd', { n: result.withoutIcd })}</>}
            {result.unreadable > 0 && <> · {t('sug.unreadable', { n: result.unreadable })}</>}
            {result.truncated && <> · {t('sug.truncated')}</>}
          </span>
        )}
        {result && result.suggestions.length === 0 && <p className="muted">{t('sug.none')}</p>}
        {result && result.suggestions.length > 0 && (
          <div className="list">
            {result.suggestions.map((suggestion) => (
              <div key={`${suggestion.fromUs}-${suggestion.toUs}`} className="list-row">
                <div className="list-row-name col" style={{ gap: 2 }}>
                  <span className="small mono ltr strong">{formatUs(suggestion.fromUs)} – {formatUs(suggestion.toUs)}</span>
                  <span className="small muted">
                    {formatDuration(suggestion.toUs - suggestion.fromUs)} · {t('ev.recordCount', { n: suggestion.records.length })}
                  </span>
                  <span className="small">
                    {suggestion.records.map((record, index) => (
                      <span key={record.recordId}>
                        {index > 0 && ', '}
                        <bdi>{record.recordName}</bdi>
                        <span className="muted"> ({categoryName(record.categoryId)} · {t('parts.relevant', { n: record.relevantCount })})</span>
                      </span>
                    ))}
                  </span>
                </div>
                <div className="list-row-actions">
                  <button className="btn sm" onClick={() => onUse(suggestion)}><Icon name="bolt" size={12} />{t('sug.use')}</button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
