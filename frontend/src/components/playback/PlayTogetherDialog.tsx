import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ApiError, api } from '../../api/client';
import type { ItemRequest, Mode, PcapEvent, PcapRecord } from '../../api/types';
import { useI18n } from '../../i18n';
import { useCatalog } from '../../state/catalog';
import { useFeedback } from '../../state/feedback';
import { useIcds } from '../../state/icds';
import { useRoom } from '../../state/live';
import { useNickname } from '../../state/nickname';
import { duplicatesInBatches, spreadPorts } from '../../util/batches';
import { icdDefaultTarget } from '../../util/icdTarget';
import { targetValid, toItemRequest } from '../../util/target';
import { rememberTargets, suggestTarget } from '../../util/targetMemory';
import { ModeBadge } from '../common/Badges';
import { Icon } from '../common/Icon';
import { Modal } from '../common/Modal';
import { PLAYING_PATH } from './NowPlaying';
import { SpeedSelect } from './SpeedSelect';
import { TargetFields } from './TargetFields';

interface Entry {
  record: PcapRecord;
  mode: Mode;
  host: string | null;
  port: number;
  /** Edited by the user: the ICD default no longer replaces it. */
  touched: boolean;
  /** The target came from the record's ICD settings. */
  fromIcd: boolean;
  /** The target is where the record was last played as part of the event. */
  fromEvent: boolean;
}

/**
 * Asks for a target per record (the same fields as the single Play dialog), then starts them all
 * at once. The server starts all of them or none. Each row starts at the event's saved target, else its ICD's default
 * target when the ICD has one.
 * <p>
 * More records than can play at once (or by choice) play in batches: groups of N started together, one after another,
 * run by the server (Now Playing shows the run, with Stop all). Records of one batch need different targets;
 * "Spread ports" gives repeated ones the next free port.
 */
export function PlayTogetherDialog({ records, onClose, onStarted, event }: {
  records: PcapRecord[]; onClose: () => void; onStarted: () => void;
  /** Playing an event: rows start at its saved targets, and the targets used are saved back to it. */
  event?: PcapEvent;
}) {
  const { t, tc } = useI18n();
  const { categoryById } = useCatalog();
  const { nickname } = useNickname();
  const { popup, toast } = useFeedback();
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const { icds } = useIcds();
  /** One speed for all of them, so they stay together; as recorded unless chosen otherwise. */
  const [speed, setSpeed] = useState(1);
  const [entries, setEntries] = useState<Entry[]>(() => records.flatMap((record): Entry[] => {
    const mode = categoryById.get(record.categoryId)?.mode;
    if (!mode) return [];
    const saved = event?.targets[record.id];
    return saved ? [{ record, mode, host: mode === 'TCP_CLIENT' ? null : saved.host, port: saved.port, touched: false, fromIcd: false, fromEvent: true }]
      : [{ record, mode, ...suggestTarget(record.id, mode), touched: false, fromIcd: false, fromEvent: false }];
  }));

  // each row starts at its ICD's default target (the ICDs load after the dialog opens); rows the user edited stay
  useEffect(() => {
    setEntries((list) => list.map((entry) => {
      if (entry.touched || entry.fromEvent) return entry; // the event's saved target wins over the ICD default
      const icdDefault = icdDefaultTarget(entry.record, entry.mode, categoryById, icds);
      return icdDefault ? { ...entry, ...icdDefault, fromIcd: true } : entry;
    }));
  }, [icds, categoryById]);
  /** Name of the record the server refused to start, highlighted until its target changes. */
  const [refused, setRefused] = useState<string | null>(null);
  const { free, max, blockedFor } = useRoom();
  // more records than the replay limit can only play in batches
  const mustBatch = max > 0 && entries.length > max;
  const [batched, setBatched] = useState(false);
  const [batchSize, setBatchSize] = useState(0);
  const inBatches = batched || mustBatch;
  const size = Math.max(1, Math.min(batchSize || max || entries.length, max || entries.length));

  // two records aimed at the same target can't play at the same time (only complete targets count,
  // so rows not filled in yet aren't flagged)
  // (in batches, only records of the same batch play at the same time)
  const duplicates = useMemo(() => {
    const positions = duplicatesInBatches(entries, inBatches ? size : entries.length);
    return new Set(entries.filter((_, index) => positions.has(index)).map((entry) => entry.record.id));
  }, [entries, inBatches, size]);
  const allValid = entries.length > 0 && duplicates.size === 0
    && entries.every((entry) => targetValid(entry.mode, entry.host, entry.port));
  /** Slots may be taken by others while the dialog is open: say how many are free (a batch run waits for them). */
  const noRoom = inBatches ? null : blockedFor(entries.length);

  const spread = () => {
    setEntries((list) => spreadPorts(list, inBatches ? size : list.length)
      .map((entry, index) => (entry === list[index] ? entry : { ...entry, touched: true, fromIcd: false, fromEvent: false })));
    setRefused(null);
  };

  const update = (recordId: string, host: string | null, port: number) => {
    setEntries((list) => list.map((entry) => (entry.record.id === recordId ? { ...entry, host, port, touched: true, fromIcd: false, fromEvent: false } : entry)));
    setRefused(null);
  };

  const start = async () => {
    if (!allValid || busy || noRoom) return;
    const items: ItemRequest[] = entries.map((entry) =>
      toItemRequest({ recordId: entry.record.id, host: entry.host, port: entry.port, sleepAfterMs: 0 }));
    setBusy(true);
    try {
      if (inBatches) {
        await api.startBatch({ items, batchSize: size, name: event?.name, startedBy: nickname, speed });
      } else {
        await api.startGroup(items, nickname, speed);
      }
      rememberTargets(items);
      if (event) {
        // best effort: the replays already started
        void api.saveEventTargets(event.id, Object.fromEntries(items.map((item) => [item.recordId, { host: item.host, port: item.port }])))
          .catch(() => undefined);
      }
      toast('success', inBatches ? t('batch.started', { n: items.length, size }) : t('together.started', { n: items.length }));
      onStarted();
      onClose();
      navigate(PLAYING_PATH); // the replays started together are shown in their own tab
    } catch (e) {
      // the server names the record that could not start; nothing was started
      const record = e instanceof ApiError ? (e.params.record as string | undefined) : undefined;
      setRefused(record ?? null);
      const text = e instanceof ApiError ? tc('err', e.code, { ...e.params, message: e.message }, e.message) : String(e);
      popup(t('err.title'), record ? `${record}: ${text}` : text);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={t('together.title', { n: entries.length })} icon="info" onClose={onClose} wide
      footer={<>
        <SpeedSelect value={speed} onChange={setSpeed} />
        <div className="grow" />
        <button className="btn ghost" onClick={onClose}>{t('common.cancel')}</button>
        <button className="btn primary" disabled={!allValid || busy || noRoom !== null} title={noRoom ?? undefined} onClick={start}>
          <Icon name="play" size={12} />{inBatches ? t('batch.start', { n: entries.length, batches: Math.ceil(entries.length / size) })
            : t('together.start', { n: entries.length })}
        </button>
      </>}>
      <p className="small muted">{t('together.hint')}</p>
      {noRoom && <p className="small" role="status" style={{ color: 'var(--warning)' }}>{noRoom}</p>}
      <div className="row wrap form-panel" style={{ gap: 10 }}>
        <label className="check-row" title={mustBatch ? t('batch.must', { max }) : undefined}>
          <input type="checkbox" checked={inBatches} disabled={mustBatch} onChange={(e) => setBatched(e.target.checked)} />
          <span className="small strong">{t('batch.toggle')}</span>
        </label>
        {inBatches && (
          <label className="small">{t('batch.size')} <input className="input" type="number" min={1} max={max || undefined} style={{ width: 70 }}
            value={size} onChange={(e) => setBatchSize(Number(e.target.value))} /></label>
        )}
        <button type="button" className="btn sm" onClick={spread} title={t('batch.spreadHelp')}>{t('batch.spread')}</button>
        <span className="small muted">
          {inBatches ? t('batch.hint', { batches: Math.ceil(entries.length / size), size, free }) : mustBatch ? t('batch.must', { max }) : ''}
        </span>
      </div>
      <form className="together-list" onSubmit={(e) => { e.preventDefault(); void start(); }}>
        {entries.map((entry, index) => {
          const duplicate = duplicates.has(entry.record.id);
          return (
            <section key={entry.record.id} className={`together-item${duplicate || refused === entry.record.name ? ' invalid' : ''}`}>
              <div className="row wrap">
                <span className="idx">{index + 1}</span>
                <strong className="grow ellipsis">{entry.record.name}</strong>
                <ModeBadge mode={entry.mode} />
              </div>
              <span className="small muted">{t(`modeHint.${entry.mode}`)}{entry.fromIcd && <> · {t('together.fromIcd')}</>}
                {entry.fromEvent && <> · {t('together.fromEvent')}</>}</span>
              <TargetFields mode={entry.mode} host={entry.host} port={entry.port} autoFocus={index === 0}
                onChange={(host, port) => update(entry.record.id, host, port)} />
              {duplicate && <span className="error-text">{t('together.duplicate')}</span>}
            </section>
          );
        })}
        <button type="submit" hidden />
      </form>
    </Modal>
  );
}
