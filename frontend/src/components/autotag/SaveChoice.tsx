import { useI18n } from '../../i18n';
import type { MatchRanges } from '../../api/types';

export type SaveMode = 'salvo' | 'whole';

export interface SaveChoiceValue {
  mode: SaveMode;
  /** The three settings of "each salvo", as typed (seconds). */
  before: string;
  after: string;
  gap: string;
}

export const DEFAULT_SAVE_CHOICE: SaveChoiceValue = { mode: 'salvo', before: '60', after: '60', gap: '30' };

/** What to send for "each salvo"; null for the whole file. */
export function matchRangesOf(value: SaveChoiceValue): MatchRanges | null {
  if (value.mode !== 'salvo') return null;
  return { beforeSeconds: Number(value.before), afterSeconds: Number(value.after), gapSeconds: Number(value.gap) };
}

/** True when the salvo settings are numbers the server accepts (margins 0-3600, pause above 0 up to 3600). */
export function saveChoiceValid(value: SaveChoiceValue): boolean {
  if (value.mode !== 'salvo') return true;
  const ok = (text: string, min: number) => text.trim() !== '' && Number(text) >= min && Number(text) <= 3600;
  return ok(value.before, 0) && ok(value.after, 0) && ok(value.gap, 0) && Number(value.gap) > 0;
}

/**
 * Auto-tagging, what to save from each matched file: each salvo (a record per stretch where the rules matched, with
 * margins) or the whole file from the first match. A small drawing shows what gets saved.
 */
export function SaveChoice({ value, onChange }: { value: SaveChoiceValue; onChange: (value: SaveChoiceValue) => void }) {
  const { t } = useI18n();
  const set = (patch: Partial<SaveChoiceValue>) => onChange({ ...value, ...patch });
  const number = (key: 'before' | 'after' | 'gap', min: number) => (
    <input className="input save-number" type="number" min={min} max={3600} value={value[key]}
      onChange={(e) => set({ [key]: e.target.value })} />
  );

  return (
    <div className="stack save-choice">
      <span className="small strong">{t('at.cutTitle')}</span>
      <div className="row wrap" style={{ gap: 18 }}>
        {(['salvo', 'whole'] as const).map((mode) => (
          <label key={mode} className={`check-row${value.mode === mode ? ' ticked' : ''}`}>
            <input type="radio" name="saveMode" checked={value.mode === mode} onChange={() => set({ mode })} />
            <span className="strong">{t(mode === 'salvo' ? 'at.cutSalvo' : 'at.cutWhole')}</span>
          </label>
        ))}
      </div>
      <SaveDrawing mode={value.mode} />
      {value.mode === 'salvo' ? (
        <p className="small save-sentence">
          <span className="muted">{t('at.salvoHelp')}</span>
          <br />
          {t('at.salvoStart')} {number('before', 0)} {t('at.salvoBefore')} {number('after', 0)} {t('at.salvoAfter')}
          <br />
          {t('at.salvoPause')} {number('gap', 1)} {t('at.salvoPauseEnd')}
        </p>
      ) : (
        <p className="small muted save-sentence">{t('at.cutWholeHelp')}</p>
      )}
    </div>
  );
}

/** A file with two salvos, and the record(s) the chosen mode saves from it. */
function SaveDrawing({ mode }: { mode: SaveMode }) {
  const { t } = useI18n();
  const salvos = [[70, 120], [190, 225]];
  const saved = mode === 'salvo' ? [[60, 140], [180, 245]] : [[70, 300]];

  return (
    <svg className="save-drawing" viewBox="0 0 320 56" role="img" aria-label={t(mode === 'salvo' ? 'at.cutSalvo' : 'at.cutWhole')}>
      <text x="0" y="16" className="save-drawing-label">{t('at.drawingFile')}</text>
      <line x1="50" y1="12" x2="300" y2="12" className="save-drawing-file" />
      {salvos.map(([from, to]) => <rect key={from} x={from} y="6" width={to - from} height="12" rx="2" className="save-drawing-salvo" />)}
      <text x="0" y="44" className="save-drawing-label">{t('at.drawingSaved')}</text>
      {saved.map(([from, to], i) => (
        <g key={from}>
          <rect x={from} y="32" width={to - from} height="16" rx="3" className="save-drawing-part" />
          <text x={(from + to) / 2} y="44" textAnchor="middle" className="save-drawing-part-label">
            {saved.length > 1 ? t('at.drawingPart', { n: i + 1 }) : t('at.drawingRecord')}
          </text>
        </g>
      ))}
    </svg>
  );
}
