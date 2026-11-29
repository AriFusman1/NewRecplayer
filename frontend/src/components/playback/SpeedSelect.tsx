import { useI18n } from '../../i18n';
import { Icon } from '../common/Icon';

/** Speeds offered: 1 = as recorded. The server accepts 0.1 to 100. */
export const SPEEDS = [1, 2, 5, 10, 20];

/**
 * How fast to play: as recorded (the default, every time the dialog opens) or faster. Faster keeps the order and the
 * relative spacing of the messages; time fixing still writes the real send time.
 */
export function SpeedSelect({ value, onChange }: { value: number; onChange: (speed: number) => void }) {
  const { t } = useI18n();
  return (
    <label className={`speed-select${value !== 1 ? ' fast' : ''}`} title={t('speed.hint')}>
      <Icon name="clock" size={14} />
      <span>{t('speed.label')}</span>
      <select className="select" value={value} onChange={(e) => onChange(Number(e.target.value))}>
        {SPEEDS.map((speed) => <option key={speed} value={speed}>{speed === 1 ? t('speed.normal') : `×${speed}`}</option>)}
      </select>
    </label>
  );
}

/** "×5" next to a replay that is not played as recorded; nothing at normal speed. */
export function SpeedBadge({ speed }: { speed: number | null | undefined }) {
  const { t } = useI18n();
  if (!speed || speed === 1) return null;
  return <span className="badge warn" title={t('speed.badgeHint', { speed })}>×{speed}</span>;
}
