import { useEffect, useState } from 'react';
import { api } from '../../api/client';
import type { BatchRun } from '../../api/types';
import { useI18n } from '../../i18n';
import { useAction } from '../../state/feedback';
import { useLive } from '../../state/live';
import { useNickname } from '../../state/nickname';
import { formatMs } from '../../util/time';
import { Icon } from '../common/Icon';
import { Confirm } from '../common/Modal';

const POLL_MS = 2000;
/** Finished runs shown under the running ones. */
const RECENT = 5;

const STATUS_LOOK: Record<BatchRun['status'], string> = { RUNNING: 'ok', DONE: 'neutral', STOPPED: 'warn' };
const ITEM_LOOK: Record<BatchRun['items'][number]['status'], string> = {
  PENDING: 'neutral', PLAYING: 'ok', COMPLETED: 'ok', FAILED: 'danger', STOPPED: 'warn', SKIPPED: 'neutral',
};

/**
 * Batch runs of every pod: the running ones with their progress and Stop all, then the last few finished ones.
 * Refreshed every 2 seconds and whenever Now Playing changes.
 */
export function BatchRuns() {
  const { t, tc } = useI18n();
  const { sessions } = useLive();
  const { nickname } = useNickname();
  const { run } = useAction();
  const [runs, setRuns] = useState<BatchRun[]>([]);
  const [stopping, setStopping] = useState<BatchRun | null>(null);
  const [open, setOpen] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    const load = () => api.batches().then((loaded) => { if (!cancelled) setRuns(loaded); }).catch(() => undefined); // the next poll retries
    void load();
    const timer = window.setInterval(load, POLL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [sessions]);

  const shown = [...runs.filter((batch) => batch.status === 'RUNNING'), ...runs.filter((batch) => batch.status !== 'RUNNING').slice(0, RECENT)];
  if (shown.length === 0) return null;

  const stop = async () => {
    if (!stopping) return;
    await run(() => api.stopBatch(stopping.id, nickname));
    setStopping(null);
  };

  return (
    <section className="card" style={{ marginBottom: 16 }}>
      <div className="card-title"><h2>{t('batch.title')}</h2></div>
      <div className="list">
        {shown.map((batch) => {
          const done = batch.summary.completed + batch.summary.failed + batch.summary.stopped + batch.summary.skipped;
          return (
            <div key={batch.id} className="col" style={{ gap: 6, padding: '8px 12px', borderBottom: '1px solid var(--border)' }}>
              <div className="row wrap" style={{ gap: 8 }}>
                <span className={`badge ${STATUS_LOOK[batch.status]}`}>{t(`batch.status.${batch.status}`)}</span>
                <strong className="grow ellipsis"><bdi>{batch.name}</bdi></strong>
                {batch.status === 'RUNNING' && (
                  <button className="btn danger sm" onClick={() => setStopping(batch)}><Icon name="stop" size={12} />{t('batch.stopAll')}</button>
                )}
                <button className="btn ghost sm" aria-expanded={open === batch.id} onClick={() => setOpen(open === batch.id ? null : batch.id)}>
                  {t('batch.details')}</button>
              </div>
              <progress max={batch.summary.total} value={done} style={{ width: '100%' }} />
              <span className="small muted">
                {batch.status === 'RUNNING' && <>{t('batch.progress', { current: Math.min(batch.currentBatch + 1, batch.batchCount), count: batch.batchCount })} · </>}
                {t('batch.summary', { ...batch.summary })}
                {batch.waitingFor && <> · {t('batch.waiting', { reason: tc('err', batch.waitingFor, {}, batch.waitingFor) })}</>}
              </span>
              <span className="small muted">
                {t('job.by', { name: batch.startedBy || '—', time: formatMs(batch.startedAtMs) })}
                {batch.stoppedBy && <> · {t('batch.stopped', { name: batch.stoppedBy })}</>}
              </span>
              {open === batch.id && (
                <div className="col" style={{ gap: 2 }}>
                  {batch.items.map((item) => (
                    <div key={item.index} className="row small" style={{ gap: 8 }}>
                      <span className="mono muted">{item.batch + 1}</span>
                      <span className="grow ellipsis"><bdi>{item.recordName}</bdi></span>
                      <span className="mono ltr muted">{item.host ? `${item.host}:${item.port}` : `:${item.port}`}</span>
                      <span className={`badge ${ITEM_LOOK[item.status]}`}>{t(`batch.item.${item.status}`)}</span>
                      {item.failureCode && <span className="small error-text">{tc('err', item.failureCode, item.failureParams ?? {}, item.failureCode)}</span>}
                    </div>
                  ))}
                </div>
              )}
            </div>
          );
        })}
      </div>
      {stopping && (
        <Confirm title={t('batch.stopAll')} body={t('batch.stopConfirm', { name: stopping.name })} danger
          confirmLabel={t('batch.stopAll')} cancelLabel={t('common.cancel')} onConfirm={() => void stop()} onCancel={() => setStopping(null)} />
      )}
    </section>
  );
}
