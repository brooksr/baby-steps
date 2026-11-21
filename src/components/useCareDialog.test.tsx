import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { CareEvent, CreateCareEventInput } from '../domain/types';
import type { UnloggedSleep } from './NightReport';
import { QuickAddDialog } from './QuickAddDialog';
import { useCareDialog } from './useCareDialog';

const PICKED_SLEEP: UnloggedSleep = {
  endedAt: new Date('2026-11-19T23:40').toISOString(),
  startedAt: new Date('2026-11-19T21:05').toISOString()
} as UnloggedSleep;

const LOGGED_FEED = {
  babyId: 'baby',
  createdAt: new Date('2026-11-20T03:10').toISOString(),
  id: 'feed-1',
  method: 'bottle',
  amountOz: 3,
  startedAt: new Date('2026-11-20T03:10').toISOString(),
  type: 'feed',
  updatedAt: new Date('2026-11-20T03:10').toISOString()
} as CareEvent;

// The parent's side of the dialog, as InternalApp wires it.
function Harness({ onSave }: { onSave: (input: CreateCareEventInput) => void }) {
  const dialog = useCareDialog();
  return (
    <>
      <button type="button" onClick={() => dialog.open('sleep')}>New sleep</button>
      <button type="button" onClick={() => dialog.open('feed')}>New feed</button>
      <button type="button" onClick={() => dialog.openPreset(PICKED_SLEEP)}>Pick sleep</button>
      <button type="button" onClick={() => dialog.edit(LOGGED_FEED)}>Edit feed</button>
      <QuickAddDialog activeTimers={{}} editEvent={dialog.editing} eventType={dialog.type} presetTimes={dialog.preset}
        onClose={dialog.close} onSave={async (input) => { onSave(input); dialog.close(); }} onTimerStart={vi.fn()} onTimerStop={vi.fn()} />
    </>
  );
}

function timeInput() {
  return screen.getByLabelText(/^time$/i) as HTMLInputElement;
}

describe('useCareDialog', () => {
  beforeEach(() => {
    localStorage.clear();
    // Only the clock is faked, so user-event's own timers still run.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-11-20T09:15'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  // The reported bug: after logging an estimated sleep off the Nights track, the
  // next new sleep opened on that stretch's times instead of now.
  it('opens a new sleep on the current time after saving a picked one', async () => {
    const user = userEvent.setup();
    const onSave = vi.fn();
    render(<Harness onSave={onSave} />);

    await user.click(screen.getByRole('button', { name: 'Pick sleep' }));
    expect(timeInput().value).toBe('2026-11-19T21:05');
    await user.click(screen.getByRole('button', { name: /save/i }));
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ startedAt: PICKED_SLEEP.startedAt, type: 'sleep' }));

    act(() => { vi.setSystemTime(new Date('2026-11-20T10:42')); });
    await user.click(screen.getByRole('button', { name: 'New sleep' }));
    expect(timeInput().value).toBe('2026-11-20T10:42');
    expect(screen.getByRole('button', { name: /start timer/i })).toBeInTheDocument();
  });

  it('opens an edit on its own time, and the next new entry on now', async () => {
    const user = userEvent.setup();
    render(<Harness onSave={vi.fn()} />);

    await user.click(screen.getByRole('button', { name: 'Edit feed' }));
    expect(timeInput().value).toBe('2026-11-20T03:10');
    await user.click(screen.getByRole('button', { name: /save/i }));

    await user.click(screen.getByRole('button', { name: 'New feed' }));
    expect(timeInput().value).toBe('2026-11-20T09:15');
    expect(screen.getByRole('heading', { name: /add/i })).toBeInTheDocument();
  });
});
