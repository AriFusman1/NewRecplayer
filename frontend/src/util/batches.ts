import type { Mode } from '../api/types';
import { portValid, targetKey, targetValid } from './target.js';

/** A record's target, as the Play together rows hold it. */
export interface BatchTarget {
  mode: Mode;
  host: string | null;
  port: number;
}

/** Which batch the record at `index` plays in (batches of `size`, in order). */
export function batchOf(index: number, size: number): number {
  return Math.floor(index / Math.max(1, size));
}

/** Positions whose complete target repeats inside their batch (records of one batch play at the same time). */
export function duplicatesInBatches(targets: BatchTarget[], size: number): Set<number> {
  const counts = new Map<string, number>();
  const keyAt = (target: BatchTarget, index: number) => `${batchOf(index, size)}|${targetKey(target.mode, target.host, target.port)}`;
  targets.forEach((target, index) => {
    if (!targetValid(target.mode, target.host, target.port)) return;
    counts.set(keyAt(target, index), (counts.get(keyAt(target, index)) ?? 0) + 1);
  });
  const repeated = new Set<number>();
  targets.forEach((target, index) => {
    if (targetValid(target.mode, target.host, target.port) && (counts.get(keyAt(target, index)) ?? 0) > 1) repeated.add(index);
  });
  return repeated;
}

/**
 * Gives every record of a batch its own target: a record whose target is taken earlier in its batch moves to the next
 * port that is free in the batch (the server's "spread ports" does the same). Records stay in their order.
 */
export function spreadPorts<T extends BatchTarget>(targets: T[], size: number): T[] {
  const taken = new Set<string>();
  let batch = -1;
  return targets.map((target, index) => {
    if (batchOf(index, size) !== batch) {
      batch = batchOf(index, size);
      taken.clear();
    }
    let port = target.port;
    while (taken.has(targetKey(target.mode, target.host, port)) && portValid(port + 1)) port++;
    taken.add(targetKey(target.mode, target.host, port));
    return port === target.port ? target : { ...target, port };
  });
}
