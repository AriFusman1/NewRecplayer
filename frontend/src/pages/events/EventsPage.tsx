import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import type { AutoTagCapabilities, EventSuggestion, PcapEvent } from '../../api/types';
import { EditEventDialog } from '../../components/events/EditEventDialog';
import { EventBuilder, type EventPreset } from '../../components/events/EventBuilder';
import { EventSuggestions } from '../../components/events/EventSuggestions';
import { SensorTimeline } from '../../components/events/SensorTimeline';
import { Icon } from '../../components/common/Icon';
import { Confirm } from '../../components/common/Modal';
import { useI18n } from '../../i18n';
import { useCatalog } from '../../state/catalog';
import { useAction } from '../../state/feedback';
import { formatMs, formatUs } from '../../util/time';

/**
 * Events: records of several sources from the same time (for example several sensors that saw one rocket).
 * Build one from a time range, find it later in the Player's event filter, and play its records together.
 */
export function EventsPage() {
  const { t } = useI18n();
  const { catalog, recordById } = useCatalog();
  const { run } = useAction();
  const [capabilities, setCapabilities] = useState<AutoTagCapabilities | null>(null);
  const [deleting, setDeleting] = useState<PcapEvent | null>(null);
  const [editing, setEditing] = useState<PcapEvent | null>(null);
  const [preset, setPreset] = useState<EventPreset | null>(null);
  const builderRef = useRef<HTMLDivElement>(null);
  const events = [...catalog.events].sort((a, b) => b.fromUs - a.fromUs);

  useEffect(() => {
    void run(async () => setCapabilities(await api.autoTagCapabilities()));
  }, [run]);

  const useSuggestion = (suggestion: EventSuggestion) => {
    setPreset({ key: Date.now(), fromUs: suggestion.fromUs, toUs: suggestion.toUs, recordIds: suggestion.records.map((record) => record.recordId) });
    builderRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  const remove = async () => {
    if (!deleting) return;
    await run(() => api.deleteEvent(deleting.id), t('ev.deleted', { name: deleting.name }));
    setDeleting(null);
  };

  return (
    <div>
      <div className="page-head">
        <div className="col" style={{ gap: 4 }}>
          <h1>{t('nav.events')}</h1>
          <span className="small muted">{t('ev.pageHelp')}</span>
        </div>
      </div>
      <div className="stack-lg">
        {capabilities && <SensorTimeline archiveConfigured={capabilities.archiveConfigured} />}
        <div ref={builderRef}>
          <EventBuilder archiveConfigured={capabilities?.archiveConfigured ?? false} onSaved={() => undefined} preset={preset}
            defaultPattern={capabilities?.fileNameTimePattern ?? null} zone={capabilities?.fileNameTimeZone} />
        </div>
        <EventSuggestions onUse={useSuggestion} />
        <section className="card">
          <div className="card-title"><h2>{t('ev.list')}</h2><span className="badge neutral">{events.length}</span></div>
          <div className="list">
            {events.length === 0 && <p className="muted" style={{ padding: 12 }}>{t('ev.empty')}</p>}
            {events.map((event) => {
              const present = event.recordIds.filter((id) => recordById.has(id)).length;
              return (
                <div key={event.id} className="list-row editable-row">
                  <div className="list-row-name col" style={{ gap: 2 }}>
                    <span className="strong ellipsis"><Icon name="bolt" size={13} /> <bdi>{event.name}</bdi></span>
                    <span className="small muted mono ltr">{formatUs(event.fromUs)} – {formatUs(event.toUs)}</span>
                    <span className="small muted">
                      {t('ev.recordCount', { n: present })} · {t('job.by', { name: event.createdBy || '—', time: formatMs(event.createdAtMs) })}
                    </span>
                    {event.description && <span className="small">{event.description}</span>}
                  </div>
                  <div className="list-row-actions">
                    <Link className="btn sm" to={`/?event=${event.id}`}><Icon name="play" size={12} />{t('ev.open')}</Link>
                    <button className="btn ghost icon sm" title={t('common.edit')} onClick={() => setEditing(event)}><Icon name="edit" /></button>
                    <button className="btn ghost icon sm" title={t('common.delete')} onClick={() => setDeleting(event)}><Icon name="trash" /></button>
                  </div>
                </div>
              );
            })}
          </div>
        </section>
      </div>
      {editing && <EditEventDialog event={editing} onClose={() => setEditing(null)} />}
      {deleting && (
        <Confirm title={t('ev.deleteTitle')} body={t('ev.deleteBody', { name: deleting.name })} danger
          confirmLabel={t('common.delete')} cancelLabel={t('common.cancel')} onConfirm={() => void remove()} onCancel={() => setDeleting(null)} />
      )}
    </div>
  );
}
