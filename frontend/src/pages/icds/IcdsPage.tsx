import { IcdFromSourcesCard } from '../../components/icd/IcdFromSourcesCard';
import { IcdsCard } from '../../components/icd/IcdsCard';
import { useI18n } from '../../i18n';
import { useIcds } from '../../state/icds';

/** ICDs as their own part of the app: upload, download, delete, and each ICD's default play target and keep-alive types. */
export function IcdsPage() {
  const { t } = useI18n();
  const { icds, reload } = useIcds();
  return (
    <div>
      <div className="page-head">
        <div className="col" style={{ gap: 4 }}>
          <h1>{t('nav.icds')}</h1>
          <span className="small muted">{t('icds.pageHelp')}</span>
        </div>
      </div>
      <div className="narrow-page">
        <div className="stack-lg">
          <IcdsCard icds={icds} reload={reload} />
          <IcdFromSourcesCard icds={icds} reload={reload} />
        </div>
      </div>
    </div>
  );
}
