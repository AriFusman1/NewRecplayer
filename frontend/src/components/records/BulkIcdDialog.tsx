import { useState } from 'react';
import { api } from '../../api/client';
import type { RecordDetection } from '../../api/types';
import { useI18n } from '../../i18n';
import { useAction, useFeedback } from '../../state/feedback';
import { useIcds } from '../../state/icds';
import { Modal } from '../common/Modal';

/**
 * Gives several records the same ICD (or sends them back to their category's), or finds each one's ICD by decoding it
 * with every ICD and saves the best fit.
 */
export function BulkIcdDialog({ recordIds, onClose }: { recordIds: string[]; onClose: () => void }) {
  const { t } = useI18n();
  const { icds } = useIcds();
  const { toast } = useFeedback();
  const { run, busy } = useAction();
  /** '' = back to the category's ICD. */
  const [icdId, setIcdId] = useState('');
  const [detections, setDetections] = useState<RecordDetection[] | null>(null);

  const save = async () => {
    const done = await run(async () => {
      const result = await api.setRecordsIcd(recordIds, icdId || null);
      toast('success', t('bulk.updated', { n: result.updated }));
    });
    if (done) onClose();
  };
  const detect = () => run(async () => {
    const results = await api.detectIcds(recordIds, true);
    setDetections(results);
    toast('success', t('bulkIcd.detected', { n: results.filter((result) => result.applied).length, total: results.length }));
  });

  return (
    <Modal title={t('bulkIcd.title', { n: recordIds.length })} onClose={onClose} wide
      footer={<>
        <button className="btn ghost" onClick={onClose}>{detections ? t('common.close') : t('common.cancel')}</button>
        <button className="btn primary" disabled={busy} onClick={save}>{busy ? t('common.loading') : t('common.save')}</button>
      </>}>
      <div className="field">
        <label>{t('bulkIcd.set')}</label>
        <select className="select" value={icdId} onChange={(e) => setIcdId(e.target.value)}>
          <option value="">{t('bulkIcd.categoryIcd')}</option>
          {icds.map((icd) => <option key={icd.id} value={icd.id}>{icd.name} ({icd.id})</option>)}
        </select>
      </div>
      <div className="col form-panel">
        <span className="section-title">{t('bulkIcd.detectTitle')}</span>
        <span className="hint small muted">{t('bulkIcd.detectHelp')}</span>
        <div className="row"><button className="btn" disabled={busy} onClick={() => void detect()}>{t('bulkIcd.detect')}</button></div>
        {detections && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>{t('job.record')}</th><th>{t('bulkIcd.found')}</th><th>{t('bulkIcd.score')}</th></tr></thead>
              <tbody>
                {detections.map((result) => (
                  <tr key={result.recordId}>
                    <td><bdi>{result.recordName}</bdi></td>
                    <td>{result.detection.best
                      ? <span className="mono ltr">{result.detection.best.icdId}</span>
                      : <span className="muted">{t('bulkIcd.none')}</span>}</td>
                    <td className="mono ltr">{result.detection.candidates[0] ? `${Math.round(result.detection.candidates[0].score * 100)}%` : '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </Modal>
  );
}
