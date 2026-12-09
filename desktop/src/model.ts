/**
 * The cloud's shape, as the phone writes it — see SyncModel.kt / FirestoreCodec.kt in the Android
 * app for the same structure on the other side. Kept free of Firebase imports so it can be tested
 * on its own and loaded by the widget windows, which never touch the cloud.
 */

export interface Task {
  id: string;
  title: string;
  done: boolean;
  createdAt: number;
  completedAt?: number | null;
  url?: string | null;
  updatedAt: number;
}

export interface List {
  id: string;
  name: string;
  accent: number;
  createdAt: number;
  daily: boolean;
  resetDay: number;
  updatedAt: number;
  order: string[];
  tasks: Record<string, Task>;
}

/** What a widget draws: a list with its tasks already in display order. */
export interface ViewList {
  id: string;
  name: string;
  accent: number;
  daily: boolean;
  tasks: Task[];
}

/** Everything the hub tells the widgets. */
export interface HubState {
  linked: boolean;
  online: boolean;
  lists: ViewList[];
}

/** What a widget asks the hub to do. */
export type WidgetAction =
  | { type: "add"; listId: string; text: string }
  | { type: "toggle"; listId: string; taskId: string }
  | { type: "edit"; listId: string; taskId: string; text: string }
  | { type: "delete"; listId: string; taskId: string }
  | { type: "clear-completed"; listId: string }
  | { type: "unpin"; listId: string }
  | { type: "open-url"; url: string }
  | { type: "open-manager" };

export const LIMITS = {
  taskTitle: 300,
  taskUrl: 2048,
  listName: 40,
  tasksPerList: 1000,
} as const;

export const ACCENT_COUNT = 6;
export const BRAND_ACCENT = 0;

/** The app's pastel fills and their deep inks (TodoAccents.kt): a pastel is never text. */
export const ACCENTS = ["#FBD87A", "#F7A9A0", "#C6ABF5", "#A3C4F7", "#97DDC0", "#C3C9D4"];
export const ACCENT_INKS = ["#7A5400", "#8F2418", "#58309F", "#154A96", "#06553B", "#414B59"];
export const ON_ACCENT = "#2A2418";

const MAX_ID = 64;

function validId(id: unknown): id is string {
  return typeof id === "string" && id.trim().length > 0 && id.length <= MAX_ID && !id.includes("/");
}

function num(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? Math.trunc(value) : null;
}

export function cleanTitle(raw: unknown): string {
  return (typeof raw === "string" ? raw : "").replace(/[\r\n]/g, " ").trim().slice(0, LIMITS.taskTitle);
}

export function cleanListName(raw: unknown): string {
  const name = (typeof raw === "string" ? raw : "").replace(/[\r\n]/g, " ").trim().slice(0, LIMITS.listName);
  return name || "Untitled list";
}

/** An http(s) link with a host, or null. Mirrors TaskLinks.sanitize. */
export function cleanUrl(raw: unknown): string | null {
  const value = typeof raw === "string" ? raw.trim() : "";
  if (!value || value.length > LIMITS.taskUrl) return null;
  if (!/^https?:\/\//i.test(value) || /\s/.test(value)) return null;
  return linkHost(value) ? value : null;
}

/** `youtube.com`, not `m.youtube.com` — the site as a person would say it. */
export function linkHost(url: string): string {
  let rest = url.replace(/^[a-z]+:\/\//i, "");
  rest = rest.split(/[/?#]/)[0];
  rest = rest.slice(rest.lastIndexOf("@") + 1).split(":")[0].toLowerCase();
  return rest.replace(/^www\./, "").replace(/^m\./, "");
}

/**
 * A document from `users/{uid}/lists/{id}`, checked and cleaned. null for a deleted list or one
 * that is not a list at all. Treated as untrusted input, exactly as the phone treats it.
 */
export function decodeList(id: string, data: Record<string, unknown> | undefined): List | null {
  if (!data || !validId(id)) return null;
  const deletedAt = num(data.deletedAt);
  if (deletedAt !== null && deletedAt > 0) return null;

  const tasks: Record<string, Task> = {};
  const rawTasks = data.tasks;
  if (rawTasks && typeof rawTasks === "object") {
    for (const [taskId, value] of Object.entries(rawTasks as Record<string, unknown>)) {
      if (!validId(taskId) || !value || typeof value !== "object") continue;
      const t = value as Record<string, unknown>;
      const title = cleanTitle(t.title);
      if (!title) continue;
      const createdAt = num(t.createdAt) ?? 0;
      tasks[taskId] = {
        id: taskId,
        title,
        done: t.done === true,
        createdAt,
        completedAt: num(t.completedAt),
        url: cleanUrl(t.url),
        updatedAt: num(t.updatedAt) ?? createdAt,
      };
    }
  }
  const createdAt = num(data.createdAt) ?? 0;
  return {
    id,
    name: cleanListName(data.name),
    accent: (((num(data.accent) ?? 0) % ACCENT_COUNT) + ACCENT_COUNT) % ACCENT_COUNT,
    createdAt,
    daily: data.daily === true,
    resetDay: num(data.resetDay) ?? 0,
    updatedAt: num(data.updatedAt) ?? createdAt,
    order: Array.isArray(data.order) ? data.order.filter((x): x is string => typeof x === "string") : [],
    tasks,
  };
}

/**
 * The task order to show: the stored order minus tasks that are gone, with tasks it does not
 * mention yet — added since it was last set — on top, newest first. SyncMerge.orderOf, exactly.
 */
export function orderOf(order: string[], tasks: Record<string, Task>): string[] {
  const known: string[] = [];
  const seen = new Set<string>();
  for (const id of order) {
    if (tasks[id] && !seen.has(id)) {
      known.push(id);
      seen.add(id);
    }
  }
  const missing = Object.values(tasks)
    .filter((t) => !seen.has(t.id))
    .sort((a, b) => b.createdAt - a.createdAt || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0))
    .map((t) => t.id);
  return [...missing, ...known];
}

export function toView(list: List): ViewList {
  return {
    id: list.id,
    name: list.name,
    accent: list.accent,
    daily: list.daily,
    tasks: orderOf(list.order, list.tasks)
      .slice(0, LIMITS.tasksPerList)
      .map((id) => list.tasks[id]),
  };
}

/** Lists in the account's order; lists it does not mention go last, oldest first. */
export function sortLists(lists: List[], listOrder: string[]): List[] {
  const position = new Map(listOrder.map((id, i) => [id, i]));
  return [...lists].sort((a, b) => {
    const pa = position.get(a.id) ?? Number.MAX_SAFE_INTEGER;
    const pb = position.get(b.id) ?? Number.MAX_SAFE_INTEGER;
    return pa - pb || a.createdAt - b.createdAt || (a.id < b.id ? -1 : 1);
  });
}

/**
 * The day a moment falls on for "reset every morning" lists, as an epoch-day count. A day runs
 * from 4 am to 4 am, as on the phone (DailyReset.kt), so both reset at the same moment.
 */
export const RESET_HOUR = 4;

export function dayOf(ms: number): number {
  const shifted = new Date(ms - RESET_HOUR * 3_600_000);
  return Math.floor(Date.UTC(shifted.getFullYear(), shifted.getMonth(), shifted.getDate()) / 86_400_000);
}

const URL_PATTERN = /https?:\/\/[^\s<>"]+/i;
const TRAILING = /[.,;:!?)\]}'"]+$/;

/**
 * What was typed, split into a title and a link, the way the phone does it (TaskLinks.split): the
 * link comes out of the title, and a bare link becomes its own readable title.
 */
export function splitLink(text: string): { title: string; url: string | null } {
  const match = URL_PATTERN.exec(text);
  const url = match ? cleanUrl(match[0].replace(TRAILING, "")) : null;
  if (!url) return { title: cleanTitle(text), url: null };
  const title = cleanTitle(text.replace(url, " ").replace(/\s{2,}/g, " "));
  return { title: title || fallbackTitle(url), url };
}

export function fallbackTitle(url: string): string {
  const rest = url.replace(/^[a-z]+:\/\//i, "").split("#")[0];
  const start = rest.search(/[/?]/);
  const path = start < 0 ? "" : rest.slice(start).replace(/\/+$/, "");
  return cleanTitle(linkHost(url) + path);
}

/** No 0/O or 1/I: read off one screen and typed into another. Same alphabet as DeviceLinks.kt. */
export const CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
export const CODE_LENGTH = 8;

export function newPairCode(random: (n: number) => Uint8Array): string {
  // 256 is a multiple of 32, so taking each byte mod 32 is uniform.
  return Array.from(random(CODE_LENGTH), (b) => CODE_ALPHABET[b % CODE_ALPHABET.length]).join("");
}

export function formatCode(code: string): string {
  return `${code.slice(0, 4)}-${code.slice(4)}`;
}
