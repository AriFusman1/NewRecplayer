import { useState } from 'react';
import { api } from '../../api/client';
import type { EventSearchRow, PcapEvent } from '../../api/types';
import { useI18n } from '../../i18n';
import { useCatalog } from '../../state/catalog';
import { useAction } from '../../state/feedback';
import { toggleIn } from '../../util/list';
import { Icon } from '../common/Icon';
import { Modal } from '../common/Modal';

/**
 * Edits an event: its name and description, removes records, and adds records from the event's time range (the
 * same search as when building it; records already in the event are left out of the list).
 */
export function EditEventDialog({ event, onClose }: { event: PcapEvent; onClose: () => void }) {
  const { t } = useI18n();
  const { recordById } = useCatalog();
  const { run, busy } = useAction();
  const [name, setName] = useState(event.name);
  const [description, setDescription] = useState(event.description);
  const [recordIds, setRecordIds] = useState<string[]>(event.recordIds.filter((id) => recordById.has(id)));
  const [candidates, setCandidates] = useState<EventSearchRow[] | null>(null);
  const [adding, setAdding] = useState<string[]>([]);

  const findMore = () => run(async () => {
    const found = await api.searchEvent(event.fromUs, event.toUs);
    const others = found.rows.filter((row) => !recordIds.includes(row.recordId));
    setCandidates(others);
    setAdding(others.filter((row) => row.relevance === 'RELEVANT').map((row) => row.recordId));
  });
  const save = async () => {
    const done = await run(() => api.updateEvent(event.id, { name: name.trim(), description, recordIds: [...recordIds, ...adding] }),
      t('ev.saved', { name: name.trim() }));
    if (done) onClose();
  };
  const total = recordIds.length + adding.length;

  return (
    <Modal title={t('ev.editTitle', { name: event.name })} onClose={onClose} wide
      footer={<>
        <button className="btn ghost" onClick={onClose}>{t('common.cancel')}</button>
        <button className="btn primary" disabled={busy || !name.trim() || total === 0} onClick={() => void save()}>{t('common.save')}</button>
      </>}>
      <div className="field">
        <label>{t('ev.name')}</label>
        <input className="input" value={name} onChange={(e) => setName(e.target.value)} />
      </div>
      <div className="field">
        <label>{t('ev.description')}</label>
        <textarea className="textarea" value={description} onChange={(e) => setDescription(e.target.value)} />
      </div>
      <div className="field">
        <label>{t('ev.recordCount', { n: recordIds.length })}</label>
        <div className="list">
          {recordIds.map((id) => (
            <div key={id} className="list-row">
              <span className="grow ellipsis"><bdi>{recordById.get(id)?.name ?? id}</bdi></span>
              <button className="btn ghost icon sm" title={t('ev.removeRecord')} onClick={() => setRecordIds(recordIds.filter((other) => other !== id))}>
                <Icon name="x" size={12} /></button>
            </div>
          ))}
          {recordIds.length === 0 && <span className="hint small muted">{t('ev.noRecordsLeft')}</span>}
        </div>
      </div>
      <div className="col form-panel">
        <div className="row wrap">
          <button className="btn" disabled={busy} onClick={() => void findMore()}><Icon name="search" size={14} />{t('ev.addFromRange')}</button>
        </div>
        {candidates && candidates.length === 0 && <span className="small muted">{t('ev.nothingToAdd')}</span>}
        {candidates?.map((row) => (
          <label key={row.recordId} className={`check-row${adding.includes(row.recordId) ? ' ticked' : ''}`}>
            <input type="checkbox" checked={adding.includes(row.recordId)} onChange={() => setAdding(toggleIn(adding, row.recordId))} />
            <bdi className="strong">{row.recordName}</bdi>
            <span className="small muted">{t(`rel.${row.relevance}`)}</span>
          </label>
        ))}
      </div>
    </Modal>
  );
}
