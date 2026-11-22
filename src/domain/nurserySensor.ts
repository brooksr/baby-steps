/**
 * The nursery sensor phone's tabs on the family sheet, and the slice of them
 * the app reads back. The phone (`oneplus` project) writes these through the
 * Pi's `POST /api/nursery`; the server's parser and this reader share the one
 * column list below, so the two cannot drift apart.
 *
 * Everything here is an experimental sensor measurement, never a care record:
 * a "cry" is a model's guess at what a microphone heard, and how much it hears
 * depends on where the phone was left. A nursery camera (the `motion` and
 * `sleep` kinds) adds what it saw — movement and a likely sleep — under the
 * same rule: the app offers it as a suggestion to log, never as an entry.
 */
export const NURSERY_SCHEMAS = {
  night: {
    columns: ['sourceDeviceId', 'nightOf', 'timezone', 'windowStartUtc', 'windowEndUtc', 'status', 'observedThroughUtc', 'expectedMs', 'capturedMs', 'validMs', 'coveragePercent', 'sessions', 'soundLevelDbfs', 'peakDbfs', 'cryEpisodes', 'cryMs', 'longestCryMs', 'speechEpisodes', 'speechMs', 'snoringEpisodes', 'snoringMs', 'coughEpisodes', 'ambientNoiseMs'],
    tab: 'Nursery Nightly Summaries'
  },
  episode: {
    columns: ['sourceDeviceId', 'sessionId', 'episodeId', 'label', 'startUtc', 'endUtc', 'durationMs', 'maxScore', 'source'],
    tab: 'Nursery Sound Episodes'
  },
  interval: {
    columns: ['sourceDeviceId', 'sessionId', 'startUtc', 'endUtc', 'durationMs', 'validMs', 'coveragePercent', 'soundLevelDbfs', 'peakDbfs', 'clippedWindows'],
    tab: 'Nursery Sound Levels'
  },
  session: {
    columns: ['sourceDeviceId', 'sessionId', 'startUtc', 'endUtc', 'status', 'elapsedMs', 'validMs', 'coveragePercent', 'capturedMs', 'silencedMs', 'observedThroughUtc', 'soundLevelDbfs', 'peakDbfs', 'error', 'model', 'modelSha256', 'modelError', 'modelStatus', 'predictions', 'droppedWindows', 'meanInferenceMs', 'maxInferenceMs', 'appVersion', 'timezone', 'sleepState', 'movementState'],
    tab: 'Nursery Sessions'
  },
  /**
   * Camera sensors only (`source: camera_experimental`): a nursery camera's
   * analyzer can see the crib, so unlike the sound-only phone it may report
   * movement and a sleep it detected. Still a sensor's guess — shown as a
   * suggestion to log, never written as an Event. No sheet tab: the Sheets
   * store is retired, these live only in the internal backend.
   */
  motion: {
    columns: ['sourceDeviceId', 'startUtc', 'endUtc', 'durationMs', 'videoMs', 'inCribMs', 'movements', 'activePercent', 'cryMs', 'source'],
    tab: 'Nursery Camera Motion'
  },
  sleep: {
    columns: ['sourceDeviceId', 'sleepId', 'startUtc', 'endUtc', 'durationMs', 'settleMs', 'source'],
    tab: 'Nursery Camera Sleeps'
  }
} as const;

/** Camera records carry this source; it is what lets them claim sight. */
export const CAMERA_SOURCE = 'camera_experimental';

/** One night's capture on one phone: how much of it was heard, and what. */
export interface NurseryNightSummary {
  /** The evening the night started — the phone's noon-to-noon `nightOf`. */
  nightOf: string;
  coveragePercent: number;
  cryEpisodes: number;
  /** `complete` once the night's noon has passed. */
  status: string;
}

export interface NurserySoundEpisode {
  label: string;
  startedAt: string;
  endedAt: string;
  maxScore: number;
}

/** A sleep a nursery camera saw: from settling still to waking. A suggestion only. */
export interface NurseryCameraSleep {
  sourceDeviceId: string;
  startedAt: string;
  endedAt: string;
  /** How long settling took before the still stretch began, when the camera saw it. */
  settleMinutes: number | null;
}

/** One camera interval (5 minutes) of movement in the crib. */
export interface NurseryMotion {
  sourceDeviceId: string;
  startedAt: string;
  endedAt: string;
  /** Minutes the video could be judged (light enough, not paused). */
  videoMinutes: number;
  inCribMinutes: number;
  movements: number;
  /** Share of analysed frames with movement, 0–100. */
  activePercent: number;
  crySeconds: number;
}

export interface NurseryData {
  nights: NurseryNightSummary[];
  episodes: NurserySoundEpisode[];
  /** Camera layers; absent when no camera has reported (or from the old sheet store). */
  cameraSleeps?: NurseryCameraSleep[];
  motion?: NurseryMotion[];
}

/** The two tabs the night report reads; levels and sessions stay on the sheet. */
export const NURSERY_READ_TABS = [NURSERY_SCHEMAS.night.tab, NURSERY_SCHEMAS.episode.tab];

/** Rows as records keyed by the tab's own header (row 1), so a moved column still reads. */
function records(values: unknown[][]) {
  const [header = [], ...rows] = values;
  const names = header.map((cell) => String(cell ?? ''));

  return rows.map((row) => Object.fromEntries(names.map((name, index) => [name, row[index]])) as Record<string, unknown>);
}

const isoOf = (value: unknown) => (typeof value === 'string' && Number.isFinite(Date.parse(value)) ? new Date(value).toISOString() : null);
const numberOf = (value: unknown) => (typeof value === 'number' && Number.isFinite(value) ? value : Number(value) || 0);

/**
 * Reads the nightly-summary and episode tabs back out of a `values:batchGet`.
 * A row that does not parse is skipped rather than failing the read: this is a
 * report's extra, and one odd row must not take the rest of it away.
 */
export function readNurseryValues(nightValues: unknown[][], episodeValues: unknown[][]): NurseryData {
  const nights = records(nightValues).flatMap((row): NurseryNightSummary[] => {
    const nightOf = String(row.nightOf ?? '');

    return /^\d{4}-\d{2}-\d{2}$/.test(nightOf)
      ? [{ coveragePercent: numberOf(row.coveragePercent), cryEpisodes: numberOf(row.cryEpisodes), nightOf, status: String(row.status ?? '') }]
      : [];
  });
  const episodes = records(episodeValues).flatMap((row): NurserySoundEpisode[] => {
    const startedAt = isoOf(row.startUtc);
    const endedAt = isoOf(row.endUtc);

    return startedAt && endedAt && typeof row.label === 'string'
      ? [{ endedAt, label: row.label, maxScore: numberOf(row.maxScore), startedAt }]
      : [];
  });

  return { episodes, nights };
}

/**
 * The internal backend's camera rows, already keyed objects (no sheet header).
 * Like the sheet reader, a row that does not parse is skipped.
 */
export function readNurseryCamera(rows: Array<{ kind: string; data: Record<string, unknown> }>): Pick<NurseryData, 'cameraSleeps' | 'motion'> {
  const cameraSleeps = rows.flatMap(({ data, kind }): NurseryCameraSleep[] => {
    const startedAt = isoOf(data.startUtc);
    const endedAt = isoOf(data.endUtc);

    return kind === 'sleep' && data.source === CAMERA_SOURCE && startedAt && endedAt && endedAt > startedAt
      ? [{ endedAt, settleMinutes: typeof data.settleMs === 'number' ? Math.round(data.settleMs / 60_000) : null, sourceDeviceId: String(data.sourceDeviceId ?? ''), startedAt }]
      : [];
  });
  const motion = rows.flatMap(({ data, kind }): NurseryMotion[] => {
    const startedAt = isoOf(data.startUtc);
    const endedAt = isoOf(data.endUtc);

    return kind === 'motion' && data.source === CAMERA_SOURCE && startedAt && endedAt
      ? [{
          activePercent: numberOf(data.activePercent),
          crySeconds: Math.round(numberOf(data.cryMs) / 1000),
          endedAt,
          inCribMinutes: numberOf(data.inCribMs) / 60_000,
          movements: numberOf(data.movements),
          sourceDeviceId: String(data.sourceDeviceId ?? ''),
          startedAt,
          videoMinutes: numberOf(data.videoMs) / 60_000
        }]
      : [];
  });
  const byStart = (a: { startedAt: string }, b: { startedAt: string }) => a.startedAt.localeCompare(b.startedAt);

  return { cameraSleeps: cameraSleeps.sort(byStart), motion: motion.sort(byStart) };
}
