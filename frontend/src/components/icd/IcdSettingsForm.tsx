import { useEffect, useState } from 'react';
import { api } from '../../api/client';
import type { IcdSummary, IcdTree, IcdTreeMessage, IcdTreeNode } from '../../api/types';
import { useI18n } from '../../i18n';
import { useAction } from '../../state/feedback';
import { portValid } from '../../util/target';
import { flatten, opcodeLabel } from '../../util/timefix';

/** Fields that can identify a track: single values. */
const TRACK_ID_KINDS = ['PRIMITIVE', 'ENUM', 'STRING', 'BIT'];

/** The message's own single-value fields (not the header's). */
function trackIdCandidates(message: IcdTreeMessage): IcdTreeNode[] {
  const header = message.fields.filter((node) => node.kind === 'HEADER').map((node) => node.path);
  return flatten(message).map(({ node }) => node)
    .filter((node) => TRACK_ID_KINDS.includes(node.kind) && !header.some((path) => node.path === path || node.path.startsWith(`${path}.`)));
}

/**
 * An ICD's settings: the host and port its records are played to by default, its keep-alive message types
 * (messages that carry no information; a record with only these in an event's time has no relevant data), and the
 * field that identifies a track (a record's track count is the number of its distinct values).
 */
export function IcdSettingsForm({ icd, onSaved }: { icd: IcdSummary; onSaved: () => Promise<void> }) {
  const { t } = useI18n();
  const { run, busy } = useAction();
  const [tree, setTree] = useState<IcdTree | null>(null);
  const [host, setHost] = useState(icd.settings.defaultHost ?? '');
  const [port, setPort] = useState(icd.settings.defaultPort === null ? '' : String(icd.settings.defaultPort));
  const [keepAlive, setKeepAlive] = useState<Set<number>>(new Set(icd.settings.keepAliveOpcodes));
  /** "opcode|path", or '' when tracks are not counted. */
  const [trackField, setTrackField] = useState(icd.settings.trackIdPath !== null && icd.settings.trackOpcode !== null
    ? `${icd.settings.trackOpcode}|${icd.settings.trackIdPath}` : '');

  useEffect(() => {
    void run(async () => setTree(await api.icdTree(icd.id)));
  }, [icd.id, run]);

  const portNumber = port.trim() === '' ? null : Number(port);
  const portOk = portNumber === null || portValid(portNumber);
  const toggle = (opcode: number) => setKeepAlive((current) => {
    const next = new Set(current);
    if (next.has(opcode)) next.delete(opcode);
    else next.add(opcode);
    return next;
  });
  const [trackOpcode, trackIdPath] = trackField ? [Number(trackField.split('|')[0]), trackField.slice(trackField.indexOf('|') + 1)] : [null, null];
  const save = () => run(async () => {
    await api.saveIcdSettings(icd.id, { defaultHost: host.trim() || null, defaultPort: portNumber,
      keepAliveOpcodes: [...keepAlive].sort((a, b) => a - b), trackOpcode, trackIdPath });
    await onSaved();
  }, t('icds.saved', { name: icd.name }));

  return (
    <div className="col form-panel icd-settings">
      <span className="section-title">{t('icds.defaultTarget')}</span>
      <span className="hint small muted">{t('icds.defaultTargetHelp')}</span>
      <div className="row wrap">
        <input className="input grow mono ltr" style={{ minWidth: 160 }} placeholder={t('icds.host')} value={host}
          onChange={(e) => setHost(e.target.value)} />
        <input className={`input mono ltr${portOk ? '' : ' invalid'}`} style={{ width: 110 }} placeholder={t('icds.port')} inputMode="numeric"
          value={port} onChange={(e) => setPort(e.target.value.replace(/[^0-9]/g, ''))} />
      </div>

      <span className="section-title" style={{ marginTop: 8 }}>{t('icds.keepAlive')}</span>
      <span className="hint small muted">{t('icds.keepAliveHelp')}</span>
      <div className="keepalive-list">
        {!tree && <span className="small muted">{t('common.loading')}</span>}
        {tree?.messages.map((message) => (
          <label key={message.opcode} className={`check-row${keepAlive.has(message.opcode) ? ' ticked' : ''}`}>
            <input type="checkbox" checked={keepAlive.has(message.opcode)} onChange={() => toggle(message.opcode)} />
            <bdi className="strong">{message.name}</bdi>
            <span className="small muted mono ltr">{opcodeLabel(message.opcode)}</span>
          </label>
        ))}
      </div>
      <span className="section-title" style={{ marginTop: 8 }}>{t('icds.trackField')}</span>
      <span className="hint small muted">{t('icds.trackFieldHelp')}</span>
      <select className="select" value={trackField} onChange={(e) => setTrackField(e.target.value)} aria-label={t('icds.trackField')}>
        <option value="">{t('icds.noTrackField')}</option>
        {tree?.messages.map((message) => (
          <optgroup key={message.opcode} label={`${message.name} (${opcodeLabel(message.opcode)})`}>
            {trackIdCandidates(message).map((node) => (
              <option key={node.path} value={`${message.opcode}|${node.path}`}>{node.path}</option>
            ))}
          </optgroup>
        ))}
      </select>
      <div className="row">
        <button className="btn primary" disabled={busy || !portOk} onClick={() => void save()}>{t('common.save')}</button>
      </div>
    </div>
  );
}
