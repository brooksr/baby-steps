# AGENTS.md

Guidance for AI agents (and humans) working in the BabySteps repo.

## What this app is

BabySteps is an offline-first PWA for shared baby-care tracking (children and
the parents doing the tracking). React
18 + TypeScript + Vite, with a hybrid local (Dexie/IndexedDB) + Google Sheets
store. The legacy deployment has no data backend — its two helpers run on the Raspberry
Pi and hold no data: the stateless token broker for one-time sign-in (see
"One-time sign-in on the Pi") and the events API that lets voice assistants
log an entry (see "Logging from outside the app"). The optional internal
account/SQLite server is stateful and deploys separately; see the section below.

## Optional internal backend

Read [docs/INTERNAL_BACKEND.md](docs/INTERNAL_BACKEND.md) and the
[deployment runbook](deployment/internal/README.md) before auth/SQLite/cutover work.
The legacy build remains default; `VITE_INTERNAL_API=/api/v1` selects the internal
PWA and `npm run build:internal` builds its separate Node 24 server/tools.
Internal ids are independent of emails/sheets. Never apply `getAccess`'s offline
full-view fallback on the server. Recheck live membership inside each transaction;
keep caregiver/watch/nursery responses and capabilities scoped server-side.
Store contracts live in `src/storage/contracts.ts`, without Node or Dexie imports.
Applied SQL migrations are immutable; append and test populated upgrades. Preserve
archiving, expected revisions, idempotent receipts, tombstones and related birth
profile changes. APIs must bypass the service worker. Account/family/host-scoped
outboxes must never be sent under a different login.

Always run ordinary web checks plus `npm run build:internal`, `npm run test:internal`
and `npm run test:e2e` for this path. Android changes also need all three modules'
unit tests/lint and phone/watch APKs. The shared Keystore instrumentation test must
run only on a test emulator/device. Do not use household connected-test targets.
Live enrollment, Sheets cutover and Pi/rpi-updater adoption are rollout gates,
not implied by passing local tests; document their actual status accurately.

## Monorepo workflow

The phone and Pixel Watch now live in `android/` (one Gradle build, `:app` and
`:wear`). Read [docs/MONOREPO.md](docs/MONOREPO.md) before cross-platform work
and [docs/BABYSTEPS_APP.md](docs/BABYSTEPS_APP.md) for the Kotlin port map,
API contract, offline writes and next priorities. Historical `oneplus` code was
imported at `c60348b`; make new changes here, not in that sibling repo.

- Keep root web/Pi paths and deployment contracts stable.
- Android builds/tests use canonical `src/data/reference/*.csv`; do not restore
  copies under Android assets. Fonts/icons remain platform-specific assets.
- Port changed domain rules and matching regression cases to Kotlin in the same
  change, or explicitly document a deliberate parity gap.
- Preserve application ids, storage keys and client-generated operation ids.
  Old installed clients must keep working across Pi deployments.
- Run `npm run android:test`, `npm run android:lint`, `npm run android:build`
  for Android or shared-reference changes; `npm run test:receiver` for the legacy
  receiver. Always run the web checks below too. API changes also need
  `npm run build:server`.
- Device installs restart the app; connected tests may erase data. Use an
  emulator/test device and export real nights before connected tests.
- Kotlin Multiplatform/browser migration is future work with explicit parity
  gates in the plan; do not replace the PWA as incidental Android cleanup.

## Commands

```bash
npm run dev      # local dev server (host 0.0.0.0)
npm run build    # tsc -b && vite build  — must pass before shipping
npm run lint     # eslint .
npm test         # vitest run
npm run build:server  # the Pi's events API → dist-server/events-api.mjs
```

Always run `npm run lint`, `npm test`, and `npm run build` before considering a
change done.

## Layout & conventions

- `src/domain/` — pure logic + data (no React). Co-located `*.test.ts`.
  - `domain/types.ts` — the `CareEvent` union is the core data model. Adding a
    new tracked thing usually starts here with a new event variant.
  - `domain/legacyEvents.ts` — reads rows written under an older schema. Nursing
    (`breastfeed`) and `bottle` are one `feed` event now (with `method`, and
    optional `durationMinutes`/`amountOz`); old rows still live in the shared
    sheet and in IndexedDB, so both stores migrate on read rather than rewriting
    history. Retire a variant the same way — never mutate stored rows in place.
  - `domain/dates.ts`, `domain/summary.ts`, `domain/firstYear.ts` — derived stats.
    Per-day averages go through `getDayMetricStats`, which counts today as the
    fraction of it that has elapsed (`getDayFraction`) rather than as a whole day
    — otherwise every average sags all morning. That fraction is floored at a
    quarter day so a 00:30 entry can't be extrapolated into a wild rate, min/max
    skip the day in progress while any finished day exists, and a *level* like
    `weightOz` is averaged plainly, since it is not a per-day rate.
  - `domain/diapers.ts` — feed → diaper lags (mean plus the quickest/slowest of
    them) and the next-change prediction.
  - `domain/diaperDetails.ts` — stool color and poop size as fields: resolves a
    stored value to a `stool-colors.csv` id, and reads both out of a note for
    rows logged before either field existed.
  - `domain/feedClock.ts` — when feeds happen across the day and how long they
    run at each of those times, in bands of 1, 2, or 3 hours.
  - `domain/feedOrder.ts` — the same day read by feed *order* instead: the
    average clock time of the first feed of the day, the second, and so on,
    over a feeding day that runs 5am to 5am and only over days whose feed count
    was an ordinary one.
  - `domain/cadence.ts` — gentle feed/bath rhythm nudges.
  - `domain/cryContext.ts` — what the log says around a bout of heard crying
    (see "Night & Day"), and the Mood entry marking one becomes.
  - `domain/whatToExpect.ts` — picks the Home "What to expect" copy for one
    profile at one moment: the pregnancy by gestational week before the birth,
    the day/week/month window after it.
  - `domain/growth/` — WHO standards data (boys and girls) + assessment logic.
  - `domain/csv.ts`, `domain/reference.ts` — CSV parsing + typed reference-data accessors.
  - `domain/dateRange.ts` — the inclusive local-day span behind the Log and
    Reports date filters, plus its presets. An empty end is open, so `ALL_TIME`
    needs no separate "filter off" flag, and a reversed pair is read as the span
    meant rather than as nothing.
  - `domain/checkup.ts` — the span since the last growth measurement, behind the
    Reports "Check-Up" period.
  - `domain/download.ts` — client-side file download helper.
  - `domain/emergency.ts` — the Care → Emergency first-aid guides, split at
    the first birthday (see "Care tabs & Emergency").
- `src/data/reference/*.csv` — **single source of truth** for reference data.
  Imported as raw text via `?raw` in `src/data/referenceSheets.ts` (bundled, so
  it works offline). Surfaced on the Learn page. Do NOT duplicate into `public/`.
- `src/components/MiniChart.tsx` — the bar chart shared by the baby and parent
  reports; `chartFormat.ts` holds its pure formatters so the component file
  exports a component and nothing else. Its tracks are `minmax(0, 1fr)` with the
  gap tightening as columns multiply — a per-column pixel floor plus gaps is
  wider than the card once a period runs to months, and the bars spill out of it.
- Event lists must be newest first regardless of API/import row order. `Timeline`
  sorts with `sortEventsDescending`; any list that slices or paginates must sort
  **before** that slice too (Home and Log). Android already sorts profile events
  in `care/model/Model.kt` before its Home/Log views.
- Mobile charts take one full content column. Keep reference details expandable
  without discarding the underlying guidance, age basis, ranges or safety copy.
  Web presentation changes need not change Kotlin calculations; native styling
  remains independent, with the shared domain behavior kept in parity.
- `src/components/` — React views. `App.tsx` owns the tab router + store wiring.
  `DateRangeFilter` is shared by the Log and by the Reports "Custom" period.
- `src/server/` — the Pi's events API (Node, bundled by `build:server`).
- `src/storage/` — local, Google Sheets, and hybrid stores. New event fields
  must be persisted here (see `googleSheetsStore.ts` column mapping).
  - `store.snapshot()` reads profile + events together. On the sheets store
    that's a single `values:batchGet`, so the two halves can never come from
    different versions of the sheet — this is the read every path should use.
    **Reads must not write.** `initialize()` seeds the Profile row only when the
    sheet has none; rewriting it on every read would clobber an edit another
    device made in between.
- Style: object keys and array entries are alphabetized; CSS is one big
  `styles.css` using CSS variables (`--font-body` Quicksand, `--font-display`
  Fraunces). Keep edits matching the surrounding idiom.

### Sheets values: RAW in, coerce out

Writes use `valueInputOption=RAW`. **Do not change this to `USER_ENTERED`.**
USER_ENTERED lets Sheets *interpret* what we send: a bare `2026-08-15` becomes a
date cell, and reading it back with `UNFORMATTED_VALUE` returns a serial number
instead of the string — which is exactly how the profile birth date stopped
surviving a round trip (and `dueDate` hid the same bug behind its default).
RAW also keeps a note beginning with `=` as text rather than a formula.

Rows written before the switch still hold serials, so `optionalDateString()`
converts a numeric cell back to a date string on read (Sheets epoch is
1899-12-30). Every date-ish column goes through it — never plain
`optionalString` — and we migrate on read rather than rewriting history.

### Archive, never delete

**There is no way to delete a person, and there must not be one.** A family may
be setting a profile aside for the saddest of reasons, so `archiveProfile` only
stamps `archivedAt` on the row: the profile keeps every field, every entry stays
exactly where it is, and `restoreProfile` clears the stamp. The Sheets store used
to blank the row; it no longer touches anything but that one column.

- Archived people leave the switcher (`getActiveProfiles`) and are listed under
  "Archived" in Settings with a **Bring back** control. `pickProfile` and
  `resolveProfile` never land on an archived profile by default, so a device
  holding that stored choice opens on someone still being tracked.
- The control is an archive box, not a trash can, and its armed state is styled
  in the ordinary blue rather than `--danger`. Nothing here is a destructive
  action, so nothing here should look like one.
- Copy across the app follows the same rule: "archived", "kept", "bring back" —
  never "delete" or "remove" about a person. The newborn check says "Below range"
  rather than "Below expected" for the same reason: these are reference bands,
  not expectations someone has failed. Clinical meaning stays intact — do not
  soften a reference range into vagueness.
- The six-week card asks a parent to put the baby down somewhere safe and step
  away. It used to open with "never shake a baby". The safety point is identical
  and the instruction is the same; naming the worst thing a frightened parent
  could do at 3am is not what makes them put the baby down. A test keeps the
  phrasing out.

### Who signed in: parents and caregivers

A **caregiver** (`kind: 'caregiver'`) is a sign-in for someone minding the
children, such as a grandparent or a sitter. It is not a tracked person: it has
no entries of its own, it is never in the switcher (`getActiveProfiles` leaves it
out, and `pickProfile`/`resolveProfile` never land on one), and its id is what
its entries carry as `caregiverId`. Settings → Family adds one, with a name, a
Google account and a phone number, and archives it like anyone else.

- Parents and caregivers carry an `email` (the last profile column). The OAuth
  scope includes `userinfo.email`, and `fetchGoogleEmail()` asks Google who
  signed in, caching the answer under `babysteps.google.email` so the right view
  opens offline. Adding that scope makes a device that had already granted
  access consent one more time.
- `domain/access.ts` `getAccess(profiles, email)` decides the view. A parent's
  email gets the full app, a caregiver's gets the caregiver view, and **any other
  email gets `none` — nothing of the family at all**, however much or little the
  family has set up. If no email is known on the device (offline, never signed
  in) it gets the full app over that device's own local data; `App` only honours
  `none` while connected, since the offline copy need not carry anyone's email.
- The caregiver view is the children's Home with `CAREGIVER_EVENT_TYPES` (every
  child entry except a birth, which also rewrites the profile) to add and the
  hero cards not linking to the Log, plus Care's Key info (read-only) and
  Emergency tabs. There is no Log, Reports, Settings, Learn, or parent in the
  switcher, and quick-add stamps `loggedBy` with no picker.
- Inside one family this is **a view, not access control.** There is no server:
  anyone the sheet is shared with could open it directly. Do not describe the
  caregiver view as a security boundary anywhere in the UI or the docs.

### Legacy Sheets families: one family is one spreadsheet

**The family id is the spreadsheet id** (`BabyProfile.familyId`, the `familyId`
column). Families never share a sheet, so no family can read another's rows —
a `familyId` filter over one shared sheet would have been a view, not privacy.

- `storage/familyDirectory.ts` + `hybridStore.connect()` pick the family: an
  invite link (`?family=<id>`, taken out of the URL by `takeJoinParam`), then
  this device's last family for that email (`babysteps.family`, keyed by
  email), then the build's own `VITE_GOOGLE_SHEET_ID`, then the families this
  account started (Drive `files.list` on the `babysteps=family` app property).
  A candidate counts only if `isFamilyMember` finds a current parent or
  caregiver with the signed-in email. 400/403/404 skip a candidate; anything
  else (offline) throws, so a dropped connection never reads as "no family".
- None found throws `NoFamilyError`, and `App` shows `FamilySetup` (boot phase
  `nofamily`): start a family — `createFamilySheet` makes a spreadsheet in the
  user's Drive (Events on sheet id 0, which row deletes address, plus Profile)
  holding the parent with their email and an optional first child — or, on a
  family where **no current parent has an email yet** (`getClaimableParents`),
  say "I'm <parent>", which stamps the email on that parent. Once any parent
  has an email, only a parent can add people, in Settings → Family.
- The `drive.file` scope only reaches files the app created. That is what lets
  it create, list and share a new family's sheet — and why the build's own sheet
  (created by hand) is still shared by hand: `shareFamilySheet` returns
  `manual` there and `App` says so in the banner.
- Adding someone with an email (or giving someone one) shares the family sheet
  with them, with an invite link in Google's email. Settings → Storage shows the
  family id and a **Copy invite link** button; a joiner's device cannot find a
  sheet someone else created any other way.
- **Invites** (`domain/invite.ts` `buildInvite`): the Invite button on a parent
  or caregiver row (not the signed-in one) sends the invite link plus sign-in
  steps through `navigator.share`, falling back to a `mailto:`.
- **The build's own sheet can be handed to the app once** with the Google
  Picker (`storage/googlePicker.ts`; needs `VITE_GOOGLE_API_KEY`). The Picker's
  app id must be the project *number* or the pick silently grants nothing, so
  `googleSetup.ts` reads it off the OAuth client id's numeric prefix rather than
  trusting a setting. A picked file is in `drive.file`'s reach, so
  `getSheetShareAccess` turns true and everyone already added is shared on it at
  once. When it does not, `describeManageResult` says which of "nothing picked",
  "not granted" (key from another project) or "not allowed to share" (not the
  owner) it was — they used to share one misleading message.
- **Test users cannot be automated** — Google has no API for the consent
  screen's list. The Settings admin checklist shows only the steps that still
  apply: test users unless `VITE_GOOGLE_OAUTH_PUBLISHED=true` (linking to the
  Audience page of `VITE_GOOGLE_CLOUD_PROJECT`), and sharing while the sheet is
  not one the app can share. Deployment settings live in `storage/googleSetup.ts`.
- **Each family has its own offline database** (`getLocalDbName`: the build's
  sheet keeps `babysteps`, others get `babysteps-<id>`). Connect merges local
  rows into the sheet, so one shared database would leak a previous family's
  cached rows into the next one's sheet.
- Every profile row on a sheet carries that sheet's id: read gives it, writes
  stamp it, and `initialize()` backfills the one column. Column Q is only
  trusted once its header says `familyId` — the live sheet once had a duplicate
  `parentRole` header there, and the cells under it are overwritten, not read.

### Adding a new profile field

Append the new key to the end of `profileHeaders` so existing sheet rows keep
their columns, and widen `PROFILE_RANGE`, `PROFILE_HEADER_RANGE`, and
`profileRowRange()` to match (they are `A:Q` as of `familyId`). The local Dexie
store needs no change — it stores the whole profile object.
A tab's grid does not grow on its own: a write past its last column fails with
"exceeds grid limits". `ensureHeaders()` calls `ensureColumns()` first, which
appends columns to Events or Profile when either is narrower than its headers,
so a new column needs nothing more than the header list.

**Reads find a column by header name, not by position.** `columnIndex()` builds
the map from the sheet's own header row, first occurrence winning, and falls back
to our array position for any header the sheet does not name (which is what a
sheet written by an older build looks like). This exists because the live Profile
tab grew a duplicate `parentRole` header past the end of the columns we write:
harmless where it sat, but one hand-inserted column away from shifting every
field after it and misreading whole rows. Writes stay in our canonical order, and
`initialize()` rewrites the header row once a session — including blanking a
trailing header cell that repeats one of our own names. A header we do not
recognise belongs to whoever added it and is left alone.

### Several children — and the parents

One profile row is one tracked person, and an event has always carried `babyId`,
so the data model needed no new shapes — what changed is that nothing may assume
there is exactly one profile, or that a profile is a baby.

- `profile.kind` is `child` or `parent`; **a row written before parents existed
  has no `kind`, and every one of those is a child**, so `getProfileKind`
  defaults rather than guessing. A parent carries `parentRole` (`mom`/`dad`/
  `parent`) and **no `dueDate`** — `dueDate` is optional on `BabyProfile` for
  exactly that reason, and the baby-only modules (`getDueDateStatus`,
  `getGestationInfo`, `getPregnancyOutlook`) return nothing without it instead of
  inventing one. Do not give a parent a due date to satisfy a type.
- `tracksCycle()` gates the cycle feature on `parentRole === 'mom'`.
- `App` branches the whole view on `isParent`: `ParentDashboard` and
  `ParentReports` instead of `Dashboard` and `Reports`, and the **Care tab drops
  out of the nav** (milestones and immunisations are a child's). `view` falls
  back to the dashboard when the active tab is not one a parent has, so landing
  on Care and then switching does not leave an empty screen.
- `snapshot()` fills `childEvents` **only when the active profile is a parent** —
  their report is partly about the babies. A child's own view has no use for a
  sibling's rows, and carrying them would churn its fingerprint on every poll.
- `domain/family.ts` (was `children.ts`) — the id (`createProfileId` slugifies the name, because
  `babyId` is a column a caregiver reads in the sheet), `createFamilyProfile`
  (a new person starts from the defaults; only units and timezone carry over,
  since those describe the household), and the **device-local** active-profile
  choice — its storage key is still `babysteps.activeChild` so a device that
  already stored one does not lose it.
  Device-local on purpose: the sheet holds every child, but one parent switching
  to the twin must not move everyone else's screen.
  Siblings are stamped strictly after the children already there — the switcher
  orders by `createdAt`, and on a fresh device the first child is seeded lazily,
  so two can otherwise land in the same millisecond and swap places.
- `Profile!A:K` is open-ended now, one row per child. A save finds the child's
  row by id (`profileRowRange`), an add writes the next free row, and a remove
  **blanks the row** rather than deleting it — row numbers stay put, a blank row
  is skipped on read, and the child's entries are never touched. Removing a
  child takes them out of the switcher; it is not a purge.
- `store.snapshot(query)` returns `profiles` (all children, oldest first) plus
  `profile`/`events` for `query.babyId` — the child named, or the first one. It
  is still a single `values:batchGet`, however many children there are.
- `App` keeps the active id in `activeChildRef` as well as in state: a poll that
  started before a switch must not apply a read about the previous child, and
  every write names the child (`babyId` on an event, `id` on a profile patch) so
  it cannot land on whoever happens to be first.
- Timers (`domain/timers.ts`) are keyed by child — twins can each be nursing.
  A device still holding the old flat map hands those timers to the child that
  asks and stores them nested on the next write.
- `sortProfiles` puts **children before parents**, each oldest first — this is a
  baby tracker, so the switcher opens on the babies.
- `ChildSwitcher` renders in the header only when there is more than one person,
  so a single-baby tracker stays uncluttered. Copy that names the active child
  goes through `getFirstName(profile)`.
- An export carries every child (`profiles`) and every child's entries; an
  export taken before this existed carries one `profile`, and still imports.

### Adding a new event type (the common path)

1. Add the variant to the `CareEvent` union + `careEventLabels` in `types.ts`.
2. Persist it: extend the row mapping in `storage/googleSheetsStore.ts` and the
   local store if needed.
3. Add a form branch in `components/QuickAddDialog.tsx` and a quick-action in
   `components/Dashboard.tsx`.
4. Fold it into `domain/summary.ts` (daily totals) and `domain/firstYear.ts`
   (trends) as appropriate.
5. Add tests next to the logic.

## Reference data already shipped

These CSVs exist in `src/data/reference/` and are parsed by typed getters in
`domain/reference.ts` — the features below mostly need UI + an event type, the
data is ready:

- `developmental-milestones.csv` → `getMilestones()`
- `temperature-ranges.csv` → `getTemperatureBands()`, `classifyTemperatureC()`
- `tummy-time-by-age.csv` → `getTummyTimeGuide()`
- `vaccination-schedule.csv` → `getVaccinationSchedule()`
- `mood-scale.csv` → `getMoodScale()`
- `stool-colors.csv` → `getStoolColors()`, `isStoolColorFlagged()`
- `food-triggers.csv` → `getFoodTriggers()`, `getFoodTriggerById()`
- `bristol-stool-scale.csv` → `getBristolScale()`, `getBristolType()`
- `fetal-development-by-week.csv` → `getFetalWeeks()`
- `what-to-expect-by-age.csv` → `getAgeStages()`
- `what-to-expect-notes.csv` → `getExpectationNotes()`

## Staged roadmap — feasible features

Ordered so each stage unblocks the next. Stage 0 is done; later stages build on it.

### Stage 0 — Foundations (DONE)
- WHO growth standards data + charts + assessment.
- Newborn first-weeks diaper/feed range checks.
- Quicksand/Fraunces typography.
- CSV infrastructure: `parseCsv`, `CsvTable`, `downloadText`, raw-imported
  reference sheets, typed `domain/reference.ts` getters, Learn page tables.
- Reference CSVs for milestones, temperature, tummy time, vaccines, mood.

### Stage 1 — Simple manual-entry logs (DONE)
Added `temperature`, `tummytime`, and `mood` events through the full pipeline
(types → Google Sheets columns `celsius`/`moodLevel` → quick-add forms →
Timeline → Dashboard quick actions).
1. **Temperature entries** — `temperature` event stores canonical `celsius`;
   quick-add accepts °F/°C; Timeline shows band via `classifyTemperatureC()`;
   Dashboard raises a fever alert (urgent under 3 months via `getAgeDays`).
2. **Tummy time** — `tummytime` event (`durationMinutes`). _Follow-up:_ show
   daily total vs `getTummyTimeGuide()` range in Reports.
3. **Mood / fussiness** — `mood` event (`level` 1–5 from `getMoodScale()`).
   _Follow-up:_ optional mood strip in Reports.

### Stage 2 — Checklists & schedules (DONE)
Added the **Care** tab (`components/Care.tsx`) plus `milestone` and `vaccine`
event types sharing one `refId` column in the Sheets store. Reference rows carry
stable ids (`getMilestoneById` / `getVaccinationById`); toggling a row in the
Care view adds/deletes the corresponding event via `App.handleToggleRef`.
4. **Milestone checklist** — `getMilestones()` grouped by age, age-appropriate
   rows tagged via `getAgeDays`, achieved date shown.
5. **Vaccination schedule** — `getVaccinationSchedule()` anchored to `birthDate`
   (calendar-month due dates), overdue highlighting, and next-due in the header.

### Parent tracking (sleep, cycle, and the baby events that touch them)

- **Most of what a parent logs is the event types that already existed** —
  `sleep`, `mood`, `temperature`, `medication`, `appointment`, `note` — against
  their own profile id. `menses`, `intake` and `output` are the parent-only
  ones. Feeds, diapers and growth stay on the baby's Home rather than being
  offered against the wrong person, and a parent's own eating and drinking is an
  `intake` for exactly the same reason — see "A parent's inputs and outputs".
- **`menses` is one *day* of a period, not a period.** People log bleeding as it
  happens and miss the odd day, so `domain/cycle.ts` groups days back into
  periods on read (a gap of up to two days stays the same period; three starts a
  new one) rather than asking anyone to close a period out. One entry per day,
  heaviest `flow` winning.
- `domain/cycle.ts` — cycles are measured **start to start**. Averages run over
  the last 6 cycles, and a span under 21 or over 60 days is dropped from them: a
  two-month hole is missed logging, not a two-month cycle, and averaging one in
  poisons every prediction after it. Dropped cycles are still listed and counted
  (`droppedCycles`), the way the feed-order day trimming is surfaced.
  - **Ovulation is counted back from the predicted next period, never forward
    from the last one** — the luteal phase (~14 days) is the stable half of a
    cycle whatever its length. The fertile window is ovulation −5/+1 days (sperm
    last about five days, the egg about one).
  - `predictCycle` returns null under two counted cycles — the line
    `predictNextDiaper` draws. The window spans shortest-to-longest recent cycle
    and never closes tighter than ±1 day around the average; confidence comes
    from the spread.
  - **A pregnancy pauses the cycle and a birth restarts it.** `getCycleContext`
    reads the children's profiles: a child with a due date and no birth means
    expecting, and the latest `birthDate` is where the current chapter starts.
    Periods logged before that birth are dropped from everything — a "cycle"
    spanning conception to birth is not a cycle, and counting one forward is how
    the dashboard came to read **"cycle day 291"**. `CycleToday.status` is
    `pregnant`, `postpartum` or `cycling`, and the views render all three.
  - **Guardrail: this is arithmetic on logged dates.** Every surface says so —
    not contraception, not a fertility test, not a pregnancy test, and irregular
    postpartum cycles make it rougher still. The postpartum state says plainly
    that **ovulation comes before the first period back**, so no period is not
    evidence of anything. Do not add anything that reads as a fertility or
    contraceptive recommendation.
- `domain/parentReport.ts` — a parent's nights, keyed by the **evening** the
  sleep started (before 10am belongs to the night before), so one night is one
  row rather than splitting at midnight. Over 16h is a timer left running, not a
  sleep, and is dropped the way a 4h+ feed is.
  - **Time in bed is not time asleep.** `getRest()` takes the span someone went
    down and got up, subtracts every wake-up, and returns what was left. A logged
    sleep entry stays a plain record of the hours in bed; the subtraction is the
    report's job, so the stored data never has to be recomputed.
    - Baby entries within `wakeupClusterMinutes` (30) of each other are **one**
      wake-up — a feed, a change and a re-settle at 2am is one broken night.
    - Every wake-up also costs `fallbackAsleepMinutes` (15 by default,
      configurable on the Rest control) for settling back down. Nobody logs the
      settling, so it is a dial rather than a measurement — and it is clamped at
      getting-up time.
    - A stretch under `minRestMinutes` (30) between wake-ups **is not counted as
      rest at all**. Twenty minutes with your eyes shut between feeds is not
      sleep, and counting it is how a shattered night reads as seven hours.
    - Which entries wake *you* is where `caregiverId` earns its place: **only an
      entry recorded against you breaks your sleep.** One naming the other parent
      cost them the night; one naming nobody is charged to no one. An earlier
      version charged unattributed entries to whoever was asking, which billed a
      broken night to the parent who slept through it — the opposite of what
      recording a caregiver is for. `care.unattributed` is what to check when a
      night looks suspiciously unbroken.
    - A parent's Home counts an entry as **today** when it started today *or
      ended* today, so the sleep you just got up from — which began last evening
      — is on the screen you look at in the morning. Its hero card counts from
      the sleep's **end** ("awake for"), since that is the question anyone has at
      breakfast; a sleep with no end is still running and counts from its start.
    - **Overlapping sleep entries are merged**, because nobody is in bed twice at
      once. A backfilled night and the same night logged by hand otherwise added
      up to a fourteen-hour night. Spans that merely touch — a night and the nap
      after it — stay two sessions.
    - A night's `sleepMinutes` sums the rest across *all* its sessions while
      `longestStretchMinutes` is the longest single run, so the longest stretch
      sits below the nightly total whenever a night was broken. And because the
      card shows a nightly **average**, widening the period can *lower* it by
      taking in worse nights — which reads as impossible next to a word like
      "longest". `bestStretchMinutes` (the best single night) is shown beside it
      for exactly that reason: it only ever goes up.

### Night shift (Settings) — currently OFF

**`SHOW_NIGHT_SHIFT` in `SettingsPanel.tsx` is `false`.** This was a one-time
pass to fill in months of history; it has been run, and a button that rewrites
the shared log across a date range is not worth leaving out. Everything behind it
is intact and tested — flip the flag to bring the section back, and adjust the
windows in `domain/nightShift.ts`.

A household that splits the night says so once instead of picking a name on
every entry. `domain/nightShift.ts` holds the windows (9:30pm–5am and 5am–9am by
default) and two pure planners; Settings runs them over the whole log.

- **Both parents get the same hours in bed** (`DEFAULT_SLEEP_WINDOW`). The shifts
  say who *got up*, not who was asleep — that is the whole point, since the
  off-duty parent then sleeps through the night entries in the report.
- `planParentSleeps` derives each entry's id from the parent, the night **and the
  window**, so a second run proposes the same entries and the merge finds them
  already there — and a nap never collides with the night it follows. It stops
  before a night that has not finished.
- The night-shift parent can also be given a `DEFAULT_NAP_WINDOW` (6–8am) nap.
  `getNightKey` keys anything before 10am to the night before, so the nap adds to
  that night's rest rather than opening a row of its own — which is how it is
  actually lived.
- `planAttribution` **never overwrites an entry that already names someone** — a
  caregiver recorded by hand is better evidence than a rule about the clock — and
  leaves anything outside the windows alone.
- `store.assignCaregivers()` writes the batch in **one** request, down the
  caregiver column only. A row at a time would be hundreds of round trips, and
  rewriting whole rows would clobber another caregiver's concurrent edit.
- The Apply button arms on the first tap and acts on the second: it writes across
  months of a shared log.

### A parent's inputs and outputs

**What a parent eats and drinks is an `intake`; what comes back out is an
`output`.** These are the parent's own rows, and they are deliberately not the
baby's `feed` and `diaper`: a feed is care given to someone else, an intake is
one person's own digestion, and folding them together would make every count on
both screens mean two different things.

- `OutputKind` is `pee`, `poo`, `fart`, `burp`, `vomit`, `reflux`, `bloating`,
  `cramp`. The last two are not outputs in any literal sense — they are what
  someone is trying to get relief *from*, and they are logged on the same scale
  as the rest so that the two are ever comparable.
- **The point of the schema is a question nobody is answering yet.** Finding the
  association between an input and an output is a separate module and a much
  harder problem; what is here is the shape of row that could answer it:
  - `intake.items` is free text and **`intake.tags` is the structured half** —
    `food-triggers.csv` ids. "Oat milk latte" and "flat white" are two strings
    and one tag, and only the tag can be counted. An id the sheet does not name
    is kept as written; whoever added it meant something by it.
  - `output.severity` (1–5) is **one scale across every kind** for the same
    reason. A 4/5 of gas and a 4/5 of cramping are otherwise two adjectives.
  - `output.bristol` (1–7, `bristol-stool-scale.csv`) and `output.color` (a
    `stool-colors.csv` id, shared with the baby's diaper) describe a stool and
    are off every other kind — a burp with a consistency is a field nothing
    could ever mean anything by.
  - `intake.caffeineMg` is the one tag with a dose worth being exact about, and
    the field only appears once the `caffeine` tag is picked.
- `domain/intakeOutput.ts` holds the pure half: the ordered kind lists the
  pickers render, the tag cell's parse/serialize (one sheet cell, comma
  separated, lowercased and de-duplicated), and `getIntakeOutputSummary`.
  - The summary counts `taggedIntakes`, `ratedOutputs` and `linkedOutputs` —
    **how much of the log could support a comparison at all.** An untagged input
    is a sentence nothing can group, an unrated output has no size to correlate,
    and an output with nothing logged in the `DEFAULT_LINK_WINDOW_HOURS` (24)
    before it is a row with no left-hand side. Both surfaces show these, because
    the honest thing to tell someone is whether what they are logging will
    answer the question later.
  - `linkedOutputs` looks **backwards only**. An input logged after an output
    is not a link however close it sits.
- Quick-add opens on the kind the button named (`presetKind`), which is why the
  parent's Home offers all eight outputs as their own chips rather than one
  "Output" button: burying them behind a picker is how a field stops being
  filled in. `App` carries the preset next to `dialogType` and clears it with
  the dialog.
- **Nothing in the app says one caused the other**, and the Reports copy says so
  outright — it is a count of what was logged, over spans short enough that
  coincidence explains most of what looks like a pattern. A symptom that keeps
  coming back is a question for a doctor. Do not add a surface that reads as a
  diagnosis or an elimination-diet recommendation.

### Who logged it (`caregiverId`)

- `caregiverId` on `BaseCareEvent` is **the profile id of a tracked parent**, and
  it is optional. Every row written before the column existed carries none, and
  an entry with no caregiver is "not recorded" — never a guess at whoever was
  most likely on. `getCaregiverName` returns nothing for an id whose profile has
  since been removed, so the entry reads as unattributed rather than showing a
  dangling id.
- The quick-add "Logged by" picker shows **only on a child's entry** (a parent
  logging their own sleep is not doing it for someone else) and defaults to this
  device's last choice, stored device-locally under `babysteps.caregiver`. That
  default is what makes the field get filled in at all; picking "Not recorded"
  clears it rather than pinning the previous person.
- `getParentReport(parentEvents, childEvents, caregiverId)` returns the load
  three ways: `care` (everything the household logged), `care.mine` (this
  parent's recorded share) and `care.unattributed` (entries naming nobody).
  **Show all three.** A report that showed only the attributed share would read
  as "you did less" on a log where people simply did not fill the field in.

### The guardians are the parent profiles

`careInfo.guardians` was a pair of name/phone boxes on the Key Info card, which
said the same thing as a parent profile and drifted from it. A parent carries a
`phone` now, and `KeyInfo` builds its guardian cards from the parent profiles
(`getCaregivers`), showing "Name · Role" and a tappable number.

- `careInfo.guardians` is **deprecated, still read, and still written back
  untouched**. A household that has not added parents yet sees the old list
  exactly as before, and saving the rest of the Key Info card carries it through
  rather than quietly dropping a phone number. Do not delete the field.
- The Key Info editor no longer has guardian boxes; it points at Settings →
  Family instead, so one record covers the guardian list, the switcher, and the
  "Logged by" picker.

### Live sync (outside the staged plan)

The shared sheet has several caregivers writing to it, so the UI polls instead
of waiting for a reload:

- `App.tsx` polls `trackerStore.snapshot()` every 45s while the tab is visible,
  and immediately on `visibilitychange` / `focus` / `online`. Chained timeouts
  (`startPolling`), never `setInterval`, so a slow read can't stack.
- `domain/snapshot.ts` fingerprints the result. State is only swapped when the
  fingerprint moves, so a quiet sheet costs zero re-renders and never disturbs
  someone mid-entry. The stringify is key-order independent on purpose — two
  reads of the same row must fingerprint the same.
- Every write bumps `mutationRef` first, and a poll drops its result if that
  counter moved while it was in flight, so an older read can't reinstate rows
  from before the write.
- Sheets requests go out `cache: 'no-store'` — a cached 200 would just hand back
  the rows we already have.

Sign-in is meant to be a once-per-device event. Three things keep it that way,
and all three matter: the silent renewal chain in `googleSheetsAuth.ts`
re-arms itself after a *failed* renewal (otherwise one hiccup lets the token
lapse), the launch reconnect retries before it will show a sign-in screen, and
the reconnect screen keeps retrying silently behind itself so it can heal
without a tap.

### One-time sign-in on the Pi (token broker)

On Pages, those three things are the best a static site can do: Google's
browser-only token flow issues **one-hour access tokens and never a refresh
token**, and renewing opens a popup the browser blocks without a tap. So the
session lapses about hourly whatever the consent screen's publishing status —
publishing only stops *refresh* tokens expiring after 7 days, and this flow has
none.

The Pi build fixes it with `server/token-broker.mjs`, a dependency-free Node
server behind the same origin at `/api/token/`. It holds the OAuth client
**secret** (in `~/babysteps/broker.env` on the Pi — never in a `VITE_` var, never
in a bundle) and does the three calls that need it: `exchange` a sign-in code,
`refresh` a refresh token, `revoke` on sign-out. **It stores nothing** — each
device keeps its own refresh token (`babysteps.google.refresh`), and the sheet is
still the database. It only answers origins in `ALLOWED_ORIGINS`.

- Only a build with `VITE_GOOGLE_TOKEN_BROKER` set (CI's `pi` job:
  `/api/token`) uses it; Pages leaves it unset and is unchanged.
- `storage/googleTokenBroker.ts` signs in by **full-page redirect**, not a popup
  — popups are what misbehave in an installed phone PWA. It asks for
  `access_type=offline` + `prompt=consent` (without `consent`, an account that
  already granted the scopes gets no refresh token) and uses PKCE. Google sends
  the page back to the app root, so **the root URL must be an authorized
  redirect URI** on the OAuth client, not just a JavaScript origin.
  `main.tsx` redeems the code (`completeGoogleSignInRedirect`) *before*
  rendering, so the app boots already granted; the query the page left with
  (an invite's `?family=`) is put back.
- `mintToken` in `googleSheetsAuth.ts` tries the refresh token first, silently,
  for every renewal. Only an explicit tap on connect may redirect
  (`allowRedirect`): the background fallback in `getGoogleSheetsAccessToken`
  must never navigate someone away mid-entry.
- **The broker being down never locks anyone out.** An unreachable broker
  (`BrokerUnavailableError`: network, 5xx) keeps the refresh token and falls
  back to Google's popup flow for the session; only a 400 from Google
  (`BrokerGrantError`: revoked, expired) drops it.
- **Framed, it is the popup flow.** The Home Assistant sidebar loads the app in
  an iframe; Google will not render sign-in in a frame and the frame's storage
  is partitioned from the top-level site's, so `isFramed()` keeps the old flow
  there.
- CI used to publish `main` to the `pi-latest` release; since the household
  Pi cut over it does so only when the repository variable
  `PUBLISH_LEGACY_PI_RELEASE` is `true` (see the internal deployment runbook).
  The release also carries
  `token-broker.mjs`, which the Pi's `update.sh` installs and restarts on
  change. Deployment scripts live in
  the separate `rpi` project (`scripts/babysteps/`).

### Logging from outside the app (`POST /api/events`)

Voice assistants, Home Assistant and other agents log an entry by sending
structured JSON to the Pi; they never see the sheet. Natural-language parsing
("add 4 oz feed") happens in the caller, not here.

```json
{ "type": "feed", "amount": 4, "unit": "oz", "timestamp": "2026-10-12T14:32:00-07:00", "source": "voice" }
```

- `domain/eventRequest.ts` is the whole contract, and it is pure: request →
  `CreateCareEventInput`, with no column names in it, so the sheet schema can
  move without breaking a caller. **A new type is one entry in `builders`**
  (and a test). `bath`, `diaper`, `feed`, `mood`, `note`, `pump`, `sleep` and
  `tummytime` (also `tummy`) ship — every child entry a voice could sensibly
  carry; the rest (growth, meds, temperature) want a screen.
  - **It refuses rather than guesses**: an amount needs a unit (`oz`/`ounce`/
    `ounces` or `ml`) because "4" is a bottle in one and a sip in the other; a
    timestamp needs an offset because the Pi's zone is not the kitchen's; more
    than one child and no `child` named is an error, not the first child. Every
    problem comes back at once, in `errors`.
  - Amounts are stored in canonical ounces via `units.ts`. Bounds borrow the
    report cutoffs: a feed over 4h and a sleep over 16h are timers left running.
  - A feed with an amount is a bottle; with only `durationMinutes` it is
    nursing. **A timed entry with no `timestamp` started that long ago** — "20
    minutes of tummy time" is said when it ends — while a `timestamp` is always
    the start. Mood takes `level` 1–5 or a word ("fussy", "happy"); a note takes
    `text` (or `notes`); a pump needs an amount and unit, side `both` unless
    said.
  - **Starting an entry**: a feed (with `method`), pump, sleep or tummy time
    sent with `"started": true` and no amount or length is saved as begun now,
    to be finished in the app — a running sleep, a pump or tummy time of 0. The
    app's feed, pump and tummy-time timers are device-local, so the Pi cannot start one. (Sleep is different since 2026-11-27: the app's Start timer saves a shared open entry, start and no end, and tapping Sleep while one runs opens it to finish, ending now, so every device and Home Assistant see him asleep.) The flag is
    explicit on purpose: without it a missing value is still an error, since
    the likelier cause is voice glue that dropped it. A sleep given as `durationMinutes` **ends** at `timestamp` (or now)
    — it is said on waking — unless `startedAt` is given; `startedAt` alone is a
    sleep still running. `start`/`end`/`startTime`/`endTime` are read too.
  - `source` is accepted and not stored — there is no column for it, and adding
    one is a schema change this contract exists to avoid.
  - `describeLoggedEvent` returns `message`, a sentence for the assistant to
    read back, in the child's units and timezone.
- `server/eventsApi.ts` is written against Fetch `Request`/`Response` (tested
  without a server); `server/main.ts` adapts it to `node:http`. **Writes go
  through `createGoogleSheetsBabyTrackerStore`** — the app's own store — so a
  row logged here is the same row a phone would write, and the app picks it up
  on its next poll.
- **Every POST needs `Authorization: Bearer $EVENTS_API_TOKEN`.** The Pi is on
  the internet through the Funnel; the token, not the network, keeps strangers
  out of the log. `GET /api/events/health` is open and lists the types.
- **`GET /api/events/status`** (same token, `?child=` with the same rule as a
  write) is the one read: the last feed, diaper and sleep (`endedAt` null is a
  sleep still running), via `getCareStatus`. The Pixel Watch app
  (`android/wear`) polls it and logs through `POST /api/events`, timing a feed
  on the watch and sending it on stop with `timestamp` = its start.
- **It signs in as a service account** (`server/serviceAccount.ts`, WebCrypto
  RS256, no dependencies), with the family sheet shared to its email as an
  editor. Unlike the broker this does hold a credential — but it belongs to no
  person, so it survives a parent signing out or revoking, and reaches only the
  sheet someone shared with it. One family per process (`BABYSTEPS_SHEET_ID`).
- `npm run build:server` (`vite.server.config.ts`) bundles it, Sheets store and
  reference CSVs included, into one `dist-server/events-api.mjs`; CI uploads it
  to the Pi release next to `token-broker.mjs`.
- A sheet error is a 502, never a 201: the caller must not tell anyone it was
  saved. There is no retry de-duplication yet — a caller that retries a request
  that did land will log it twice.

### The native Android app (`/api/events/app`)

The Android app in `android/app` rebuilds this UI natively and has no Google sign-in, so
it reads and writes the family sheet through the Pi (`server/appApi.ts`).

- **Its own token, `APP_API_TOKEN`**, and the route is off without it. It can
  edit and delete, so it is not the events token every voice assistant holds.
  `rpi/scripts/babysteps/install.sh` generates it into `events.env`.
- `GET /api/events/app` is `store.exportData()`: every profile, every entry and
  both lists, gzipped (the whole log, a tenth of the size). The phone does the
  per-person filtering itself. `GET /api/events/app/nursery` is
  `readNurseryData()` for the Night & Day report.
- `POST /api/events/app` with `{ op, ... }` runs one store call — `addEvent`,
  `updateEvent`, `deleteEvent`, `addProfile`, `saveProfile` (must name an
  `id`), `archiveProfile`, `restoreProfile`, `saveShoppingItem`,
  `removeShoppingItem`, `saveTask`, `removeTask`. The phone names its own entry
  ids, and an `addEvent` whose id is already on the sheet returns that row, so a
  retry after a lost reply never writes twice. An edit to a row deleted
  elsewhere is a 409, so the phone drops it instead of retrying forever.
- It runs `store.initialize()` once per process before the first read or write,
  the way the web app does at connect — that is what creates the list tabs on an
  old sheet. Change the store's ops here and in the app's `PiApi.kt` together.

### Nursery sensor delivery (`POST /api/nursery`)

The nursery sensor phone (the `android/app` module) sends numeric
sound summaries here every five minutes; `server/nurseryApi.ts` upserts them
into four tabs of the family sheet: **Nursery Nightly Summaries** (one row per
night, noon to noon, the report row), **Nursery Sound Episodes** (likely cry,
speech, snoring, cough), **Nursery Sound Levels** (15-minute intervals) and
**Nursery Sessions** (capture health). About 100 rows a day; per-second data
stays on the phone.

- **It never writes Events.** These are experimental model estimates, not care
  records. Suggested events built from them (a likely cry, a quiet window that
  might be sleep) belong in the app and must read as suggestions. The phone
  makes no sleep, mood or movement claim; the parser refuses one.
- **Nursery camera live view (Android only, 2026-11-22).** A camera button in
  the app header (`care/ui/NurseryLive.kt`) plays the camera's RTSP stream with
  Media3 straight off the home network: video and sound never touch the Pi, and
  the camera is internet-blocked, so it works on home Wi-Fi only. The address
  (with its login) is set per phone in Settings → Nursery camera and kept in
  private prefs; the button shows only once it is set. Android 17 needs the
  runtime `ACCESS_LOCAL_NETWORK` permission for any LAN connection, which the
  view requests. The PWA has no live view (deliberate: it is reachable from the
  internet through Funnel).
  The stream lives in `nursery/NurseryPlayer.kt` (not the screen): a
  `mediaPlayback` foreground service (`NurseryListenService`) keeps the sound
  playing with the screen off or the app in the background, and reopening reuses
  the player, so the picture is back at once; while open the view shows over the
  lock screen. Closing the view (or the notification's Stop) ends it. The sound
  goes through `NoiseFilter` (`nursery/Denoiser.kt`, spectral subtraction): it
  learns the white-noise machine's steady floor per frequency band and turns it
  down by up to 20 dB, so cries and fussing stand out; Settings → Nursery camera
  switches it (on by default, per phone) and the sound bars read the unfiltered
  stream. Over the
  picture: sound bars (`LevelMeter`, a Media3 audio processor, before volume; they read loudness above the learned background, `Background`, so they stay flat on the white-noise machine alone),
  an estimate of how far behind live it is (buffer + camera), and KPIs from the
  home server's analyzer (HomeLab `cameras/analyzer`, read-only `GET /live` on
  the LAN, `NurseryStats.kt`): in bed, asleep, time to settle, last 12 h totals.
  Under the headline the live view shows what the **log** says (asleep since /
  awake since, from a running timer or an open entry), and when the camera has
  disagreed for 5 minutes (`nursery/LoggedSleep.kt`, `/live`'s `asleep` and
  `woke_ago`) a button opens the usual sleep form filled in: a new sleep from
  the camera's start, or the open entry/timer ended at the camera's wake. Nothing
  is saved until someone taps Save, and nothing is offered when the camera can't see.
  That address is per phone (Settings → Nursery camera) and is plain HTTP, so
  `res/xml/network_security_config.xml` allows cleartext for that one LAN host
  only. These numbers are the camera's guesses for watching live; they are
  never written as BabySteps events.
  **Zoom** (`NurseryStats.zoom`) scales and turns the picture so he fills the
  screen head-up, from `/live`'s `view` (the detector's box plus the turn the
  position check found); the player is a TextureView (`res/layout/nursery_player.xml`)
  so it can be transformed. The analyzer's experimental vision-model position
  check shows as an "AI check (test)" line; it is log-only on the server and
  must never read as an alert or an all-clear.
- **Camera sensors may claim sight (2026-11-22).** A nursery camera (the
  HomeLab analyzer, enrolled as a `nursery` native device) sends two more
  kinds through the internal backend's `nursery-delivery` only: `motion`
  (5-minute movement intervals) and `sleep` (a sleep it detected), plus cry
  and `baby_fuss` episodes. Both camera kinds must carry
  `source: camera_experimental` — that is what lets them claim movement or
  sleep; a phone `session` is still refused one. They are still never Events:
  Night & Day shows them in a **Nursery camera** panel, a detected sleep is
  only counted once someone taps Log (the usual sleep form) or "Log N camera
  sleeps", and the parts a logged sleep already covers are not offered. The
  camera kinds have no Sheets tab: the Sheets store is retired. Android
  (`NightRepository.kt`, Nights) does not read them yet — a deliberate parity
  gap; the PWA is where they show.
- Reports → **Nights** reads the Nightly Summaries and Sound Episodes tabs
  back as a heard-crying layer (see "Nights" below).
- The contract is versioned (`schemaVersion` 2) and mirrored in the phone's
  `NightRepository.kt` and `android/integration/google-apps-script/Code.js`.
  Change all three together. A bad record refuses the whole batch with a
  reason (400); nothing is partially written.
- **Every write is an upsert by `recordKey`** (column A): the phone queues
  durably and retries, and must be able to resend a batch whose reply was
  lost. The reply lists exactly the keys stored; the phone drops only those.
  Writes are serialized in-process, and values are written RAW.
- A missing tab is created and a header-only tab adopts the header; a tab
  holding rows under another header is a 409, never overwritten. The Sessions
  tab has 28 columns, so the grid is widened past the default 26.
- **Its own token, `NURSERY_API_TOKEN`** (`Authorization: Bearer`), separate
  from `EVENTS_API_TOKEN`, so the phone can write only these tabs. Without it
  the route is a 404. `main.ts` allows this route a 180 KB body (100 records).
- On the Pi, nginx proxies `= /api/nursery` to the events container
  (`rpi/scripts/babysteps/nginx.conf`); `install.sh` generates the token.

### Outside the staged plan
- **Bath** — a `bath` event carrying nothing but time and notes, so it needs no
  new Sheets column (it reads and writes the base row, like `sleep`). Dashboard
  has a quick action plus a "Last bath" status card. Baths are counted in days,
  not hours, so the card uses `formatDaysSince` (calendar-day diff — "1 day",
  not "14h"; "Yesterday" overflows a phone-width card) rather than `formatAgo`,
  and `predictNextBath` names the 2–3 day window by weekday ("Next ~Fri–Sat").
- **Hero cards** (Feed / Diaper / Sleep / Bath, each headed by its icon rather
  than the word "Last") only render once that type has an entry — an empty log
  shows the quick-add grid, not four "None" tiles — and the `.hero-metrics` row
  is left out entirely while all four are. The row sits under the blue band,
  not inside it, on the same grid as the buttons. A missing card leaves an empty slot,
  so each card stays over its own button in the first quick-add row (four to a
  row, pump under feed). Sleep reads "Asleep" while a sleep runs and "Awake ·
  slept 1h 30m" counted from the last one's end otherwise. Each card has a gray
  bottom border; past due, that border turns the family color (no amber fill).
- **Next sleep / wake** (`domain/sleepPrediction.ts`) — the sleep card's foot
  reads "~7–7:30 AM · wake" while asleep and "~1:30–2 PM · nap" (or "· back
  down" at night) while awake. Asleep, it is this baby's recent sleep length of
  the same kind (a start 7pm–6am is night, otherwise a nap); awake, the recent
  time up between sleeps from the same part of the day. Recency-weighted over
  14 days (half-life 3 days), overlapping entries merged, window ±15–60 min. It
  declines under 3 samples and once the window is a whole typical stretch
  stale. A reading of the log, never advice about when a baby should sleep.
  Ported to Kotlin as `SleepPrediction` in `domain/Care.kt`.
- **The bottom nav is pinned flush to the screen's bottom edge**; the home
  indicator inset is padding inside the bar (`viewport-fit=cover` in
  `index.html` is what makes `env(safe-area-inset-bottom)` non-zero).
- **Each tab keeps its scroll** (`src/useTabScroll.ts`, used by `App` and
  `InternalApp`): a tab not visited yet opens at the top, and returning to one
  restores where it was left, retrying a few frames while charts and loaded
  data grow the page back to that height.
- **Home's entries open in the Log**: tapping one of today's rows switches to
  an unfiltered Log with that entry's edit dialog open (`Timeline` `onOpen`, a
  button stretched over the row). A caregiver has no Log, so their rows stay
  inert.
- **Hero card predictions** read "~6:30–7:30 AM · left" (feed side) or
  "· wet" (diaper kind), from `formatClockRange` — each prediction's window,
  rounded to the quarter hour, with the minutes dropped when both ends are on
  the hour. Past the estimate they read "Due now" / "Likely now".
- **Diaper color & size** — a dirty (or both) change carries `poopSize`
  (small/medium/large) and `color`, a `stool-colors.csv` id. The reference row's
  guidance shows under the selector, styled `.field-note.flagged` when
  `flagFromDay` has passed — black only after the first week (meconium before
  it), red/white/gray at any age, normal and green never. Age is taken at the
  *entry's* time, so back-dating moves the line. Wet-only changes carry neither
  field. Sizes are weighted for reporting by `POOP_SIZE_WEIGHTS` — large 1,
  medium 2/3, small 1/3, and a change logged without a size counts as a medium
  one — the middle of the scale is the honest guess, where either extreme would
  bias the daily figure. `FirstYearPoint` and `DailySummary` both
  carry the size counts plus the weighted `poopLoad`; Reports shows a Poops/day
  card (weighted average, size breakdown, weighted total vs. raw change count)
  and the daily Dirty card adds the same breakdown once anything that day is
  sized. Every per-day Reports card carries its min–max range under the average;
  a range collapses to one number when the span never varied, and it is left off
  where it would be meaningless (a longest-sleep max, an L/R split). Color used to be a free-text box and size was never a field, so
  `migrateStoredEvent` resolves old spellings ("mustard" → `normal`) and reads
  both out of the note ("big yellow blowout") on the way in — an unrecognized
  word is kept as written, and history is never rewritten. See Guardrails: the
  note repeats the reference row and points at the pediatrician, nothing more.
- **Diaper rhythm** (`domain/diapers.ts`) — no new event type, all derived from
  the `diaper` and `feed` events already logged.
  - `getFeedToDiaperLags()` — mean wait from a feed to the next wet / next dirty
    diaper, dropping pairs more than 6h apart as unrelated. Shown as one Reports
    insight card, **Feed → diaper**, wet stacked over dirty.
  - `predictNextDiaper()` — a recency-weighted average of recent gaps between
    changes (weights halve every 3 days, so a changing routine shows up fast),
    projected off the last change and pulled toward the usual feed → wet lag when
    a feed was logged since. Interval spread becomes the window and the
    confidence; it returns `null` under 4 intervals rather than guessing. Shown
    as a Dashboard status row. Informational only — see Guardrails.
  - Wet/dirty per-day averages ride along in `firstYearAnalytics.stats`, averaged
    over the days that logged any diaper so the splits add up to the total.
- **Feed clock** (`domain/feedClock.ts` + `components/FeedClock.tsx`) — no new
  event type: the shape of the feeding day, derived from the `feed` events
  already logged, scoped by the selected Reports period.
  - One chart, **Feeds & length by time of day**: each band's bar counts the
    feeds that started there, and a dark mark across it is their mean length on
    its own scale (the legend names the top of that scale). A band with no timed
    feed has no mark. Feeds are
    bucketed by the hour they *started*, so a session running past its band
    still belongs to the time it was offered.
  - Band width is a 1h/2h/3h control on the section heading. Three is the
    default — eight bands fit a phone and each holds enough feeds for its
    average to mean something. At 24 bands there is no room for a number over
    each bar, so the per-bar values drop and the hour ticks thin to every third;
    the tap readout still names any band.
  - Length comes from `getEventDurationMinutes`, so a nursing `durationMinutes`
    or an `endedAt` span both count and an untimed bottle does not — the card
    says "N of M timed" rather than averaging a missing length as zero. Over
    `MAX_FEED_MINUTES` (4h) is a timer left running, not a feeding, and is
    dropped the way `feedGapStats` drops an overnight gap.
  - `feedsPerDay` divides by how much of that band was actually *observed*:
    whole days count 1, a band later today counts the fraction of it that has
    passed, and one still to come counts 0 — the `getDayFraction` reasoning
    applied to a slice of the day, so the evening does not read quiet every
    morning. Under a quarter of a band observed it returns null rather than
    extrapolating. Bars stay raw counts (an empty hour draws no bar at all);
    the rate that corrects for a partial day is on the readout.
  - `busiest` needs only a feed, but `longest`/`shortest` need
    `MIN_BAND_SAMPLES` (3) timed feeds — like `predictNextDiaper`, it declines
    rather than naming a band off one session. Informational only, see Guardrails.
- **Feed order** (`domain/feedOrder.ts` + `components/FeedOrder.tsx`) — the
  companion cut to the feed clock, over the same `feed` events and the same
  Reports period. The clock asks "how busy is 9am?"; this asks "what time is the
  third feed usually?" — feeds are numbered within their local day and each
  index is averaged across days.
  - One row per index on a shared 24-hour track, so the shape of a day reads
    straight down the column. The bar is the earliest-to-latest spread that
    index has run to and the mark inside it is the average, so an unsettled feed
    shows as a wide bar rather than hiding inside its own mean. Each row also
    carries the mean wait since that day's previous feed, and the day count
    behind it.
  - **The feeding day starts at `FEED_DAY_START_HOUR` (5am), not midnight** —
    this module only. Counting from midnight made a 1am feed the *first* feed of
    a new day when it is really the tail of the night before, which put a Feed 1
    in the small hours and pushed the whole sequence out of step. Five is past
    the night feeds and early enough that a real morning start still lands on
    the right day. The day key shifts the *calendar date* rather than
    subtracting hours, so a DST change cannot move the boundary. Everywhere else
    in the app still uses `getLocalDateKey`'s midnight.
  - Slot stats are **offsets from the day start** (0–1440), not clock times, so
    they sort and plot in the order the day happens and a day can cross midnight
    — 11pm and 1am are 18h and 20h into the same day. `toClockMinutes` converts
    one back for reading; the track and its axis both run start-hour to
    start-hour, so a late feed sits at the right-hand end where it belongs.
  - Each index averages only the days that actually reached it, so a day still
    in progress contributes the feeds it has had without dragging down the ones
    it has not — no partial-day weighting is needed here, unlike the feed clock.
  - **Only ordinary days count**: a feeding day is included when it logged
    between `FEED_DAY_MIN_FEEDS` (9) and `FEED_DAY_MAX_FEEDS` (11) feeds. A day
    holding three is a hole in the log or the ragged end of the selected range,
    and folding one in stretched every index across the clock — its lone morning
    feed is "feed 1" exactly like a proper day's, and its afternoon one is
    "feed 2" where a full day is on its fifth. Trimming is what makes a row's
    spread mean "when this feed happens" rather than "how uneven the logging
    was". Days are dropped whole, never trimmed feed by feed.
    **These bounds are tuned to a newborn's ~10 feeds a day and will need
    revisiting as feeding drops off** — once a typical day is seven feeds, no
    day clears 9 and the section says so instead of charting.
  - `days` is the counted days and `loggedDays` every day in the span; the
    `.feed-order-scope` line under the summary says "8 of 22 days · only days
    with 9–11 feeds · day starts 5:00 AM", because every number in the section
    is about that subset rather than about the whole period.
  - Under `MIN_ORDER_DAYS` (3) days an index still shows, dimmed via
    `.feed-order-row.sparse`, and `typicalCount` stops the summary sentence at
    the first thin index so one long day cannot stretch the sequence.
  - `formatMinutesOfDay` in `domain/dates.ts` renders an average time of day —
    it belongs to no date, so it formats off a fixed UTC instant (a DST
    transition must not shift it) while still following the reader's 12/24-hour
    locale.
- **What to expect** (`domain/whatToExpect.ts` + `components/WhatToExpect.tsx`) —
  the Home orientation card, under the alerts and the newborn check: what is
  happening today comes first, what to expect of this week comes after it. No new
  event type — it reads the profile and three CSVs.
  - Two phases share the card. Before the birth it reads the pregnancy by
    gestational week, counted back from `dueDate` (which is 40w0d by definition,
    so no new profile field is needed). After it, the day / week / month window
    the baby is in. Weeks past the last written row clamp to it — a pregnancy at
    42 weeks still has week 41 to say — but a due date early enough to sit before
    week 4 returns null and the card is absent rather than inventing a row.
  - `what-to-expect-by-age.csv` tiles **0–730 days with no gap and no overlap**,
    on the same ladder `formatAgeSummary` uses: days, then weeks, then months.
    `whatToExpect.test.ts` asserts the tiling, so a new row has to be spliced in
    by adjusting its neighbours' bounds rather than dropped on top of them.
  - **Which age the stage is read at** (`getStageAgeDays`) is the whole preterm
    story, in one line: `max(min(ageDays, 28), ageDays - correctionDays)`. The
    newborn window runs on the calendar — milk coming in, the cord stump,
    meconium and regaining birth weight all happen a fixed number of days after
    the birth however early it was — so inside 28 days the stage is chronological.
    Past it, skills lead and the stage follows corrected age. The `min` is what
    stops a 34-weeker jumping *backwards* to "Day 1" on day 29: the card holds at
    the end of the newborn window until corrected age catches up, and can never
    move backwards as the days pass (asserted). For a term birth the two ages are
    equal and the formula is just the age.
  - The card says which age it is reading, and says it three ways, because
    "corrected" alone would be wrong in the middle case: reading at the actual
    age, at the corrected age, or **held at the newborn window while corrected
    age catches up**. `basis` is only `'corrected'` while the correction is
    actually moving the answer.
  - **Personal notes** (`what-to-expect-notes.csv`) are matched on
    **chronological** age, not the corrected age the stage uses — a car seat
    screen, a cord stump and an RSV season arrive on the calendar. A profile can
    match several audiences at once (`preterm` *and* `late-preterm` *and* `boy`);
    `AUDIENCE_ORDER` sorts preterm above sex-specific ones and the card keeps the
    first `MAX_NOTES` (3), since a preterm note changes what you do today.
  - **Copy tokens**: `{name}`, `{their}`, `{them}`, filled by `personalize()`.
    `{name}` is deliberately the only *subject* available — it is singular
    whatever the pronouns are, so a verb written in the CSV agrees for every
    profile. A `{they}` token would need "he is" and "they are" to be two rows.
    A test fails the build on any token in the shipped copy that is not on the
    list, so a `{they}` cannot reach the Home screen as literal braces.
  - **Ages 2–18 are outlined, not written.** `FUTURE_STAGE_OUTLINE` names seven
    bands (toddler through late adolescence) and the themes each has to cover.
    It is exported so the shape is reviewable and the coverage is testable, and
    **deliberately rendered nowhere** — the Learn page lists only what ships, and
    a roadmap on the Home screen would be advertising an unbuilt feature. Past
    two years the card says the guidance stops there and points at Care and the
    pediatrician. A preterm baby stays inside the copy past 730 chronological
    days, because the stage is read at corrected age.
  - Informational only — see Guardrails. The footnote points at the pediatrician
    and the copy suggests nothing beyond ordinary caregiving.
- **Cadence nudges** (`domain/cadence.ts`) — `getCadenceReminders()` flags a feed
  past 3h (`FEED_CADENCE_HOURS` 2–3, day and night) and a bath past 3 calendar
  days (`BATH_CADENCE_DAYS` 2–3). Rendered as `.status-row.gentle` rows on the
  Dashboard — a lavender edge, deliberately not the red `.urgent` used by the
  fever alert. Three rules keep them gentle: nothing fires until the *top* of the
  range has passed, nothing fires while a feed timer is running, and nothing
  fires with no earlier event to measure from (an empty log means unknown, not
  overdue). Copy suggests offering a feed or a bath and points at the
  pediatrician — never more than that.
- **Daily trend charts share one card** (`components/TrendCharts.tsx`):
  Feeds/day, Sleep/day, Diapers/day and Milk/day for the last 14 logged days,
  all four at once as `compact` `MiniChart`s in side-by-side columns (four
  across where there is room, two by two on a phone). Each keeps its heading,
  family color, stacked parts and expand-to-detail. There is no second copy
  under the period control; the period's per-day figures are its summary cards.
- **Reports page order** — the period control sits directly above the first
  thing it changes. Everything above it (First Year, recent trends, growth
  standards, and the night-by-night **Night & Day** card) is period-independent;
  everything below (Sleep averages, Insights, Feed clock, Feed order, and the
  day/period summary) reads from the selected period. `NightAverages` lives in
  `NightReport.tsx` but renders under the control; Reports hands both one cached
  nursery loader so the sensor tabs are read once. The control
  block carries the Custom date picker and the Check-Up summary with it, since
  those are part of choosing a period rather than results of one. Weight gain
  is deliberately all-time and says so on the card. The all-time Longest sleep
  card is gone: Nights shows the longest sleep of the night and the longest
  stretch averaged over the period, and a third figure only repeated them.
- **Night & Day** (`domain/babyNights.ts` + `components/NightReport.tsx`) — a
  baby's night, 7pm–7am keyed by the evening, with the day after it underneath,
  stepped through one night at a time, with
  averages (night sleep, wakes/night, longest stretch, naps/day) over the
  **finished** nights of the Reports period: Week/Month/Year are the last 7/30/365
  nights by the calendar (`getRecentNightsRange`), Custom and Check-Up their
  ranges, and Day shows the one night with no averages. Under the cards,
  **Wakes/night** and **Naps/day** are charted one bar per night/day
  (`napDays`: a logged sleep is a nap when more than half of it falls in
  7am–7pm, so a late wake-up or an early bedtime is not one). The charts are
  ported to Android (`BabyNights.report` `napDays`, `NightAverages`).
  - **Everything logged is on the track, not in a table**: sleep as bars (solid
    logged, hatched estimated), time awake as gaps, each entry as a dot in its
    event color, wake times underneath (a label too close to the one before drops
    a row), heard crying as ticks above. The track's accessible name reads every
    wake out. Night feeds get logged; night sleep mostly
  does not, so the night is read from what interrupts it:
  - **Wakes** are feeds, changes, meds and temperatures within 30 minutes of
    each other. A logged sleep that ended just before one is when it began, and
    one starting within an hour after is when the baby went back down; otherwise
    a wake ending on a timed feed resumes sleep when the feed ends (babies mostly
    drop off feeding), and any other wake is charged `SETTLE_MINUTES` (15). Two wakes under `MIN_STRETCH_MINUTES` (30)
    apart are one wake. Pumping is the parent's and never a wake.
  - **Going down and getting up are not wakes.** Entries within 30 minutes of
    either end are `edges`, and with no bedtime logged everything before 9pm is
    the bedtime routine. A logged sleep starting 4pm–11pm that runs into the
    window *is* bedtime and opens the night, earlier or later than 7pm.
  - **Sleep windows are logged where logged and estimated everywhere else**, and
    the track draws the two differently (solid vs hatched). An estimate must
    never pass for a record — every number says which it is.
  - **An estimate can be made a record.** Each stretch carries `unlogged`, the
    parts no sleep entry covers (30 minutes or more), so logging a mixed stretch
    never writes over sleep already logged. Tapping a hatched bar opens the sleep
    form on that part (`presetTimes`, with no timer to start); **Log N estimated
    sleeps** writes the night's finished parts at once. A part still going opens
    with no end (a sleep still running) and is left out of the bulk write — the
    baby may be up. Each bar shows its length in the middle when there is room,
    and its start time on a row under the track, above the wake times.
  - A night nobody logged anything around is untracked and left out of the
    averages rather than read as a perfect night. The night under way is never
    averaged in.
  - **The nursery sensor is a layer, not a record.** `readNurseryData()` reads
    the Nightly Summaries and Sound Episodes tabs (not part of `snapshot`, so the
    poll does not pay for it) and heard crying draws as ticks above the track:
    matched to a logged wake, or outlined as a *possible* wake with nothing
    logged. It never adds a wake and never touches a logged sleep — how much a
    phone hears depends on where it was left. **It does cut estimated sleep**:
    an estimate is a guess too, and drawing hatched sleep straight through
    crying the phone heard is the estimate contradicting the only evidence
    there is. A bout comes out of estimated time plus `SETTLE_MINUTES` after
    it, like a wake, and a piece left under 30 minutes is not sleep. Its
    coverage figure is the phone's own noon-to-noon day.
  - `NURSERY_SCHEMAS` lives in `domain/nurserySensor.ts`, shared by the Pi's
    parser and this reader.
  - **A nursery camera is a layer too** (`BabyNight.camera`, `BabyDay.camera`,
    `getCameraLayer`): its sleeps and movement over the window, shown by
    `CameraPanel`. A camera sleep never adds to `sleepMinutes` or cuts an
    estimate; its `unlogged` parts (not covered by a logged sleep, 30 minutes
    or more) are what Log offers. An interval with movement in 10% or more of
    its frames counts as restless.
  - **The day** (`getBabyDay`) runs from that night's getting up to the next
    night's going down, so the two tracks tile. Its sleep is **never
    estimated** — a baby is awake between daytime feeds — so naps are drawn only
    as logged. The stretches with nothing logged (entries plus settling, 30
    minutes or more) are `openings`: drawn as dashed outlines and tapped to log a
    nap, never drawn as sleep.
  - **Heard crying can become Mood.** Every bout across the night and the day
    is a chip (and its tick is a button): tap one for the log's context, mark it
    or all of them as Crying (`CRYING_MOOD_LEVEL`, 4). A crying-or-worse mood
    entry within 5 minutes already marks a bout. Marking is the only way the
    sensor's output becomes a care record, and it is someone's choice.
  - **The sensor cannot say why a baby cried.** The phone's model is YAMNet,
    with a single "baby cry" class, and no audio is kept to re-ask. Do not add
    a hungry/tired/pain classifier on top of it. `getCryContext` reads the log
    instead: time since the last feed and change against this baby's median
    recent gap (`due` past it, nothing under 4 gaps), time awake since a logged
    sleep, and any temperature or medicine in the 6 hours before. Those are
    facts, not a cause, and the card says pain, illness, room temperature,
    overstimulation and wanting company leave nothing in a log. Do not name a
    cause, and never anything that reads as a diagnosis.
- **Date range filters** (`domain/dateRange.ts` + `components/DateRangeFilter.tsx`)
  — presets plus From/To on the Log, and as a **Custom** period on Reports.
  Custom and Check-Up are the Reports periods that filter by calendar day;
  Week/Month/Year still count back over the days that logged something, so a
  quiet stretch shows as a gap under those two but is skipped by the others.
- **Check-Up period** (`domain/checkup.ts`) — a Reports period spanning the last
  growth measurement through today, so a visit can be described as "since last
  time". Weights and lengths are taken at the appointment, so the last
  measurement *is* the last appointment; `birth` counts as one so the first span
  starts at the hospital, a row with no numbers on it can't anchor, and a
  measurement dated ahead of today is skipped rather than collapsing the span.
  Needs no new event type or column. The card above the charts names the anchor
  date and what was measured then; with nothing measured yet the period says so
  instead of charting all time.
- **Care tabs & Emergency** — the Care page is four tabs (Key info, Milestones,
  Vaccines, Emergency), one section at a time, opening on Key info.
  911 and Poison Control live only on Emergency; Key Info lists the household's
  own people. Each Key Info card carries a small role label ("Pediatrician",
  "OB / Midwife", "Pharmacy") above the name, since "Dr. Patel" or "CVS" alone
  leaves the reader guessing.
  `EmergencyGuide` sits on `domain/emergency.ts`: tap-to-call 911 / Poison
  Control (`EMERGENCY_LINES`) plus the pediatrician when Key Info holds a number,
  then first-aid cards with CPR and choking open by default.
  - **Technique splits at the first birthday** (`INFANT_MAX_DAYS`), the AHA's
    infant/child line: infant choking is back blows + chest thrusts and **never
    abdominal thrusts** (a test holds that), compressions 1½ in vs 2 in. Before a
    birth it opens on the infant set. A switch overrides the group for a sibling
    or a rehearsal, and the age-tightened cards then follow the *group*, not the
    child — a fever under `YOUNG_INFANT_FEVER_DAYS` (90) is retitled and moved up
    beside breathing.
  - **Reachable before sign-in.** The sign-in and "Welcome back" screens carry
    an Emergency button that opens the same guide in the splash, with no
    network. The sheet cannot be read there and Dexie is not a copy of it, so
    `App` remembers the on-screen child (or a parent's first child) under
    `babysteps.emergencyChild` — birth date, name and pediatrician only. App
    keeps the splash up while `splashEmergency` is open, so a restore finishing
    behind it does not swap the screen out from under someone mid-CPR.
  - Every card leads with **when to call 911**. First aid only: no medicine
    names and no doses (a test scans the copy), and the footnote points at a
    hands-on CPR class. Danger red is right here — unlike archiving, this *is*
    the urgent surface.
- **Sign out** — the last control on Settings. `App.handleSignOut` calls
  `signOutGoogle()` (token, grant and cached email) and reloads without the
  hash, so the next boot has no grant and opens on the sign-in screen at Home.
  The device's cached entries are kept; signing out is not a wipe.
  The "Tap to reconnect" screen carries the same control, since an account
  Google refuses (not a test user) otherwise leaves no way out. Signing out — or
  an interactive sign-in failing — sets `babysteps.google.pickAccount`, so the
  next interactive request uses `prompt: 'select_account'` instead of silently
  reusing the account it just left; a successful sign-in clears it.
- **Theme** — the light/dark control sits at the top of **Settings**, beside
  the **Learn** button, with no card of its own. The app header holds only the
  wordmark; Settings is also the only way into Learn (still routable at
  `#learn`, and the bottom nav stays visible there). In the internal app,
  **Data & backups** (`components/DataBackups.tsx`) and the Privacy/Terms links
  live on the Account page instead of Settings, and the queued-changes card
  appears only when a change needs review — waiting changes sync on their own.
- **Event colors** — care events are color-coded by family (feeds blue, diapers
  amber, tummy teal, bath cyan, sleep indigo, meds/temp/vaccines coral,
  birth/growth/milestones green, mood pink, appointments/notes slate). The pair
  rides on the element as `data-event={type}` plus two custom properties:
  `--event-tint` for the mark, `--event-fill` for the surface behind it. The
  Home quick-add grid reads only the tint (its tiles are plain panels, the icon
  carries the color) and the Log timeline chip reads both, so one block keeps
  the surfaces in step. Reports tags each metric card and `MiniChart`
  (which takes an `event` prop) — cards carry no icon, so a 3px leading edge does
  the coding, and the chart bars draw in the family tint over its fill. Care tags
  its Milestones and Vaccinations sections, which tints the idle `.check-box`;
  the done and overdue states are more specific and still take the box over. The
  one stacked chart is the exception: wet vs dirty is a different dimension from
  the family hue, so those two parts keep their own blue/amber pair, and the
  selected bar deepens with a `filter` rather than switching to a fixed blue. Both fall back to the old flat blue, so an untagged
  element is unchanged, and a running timer still takes a quick-add tile
  through `.timer-active`.
- **Nav colors** — each bottom-nav tab owns a hue, keyed off `data-nav={tab.id}`
  and carried by two custom properties: `--nav-tint` colors the idle icon,
  `--nav-fill` fills the selected pill. Fills stay pastel in both themes (the
  trick `--accent` already plays) so one dark ink reads on all five; only the
  tints are re-picked under `[data-theme='dark']`, where the light ones would
  disappear into the panel.
- **Growth standards in three columns** — weight, length and head side by
  side, each the latest reading, its percentile and band pill over its own
  narrow WHO chart in the profile's units (`GrowthChart` is drawn 160×150 for
  that column), with the reference range behind a details toggle.
- **Age basis** — `GrowthStandards` opens on **corrected** age, since the WHO
  curves are built on term births. The control only appears when there is
  gestation to correct for, and `activeBasis` falls back to actual otherwise, so
  a term profile never sees it.
- **Profile gender** (`BabyProfile.gender`) — recorded because growth standards
  are sex-specific. Both WHO tables ship (`whoBoyStandards.ts`,
  `whoGirlStandards.ts`, plus the `*-boys.csv` / `*-girls.csv` sheets on Learn);
  `growth/standards.ts` `getGrowthStandards(gender)` puts a girl on the girls'
  curves and a boy, `other` or unset on the boys' — WHO publishes nothing in
  between, and `GrowthStandards` says so on the card when no sex is set. The
  girls' ±2 SD bounds are computed from WHO's LMS parameters; a test holds the
  typed tables and the CSVs to the same numbers.
- **Timezone** is a select over `Intl.supportedValuesOf('timeZone')`
  (`getTimezoneOptions`), which always includes the device zone and whatever the
  profile already holds — a zone chosen on another device must stay selectable.
- **Preferred units** (`BabyProfile.preferredUnits`) — American is the default;
  metric display/input converts at the UI boundary while stored event fields
  remain canonical ounces, inches, and Celsius. American weight can be shown as
  pounds + ounces or ounces only.
- **Hero age** — after birth the profile band headlines `formatAgeSummary()`
  ("2 weeks"): days for the first fortnight, then weeks, then calendar months,
  then years. The exact "N days old" line sits under it only from day 14, since
  before that the headline already says days. Pre-birth the band still shows the
  big due-date countdown number, which is what `.profile-band h1` is sized for —
  hence the smaller `.age-headline` variant for words.

## V2 — deferred

V1 is feature-complete and paused. The remaining roadmap items are deferred to a
future V2 and should not be started without an explicit go-ahead. The reference
data for several of them already ships (see `domain/reference.ts`).

The Learn page no longer advertises any of this — it lists only what ships, so
anything added below must not reappear there until it is actually built.

### V2.1 — Inventory & richer tracking
- **Milk inventory** — track pumped-milk stash (add on pump, subtract on a bottle
  feed from stash). New lightweight inventory store or derive from existing pump
  and `feed` events. Low-stock indicator.

### V2.2 — Notifications & media (needs platform plumbing)
- **Feed & med reminders** — schedule local notifications via the service
  worker (`public/sw.js`) + Notification/Push API. Settings to configure
  intervals; respect quiet hours.
- **Photo growth journal & PDF export** — attach photos to growth/note events
  (IndexedDB blobs; Sheets stores a reference only). Generate a shareable PDF
  summary (growth charts + milestones) for the pediatrician.

### V2.3 — Collaboration
- **Multi-caregiver handoff notes** — structured shift handoff (last feed/sleep/
  diaper + free note), leaning on the existing shared Google Sheet for sync.

### V2 — also worth doing
- Tummy-time daily total vs `getTummyTimeGuide()` and a mood strip in Reports
  (the Stage 1 follow-ups).
- **Editable Key info** — make `domain/medicalInfo.ts` (hospital, OB, contacts,
  "to have on hand") user-editable and persisted on the profile, instead of
  hard-coded. Today it's static + a prompt list shown in the Care tab and a
  hospital-directions shortcut on the Dashboard.

## Google integrations

- **Sheets API** — already the sync backend (`storage/googleSheetsStore.ts`,
  OAuth in `googleSheetsAuth.ts`). Keep enabled.
- **Calendar** — no calendar integration ships today (the Dashboard embed and
  `domain/calendar.ts` were removed). An embed + subscribe link needs no
  API/quota if it comes back; only enable the **Calendar API** (scope
  `calendar.events`) if we want to read/write events in-app.
- **Photos** — no photo integration ships today (the header album link and
  `domain/media.ts` were removed). Google Photos blocks iframing and, since the
  2025 Library API changes, there is no whole-album read scope. If we ever pull
  photos in-app, use the **Photos Picker API** (user-picked), not the Library API.

## Sample / seed data

`domain/seed/firstMonthSeed.ts` builds a deterministic first-month dataset with
planted WARNING (low diapers/feeds on days 3 & 12) and DANGER (fever days 10 &
30) markers plus growth points above/below range; `fullYearSeed.ts` does the
same across a year. Markers are asserted in the seed test.

These are **test and development fixtures only** — the Settings buttons that
loaded them into live data were removed, since seeding merges through the active
store and would write sample rows straight into the shared Google Sheet.

## Guardrails

- This app is **not a medical device.** Never add diagnosis, vitals monitoring,
  dosing advice, or contraceptive/fertility guidance — see the Learn page "will
  never support" list. Reference ranges and cycle estimates are informational and
  must point users back to their pediatrician, doctor, or midwife.
- Keep it offline-first: bundle data (no runtime fetches for core features),
  and make sure new state flows through the hybrid store so it syncs.
