import { describe, expect, it } from 'vitest';
import { getBabyDay, getBabyNight, getBabyNightsReport, getCurrentNightKey, getRecentNightsRange, shiftNightKey } from './babyNights';
import { readNurseryCamera, type NurseryData } from './nurserySensor';
import type { CareEvent } from './types';

const base = { babyId: 'avery-example', createdAt: '2026-10-01T00:00:00.000Z', syncState: 'synced' as const, updatedAt: '2026-10-01T00:00:00.000Z' };
const at = (local: string) => new Date(local).toISOString();

function feed(startedAt: string, durationMinutes = 20): CareEvent {
  return { ...base, durationMinutes, id: `feed_${startedAt}`, method: 'nursing', startedAt: at(startedAt), type: 'feed' } as CareEvent;
}

function diaper(startedAt: string): CareEvent {
  return { ...base, id: `diaper_${startedAt}`, kind: 'wet', startedAt: at(startedAt), type: 'diaper' } as CareEvent;
}

function sleep(startedAt: string, endedAt?: string): CareEvent {
  return { ...base, endedAt: endedAt ? at(endedAt) : undefined, id: `sleep_${startedAt}`, startedAt: at(startedAt), type: 'sleep' } as CareEvent;
}

function pump(startedAt: string): CareEvent {
  return { ...base, amountOz: 3, id: `pump_${startedAt}`, startedAt: at(startedAt), type: 'pump' } as CareEvent;
}

/** A night shaped like a real one: bedtime logged, then only the feeds and changes. */
const loggedNight: CareEvent[] = [
  sleep('2026-10-12T19:00', '2026-10-12T21:50'),
  diaper('2026-10-12T21:52'),
  feed('2026-10-12T21:55'),
  feed('2026-10-13T01:13'),
  pump('2026-10-13T02:30'),
  feed('2026-10-13T03:08'),
  feed('2026-10-13T05:32'),
  diaper('2026-10-13T05:43')
];

const afternoon = new Date('2026-10-13T15:00');

const nursery: NurseryData = {
  episodes: [
    { endedAt: at('2026-10-13T01:12:30'), label: 'baby_cry', maxScore: 0.9, startedAt: at('2026-10-13T01:12') },
    { endedAt: at('2026-10-13T01:14:10'), label: 'baby_cry', maxScore: 0.8, startedAt: at('2026-10-13T01:14') },
    { endedAt: at('2026-10-13T02:31'), label: 'baby_cry', maxScore: 0.7, startedAt: at('2026-10-13T02:30') },
    { endedAt: at('2026-10-13T04:00:05'), label: 'speech', maxScore: 0.9, startedAt: at('2026-10-13T04:00') }
  ],
  nights: [{ coveragePercent: 98.3, cryEpisodes: 3, nightOf: '2026-10-12', status: 'complete' }]
};

const clock = (iso: string) => {
  const date = new Date(iso);
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`;
};

describe('a nursery camera over the night', () => {
  const motion = (local: string, movements: number, activePercent: number) => ({
    activePercent, crySeconds: 0, endedAt: at(new Date(new Date(local).getTime() + 5 * 60_000).toISOString().slice(0, 16)), inCribMinutes: 5, movements,
    sourceDeviceId: 'cam-1', startedAt: at(local), videoMinutes: 5
  });
  const camera: NurseryData = {
    ...nursery,
    cameraSleeps: [
      // Overlaps the logged bedtime sleep (19:00–21:50): only the rest is offered.
      { endedAt: at('2026-10-12T22:30'), settleMinutes: 12, sourceDeviceId: 'cam-1', startedAt: at('2026-10-12T21:00') },
      { endedAt: at('2026-10-13T01:05'), settleMinutes: null, sourceDeviceId: 'cam-1', startedAt: at('2026-10-12T23:00') }
    ],
    motion: [motion('2026-10-12T23:00', 1, 2), motion('2026-10-12T23:05', 9, 25), motion('2026-10-13T08:00', 4, 5)]
  };

  it('offers what the camera saw as sleeps to log, never counting them as sleep', () => {
    const night = getBabyNight(loggedNight, '2026-10-12', camera, afternoon);
    const plain = getBabyNight(loggedNight, '2026-10-12', nursery, afternoon);

    expect(night.sleepMinutes).toBe(plain.sleepMinutes);
    expect(night.camera?.sleeps.map((s) => [clock(s.startedAt), clock(s.endedAt), s.settleMinutes])).toEqual([['21:00', '22:30', 12], ['23:00', '01:05', null]]);
    expect(night.camera?.sleeps[0].unlogged.map((part) => [clock(part.startedAt), clock(part.endedAt)])).toEqual([['21:50', '22:30']]);
    expect(night.camera?.sleeps[1].unlogged).toHaveLength(1);
  });

  it('sums movement inside the night only, calling a busy interval restless', () => {
    const night = getBabyNight(loggedNight, '2026-10-12', camera, afternoon);

    expect(night.camera).toMatchObject({ inCribMinutes: 10, movements: 10, restlessMinutes: 5, videoMinutes: 10 });
    expect(getBabyDay(loggedNight, '2026-10-12', camera, afternoon).camera).toMatchObject({ movements: 4, sleeps: [] });
    expect(getBabyNight(loggedNight, '2026-10-12', nursery, afternoon).camera).toBeNull();
  });

  it('reads camera rows from the backend, skipping any that is not from a camera', () => {
    const read = readNurseryCamera([
      { data: { endUtc: '2026-10-13T05:00:00Z', settleMs: 600000, source: 'camera_experimental', sourceDeviceId: 'cam-1', startUtc: '2026-10-13T03:00:00Z' }, kind: 'sleep' },
      { data: { endUtc: '2026-10-13T05:00:00Z', source: 'model_experimental', startUtc: '2026-10-13T03:00:00Z' }, kind: 'sleep' },
      { data: { activePercent: 12, cryMs: 4000, endUtc: '2026-10-13T03:05:00Z', inCribMs: 300000, movements: 2, source: 'camera_experimental', sourceDeviceId: 'cam-1', startUtc: '2026-10-13T03:00:00Z', videoMs: 240000 }, kind: 'motion' },
      { data: { endUtc: '2026-10-13T03:04:00Z', label: 'baby_cry', startUtc: '2026-10-13T03:02:00Z' }, kind: 'episode' }
    ]);

    expect(read.cameraSleeps).toEqual([{ endedAt: '2026-10-13T05:00:00.000Z', settleMinutes: 10, sourceDeviceId: 'cam-1', startedAt: '2026-10-13T03:00:00.000Z' }]);
    expect(read.motion).toEqual([{ activePercent: 12, crySeconds: 4, endedAt: '2026-10-13T03:05:00.000Z', inCribMinutes: 5, movements: 2, sourceDeviceId: 'cam-1', startedAt: '2026-10-13T03:00:00.000Z', videoMinutes: 4 }]);
  });
});

describe('a baby’s night', () => {
  it('reads wakes from night care entries and sleep from the stretches between them', () => {
    const night = getBabyNight(loggedNight, '2026-10-12', null, afternoon);

    expect(night.tracked).toBe(true);
    expect(night.inProgress).toBe(false);
    expect(clock(night.bedtime as string)).toBe('19:00');
    // The 21:52 change and 21:55 feed are one wake, which began when the logged sleep ended.
    expect(night.wakes.map((wake) => [clock(wake.startedAt), clock(wake.resumedAt), wake.entries])).toEqual([
      ['21:50', '22:15', 2],
      ['01:13', '01:33', 1],
      ['03:08', '03:28', 1],
      ['05:32', '05:52', 2]
    ]);
    expect(night.wakes[0].items.map((item) => [clock(item.startedAt), item.type])).toEqual([
      ['21:52', 'diaper'],
      ['21:55', 'feed']
    ]);
    // A pump is the parent's, not a wake.
    expect(night.wakes.flatMap((wake) => wake.types)).not.toContain('pump');
    expect(night.sleeps.map((stretch) => [clock(stretch.startedAt), stretch.minutes, stretch.source])).toEqual([
      ['19:00', 170, 'logged'],
      ['22:15', 178, 'estimated'],
      ['01:33', 95, 'estimated'],
      ['03:28', 124, 'estimated'],
      ['05:52', 68, 'estimated']
    ]);
    expect(night.sleepMinutes).toBe(635);
    expect(night.longestStretchMinutes).toBe(178);
    expect(night.estimated).toBe(true);
  });

  it('lays heard crying over the night, cutting estimated sleep but never a wake or a logged sleep', () => {
    const plain = getBabyNight(loggedNight, '2026-10-12', null, afternoon);
    const heard = getBabyNight(loggedNight, '2026-10-12', nursery, afternoon);

    // 01:12 cry trims the stretch before the 01:13 feed; the 02:30 one ends the
    // 01:33 stretch, and the 22 minutes after it settles are too short to be sleep.
    expect(heard.sleeps.map((stretch) => [clock(stretch.startedAt), clock(stretch.endedAt), stretch.source])).toEqual([
      ['19:00', '21:50', 'logged'],
      ['22:15', '01:12', 'estimated'],
      ['01:33', '02:30', 'estimated'],
      ['03:28', '05:32', 'estimated'],
      ['05:52', '07:00', 'estimated']
    ]);
    expect(heard.sleepMinutes).toBe(plain.sleepMinutes - 1 - 38);
    expect(heard.wakes).toHaveLength(plain.wakes.length);
    expect(heard.wakes.map((wake) => wake.heard)).toEqual([false, true, false, false]);
    // Two close episodes are one bout; speech is not crying.
    expect(heard.heard.map((cry) => [clock(cry.startedAt), cry.episodes, cry.withWake])).toEqual([
      ['01:12', 2, true],
      ['02:30', 1, false]
    ]);
    expect(heard.sensor).toEqual({ coveragePercent: 98.3, cryEpisodes: 3 });
  });

  it('leaves logged sleep as written when the sensor heard crying in it', () => {
    const inBed: NurseryData = {
      episodes: [{ endedAt: at('2026-10-12T20:05'), label: 'baby_cry', maxScore: 0.9, startedAt: at('2026-10-12T20:00') }],
      nights: nursery.nights
    };
    const plain = getBabyNight(loggedNight, '2026-10-12', null, afternoon);
    const heard = getBabyNight(loggedNight, '2026-10-12', inBed, afternoon);

    expect(heard.sleeps).toEqual(plain.sleeps);
    expect(heard.heard.map((cry) => [clock(cry.startedAt), cry.withWake])).toEqual([['20:00', false]]);
  });

  it('treats entries at either end of the night as going down and getting up, not wakes', () => {
    const night = getBabyNight([feed('2026-10-12T19:10', 15), feed('2026-10-13T02:00'), feed('2026-10-13T06:45')], '2026-10-12', null, afternoon);

    expect(night.bedtime).toBeNull();
    expect(night.wakes).toHaveLength(1);
    expect(night.edges.map((edge) => clock(edge.startedAt))).toEqual(['19:10', '06:45']);
    expect(night.sleeps.map((stretch) => [clock(stretch.startedAt), stretch.minutes])).toEqual([
      ['19:25', 395],
      ['02:20', 265]
    ]);
  });

  it('reads an evening entry before 9pm as the bedtime routine unless a bedtime was logged', () => {
    const evening = [diaper('2026-10-12T19:30'), feed('2026-10-12T20:10'), feed('2026-10-13T01:00')];
    const unlogged = getBabyNight(evening, '2026-10-12', null, afternoon);

    expect(unlogged.wakes.map((wake) => clock(wake.startedAt))).toEqual(['01:00']);
    expect(unlogged.edges.map((edge) => [clock(edge.startedAt), edge.entries])).toEqual([['19:30', 2]]);
    expect(clock(unlogged.sleeps[0].startedAt)).toBe('20:30');
    // Down at 7, up for a feed at 8: with the bedtime logged, that feed broke the night.
    const logged = getBabyNight(
      [sleep('2026-10-12T19:00', '2026-10-12T20:00'), feed('2026-10-12T20:10'), sleep('2026-10-12T20:45', '2026-10-13T00:50'), feed('2026-10-13T01:00')],
      '2026-10-12',
      null,
      afternoon
    );
    expect(logged.wakes.map((wake) => [clock(wake.startedAt), clock(wake.resumedAt)])).toEqual([
      ['20:00', '20:45'],
      ['00:50', '01:20']
    ]);
  });

  it('joins two wakes with too little between them to count as sleep', () => {
    const night = getBabyNight([feed('2026-10-13T01:00', 15), feed('2026-10-13T01:40', 15)], '2026-10-12', null, afternoon);

    expect(night.wakes.map((wake) => [clock(wake.startedAt), clock(wake.resumedAt), wake.entries])).toEqual([['01:00', '01:55', 2]]);
  });

  it('starts estimated sleep when a timed feed ends, and charges settling after anything else', () => {
    // Asleep by the end of the feed; a change after it, or a feed with no length, still takes settling.
    const night = getBabyNight(
      [feed('2026-10-12T22:00'), feed('2026-10-13T01:00'), diaper('2026-10-13T01:25'), feed('2026-10-13T04:00', 0)],
      '2026-10-12',
      null,
      afternoon
    );

    expect(night.wakes.map((wake) => [clock(wake.startedAt), clock(wake.resumedAt)])).toEqual([
      ['22:00', '22:20'],
      ['01:00', '01:40'],
      ['04:00', '04:15']
    ]);
  });

  it('takes a logged resettle over the settling allowance', () => {
    const night = getBabyNight([feed('2026-10-13T01:00'), sleep('2026-10-13T01:25', '2026-10-13T05:00')], '2026-10-12', null, afternoon);

    expect(clock(night.wakes[0].resumedAt)).toBe('01:25');
    expect(night.sleeps.find((stretch) => clock(stretch.startedAt) === '01:25')?.source).toBe('mixed');
    // Logging it writes only what the sleep entry does not already cover.
    expect(night.sleeps.find((stretch) => clock(stretch.startedAt) === '01:25')?.unlogged.map((part) => [clock(part.startedAt), part.endedAt && clock(part.endedAt)])).toEqual([
      ['05:00', '07:00']
    ]);
  });

  it('runs a night still under way up to now', () => {
    const events = [sleep('2026-10-12T19:30'), feed('2026-10-13T01:00')];
    const night = getBabyNight(events, '2026-10-12', null, new Date('2026-10-13T02:30'));

    expect(night.inProgress).toBe(true);
    expect(clock(night.bedtime as string)).toBe('19:30');
    expect(night.sleeps.map((stretch) => [clock(stretch.startedAt), clock(stretch.endedAt)])).toEqual([
      ['19:30', '01:00'],
      ['01:20', '02:30']
    ]);
    // A sleep still running already covers both.
    expect(night.sleeps.flatMap((stretch) => stretch.unlogged)).toEqual([]);
    // With none, the stretch under way would log as a sleep still running, not one that just ended.
    const unlogged = getBabyNight([feed('2026-10-12T21:00'), feed('2026-10-13T01:00')], '2026-10-12', null, new Date('2026-10-13T02:30'));
    expect(unlogged.sleeps.map((stretch) => stretch.unlogged.map((part) => [clock(part.startedAt), part.endedAt && clock(part.endedAt)]))).toEqual([
      [['19:00', '21:00']],
      [['21:20', '01:00']],
      [['01:20', null]]
    ]);
    // Twenty-five minutes back down is not yet a stretch.
    expect(getBabyNight(events, '2026-10-12', null, new Date('2026-10-13T01:45')).sleeps).toHaveLength(1);
  });

  it('says nothing about a night nobody logged around', () => {
    const night = getBabyNight([], '2026-10-12', nursery, afternoon);

    expect(night.tracked).toBe(false);
    expect(night.sleeps).toEqual([]);
    expect(night.sensor).not.toBeNull();
  });
});

describe('nights over a span', () => {
  it('averages finished, tracked nights only, and counts logged naps by day', () => {
    const events = [
      ...loggedNight,
      sleep('2026-10-12T09:30', '2026-10-12T11:00'),
      sleep('2026-10-12T13:00', '2026-10-12T14:00'),
      feed('2026-10-11T23:00'),
      feed('2026-10-12T03:00'),
      // Tonight is under way, and must not be averaged in.
      feed('2026-10-13T19:30')
    ];
    const now = new Date('2026-10-13T21:00');
    const report = getBabyNightsReport(events, null, getRecentNightsRange(events, 7, now), now);

    expect(report.nights.map((night) => night.dateKey)).toEqual(['2026-10-11', '2026-10-12']);
    expect(report.wakes).toEqual({ average: 3, max: 4, min: 2 });
    expect(report.longestStretchMinutes?.max).toBe(Math.max(...report.nights.map((night) => night.longestStretchMinutes)));
    expect(report.napMinutes).toEqual({ average: 150, max: 150, min: 150 });
    expect(report.napCount).toEqual({ average: 2, max: 2, min: 2 });
    expect(report.napDays).toEqual([{ dateKey: '2026-10-12', minutes: 150, naps: 2 }]);
    expect(report.estimatedNights).toBe(2);
    expect(report.span).toBe(7);
  });

  it('counts a nap only when most of it falls in the day', () => {
    const events = [
      // A night that ran past 7am, and a bedtime just before 7pm: neither is a nap.
      sleep('2026-10-11T22:00', '2026-10-12T07:40'),
      sleep('2026-10-12T18:30', '2026-10-12T23:00'),
      // A midday nap is one.
      sleep('2026-10-12T12:00', '2026-10-12T13:00'),
      feed('2026-10-13T02:00')
    ];
    const now = new Date('2026-10-14T12:00');
    const report = getBabyNightsReport(events, null, { from: '2026-10-12', to: '2026-10-12' }, now);

    expect(report.napDays.map((day) => day.naps)).toEqual([1]);
  });

  it('takes a calendar range, stopping at the last finished night', () => {
    const events = [feed('2026-10-11T23:00'), ...loggedNight];

    expect(getBabyNightsReport(events, null, { from: '2026-10-12', to: '2026-10-20' }, afternoon).nights.map((night) => night.dateKey)).toEqual(['2026-10-12']);
    // An open start begins at the first entry rather than at the dawn of time.
    expect(getBabyNightsReport(events, null, { from: '', to: '' }, afternoon).span).toBe(3);
  });

  it('has no averages without a tracked night', () => {
    const report = getBabyNightsReport([], null, getRecentNightsRange([], 7, afternoon), afternoon);

    expect(report.nights).toEqual([]);
    expect(report.sleepMinutes).toBeNull();
    expect(report.wakes).toBeNull();
  });
});

describe('night keys', () => {
  it('is last night until 7pm, then tonight', () => {
    expect(getCurrentNightKey(new Date('2026-10-13T05:00'))).toBe('2026-10-12');
    expect(getCurrentNightKey(new Date('2026-10-13T18:59'))).toBe('2026-10-12');
    expect(getCurrentNightKey(new Date('2026-10-13T19:00'))).toBe('2026-10-13');
  });

  it('steps by calendar day across a month end', () => {
    expect(shiftNightKey('2026-10-31', 1)).toBe('2026-11-01');
    expect(shiftNightKey('2026-11-01', -1)).toBe('2026-10-31');
  });
});

describe('the day after a night', () => {
  const day = [
    ...loggedNight,
    feed('2026-10-13T08:00'),
    sleep('2026-10-13T09:30', '2026-10-13T11:00'),
    feed('2026-10-13T11:10'),
    feed('2026-10-13T14:00')
  ];

  it('runs from getting up to going down, with logged naps and room to log one', () => {
    const today = getBabyDay(day, '2026-10-12', nursery, afternoon);

    expect(today.dateKey).toBe('2026-10-13');
    expect([clock(today.startedAt), clock(today.endedAt)]).toEqual(['07:00', '19:00']);
    expect(today.inProgress).toBe(true);
    expect(today.naps.map((nap) => [clock(nap.startedAt), nap.minutes, nap.source])).toEqual([['09:30', 90, 'logged']]);
    expect(today.napMinutes).toBe(90);
    // Gaps are offered, never drawn as sleep. 14:35 to now is not yet long enough.
    const openings = (of: typeof today) => of.openings.map((opening) => [clock(opening.startedAt), opening.endedAt && clock(opening.endedAt)]);
    expect(openings(today)).toEqual([
      ['07:00', '08:00'],
      ['08:35', '09:30'],
      ['11:45', '14:00']
    ]);
    // An hour on, it is — and still going, so it would log as a nap still running.
    expect(openings(getBabyDay(day, '2026-10-12', null, new Date('2026-10-13T16:00'))).slice(-1)[0]).toEqual(['14:35', null]);
    expect(today.items.map((item) => clock(item.startedAt))).toEqual(['08:00', '11:10', '14:00']);
  });

  it('has not begun while the night before is still going', () => {
    expect(getBabyDay(day, '2026-10-12', null, new Date('2026-10-13T03:00')).upcoming).toBe(true);
  });
});
