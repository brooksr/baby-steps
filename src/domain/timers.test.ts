import { beforeEach, describe, expect, it } from 'vitest';
import { loadActiveTimers, saveActiveTimers, timersAfterSave } from './timers';

const STORAGE_KEY = 'babysteps-timers';

describe('active timers', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  // Twins can each be nursing, so a running timer belongs to a child.
  it("keeps each child's timers to themselves", () => {
    saveActiveTimers('avery-example', { feed: { startedAt: '2026-09-02T12:00:00.000Z' } });
    saveActiveTimers('riley-example', { sleep: { startedAt: '2026-09-02T13:00:00.000Z' } });

    expect(loadActiveTimers('avery-example')).toEqual({ feed: { startedAt: '2026-09-02T12:00:00.000Z' } });
    expect(loadActiveTimers('riley-example')).toEqual({ sleep: { startedAt: '2026-09-02T13:00:00.000Z' } });
  });

  it('forgets a child with nothing running', () => {
    saveActiveTimers('avery-example', { feed: { startedAt: '2026-09-02T12:00:00.000Z' } });
    saveActiveTimers('avery-example', {});

    expect(loadActiveTimers('avery-example')).toEqual({});
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}')).toEqual({});
  });

  // A device upgrading mid-feed had one flat map for the one baby it tracked.
  it('hands a pre-multi-child timer to the child that asks, then stores it nested', () => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify({ feed: { startedAt: '2026-09-02T12:00:00.000Z' } }));

    expect(loadActiveTimers('avery-example')).toEqual({ feed: { startedAt: '2026-09-02T12:00:00.000Z' } });

    saveActiveTimers('avery-example', { feed: { startedAt: '2026-09-02T12:00:00.000Z' } });

    expect(JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}')).toEqual({
      'avery-example': { feed: { startedAt: '2026-09-02T12:00:00.000Z' } }
    });
  });

  // Retired keys (breastfeed/bottle) must not stick around with nothing able
  // to stop them.
  it('drops timer types the app no longer has', () => {
    localStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({ 'avery-example': { breastfeed: { startedAt: '2026-09-02T12:00:00.000Z' }, feed: { startedAt: '2026-09-02T12:30:00.000Z' } } })
    );

    expect(loadActiveTimers('avery-example')).toEqual({ feed: { startedAt: '2026-09-02T12:30:00.000Z' } });
  });
});

describe('timersAfterSave', () => {
  const running = { feed: { startedAt: '2026-09-02T12:00:00.000Z' }, sleep: { startedAt: '2026-09-02T11:00:00.000Z' } };

  // Left running, the next feed would open on this old start instead of now.
  it('ends the timer of a new entry saved over it', () => {
    expect(timersAfterSave(running, 'feed', false)).toEqual({ sleep: running.sleep });
  });

  it('leaves timers alone for an edit or an untimed entry', () => {
    expect(timersAfterSave(running, 'feed', true)).toBe(running);
    expect(timersAfterSave(running, 'diaper', false)).toBe(running);
    expect(timersAfterSave({}, 'feed', false)).toEqual({});
  });
});
