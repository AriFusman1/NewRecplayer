import { useMemo, useRef, useState } from 'react';
import { api } from '../../api/client';
import type { IcdConvertResult, IcdSourcesView, IcdSummary } from '../../api/types';
import { useI18n } from '../../i18n';
import { useAction } from '../../state/feedback';
import { badOpcodes, configOf, draftFromSaved, EMPTY_DRAFT, fileToBase64, guessHeader, type IcdDraft } from '../../util/icdSources';
import { formatNumber } from '../../util/time';
import { Icon } from '../common/Icon';
import { ConvertResultPanel, HeaderSection, MessagesSection } from './IcdSourcesSections';

/**
 * ICDs from the GwMessenger sources: upload the sources jar, choose the header class (and its opcode and length fields)
 * and an opcode per message class, Convert (the backend runs the ICD converter on the jar and checks the result), then
 * Save: the ICD is stored like an uploaded one. Starting from a saved ICD fills in its choices, for a new jar version.
 */
export function IcdFromSourcesCard({ icds, reload }: { icds: IcdSummary[]; reload: () => Promise<void> }) {
  const { t } = useI18n();
  const { run, busy } = useAction();
  const fileInput = useRef<HTMLInputElement>(null);
  const [file, setFile] = useState<File | null>(null);
  const [view, setView] = useState<IcdSourcesView | null>(null);
  const [draft, setDraft] = useState<IcdDraft>(EMPTY_DRAFT);
  const [startFrom, setStartFrom] = useState('');
  const [missing, setMissing] = useState<string[]>([]);
  const [result, setResult] = useState<IcdConvertResult | null>(null);

  const classes = useMemo(() => view?.classes.filter((one) => !one.isEnum) ?? [], [view]);
  const bad = badOpcodes(draft.opcodes);
  const messageCount = Object.entries(draft.opcodes).filter(([name, opcode]) => opcode.trim() && name !== draft.headerClass).length;
  const ready = !!draft.id.trim() && !!draft.name.trim() && !!draft.headerClass && !!draft.opcodeField && messageCount > 0 && bad.size === 0;
  const savedIcds = icds.filter((icd) => icd.source === 'JSON');

  const edit = (change: Partial<IcdDraft>) => {
    setDraft({ ...draft, ...change });
    setResult(null);
  };

  const choose = (chosen: File) => void run(async () => {
    const inspected = await api.inspectIcdSources(chosen);
    setFile(chosen);
    setView(inspected);
    setResult(null);
    setMissing([]);
    setStartFrom('');
    setDraft({ ...EMPTY_DRAFT, headerClass: guessHeader(inspected.classes) });
  }).finally(() => { if (fileInput.current) fileInput.current.value = ''; });

  /** A saved ICD's id, name, header and opcodes, for the classes this jar has. */
  const startFromSaved = (icdId: string) => {
    setStartFrom(icdId);
    if (!icdId || !view) return;
    void run(async () => {
      const saved = await api.icdJson(icdId);
      const filled = draftFromSaved(saved, view.classes.map((one) => one.name));
      setDraft(filled.draft);
      setMissing(filled.missing);
      setResult(null);
    });
  };

  const convert = () => file && ready && void run(async () => {
    setResult(await api.convertIcdSources(await fileToBase64(file), configOf(draft)));
  });

  const save = () => result && void run(async () => {
    await api.uploadIcd(result.json);
    await reload();
    setResult(null);
  }, t('icdsrc.saved', { name: result?.name ?? '' }));

  return (
    <section className="card">
      <div className="card-title"><h2>{t('icdsrc.title')}</h2></div>
      <div className="col form-panel">
        <span className="hint small muted">{t('icdsrc.help')}</span>
        <div className="row wrap">
          <input ref={fileInput} type="file" accept=".jar,.zip" hidden
            onChange={(e) => { const chosen = e.target.files?.[0]; if (chosen) choose(chosen); }} />
          <button className="btn primary" disabled={busy} onClick={() => fileInput.current?.click()}>
            <Icon name="upload" />{t('icdsrc.choose')}
          </button>
          {file && view && (
            <span className="small muted">
              <bdi className="mono">{file.name}</bdi> · {t('icdsrc.found', { files: formatNumber(view.javaFiles), classes: formatNumber(classes.length) })}
            </span>
          )}
        </div>
        {view && view.warnings.length > 0 && (
          <details className="small"><summary>{t('icdsrc.parseWarnings', { n: view.warnings.length })}</summary>
            <ul className="icdsrc-list">{view.warnings.map((warning) => <li key={warning} className="mono">{warning}</li>)}</ul>
          </details>
        )}
      </div>

      {view && (
        <div className="col" style={{ gap: 12, marginTop: 12 }}>
          {savedIcds.length > 0 && (
            <label className="row wrap small" style={{ gap: 8 }}>
              <span className="strong">{t('icdsrc.startFrom')}</span>
              <select className="select" value={startFrom} onChange={(e) => startFromSaved(e.target.value)}>
                <option value="">{t('icdsrc.startNew')}</option>
                {savedIcds.map((icd) => <option key={icd.id} value={icd.id}>{icd.name} ({icd.id})</option>)}
              </select>
              <span className="muted">{t('icdsrc.startFromHelp')}</span>
            </label>
          )}
          {missing.length > 0 && <p className="small filter-error" style={{ margin: 0 }}>{t('icdsrc.missing', { classes: missing.join(', ') })}</p>}

          <div className="icdsrc-grid">
            <label className="col small">{t('icdsrc.id')}
              <input className="input mono" value={draft.id} placeholder="gw-messenger-v1" onChange={(e) => edit({ id: e.target.value })} /></label>
            <label className="col small">{t('icdsrc.name')}
              <input className="input" value={draft.name} placeholder="GwMessenger v1" onChange={(e) => edit({ name: e.target.value })} /></label>
            <label className="col small">{t('icdsrc.byteOrder')}
              <select className="select" value={draft.byteOrder} onChange={(e) => edit({ byteOrder: e.target.value as IcdDraft['byteOrder'] })}>
                <option value="BIG_ENDIAN">{t('icdsrc.bigEndian')}</option>
                <option value="LITTLE_ENDIAN">{t('icdsrc.littleEndian')}</option>
              </select></label>
          </div>

          <HeaderSection classes={classes} draft={draft} edit={edit} />
          <MessagesSection classes={classes} draft={draft} edit={edit} messageCount={messageCount} bad={bad} />

          <div className="row wrap">
            <button className="btn primary" disabled={!ready || busy} onClick={convert}><Icon name="bolt" size={14} />{t('icdsrc.convert')}</button>
            {!ready && <span className="small muted">{t('icdsrc.needs')}</span>}
          </div>

          {result && <ConvertResultPanel result={result} busy={busy} onSave={save} />}
        </div>
      )}
    </section>
  );
}
