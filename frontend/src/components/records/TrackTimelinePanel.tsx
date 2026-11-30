import { useEffect, useState } from 'react';
import { api } from '../../api/client';
import type { TrackTimeline } from '../../api/types';
import { useI18n } from '../../i18n';
import { useAction } from '../../state/feedback';
import { formatUs } from '../../util/time';

const BINS = 60;

/** Distinct tracks over the record's range, one bar per bin (hover for the time and count); loaded when shown. */
export function TrackTimelinePanel({ recordId }: { recordId: string }) {
  const { t } = useI18n();
  const { run } = useAction();
  const [timeline, setTimeline] = useState<TrackTimeline | null>(null);

  useEffect(() => {
    void run(async () => setTimeline(await api.trackTimeline(recordId, BINS)));
  }, [recordId, run]);

  if (!timeline) return <div className="small muted">{t('common.loading')}</div>;
  const max = Math.max(1, ...timeline.bins.map((bin) => bin.tracks));
  return (
    <div className="col" style={{ gap: 4 }} onClick={(e) => e.stopPropagation()}>
      <div className="small muted">{t('tl.summary', { n: timeline.totalTracks, max })}</div>
      <div className="mini-bars" style={{ direction: 'ltr' }} aria-label={t('tl.title')}>
        {timeline.bins.map((bin) => (
          <span key={bin.startUs} title={t('tl.bin', { time: formatUs(bin.startUs), n: bin.tracks })}
            style={{ height: `${bin.tracks === 0 ? 4 : Math.max(10, (bin.tracks / max) * 100)}%`, opacity: bin.tracks === 0 ? 0.25 : 1 }} />
        ))}
      </div>
    </div>
  );
}
