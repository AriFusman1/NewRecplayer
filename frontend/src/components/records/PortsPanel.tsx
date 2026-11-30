import { useEffect, useMemo, useState } from 'react';
import { api } from '../../api/client';
import type { CaptureSummary, Mode, PcapRecord } from '../../api/types';
import { useI18n } from '../../i18n';
import { useAction, useFeedback } from '../../state/feedback';
import { useNickname } from '../../state/nickname';
import { portSeries } from '../../util/portSeries';
import { formatNumber, formatUs } from '../../util/time';
import { Icon } from '../common/Icon';

/**
 * The packets of each of the record's ports over its range (from the capture's summary), and Split by port: one
 * record per port on the same file, so each plays only its own port. Shown for records with several ports.
 */
export function PortsPanel({ record, mode }: { record: PcapRecord; mode: Mode }) {
  const { t } = useI18n();
  const { run, busy } = useAction();
  const { toast } = useFeedback();
  const { nickname } = useNickname();
  const [summary, setSummary] = useState<CaptureSummary | null>(null);
  const [chosen, setChosen] = useState<number[]>(record.ports);
  const [deleteOriginal, setDeleteOriginal] = useState(true);

  useEffect(() => {
    void run(async () => setSummary(await api.fileSummary(record.fileId)));
  }, [record.fileId, run]);

  const series = useMemo(() => (summary ? portSeries(summary, record, mode) : null), [summary, record, mode]);
  if (!series) return <div className="small muted">{t('common.loading')}</div>;
  const max = Math.max(1, ...series.flatMap((one) => one.bars));
  const toggle = (port: number) => setChosen(chosen.includes(port) ? chosen.filter((other) => other !== port) : [...chosen, port]);

  const split = () => run(async () => {
    const made = await api.splitRecord(record.id, { ports: chosen, deleteOriginal, createdBy: nickname });
    toast('success', t('ports.splitDone', { n: made.length }));
  });

  return (
    <div className="col ports-panel" style={{ gap: 8 }} onClick={(e) => e.stopPropagation()}>
      {series.map((one) => (
        <label key={one.port} className={`port-graph${chosen.includes(one.port) ? ' on' : ''}`}>
          <span className="row" style={{ gap: 8 }}>
            <input type="checkbox" checked={chosen.includes(one.port)} onChange={() => toggle(one.port)} />
            <span className="mono strong">{one.port}</span>
            <span className="small muted">{t('upload.packets', { n: formatNumber(one.packets) })}</span>
          </span>
          <span className="mini-bars" style={{ direction: 'ltr' }} aria-label={t('ports.graph', { port: one.port })}>
            {one.bars.map((count, i) => (
              <span key={i} title={String(count)}
                style={{ height: `${count === 0 ? 4 : Math.max(10, (count / max) * 100)}%`, opacity: count === 0 ? 0.25 : 1 }} />
            ))}
          </span>
        </label>
      ))}
      <div className="small muted ltr">{formatUs(record.startUs)} – {formatUs(record.endUs)}</div>
      <label className="check-row small">
        <input type="checkbox" checked={deleteOriginal} onChange={(e) => setDeleteOriginal(e.target.checked)} />
        <span>{t('ports.deleteOriginal')}</span>
      </label>
      <div className="row">
        <button className="btn sm" disabled={busy || chosen.length === 0} onClick={() => void split()}>
          <Icon name="layers" size={14} />{t('ports.split', { n: chosen.length })}
        </button>
        <span className="small muted">{t('ports.splitHelp')}</span>
      </div>
    </div>
  );
}
