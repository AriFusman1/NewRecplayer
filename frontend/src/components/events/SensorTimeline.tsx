import { useRef, useState, type PointerEvent } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import type { PcapEvent } from '../../api/types';
import { useI18n } from '../../i18n';
import { useCatalog } from '../../state/catalog';
import { useAction } from '../../state/feedback';
import { useIcds } from '../../state/icds';
import { useNickname } from '../../state/nickname';
import { binAt, groupLines, windowOf, type BinSpan, type ViewLine } from '../../util/sensorTimeline';
import { archiveMessagesView, archivePacketsView, catalogMessagesView, catalogPacketsView, serverOfSensor, tickedSensorLines,
  type Kind, type SensorView, type Source } from '../../util/sensorViews';
import { formatDuration, formatNumber, formatUs } from '../../util/time';
import { absoluteRange, resolveRange, type TimeRange } from '../../util/timeRange';
import { Icon } from '../common/Icon';
import { TimeRangePicker } from '../common/TimeRangePicker';
import { CategorySelect } from '../records/CategorySelect';

const BINS = 300;
const DEFAULT_RANGE: TimeRange = { from: 'now-6h', to: 'now' };

/** What a load asks for. */
interface Query {
  source: Source;
  kind: Kind;
  /** '' = every ICD. */
  icdId: string;
}

/**
 * The sensors timeline: every sensor in all the recordings of a time range, one graph line each. From the archive
 * (default when one is configured) a sensor is a server folder (paz-opr…) and a port, read straight from its pcaps;
 * from the catalog it is a category's port. The catalog can also show message types: each sensor's recordings decoded
 * with their ICD, a line per type. An ICD filter keeps the sensors of one ICD. Drag across the lines to choose a
 * window, zoom into it, then name it and create an event: each ticked sensor's recordings in the window become new
 * records playing only its port.
 */
export function SensorTimeline({ archiveConfigured }: { archiveConfigured: boolean }) {
  const { t } = useI18n();
  const { run, busy } = useAction();
  const { nickname } = useNickname();
  const { catalog } = useCatalog();
  const { icds } = useIcds();
  const [query, setQuery] = useState<Query>({ source: archiveConfigured ? 'archive' : 'catalog', kind: 'packets', icdId: '' });
  const [range, setRange] = useState<TimeRange>(DEFAULT_RANGE);
  const [view, setView] = useState<SensorView | null>(null);
  /** The ranges zoomed in from, to go back to. */
  const [history, setHistory] = useState<TimeRange[]>([]);
  const [span, setSpan] = useState<BinSpan | null>(null);
  const [dragging, setDragging] = useState(false);
  /** Ticked sensors (their `sensor` keys). */
  const [ticked, setTicked] = useState<string[]>([]);
  /** Archive sensors: the category each one's records go to (remembered by the server once used). */
  const [categoryFor, setCategoryFor] = useState<Record<string, string>>({});
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [created, setCreated] = useState<PcapEvent | null>(null);
  const graphRef = useRef<HTMLDivElement>(null);

  const win = view && span ? windowOf(view, span) : null;
  const tickedSensors = view ? tickedSensorLines(view.lines, ticked) : [];
  const missingCategory = view?.source === 'archive' && tickedSensors.some((line) => !categoryFor[line.sensor]);
  const icdOfCategory = (categoryId: string | null) => catalog.categories.find((category) => category.id === categoryId)?.icdId ?? null;

  /** Asks the server for the view of a range (resolved by the caller). */
  const fetchView = async (range: { fromUs: number; toUs: number }, asked: Query): Promise<SensorView> => {
    const body = { fromUs: range.fromUs, toUs: range.toUs, bins: BINS, icdId: asked.icdId || undefined };
    if (asked.source === 'archive' && asked.kind === 'messages') return archiveMessagesView(await api.archiveMessages(body));
    if (asked.source === 'archive') return archivePacketsView(await api.archiveTimeline(body), asked.icdId, icdOfCategory);
    if (asked.kind === 'messages') return catalogMessagesView(await api.sensorMessages(body));
    return catalogPacketsView(await api.sensorTimeline(body));
  };

  /** Loads a range; relative bounds ("now-6h") are resolved now, so Show again moves them along. */
  const load = async (shown: TimeRange, asked: Query = query) => {
    const range = resolveRange(shown);
    if (!range) return;
    const loaded = await fetchView(range, asked);
    setView(loaded);
    setSpan(null);
    // archive sensors with a remembered category start with it chosen for cutting
    if (loaded.source === 'archive') rememberCategories(loaded.lines);
    setTicked((current) => {
      const sensors = [...new Set(loaded.lines.map((line) => line.sensor))];
      const kept = current.filter((sensor) => sensors.includes(sensor));
      return kept.length > 0 ? kept : sensors;
    });
  };

  const rememberCategories = (lines: ViewLine[]) => setCategoryFor((current) => {
    const next = { ...current };
    lines.forEach((line) => { if (line.categoryId && !next[line.sensor]) next[line.sensor] = line.categoryId; });
    return next;
  });

  const show = (next: TimeRange = range) => void run(async () => {
    setRange(next);
    setHistory([]);
    await load(next);
  });
  /** A new source, kind or ICD; a timeline already shown is loaded again with it. */
  const ask = (change: Partial<Query>) => {
    const next = { ...query, ...change };
    setQuery(next);
    if (view) void run(() => load(range, next));
  };
  const zoomIn = () => view && win && void run(async () => {
    const next = absoluteRange(win.fromUs, win.toUs);
    setHistory([...history, range]);
    setRange(next);
    await load(next);
  });
  const zoomOut = () => view && history.length > 0 && void run(async () => {
    const previous = history[history.length - 1];
    setHistory(history.slice(0, -1));
    setRange(previous);
    await load(previous);
  });

  const create = () => view && win && void run(async () => {
    const body = { name: name.trim(), description, fromUs: win.fromUs, toUs: win.toUs, createdBy: nickname };
    const event = view.source === 'archive'
      ? await api.cutArchiveTimeline({ ...body, sensors: tickedSensors.map((line) => ({ server: serverOfSensor(line.sensor),
        port: line.port, categoryId: categoryFor[line.sensor] })) })
      : await api.cutSensorTimeline({ ...body, sensors: tickedSensors.map((line) => ({ categoryId: line.categoryId!, port: line.port })) });
    setCreated(event);
    setName('');
    setDescription('');
    if (view.source === 'archive') await load(absoluteRange(view.fromUs, view.toUs)); // shows the remembered categories
  }, t('stl.created', { name: name.trim() }));

  const bins = view?.lines[0]?.counts.length ?? BINS;
  const binOf = (e: PointerEvent<HTMLDivElement>) => {
    const rect = graphRef.current!.getBoundingClientRect();
    return binAt((e.clientX - rect.left) / rect.width, bins);
  };
  const down = (e: PointerEvent<HTMLDivElement>) => {
    if (!view) return;
    graphRef.current!.setPointerCapture(e.pointerId);
    const bin = binOf(e);
    setSpan({ fromBin: bin, toBin: bin });
    setDragging(true);
  };
  const move = (e: PointerEvent<HTMLDivElement>) => dragging && span && setSpan({ ...span, toBin: binOf(e) });
  const up = () => setDragging(false);
  const toggle = (sensor: string) => setTicked(ticked.includes(sensor) ? ticked.filter((other) => other !== sensor) : [...ticked, sensor]);

  const messages = view?.kind === 'messages';
  const groups = view ? groupLines(view.lines) : [];
  const max = Math.max(1, ...(view?.lines.flatMap((line) => line.counts) ?? []));
  const selFrom = span ? Math.min(span.fromBin, span.toBin) : 0;
  const selTo = span ? Math.max(span.fromBin, span.toBin) : 0;
  const lineHeight = (count: number, lineMax: number) => Math.max(6, (count / lineMax) * 100);

  return (
    <section className="card">
      <div className="card-title"><h2>{t('stl.title')}</h2></div>
      <p className="small muted" style={{ marginTop: 0 }}>{t('stl.help')}</p>
      <div className="row wrap" style={{ gap: 18, marginBottom: 8 }}>
        {archiveConfigured && (['archive', 'catalog'] as const).map((option) => (
          <label key={option} className={`check-row${query.source === option ? ' ticked' : ''}`}>
            <input type="radio" name="timelineSource" checked={query.source === option} onChange={() => ask({ source: option })} />
            <span className="strong">{t(option === 'archive' ? 'stl.sourceArchive' : 'stl.sourceCatalog')}</span>
          </label>
        ))}
        <div className="segmented" role="group" aria-label={t('stl.kindPackets')}>
          {(['packets', 'messages'] as const).map((option) => (
            <button key={option} type="button" className={`btn sm${query.kind === option ? ' primary' : ' ghost'}`}
              aria-pressed={query.kind === option} onClick={() => ask({ kind: option })}>
              {t(option === 'packets' ? 'stl.kindPackets' : 'stl.kindMessages')}
            </button>
          ))}
        </div>
        <label className="row small" style={{ gap: 6 }}>
          <span className="muted">{t('stl.icd')}</span>
          <select className="select" value={query.icdId} onChange={(e) => ask({ icdId: e.target.value })}>
            <option value="">{t('stl.allIcds')}</option>
            {icds.map((icd) => <option key={icd.id} value={icd.id}>{icd.name}</option>)}
          </select>
        </label>
      </div>
      <div className="row wrap">
        <TimeRangePicker value={range} onChange={(next) => show(next)} disabled={busy} />
        <button className="btn primary" disabled={!resolveRange(range) || busy} onClick={() => show()}>
          <Icon name="search" size={14} />{t('stl.show')}</button>
      </div>
      {query.source === 'archive' && <span className="hint small muted">{t('stl.archiveHelp')}</span>}
      {query.kind === 'messages' && (
        <span className="hint small muted">{t(query.source === 'archive' ? 'stl.messagesHelpArchive' : 'stl.messagesHelp')}</span>
      )}

      {view && (
        <div className="col" style={{ gap: 10, marginTop: 12 }}>
          <div className="row wrap" style={{ gap: 8 }}>
            <span className="small muted mono ltr">{formatUs(view.fromUs)} – {formatUs(view.toUs)}</span>
            <span className="small muted">{t(view.summary.key, view.summary.params)}</span>
            {view.withoutIcd > 0 && (
              <span className="small muted">{t(view.source === 'archive' ? 'stl.withoutIcdArchive' : 'stl.withoutIcd', { n: view.withoutIcd })}</span>
            )}
            <div className="grow" />
            <button className="btn sm" disabled={!win || busy} onClick={zoomIn}><Icon name="search" size={13} />{t('stl.zoomIn')}</button>
            <button className="btn ghost sm" disabled={history.length === 0 || busy} onClick={zoomOut}>{t('stl.zoomOut')}</button>
          </div>
          {view.lines.length === 0 ? <p className="muted small">{t('stl.empty')}</p> : (
            <div className="stl-grid">
              <div className="stl-labels">
                {groups.map((group) => (
                  <div key={group.key} className="stl-group">
                    {messages ? (
                      <label className="check-row small strong ellipsis">
                        <input type="checkbox" checked={ticked.includes(group.key)} onChange={() => toggle(group.key)} />
                        <bdi>{group.label}</bdi>
                      </label>
                    ) : <span className="small strong ellipsis"><bdi>{group.label}</bdi></span>}
                    {group.lines.map((line) => messages ? (
                      <span key={line.key} className="stl-label row small" style={{ gap: 6 }} title={line.label}>
                        <bdi className="ellipsis">{line.label}</bdi>
                        <span className="muted">{formatNumber(line.packets)}</span>
                      </span>
                    ) : (
                      <label key={line.key} className="stl-label check-row small">
                        <input type="checkbox" checked={ticked.includes(line.sensor)} onChange={() => toggle(line.sensor)} />
                        <span className="mono">{line.label}</span>
                        <span className="muted">{formatNumber(line.packets)}</span>
                        {view.source === 'archive' && line.categoryName && <span className="chip tag"><bdi>{line.categoryName}</bdi></span>}
                      </label>
                    ))}
                  </div>
                ))}
              </div>
              <div ref={graphRef} className="stl-graphs" onPointerDown={down} onPointerMove={move} onPointerUp={up}>
                {groups.map((group) => (
                  <div key={group.key} className="stl-group">
                    <span className="small">&nbsp;</span>
                    {group.lines.map((line) => {
                      // message types are scaled per line, so a rare type still shows next to a frequent one
                      const lineMax = messages ? Math.max(1, ...line.counts) : max;
                      return (
                        <svg key={line.key} className={`stl-line${ticked.includes(line.sensor) ? '' : ' off'}`}
                          viewBox={`0 0 ${bins} 100`} preserveAspectRatio="none" aria-label={`${group.label} ${line.label}`}>
                          {line.counts.map((count, i) => count > 0 && (
                            <rect key={i} x={i} width={1} y={100 - lineHeight(count, lineMax)} height={lineHeight(count, lineMax)}>
                              <title>{`${line.label}: ${count}`}</title>
                            </rect>
                          ))}
                        </svg>
                      );
                    })}
                  </div>
                ))}
                {span && (
                  <div className="stl-selection" style={{ left: `${(selFrom / bins) * 100}%`, width: `${((selTo - selFrom + 1) / bins) * 100}%` }} />
                )}
              </div>
            </div>
          )}
          {win ? (
            <div className="col form-panel" style={{ gap: 8 }}>
              <span className="small">
                <span className="strong">{t('stl.window')}</span>{' '}
                <span className="mono ltr">{formatUs(win.fromUs)} – {formatUs(win.toUs)}</span>{' '}
                <span className="muted">({formatDuration(win.toUs - win.fromUs + 1)})</span>
              </span>
              {view.source === 'archive' && tickedSensors.length > 0 && (
                <div className="col" style={{ gap: 6 }}>
                  <span className="small strong">{t('stl.categories')}</span>
                  {tickedSensors.map((line) => (
                    <div key={line.sensor} className="row wrap stl-category-row">
                      <span className="mono small" style={{ minWidth: 150 }}>{line.sensor}</span>
                      <CategorySelect value={categoryFor[line.sensor] ?? ''} onChange={(id) => setCategoryFor({ ...categoryFor, [line.sensor]: id })} />
                    </div>
                  ))}
                  <span className="hint small muted">{t('stl.categoriesHelp')}</span>
                </div>
              )}
              <div className="row wrap">
                <input className="input" placeholder={t('stl.name')} value={name} onChange={(e) => setName(e.target.value)} style={{ minWidth: 220 }} />
                <input className="input grow" placeholder={t('ev.description')} value={description} onChange={(e) => setDescription(e.target.value)} />
                <button className="btn primary" disabled={!name.trim() || tickedSensors.length === 0 || missingCategory || busy} onClick={create}>
                  <Icon name="bolt" size={14} />{t('stl.create', { n: tickedSensors.length })}</button>
              </div>
              <span className="hint small muted">{t(view.source === 'archive' ? 'stl.createHelpArchive' : 'stl.createHelp')}</span>
            </div>
          ) : view.lines.length > 0 && <span className="hint small muted">{t('stl.dragHint')}</span>}
          {created && (
            <p className="small" style={{ margin: 0 }}>
              {t('stl.createdDetail', { name: created.name, n: created.recordIds.length })}{' '}
              <Link to={`/?event=${created.id}`}>{t('ev.open')}</Link>
            </p>
          )}
        </div>
      )}
    </section>
  );
}
