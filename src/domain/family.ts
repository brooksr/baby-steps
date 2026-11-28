import { createDefaultBabyProfile, getDeviceTimezone } from './dates';
import type { BabyGender, BabyProfile, CareContact, ParentRole, PreferredUnits, ProfileKind } from './types';

// Keeps its original name: a device that already stored a choice under this key
// must not lose it just because the switcher grew to cover parents too.
const ACTIVE_PROFILE_KEY = 'babysteps.activeChild';
const CAREGIVER_KEY = 'babysteps.caregiver';
const EMERGENCY_CHILD_KEY = 'babysteps.emergencyChild';

/** What to call someone whose profile has no usable name yet. */
const UNNAMED = 'Baby';

function safeStorage(): Storage | null {
  try {
    return window.localStorage;
  } catch {
    return null;
  }
}

/**
 * Who this device logs as, remembered between entries. A phone belongs to one
 * person, so the quick-add form opens on whoever used it last rather than
 * asking every time — which is the difference between a field people fill in
 * and one they skip. Device-local, like the active-profile choice.
 */
export function getStoredCaregiverId(): string | undefined {
  return safeStorage()?.getItem(CAREGIVER_KEY) ?? undefined;
}

export function storeCaregiverId(id: string): void {
  const storage = safeStorage();

  if (!storage) {
    return;
  }

  // An entry saved with no caregiver clears the default rather than pinning the
  // previous one — "not recorded" is a choice, not a blank to be filled in.
  if (id) {
    storage.setItem(CAREGIVER_KEY, id);
  } else {
    storage.removeItem(CAREGIVER_KEY);
  }
}

/**
 * A row written before parents existed is a child — never a guess, just what
 * the app was when that row was written.
 */
export function getProfileKind(profile: Pick<BabyProfile, 'kind'>): ProfileKind {
  return profile.kind === 'parent' || profile.kind === 'caregiver' ? profile.kind : 'child';
}

export function isParent(profile: Pick<BabyProfile, 'kind'>): boolean {
  return getProfileKind(profile) === 'parent';
}

export function isChild(profile: Pick<BabyProfile, 'kind'>): boolean {
  return getProfileKind(profile) === 'child';
}

/**
 * A sign-in for someone minding the children, not a tracked person — so it is
 * never in the switcher, never the profile on screen, and has no entries of its
 * own. Its id is what their entries carry as `caregiverId`.
 */
export function isCaregiverAccount(profile: Pick<BabyProfile, 'kind'>): boolean {
  return getProfileKind(profile) === 'caregiver';
}

/** Emails are compared as Google reports them: trimmed and lowercased. */
export function normalizeEmail(email: string | undefined): string | undefined {
  return email?.trim().toLowerCase() || undefined;
}

export function isArchived(profile: Pick<BabyProfile, 'archivedAt'>): boolean {
  return Boolean(profile.archivedAt);
}

/**
 * Everyone the switcher shows: archived profiles are kept, just set aside, and
 * caregiver sign-ins are not people being tracked.
 */
export function getActiveProfiles(profiles: BabyProfile[]): BabyProfile[] {
  return sortProfiles(profiles.filter((profile) => !isArchived(profile) && !isCaregiverAccount(profile)));
}

/**
 * Parents are tracked people (their own sleep, mood, cycle…) only when their profile says so: the family stopped
 * logging their own entries, so a parent without `tracked: true` stays out of the switcher. They are still the
 * names an entry can be logged under (`getCaregivers`), and everything already logged for them is kept.
 */
export function isTracked(profile: Pick<BabyProfile, 'kind' | 'tracked'>): boolean {
  return !isParent(profile) || profile.tracked === true;
}

/** Who the switcher shows: the active people, without parents who aren't tracked. */
export function getTrackedProfiles(profiles: BabyProfile[]): BabyProfile[] {
  return getActiveProfiles(profiles).filter(isTracked);
}

/** The caregiver sign-ins still in use, oldest first. */
export function getCaregiverAccounts(profiles: BabyProfile[]): BabyProfile[] {
  return sortProfiles(profiles.filter((profile) => !isArchived(profile) && isCaregiverAccount(profile)));
}

export function getArchivedProfiles(profiles: BabyProfile[]): BabyProfile[] {
  return sortProfiles(profiles.filter(isArchived));
}

/**
 * Cycle tracking is offered to a parent whose role is `mom` — the role the
 * feature was asked for. Everyone else's profile simply never shows it.
 */
export function tracksCycle(profile: Pick<BabyProfile, 'kind' | 'parentRole'>): boolean {
  return isParent(profile) && profile.parentRole === 'mom';
}

/**
 * Which person this device is looking at. Device-local on purpose: the shared
 * sheet holds the whole family, but each caregiver's phone picks its own — one
 * parent switching to the twin must not move everyone else's screen.
 */
export function getStoredActiveProfileId(): string | undefined {
  return safeStorage()?.getItem(ACTIVE_PROFILE_KEY) ?? undefined;
}

export function storeActiveProfileId(id: string): void {
  safeStorage()?.setItem(ACTIVE_PROFILE_KEY, id);
}

/** Just what the Emergency guide reads: an age to tailor to, and who to call. */
type EmergencyChild = Pick<BabyProfile, 'birthDate' | 'name'> & { pediatrician?: CareContact };

/**
 * The child the sign-in screen's Emergency guide is about. Before sign-in there
 * is no sheet to read, and the local database is not a copy of it, so the app
 * remembers this much on the device whenever a child is on screen — enough to
 * pick infant vs child technique without waiting on a network.
 */
export function storeEmergencyChild(profile: BabyProfile): void {
  const remembered: EmergencyChild = {
    birthDate: profile.birthDate,
    name: profile.name,
    pediatrician: profile.careInfo?.pediatrician
  };

  try {
    safeStorage()?.setItem(EMERGENCY_CHILD_KEY, JSON.stringify(remembered));
  } catch {
    // A full or blocked storage just means the guide opens on the default age.
  }
}

/** The remembered child as a profile, or the default (an infant) when none is. */
export function getStoredEmergencyChild(): BabyProfile {
  const base = createDefaultBabyProfile();

  try {
    const raw = safeStorage()?.getItem(EMERGENCY_CHILD_KEY);
    if (!raw) return base;
    const stored = JSON.parse(raw) as Partial<EmergencyChild>;

    return {
      ...base,
      birthDate: typeof stored.birthDate === 'string' ? stored.birthDate : undefined,
      careInfo: stored.pediatrician ? { pediatrician: stored.pediatrician } : undefined,
      name: typeof stored.name === 'string' && stored.name.trim() ? stored.name : base.name
    };
  } catch {
    return base;
  }
}

const KIND_ORDER: Record<ProfileKind, number> = { caregiver: 2, child: 0, parent: 1 };

/**
 * Children first, then parents, then caregiver sign-ins, each oldest first —
 * the app is a baby tracker, so the switcher opens on the babies. Within a
 * group the order is the order they were added, and is the same on every
 * device. `createdAt` can tie (an import writes a batch in one go), so name
 * breaks it rather than leaving it to whatever order the table happened to
 * return.
 */
export function sortProfiles(profiles: BabyProfile[]): BabyProfile[] {
  return [...profiles].sort((left, right) => {
    const byKind = KIND_ORDER[getProfileKind(left)] - KIND_ORDER[getProfileKind(right)];

    if (byKind !== 0) {
      return byKind;
    }

    const byCreated = left.createdAt.localeCompare(right.createdAt);
    return byCreated !== 0 ? byCreated : left.name.localeCompare(right.name);
  });
}

/** Who an entry can be attributed to: the tracked parents, in switcher order. */
export function getCaregivers(profiles: BabyProfile[]): BabyProfile[] {
  return getActiveProfiles(profiles).filter(isParent);
}

/**
 * The caregiver to show on an entry. A parent removed from the family since is
 * unresolvable — history keeps the id, but there is no name left to print, so
 * the entry reads as unattributed rather than as a dangling id.
 */
export function getCaregiverName(profiles: BabyProfile[], caregiverId: string | undefined): string | undefined {
  if (!caregiverId) {
    return undefined;
  }

  const match = profiles.find((person) => person.id === caregiverId);
  return match ? getFirstName(match) : undefined;
}

/** First name only — the app talks about a child, not a filing entry. */
export function getFirstName(profile: Pick<BabyProfile, 'name'> | null | undefined): string {
  return profile?.name.trim().split(/\s+/)[0] || UNNAMED;
}

function slugify(name: string) {
  return name
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '')
    .slice(0, 32);
}

/**
 * A readable id, because it is what a caregiver sees in the shared sheet's
 * `babyId` column. Suffixed only on a collision, so the first person of a name
 * reads as plain `riley-example`.
 */
export function createProfileId(name: string, existingIds: readonly string[] = []): string {
  const base = slugify(name) || 'child';
  const taken = new Set(existingIds);

  if (!taken.has(base)) {
    return base;
  }

  for (let suffix = 2; suffix < 100; suffix += 1) {
    const candidate = `${base}-${suffix}`;
    if (!taken.has(candidate)) {
      return candidate;
    }
  }

  return `${base}-${Date.now().toString(36)}`;
}

export interface NewProfileInput {
  birthDate?: string;
  /** A child's due date. Leave unset for a parent. */
  dueDate?: string;
  email?: string;
  gender?: BabyGender;
  kind?: ProfileKind;
  name: string;
  parentRole?: ParentRole;
  phone?: string;
  preferredUnits?: PreferredUnits;
  timezone?: string;
}

/**
 * A new person starts from the defaults rather than from whoever is on screen —
 * only the units and timezone carry over, since those describe the household,
 * not the person.
 *
 * Stamped strictly after the children already there: the switcher orders by
 * `createdAt`, and on a fresh device the first child is seeded lazily, so both
 * can otherwise land in the same millisecond and swap places.
 */
export function createFamilyProfile(input: NewProfileInput, existing: readonly BabyProfile[] = [], now = new Date()): BabyProfile {
  const latest = existing.reduce((newest, person) => (person.createdAt > newest ? person.createdAt : newest), '');
  const own = now.toISOString();
  const timestamp = own > latest ? own : new Date(new Date(latest).getTime() + 1).toISOString();
  const defaults = createDefaultBabyProfile(now);

  return {
    birthDate: input.birthDate || undefined,
    createdAt: timestamp,
    dueDate: input.dueDate || undefined,
    email: normalizeEmail(input.email),
    gender: input.gender,
    id: createProfileId(
      input.name,
      existing.map((person) => person.id)
    ),
    kind: input.kind ?? 'child',
    name: input.name.trim(),
    parentRole: input.parentRole,
    phone: input.phone?.trim() || undefined,
    preferredUnits: input.preferredUnits ?? defaults.preferredUnits,
    syncState: 'local',
    timezone: input.timezone ?? getDeviceTimezone(),
    // A parent added from here on is tracked; only the parents from before the flag stay hidden (`isTracked`).
    tracked: (input.kind ?? 'child') === 'parent' ? true : undefined,
    updatedAt: timestamp
  };
}
