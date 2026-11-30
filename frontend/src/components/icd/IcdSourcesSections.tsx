import { useEffect, useMemo, useState } from 'react';
import type { IcdConvertResult, SourceClass } from '../../api/types';
import { useI18n } from '../../i18n';
import type { IcdDraft } from '../../util/icdSources';
import { Icon } from '../common/Icon';

/** The sections of "ICD from GwMessenger sources": the header choices, the message opcodes, and the converted result. */

type Edit = (change: Partial<IcdDraft>) => void;

/** The header class, its opcode and length fields, and whether the length counts the header. */
export function HeaderSection({ classes, draft, edit }: { classes: SourceClass[]; draft: IcdDraft; edit: Edit }) {
  const { t } = useI18n();
  const header = classes.find((one) => one.name === draft.headerClass);
  const fieldOptions = header?.fields.map((field) => <option key={field.name} value={field.name}>{field.name} : {field.type}</option>);

  return (
    <div className="col form-panel" style={{ gap: 8 }}>
      <span className="section-title">{t('icdsrc.header')}</span>
      <div className="icdsrc-grid">
        <label className="col small">{t('icdsrc.headerClass')}
          <select className="select mono" value={draft.headerClass}
            onChange={(e) => edit({ headerClass: e.target.value, opcodeField: '', lengthField: '' })}>
            <option value="">—</option>
            {classes.map((one) => <option key={one.name} value={one.name}>{one.name}{one.binaryData ? '' : ` (${t('icdsrc.notBinary')})`}</option>)}
          </select></label>
        <label className="col small">{t('icdsrc.opcodeField')}
          <select className="select mono" value={draft.opcodeField} disabled={!header} onChange={(e) => edit({ opcodeField: e.target.value })}>
            <option value="">—</option>
            {fieldOptions}
          </select></label>
        <label className="col small">{t('icdsrc.lengthField')}
          <select className="select mono" value={draft.lengthField} disabled={!header} onChange={(e) => edit({ lengthField: e.target.value })}>
            <option value="">{t('icdsrc.noLength')}</option>
            {fieldOptions}
          </select></label>
      </div>
      <label className="check-row small">
        <input type="checkbox" checked={draft.lengthIncludesHeader} disabled={!draft.lengthField}
          onChange={(e) => edit({ lengthIncludesHeader: e.target.checked })} />
        <span>{t('icdsrc.lengthIncludesHeader')}</span>
      </label>
    </div>
  );
}

/** An opcode box per class (filtered by name, @BinaryData only by default); `bad` marks invalid or repeated opcodes. */
export function MessagesSection({ classes, draft, edit, messageCount, bad }: {
  classes: SourceClass[]; draft: IcdDraft; edit: Edit; messageCount: number; bad: Set<string>;
}) {
  const { t } = useI18n();
  const [filter, setFilter] = useState('');
  const [binaryOnly, setBinaryOnly] = useState(true);
  const opcodeOf = (className: string) => draft.opcodes[className] ?? '';
  const shown = classes.filter((one) => one.name !== draft.headerClass)
    .filter((one) => !binaryOnly || one.binaryData || opcodeOf(one.name).trim())
    .filter((one) => one.name.toLowerCase().includes(filter.trim().toLowerCase()));

  return (
    <div className="col form-panel" style={{ gap: 8 }}>
      <div className="row wrap" style={{ gap: 10 }}>
        <span className="section-title">{t('icdsrc.messages', { n: messageCount })}</span>
        <div className="grow" />
        <input className="input" style={{ maxWidth: 220 }} placeholder={t('icdsrc.filter')} value={filter} onChange={(e) => setFilter(e.target.value)} />
        <label className="check-row small"><input type="checkbox" checked={binaryOnly} onChange={(e) => setBinaryOnly(e.target.checked)} />
          <span>{t('icdsrc.binaryOnly')}</span></label>
      </div>
      <span className="hint small muted">{t('icdsrc.messagesHelp')}</span>
      <div className="icdsrc-table">
        {shown.map((one) => (
          <div key={one.name} className={`icdsrc-row${opcodeOf(one.name).trim() ? ' on' : ''}`}>
            <input className={`input mono icdsrc-opcode${bad.has(one.name) ? ' invalid' : ''}`} placeholder="0x01"
              aria-label={t('icdsrc.opcodeOf', { name: one.name })} value={opcodeOf(one.name)}
              onChange={(e) => edit({ opcodes: { ...draft.opcodes, [one.name]: e.target.value } })} />
            <span className="col" style={{ gap: 0, minWidth: 0 }}>
              <span className="mono strong ellipsis">{one.name}</span>
              {one.description && <span className="small muted ellipsis" title={one.description}>{one.description}</span>}
            </span>
            <span className="small muted">{t('icdsrc.fields', { n: one.fields.filter((field) => field.ordinal !== null).length })}</span>
          </div>
        ))}
        {shown.length === 0 && <span className="small muted">{t('icdsrc.noClasses')}</span>}
      </div>
      {bad.size > 0 && <span className="small filter-error">{t('icdsrc.badOpcodes', { classes: [...bad].join(', ') })}</span>}
    </div>
  );
}

/** The converted ICD: its problems (saving waits until there are none), the converter's notes, Save and Download. */
export function ConvertResultPanel({ result, busy, onSave }: { result: IcdConvertResult; busy: boolean; onSave: () => void }) {
  const { t } = useI18n();
  const downloadUrl = useMemo(() => URL.createObjectURL(new Blob([result.json], { type: 'application/json' })), [result]);
  useEffect(() => () => URL.revokeObjectURL(downloadUrl), [downloadUrl]);

  return (
    <div className="col form-panel" style={{ gap: 8 }}>
      <span className="strong">{t('icdsrc.result', { name: result.name, n: result.messageCount })}</span>
      {result.replaces && <span className="small muted">{t('icdsrc.replaces', { id: result.id })}</span>}
      {result.problems.length > 0 && (
        <div className="col small" style={{ gap: 2 }}>
          <span className="filter-error">{t('icdsrc.problems', { n: result.problems.length })}</span>
          <ul className="icdsrc-list">{result.problems.map((problem) => <li key={problem.path + problem.message} className="mono">{problem.path}: {problem.message}</li>)}</ul>
        </div>
      )}
      {result.warnings.length > 0 && (
        <details className="small" open={result.warnings.length <= 5}><summary>{t('icdsrc.warnings', { n: result.warnings.length })}</summary>
          <ul className="icdsrc-list">{result.warnings.map((warning) => <li key={warning} className="mono">{warning}</li>)}</ul>
        </details>
      )}
      <div className="row wrap">
        <button className="btn primary" disabled={result.problems.length > 0 || busy} onClick={onSave}>
          <Icon name="check" size={14} />{t(result.replaces ? 'icdsrc.saveReplace' : 'icdsrc.save')}</button>
        <a className="btn ghost" href={downloadUrl} download={`${result.id}.icd.json`}><Icon name="download" />{t('icdsrc.download')}</a>
      </div>
    </div>
  );
}
