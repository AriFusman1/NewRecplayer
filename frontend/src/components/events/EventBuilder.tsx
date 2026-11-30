import { Fragment, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import type { EventSearchResult, EventSearchRow, TagJob } from '../../api/types';
import { useI18n } from '../../i18n';
import { useCatalog } from '../../state/catalog';
import { useAction } from '../../state/feedback';
import { useNickname } from '../../state/nickname';
import { toggleIn } from '../../util/list';
import { formatNumber, formatUs } from '../../util/time';
import { absoluteRange, EMPTY_RANGE, resolveRange, type TimeRange } from '../../util/timeRange';
import { ArchiveBrowser } from '../autotag/ArchiveBrowser';
import { FileNameTimeField } from '../autotag/FileNameTimeField';
import { MessageCounts } from '../autotag/MessageCounts';
import { Icon } from '../common/Icon';
import { TimeRangePicker } from '../common/TimeRangePicker';
import { CategorySelect } from '../records/CategorySelect';

const POLL_MS = 2000;

const RELEVANCE_LOOK: Record<EventSearchRow['relevance'], string> = {
  RELEVANT: 'ok', ONLY_KEEPALIVE: 'neutral', NO_ICD: 'warn', NO_DATA_IN_RANGE: 'neutral',
};

/**
 * Builds an event: a time range, the catalog records that overlap it (each judged relevant when it has a message that
 * is not one of its ICD's keep-alive types), optionally archive files of that time scanned and saved as records,
 * then the ticked records are saved together under a name.
 */
/** A moment to build the event from (a suggestion): its range and the records to tick. A new `key` applies it again. */
export interface EventPreset {
  key: number;
  fromUs: number;
  toUs: number;
  recordIds: string[];
}

export function EventBuilder({ archiveConfigured, onSaved, preset, defaultPattern = null, zone = 'Asia/Jerusalem' }: {
  archiveConfigured: boolean;
  onSaved: () => void;
  preset?: EventPreset | null;
  /** The archive's configured file-name time pattern. */
  defaultPattern?: string | null;
  zone?: string;
}) {
  const { t, dir } = useI18n();
  const { catalog } = useCatalog();
  const { nickname } = useNickname();
  const { run, busy } = useAction();
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [range, setRange] = useState<TimeRange>(EMPTY_RANGE);
  const [result, setResult] = useState<EventSearchResult | null>(null);
  const [ticked, setTicked] = useState<string[]>([]);
  /** Records whose detected ICD will be saved on them. */
  const [keepIcd, setKeepIcd] = useState<string[]>([]);
  const [open, setOpen] = useState<string[]>([]);
  const [useArchive, setUseArchive] = useState(false);
  const [prefix, setPrefix] = useState('');
  const [archiveCategory, setArchiveCategory] = useState('');
  const [scan, setScan] = useState<TagJob | null>(null);
  const [scanParts, setScanParts] = useState(false);
  const [pattern, setPattern] = useState(defaultPattern ?? '');
  useEffect(() => setPattern(defaultPattern ?? ''), [defaultPattern]);
  const runRef = useRef(run);
  runRef.current = run;

  // relative bounds ("now-6h") are resolved when the range is picked
  const resolved = useMemo(() => resolveRange(range), [range]);
  const rangeOk = resolved !== null;
  const fromUs = resolved?.fromUs ?? null;
  const toUs = resolved?.toUs ?? null;
  const scanning = scan !== null && (scan.status === 'PENDING' || scan.status === 'RUNNING');
  const categoryName = (id: string) => catalog.categories.find((category) => category.id === id)?.name ?? '';

  /** @param tick the records to tick; default: the relevant ones */
  const search = async (fromValue: number, toValue: number, tick?: string[]) => {
    const found = await api.searchEvent(fromValue, toValue);
    setResult(found);
    // relevant records are ticked, and the ICDs detected for them are kept
    const relevant = found.rows.filter((row) => row.relevance === 'RELEVANT');
    setTicked(tick ? found.rows.filter((row) => tick.includes(row.recordId)).map((row) => row.recordId) : relevant.map((row) => row.recordId));
    setKeepIcd(relevant.filter((row) => row.icdDetected).map((row) => row.recordId));
  };

  // a suggestion fills the range (to the second) and the name, and ticks its records
  useEffect(() => {
    if (!preset) return;
    const presetRange = absoluteRange(preset.fromUs, preset.toUs);
    const presetUs = resolveRange(presetRange)!;
    setRange(presetRange);
    setName((current) => current.trim() ? current : t('sug.defaultName', { time: presetRange.from }));
    void runRef.current(() => search(presetUs.fromUs, presetUs.toUs, preset.recordIds));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [preset?.key]);
  const find = (next: TimeRange = range) => {
    const chosen = resolveRange(next);
    if (!chosen) return;
    void run(() => search(chosen.fromUs, chosen.toUs));
  };
  /** Picking a range finds its records at once, as a Grafana range refreshes its panels. */
  const pickRange = (next: TimeRange) => {
    setRange(next);
    find(next);
  };

  const startScan = () => {
    if (!rangeOk || !archiveCategory) return;
    void run(async () => setScan(await api.createTagJob({
      categoryId: archiveCategory, ruleIds: [], evaluateOnly: false, kind: 'ARCHIVE_FOLDER', folder: prefix, recursive: true,
      createdBy: nickname, purpose: 'EVENT_SCAN', eventFromUs: fromUs!, eventToUs: toUs!, relevantPartsOnly: scanParts,
      fileNameTimePattern: pattern.trim(),
    })));
  };

  // poll the archive scan; when it ends, search again: the records it saved overlap the range and join the table
  useEffect(() => {
    if (!scan || !scanning) return;
    const timer = window.setTimeout(() => void runRef.current(async () => {
      const loaded = await api.tagJob(scan.id);
      setScan(loaded);
      if (loaded.status === 'DONE' && loaded.eventScan) await search(loaded.eventScan.fromUs, loaded.eventScan.toUs);
    }), POLL_MS);
    return () => window.clearTimeout(timer);
  }, [scan, scanning]); // eslint-disable-line react-hooks/exhaustive-deps

  const save = () => run(async () => {
    const assignIcds: Record<string, string> = {};
    result?.rows.filter((row) => row.icdDetected && row.icdId && keepIcd.includes(row.recordId) && ticked.includes(row.recordId))
      .forEach((row) => { assignIcds[row.recordId] = row.icdId!; });
    await api.createEvent({ name: name.trim(), description, fromUs: result!.fromUs, toUs: result!.toUs, recordIds: ticked, assignIcds,
      createdBy: nickname });
    setName('');
    setDescription('');
    setResult(null);
    setTicked([]);
    setScan(null);
    onSaved();
  }, t('ev.saved', { name: name.trim() }));

  const scanSaved = scan?.results.filter((item) => item.status === 'MATCHED_SAVED' || item.status === 'MATCHED_EXISTING_UPDATED').length ?? 0;

  return (
    <section className="card">
      <div className="card-title"><h2>{t('ev.new')}</h2></div>
      <ol className="how-it-works">
        <li><Icon name="calendar" size={16} /><span>{t('ev.how1')}</span></li>
        <li><Icon name="search" size={16} /><span>{t('ev.how2')}</span></li>
        <li><Icon name="bolt" size={16} /><span>{t('ev.how3')}</span></li>
      </ol>

      <div className="col form-panel">
        <span className="section-title">{t('ev.range')}</span>
        <div className="row wrap">
          <TimeRangePicker value={range} onChange={pickRange} placeholder={t('tr.choose')} disabled={busy} />
          <button className="btn primary" disabled={!rangeOk || busy} onClick={() => find()}><Icon name="search" size={14} />{t('ev.find')}</button>
        </div>
        <span className="hint small muted">{t('ev.rangeHint')}</span>
      </div>

      {archiveConfigured && (
        <div className="col form-panel">
          <label className="check-row">
            <input type="checkbox" checked={useArchive} onChange={(e) => setUseArchive(e.target.checked)} />
            <span className="strong">{t('ev.useArchive')}</span>
          </label>
          {useArchive && (
            <>
              <span className="hint small muted">{t('ev.archiveHelp')}</span>
              <ArchiveBrowser prefix={prefix} onPrefix={setPrefix} />
              <p className="small muted" style={{ margin: 0 }}>{t('ev.archiveFolder', { folder: prefix || '/' })}</p>
              <FileNameTimeField value={pattern} onChange={setPattern} zone={zone} />
              <CategorySelect value={archiveCategory} onChange={setArchiveCategory} />
              <span className="hint small muted">{t('ev.archiveCategoryHelp')}</span>
              <label className="check-row" title={t('at.relevantPartsOnlyHelp')}>
                <input type="checkbox" checked={scanParts} onChange={(e) => setScanParts(e.target.checked)} />
                <span className="small">{t('at.relevantPartsOnly')}</span>
              </label>
              <div className="row wrap">
                <button className="btn" disabled={!rangeOk || !archiveCategory || busy || scanning} onClick={startScan}>
                  <Icon name="folder" size={14} />{t('ev.scan')}</button>
                {scan && (
                  <span className="small">
                    {scanning
                      ? t('ev.scanProgress', { done: scan.filesDone, total: scan.inputs.length })
                      : t('ev.scanDone', { n: scanSaved, total: scan.inputs.length })}
                    {' · '}<Link to={`/events/scans/${scan.id}`}>{t('ev.scanDetails')}</Link>
                  </span>
                )}
              </div>
            </>
          )}
        </div>
      )}

      {result && (
        <div className="col" style={{ gap: 8, marginTop: 12 }}>
          <div className="row wrap" style={{ gap: 8 }}>
            <span className="strong">{t('ev.found', { n: result.rows.length })}</span>
            <span className="small muted mono ltr">{formatUs(result.fromUs)} – {formatUs(result.toUs)}</span>
            {result.truncated && <span className="badge warn">{t('ev.truncated', { max: result.maxRecords })}</span>}
          </div>
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr>
                  <th /><th /><th>{t('job.record')}</th><th>{t('ev.icdColumn')}</th><th>{t('at.status')}</th>
                  <th>{t('ev.relevant')}</th><th>{t('ev.firstRelevant')}</th>
                </tr>
              </thead>
              <tbody>
                {result.rows.map((row) => (
                  <Fragment key={row.recordId}>
                    <tr className={ticked.includes(row.recordId) ? 'ticked' : ''}>
                      <td><input type="checkbox" aria-label={row.recordName} checked={ticked.includes(row.recordId)}
                        onChange={() => setTicked(toggleIn(ticked, row.recordId))} /></td>
                      <td>{row.counts.length > 0 && (
                        <button className="btn ghost icon sm" aria-expanded={open.includes(row.recordId)}
                          onClick={() => setOpen(toggleIn(open, row.recordId))}>
                          {open.includes(row.recordId) ? '▾' : dir === 'rtl' ? '◂' : '▸'}</button>
                      )}</td>
                      <td>
                        <div><bdi>{row.recordName}</bdi></div>
                        <div className="small muted"><bdi>{categoryName(row.categoryId)}</bdi></div>
                      </td>
                      <td>
                        {row.icdId ? <span className="mono ltr small">{row.icdId}</span> : <span className="muted">—</span>}
                        {row.icdDetected && (
                          <label className="check-row small" title={t('ev.detectedHint', { score: Math.round(row.detectedScore * 100) })}>
                            <input type="checkbox" checked={keepIcd.includes(row.recordId)} onChange={() => setKeepIcd(toggleIn(keepIcd, row.recordId))} />
                            {t('ev.keepDetected')}
                          </label>
                        )}
                      </td>
                      <td><span className={`badge ${RELEVANCE_LOOK[row.relevance]}`}>{t(`rel.${row.relevance}`)}</span></td>
                      <td>{formatNumber(row.relevantCount)} <span className="muted small">/ {formatNumber(row.relevantCount + row.keepAliveCount)}</span></td>
                      <td className="small mono ltr">{row.firstRelevantUs !== null ? formatUs(row.firstRelevantUs) : '—'}</td>
                    </tr>
                    {open.includes(row.recordId) && (
                      <tr className="result-details"><td /><td /><td colSpan={5}><MessageCounts counts={row.counts} /></td></tr>
                    )}
                  </Fragment>
                ))}
                {result.rows.length === 0 && <tr><td colSpan={7} className="muted">{t('ev.noneFound')}</td></tr>}
              </tbody>
            </table>
          </div>

          <div className="col form-panel">
            <span className="section-title">{t('ev.saveTitle')}</span>
            <div className="row wrap">
              <input className="input grow" style={{ minWidth: 200 }} placeholder={t('ev.name')} value={name} onChange={(e) => setName(e.target.value)} />
            </div>
            <textarea className="textarea" placeholder={t('ev.description')} value={description} onChange={(e) => setDescription(e.target.value)} />
            <div className="row wrap">
              <button className="btn primary" disabled={busy || !name.trim() || ticked.length === 0} onClick={() => void save()}>
                <Icon name="bolt" size={14} />{t('ev.save', { n: ticked.length })}</button>
              {ticked.length === 0 && <span className="small muted">{t('ev.tickSome')}</span>}
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
