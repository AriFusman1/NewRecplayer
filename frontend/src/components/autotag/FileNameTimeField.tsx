import { useI18n } from '../../i18n';

/**
 * How capture times are written in archive file names (for example yyyy-MM-dd_HH-mm-ss): files are then selected by
 * that time instead of S3 LastModified, which is when the file was written. Empty = LastModified.
 */
export function FileNameTimeField({ value, onChange, zone }: { value: string; onChange: (value: string) => void; zone: string }) {
  const { t } = useI18n();
  return (
    <label className="col small" style={{ gap: 4 }}>
      <span>{t('fnt.label')}</span>
      <input className="input mono ltr" style={{ maxWidth: 260 }} value={value} placeholder="yyyy-MM-dd_HH-mm-ss"
        onChange={(e) => onChange(e.target.value)} />
      <span className="hint muted">{t('fnt.help', { zone })}</span>
    </label>
  );
}
