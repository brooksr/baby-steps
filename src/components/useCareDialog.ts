import { useCallback, useState } from 'react';
import type { CareEvent, CareEventType } from '../domain/types';
import type { UnloggedSleep } from './NightReport';

/**
 * What the add/edit dialog is showing. Every way of opening or closing it
 * replaces all three fields together: an estimated sleep picked off the Nights
 * track, or an entry being edited, must never outlive its own dialog and leak
 * its times into the next new entry — a new entry opens on the current time.
 */
export function useCareDialog() {
  const [type, setType] = useState<CareEventType | null>(null);
  const [editing, setEditing] = useState<CareEvent | null>(null);
  const [preset, setPreset] = useState<UnloggedSleep | null>(null);

  /** A new entry of this type, opening on the current time (or a running timer's start). */
  const open = useCallback((next: CareEventType) => {
    setEditing(null);
    setPreset(null);
    setType(next);
  }, []);

  /** A new sleep opening on an estimated stretch's times. */
  const openPreset = useCallback((sleep: UnloggedSleep) => {
    setEditing(null);
    setPreset(sleep);
    setType('sleep');
  }, []);

  /** An entry already logged, opening on its own times. */
  const edit = useCallback((event: CareEvent) => {
    setPreset(null);
    setType(null);
    setEditing(event);
  }, []);

  const close = useCallback(() => {
    setType(null);
    setEditing(null);
    setPreset(null);
  }, []);

  return { close, edit, editing, open, openPreset, preset, type };
}
