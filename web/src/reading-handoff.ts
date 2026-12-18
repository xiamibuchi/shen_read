import { api } from './api';
import type { Locator } from './types';

export type ManualHandoffPosition = {
  chapter: number;
  offset: number;
  revision: string;
};

export function manualHandoffRequest(bookId: string, position: ManualHandoffPosition, basePosition?: Locator) {
  return {
    id: bookId,
    position: { ...position, basePosition: basePosition ?? null },
  };
}

/** Persist a position for explicit handoff to the phone. Automatic progress uses useWebProgress. */
export function saveManualHandoff(
  bookId: string,
  position: ManualHandoffPosition,
  basePosition?: Locator,
): Promise<Locator> {
  return api<Locator>('library/handoff', manualHandoffRequest(bookId, position, basePosition));
}
