import type { CaptureSummary, Mode, PcapRecord } from '../api/types';
import { endpointSide } from './mode.js';

/** Bars per port graph at most. */
export const MAX_BARS = 60;

/** One port of a record: its packets per bar over the record's range. */
export interface PortSeries {
  port: number;
  packets: number;
  bars: number[];
}

/** Each record port's packets per bar, cut to the record's range and merged down to {@link MAX_BARS} bars. */
export function portSeries(summary: CaptureSummary, record: Pick<PcapRecord, 'ports' | 'startUs' | 'endUs'>, mode: Mode): PortSeries[] {
  const side = endpointSide(mode);
  const binUs = summary.binUs ?? 0;
  const first = binUs > 0 ? Math.max(0, Math.floor((record.startUs - summary.startUs) / binUs)) : 0;
  const last = binUs > 0 ? Math.max(first, Math.floor((record.endUs - summary.startUs) / binUs)) : 0;
  const width = Math.max(1, Math.ceil((last - first + 1) / MAX_BARS));

  return record.ports.map((port) => {
    const endpoint = summary.endpoints.find((candidate) => candidate.protocol === side.protocol && candidate.role === side.role
      && candidate.port === port);
    const bars = new Array<number>(Math.ceil((last - first + 1) / width)).fill(0);
    let packets = 0;

    if (endpoint?.counts && endpoint.binFrom !== undefined) {
      endpoint.counts.forEach((count, i) => {
        const bin = endpoint.binFrom! + i;
        if (bin < first || bin > last) return;
        bars[Math.floor((bin - first) / width)] += count;
        packets += count;
      });
    }
    return { port, packets, bars };
  });
}
