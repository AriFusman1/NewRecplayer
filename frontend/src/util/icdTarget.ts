import type { Category, IcdSummary, Mode, PcapRecord } from '../api/types';

/** The ICD a record's messages follow: its own, else its category's; null when neither has one. */
export function effectiveIcdId(record: Pick<PcapRecord, 'icdId' | 'categoryId'>, categoryById: Map<string, Category>): string | null {
  return record.icdId ?? categoryById.get(record.categoryId)?.icdId ?? null;
}

/**
 * Where a record plays by default according to its ICD's settings, or null when its ICD has no default port.
 * A TCP_CLIENT record only listens on the port, so it gets no host.
 */
export function icdDefaultTarget(record: Pick<PcapRecord, 'icdId' | 'categoryId'>, mode: Mode, categoryById: Map<string, Category>,
  icds: IcdSummary[]): { host: string | null; port: number } | null {
  const icdId = effectiveIcdId(record, categoryById);
  const settings = icdId ? icds.find((icd) => icd.id === icdId)?.settings : undefined;
  if (!settings || settings.defaultPort === null) return null;
  // like initialHost in target.ts (not imported, so the unit tests run on this file alone)
  return { host: mode === 'TCP_CLIENT' ? null : settings.defaultHost ?? '', port: settings.defaultPort };
}
