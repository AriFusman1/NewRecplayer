import { useState } from 'react';
import { api } from '../../api/client';
import type { RelevantPartsResult } from '../../api/types';
import { Icon } from '../../components/common/Icon';
import { useI18n } from '../../i18n';
import { useAction } from '../../state/feedback';
import { toggleIn } from '../../util/list';
import { formatDuration, formatUs } from '../../util/time';

interface Props {
  uploadId: string;
  categoryId: string;
  ports: number[];
  ip: string | null;
  startUs: number;
  endUs: number;
  name: string;
  busy: boolean;
  /** Sets the record's range to one part. */
  onUseRange: (startUs: number, endUs: number) => void;
  /** Saves the ticked parts as records, in order. */
  onSaveParts: (parts: { startUs: number; endUs: number }[]) => void;
}

/**
 * Finds the parts of the upload that hold relevant data (messages that are not keep-alives of the ICD): use one as
 * the record's range, or save one record per part. Most sensor data is keep-alives, so this keeps only what is worth
 * playing.
 */
export function RelevantPartsPanel({ uploadId, categoryId, ports, ip, startUs, endUs, name, busy, onUseRange, onSaveParts }: Props) {
  const { t } = useI18n();
  const { run, busy: finding } = useAction();
  const [gap, setGap] = useState('30');
  const [margin, setMargin] = useState('5');
  const [result, setResult] = useState<RelevantPartsResult | null>(null);
  const [ticked, setTicked] = useState<number[]>([]);
  const ready = !!categoryId && ports.length > 0;

  const find = () => run(async () => {
    const found = await api.relevantParts({ uploadId, fileId: null, categoryId, ports, ip, startUs, endUs }, Number(gap) || 30, Number(margin) || 0);
    setResult(found);
    setTicked(found.parts.map((_, index) => index));
  });
  const chosen = result ? result.parts.filter((_, index) => ticked.includes(index)) : [];

  return (
    <div className="col form-panel">
      <span className="section-title">{t('parts.title')}</span>
      <span className="hint small muted">{t('parts.help')}</span>
      <div className="row wrap" style={{ gap: 8 }}>
        <label className="small">{t('parts.gap')} <input className="input" type="number" min={1} style={{ width: 80 }} value={gap}
          onChange={(e) => setGap(e.target.value)} /></label>
        <label className="small">{t('parts.margin')} <input className="input" type="number" min={0} style={{ width: 80 }} value={margin}
          onChange={(e) => setMargin(e.target.value)} /></label>
        <button className="btn" disabled={!ready || finding || busy} onClick={() => void find()}><Icon name="search" size={14} />{t('parts.find')}</button>
        {!ready && <span className="small muted">{t('parts.needPorts')}</span>}
      </div>
      {result && (
        <>
          <span className="small muted">
            {t('parts.summary', { n: result.parts.length, relevant: result.relevantCount, keepAlive: result.keepAliveCount })}
            {result.icdDetected && <> · {t('parts.detected', { icd: result.icdId })}</>}
          </span>
          {result.parts.map((part, index) => (
            <div key={part.startUs} className="row wrap" style={{ gap: 8 }}>
              <label className={`check-row${ticked.includes(index) ? ' ticked' : ''}`}>
                <input type="checkbox" checked={ticked.includes(index)} onChange={() => setTicked(toggleIn(ticked, index))} />
                <span className="strong">{t('parts.part', { n: index + 1 })}</span>
              </label>
              <span className="small mono ltr">{formatUs(part.startUs)} – {formatUs(part.endUs)}</span>
              <span className="small muted">{formatDuration(part.endUs - part.startUs)} · {t('parts.relevant', { n: part.relevantCount })}</span>
              <button className="btn ghost sm" onClick={() => onUseRange(part.startUs, part.endUs)}>{t('parts.useRange')}</button>
            </div>
          ))}
          {result.parts.length > 0 && (
            <div className="row">
              <button className="btn primary" disabled={busy || chosen.length === 0 || !name.trim()} onClick={() => onSaveParts(chosen)}>
                {t('parts.save', { n: chosen.length })}</button>
              {!name.trim() && <span className="small muted">{t('parts.needName')}</span>}
            </div>
          )}
        </>
      )}
    </div>
  );
}
