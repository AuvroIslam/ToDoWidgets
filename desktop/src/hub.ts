/**
 * The hub: the app's one hidden-by-default window, and the only code that talks to the cloud.
 *
 * It signs this PC in anonymously, gets it linked to a phone's account with a short code, then
 * keeps a live view of that account's lists. Widgets (widget.ts) are thin views: the hub sends
 * them the lists and carries out what they ask for. One connection, however many widgets.
 *
 * Writes from here are field-level updates of single tasks — never a whole list — so a tick here
 * and an edit on the phone merge on the server instead of one overwriting the other, and they
 * queue while offline. Each carries the same per-task stamps the phone's merge relies on.
 */
import { invoke } from "@tauri-apps/api/core";
import { emit, listen } from "@tauri-apps/api/event";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { disable as disableAutostart, enable as enableAutostart, isEnabled as autostartEnabled } from "@tauri-apps/plugin-autostart";
import { openUrl } from "@tauri-apps/plugin-opener";
import { onAuthStateChanged, signInAnonymously, type User } from "firebase/auth";
import {
  clearIndexedDbPersistence,
  collection,
  deleteDoc,
  deleteField,
  doc,
  FieldPath,
  type FirestoreError,
  onSnapshot,
  serverTimestamp,
  setDoc,
  terminate,
  Timestamp,
  type Unsubscribe,
  updateDoc,
} from "firebase/firestore";
import { firebase } from "./firebase.ts";
import {
  ACCENT_COUNT,
  cleanListName,
  dayOf,
  decodeList,
  formatCode,
  LIMITS,
  type List,
  newPairCode,
  sortLists,
  splitLink,
  type Task,
  toView,
  type ViewList,
  type WidgetAction,
} from "./model.ts";
import { type ListSettings, openEditor, renderManager, type ManagerView } from "./manager.ts";
import { renderTasks } from "./tasks.ts";

const CODE_TTL_MS = 10 * 60_000;
/** Same cap as the phone (TodoLimits.MAX_LISTS). */
const MAX_LISTS = 100;
const DOWNLOAD_ANDROID = "https://github.com/AuvroIslam/ToDoWidgets/releases/latest";

// ------------------------------------------------------------------ local settings

interface Owner {
  uid: string;
  name: string;
}

interface Geometry {
  x: number;
  y: number;
  width: number;
  height: number;
}

const settings = {
  owner(): Owner | null {
    try {
      const value = JSON.parse(localStorage.getItem("owner") ?? "null");
      return value && typeof value.uid === "string" ? value : null;
    } catch {
      return null;
    }
  },
  setOwner(owner: Owner | null) {
    if (owner) localStorage.setItem("owner", JSON.stringify(owner));
    else localStorage.removeItem("owner");
  },
  pinned(): string[] {
    try {
      const value = JSON.parse(localStorage.getItem("pinned") ?? "[]");
      return Array.isArray(value) ? value.filter((x) => typeof x === "string") : [];
    } catch {
      return [];
    }
  },
  setPinned(ids: string[]) {
    localStorage.setItem("pinned", JSON.stringify([...new Set(ids)]));
  },
  /** Written by each widget as it is moved or resized (widget.ts). */
  geometry(listId: string): Geometry | null {
    try {
      const g = JSON.parse(localStorage.getItem(`geom:${listId}`) ?? "null");
      return g && [g.x, g.y, g.width, g.height].every(Number.isFinite) ? g : null;
    } catch {
      return null;
    }
  },
};

// ---------------------------------------------------------------------- state

type Phase =
  | { kind: "unconfigured" }
  | { kind: "starting"; message: string | null }
  | { kind: "pairing"; code: string | null; expiresAt: number; message: string | null }
  | { kind: "linked" };

let phase: Phase = { kind: "starting", message: null };
let user: User | null = null;
let owner: Owner | null = null;
let lists: List[] = [];
let listOrder: string[] = [];
let online = false;
let serverConfirmed = false;
let autostart = false;
/** Which screen the linked window shows: the tasks themselves, or widgets and settings. */
let screen: "tasks" | "settings" = "tasks";
const tasksRoot = document.createElement("div");
tasksRoot.className = "tasks-root";

const subscriptions: Unsubscribe[] = [];
const openWidgets = new Set<string>();
const resetting = new Set<string>();
let pairing: { unsubscribe: Unsubscribe; timer: number; ref: ReturnType<typeof doc> } | null = null;

const win = getCurrentWindow();

function showManager() {
  void win.show().then(() => win.setFocus());
}

// ---------------------------------------------------------------------- render

function views(): ViewList[] {
  return sortLists(lists, listOrder).map(toView);
}

function render() {
  const app = document.getElementById("app")!;
  if (phase.kind === "linked" && screen === "tasks") {
    if (tasksRoot.parentElement !== app) app.replaceChildren(tasksRoot);
    renderTasks(
      tasksRoot,
      { lists: views(), pinned: new Set(settings.pinned()), online },
      {
        act: handle,
        restore: restoreTask,
        togglePin: setPinned,
        editList: (listId) => {
          const list = lists.find((l) => l.id === listId);
          if (!list) return;
          openEditor(list, lists.length);
          screen = "settings";
          render();
        },
        newList: () => {
          openEditor(null, lists.length);
          screen = "settings";
          render();
        },
        settings: () => {
          screen = "settings";
          render();
        },
      },
    );
    return;
  }
  const view: ManagerView =
    phase.kind === "linked"
      ? {
          kind: "linked",
          ownerName: owner?.name ?? "",
          online,
          lists: views(),
          pinned: new Set(settings.pinned()),
          autostart,
          canCreate: lists.length < MAX_LISTS,
        }
      : phase.kind === "pairing"
        ? { kind: "pairing", code: phase.code ? formatCode(phase.code) : null, expiresAt: phase.expiresAt, message: phase.message }
        : phase.kind === "starting"
          ? { kind: "starting", message: phase.message }
          : { kind: "unconfigured" };
  renderManager(app, view, {
    onBack: () => {
      screen = "tasks";
      render();
    },
    onTogglePin: (listId, on) => setPinned(listId, on),
    onToggleAutostart: (on) => void setAutostart(on),
    onDisconnect: () => void disconnect(),
    onGetPhoneApp: () => void openUrl(DOWNLOAD_ANDROID),
    onCreateList: createList,
    onUpdateList: updateList,
    onDeleteList: deleteList,
  });
}

function broadcast() {
  void emit("hub-state", { linked: phase.kind === "linked", online, lists: views() });
}

// --------------------------------------------------------------------- widgets

function setPinned(listId: string, on: boolean) {
  const pinned = settings.pinned().filter((id) => id !== listId);
  if (on) pinned.push(listId);
  settings.setPinned(pinned);
  syncWidgets();
  render();
}

/** Opens a widget for every pinned list and closes the rest. */
function syncWidgets() {
  const live = new Set(lists.map((l) => l.id));
  let pinned = settings.pinned();
  // A pinned list deleted on the phone: only trusted once the server has said so, not from a
  // possibly stale copy on disk at start-up.
  if (serverConfirmed) {
    const kept = pinned.filter((id) => live.has(id));
    if (kept.length !== pinned.length) settings.setPinned((pinned = kept));
  }
  for (const id of pinned) {
    if (live.has(id) && !openWidgets.has(id)) {
      openWidgets.add(id);
      invoke("open_widget", { listId: id, geometry: settings.geometry(id) }).catch((e) => {
        openWidgets.delete(id);
        console.warn("open_widget failed", e);
      });
    }
  }
  for (const id of [...openWidgets]) {
    if (!pinned.includes(id) || (serverConfirmed && !live.has(id))) {
      openWidgets.delete(id);
      void invoke("close_widget", { listId: id });
    }
  }
}

function closeAllWidgets() {
  for (const id of openWidgets) void invoke("close_widget", { listId: id });
  openWidgets.clear();
}

// ------------------------------------------------------------------- startup

async function main() {
  render();
  await listen<WidgetAction>("widget-action", (e) => handle(e.payload));
  await listen("widget-ready", () => broadcast());

  if (!firebase) {
    phase = { kind: "unconfigured" };
    render();
    showManager();
    return;
  }
  autostart = await autostartEnabled().catch(() => false);
  const atLogin = await invoke<boolean>("launched_at_login").catch(() => false);

  const flash = sessionStorage.getItem("flash");
  sessionStorage.removeItem("flash");

  onAuthStateChanged(firebase.auth, (current) => {
    if (!current) {
      void signIn();
      return;
    }
    if (user?.uid === current.uid) return;
    user = current;
    const saved = settings.owner();
    if (saved) {
      startLinked(saved);
      if (!atLogin) showManager();
    } else {
      void startPairing(flash);
      showManager();
    }
  });

  setInterval(runDailyResets, 60_000);
  window.addEventListener("online", () => {
    if (!user) void signIn();
  });
}

async function signIn() {
  try {
    await signInAnonymously(firebase!.auth);
  } catch (e) {
    console.warn("Anonymous sign-in failed", e);
    phase = { kind: "starting", message: "Can't reach TodoWidget's cloud. Check the internet connection; this retries on its own." };
    render();
    showManager();
    setTimeout(() => void signIn(), 15_000);
  }
}

// ------------------------------------------------------------------- pairing

/**
 * Offers a code for a phone to claim. The phone does the approving (DeviceLinks.kt); this side
 * can only publish its own anonymous id under a short-lived code and wait.
 */
async function startPairing(message: string | null = null) {
  stopPairing();
  const current = user!;
  const db = firebase!.db;
  phase = { kind: "pairing", code: null, expiresAt: 0, message };
  render();
  const deviceName = await invoke<string>("device_name").catch(() => "PC");

  for (let attempt = 0; attempt < 5; attempt++) {
    const code = newPairCode((n) => crypto.getRandomValues(new Uint8Array(n)));
    const expiresAt = Date.now() + CODE_TTL_MS;
    const ref = doc(db, "pairCodes", code);
    try {
      await setDoc(ref, {
        pcUid: current.uid,
        deviceName: deviceName.slice(0, 60),
        platform: "windows",
        createdAt: serverTimestamp(),
        expiresAt: Timestamp.fromMillis(expiresAt),
      });
    } catch (e) {
      // Taken by another PC (the rules refuse to overwrite it): try another code.
      if ((e as FirestoreError).code === "permission-denied") continue;
      console.warn("Could not offer a code", e);
      break;
    }
    const unsubscribe = onSnapshot(ref, (snap) => {
      const data = snap.data();
      if (data && typeof data.ownerUid === "string") {
        void claimed({ uid: data.ownerUid, name: typeof data.ownerName === "string" ? data.ownerName : "" });
      }
    });
    // Replaced shortly before it runs out, so the code on screen always still works.
    const timer = window.setTimeout(() => void startPairing(), CODE_TTL_MS - 45_000);
    pairing = { unsubscribe, timer, ref };
    phase = { kind: "pairing", code, expiresAt, message };
    render();
    return;
  }
  phase = {
    kind: "pairing",
    code: null,
    expiresAt: 0,
    message: "Couldn't get a code. Check the internet connection and that this PC's clock is right.",
  };
  render();
  window.setTimeout(() => void startPairing(), 15_000);
}

function stopPairing() {
  if (!pairing) return;
  pairing.unsubscribe();
  clearTimeout(pairing.timer);
  void deleteDoc(pairing.ref).catch(() => {});
  pairing = null;
}

async function claimed(by: Owner) {
  stopPairing();
  settings.setOwner(by);
  startLinked(by);
}

// -------------------------------------------------------------------- linked

function startLinked(by: Owner) {
  owner = by;
  phase = { kind: "linked" };
  const db = firebase!.db;
  const userRef = doc(db, "users", by.uid);

  subscriptions.push(
    onSnapshot(
      collection(userRef, "lists"),
      { includeMetadataChanges: true },
      (snap) => {
        lists = snap.docs.map((d) => decodeList(d.id, d.data())).filter((l): l is List => l !== null);
        online = !snap.metadata.fromCache;
        if (online) serverConfirmed = true;
        refresh();
        runDailyResets();
      },
      accessLost,
    ),
    onSnapshot(
      userRef,
      (snap) => {
        const order = snap.data()?.listOrder;
        listOrder = Array.isArray(order) ? order.filter((x): x is string => typeof x === "string") : [];
        refresh();
      },
      accessLost,
    ),
    // The phone removing this PC deletes this document; the rules then shut it out.
    onSnapshot(
      doc(userRef, "devices", user!.uid),
      { includeMetadataChanges: true },
      (snap) => {
        if (!snap.exists() && !snap.metadata.fromCache) void unlinked("This PC was disconnected from your phone.");
      },
      accessLost,
    ),
  );
  refresh();
}

function refresh() {
  broadcast();
  syncWidgets();
  render();
}

function accessLost(error: FirestoreError) {
  if (error.code === "permission-denied") {
    void unlinked("This PC was disconnected from your phone.");
  } else {
    console.warn("Listener error", error);
  }
}

/**
 * Back to a fresh, unlinked PC: widgets closed, and the cached copy of the account's lists wiped
 * from disk — a PC that has been disconnected should not keep someone's lists lying around.
 */
let unlinking = false;
async function unlinked(message: string) {
  if (unlinking) return;
  unlinking = true;
  subscriptions.splice(0).forEach((u) => u());
  closeAllWidgets();
  settings.setOwner(null);
  settings.setPinned([]);
  for (const key of Object.keys(localStorage)) if (key.startsWith("geom:") || key.startsWith("showDone:")) localStorage.removeItem(key);
  sessionStorage.setItem("flash", message);
  try {
    await terminate(firebase!.db);
    await clearIndexedDbPersistence(firebase!.db);
  } catch (e) {
    console.warn("Could not clear the cache", e);
  }
  location.reload();
}

async function disconnect() {
  if (!user || !owner) return;
  // Best effort: removes this PC from the phone's list. Offline, the phone can remove it later.
  await Promise.race([
    deleteDoc(doc(firebase!.db, "users", owner.uid, "devices", user.uid)).catch(() => {}),
    new Promise((resolve) => setTimeout(resolve, 4000)),
  ]);
  await unlinked("Disconnected. Type a new code on your phone to connect again.");
}

async function setAutostart(on: boolean) {
  try {
    if (on) await enableAutostart();
    else await disableAutostart();
    autostart = await autostartEnabled();
  } catch (e) {
    console.warn("Autostart change failed", e);
  }
  render();
}

// ------------------------------------------------------------------- writes

function listRef(listId: string) {
  return doc(firebase!.db, "users", owner!.uid, "lists", listId);
}

/** Field-level update of one list. Never awaited: offline it queues and resolves much later. */
function update(listId: string, ...fieldsAndValues: unknown[]) {
  const [field, value, ...rest] = fieldsAndValues as [FieldPath | string, unknown, ...unknown[]];
  updateDoc(listRef(listId), field, value, ...rest, "serverUpdatedAt", serverTimestamp()).catch((e) =>
    console.warn("Write failed", e),
  );
}

/** A task as stored: Firestore refuses `undefined`, so absent fields are left out entirely. */
function stored(t: Task): Record<string, unknown> {
  const out: Record<string, unknown> = { title: t.title, done: t.done, createdAt: t.createdAt, updatedAt: t.updatedAt };
  if (t.completedAt != null) out.completedAt = t.completedAt;
  if (t.url) out.url = t.url;
  return out;
}

/** Undo of a delete: the task back, stamped now so it beats its own tombstone everywhere. */
function restoreTask(listId: string, task: Task) {
  if (phase.kind !== "linked" || !lists.some((l) => l.id === listId)) return;
  update(
    listId,
    new FieldPath("tasks", task.id),
    stored({ ...task, updatedAt: Date.now() }),
    new FieldPath("deletedTasks", task.id),
    deleteField(),
  );
}

function findTask(listId: string, taskId: string): Task | undefined {
  return lists.find((l) => l.id === listId)?.tasks[taskId];
}

function handle(action: WidgetAction) {
  if (action.type === "open-manager") return showManager();
  if (action.type === "open-url") return void openUrl(action.url);
  if (action.type === "unpin") return setPinned(action.listId, false);
  if (phase.kind !== "linked") return;
  const now = Date.now();

  switch (action.type) {
    case "add": {
      const list = lists.find((l) => l.id === action.listId);
      if (!list || Object.keys(list.tasks).length >= LIMITS.tasksPerList) return;
      const { title, url } = splitLink(action.text);
      if (!title) return;
      const task: Task = { id: crypto.randomUUID(), title, done: false, createdAt: now, url, updatedAt: now };
      // Not added to the stored order: a task the order does not mention is shown on top, which
      // is where a new one belongs, on the phone too.
      update(action.listId, new FieldPath("tasks", task.id), stored(task));
      return;
    }
    case "toggle": {
      const t = findTask(action.listId, action.taskId);
      if (!t) return;
      const done = !t.done;
      update(action.listId, new FieldPath("tasks", t.id), stored({ ...t, done, completedAt: done ? now : null, updatedAt: now }));
      return;
    }
    case "edit": {
      const t = findTask(action.listId, action.taskId);
      if (!t) return;
      const { title, url } = splitLink(action.text);
      if (!title) return;
      update(action.listId, new FieldPath("tasks", t.id), stored({ ...t, title, url: url ?? t.url, updatedAt: now }));
      return;
    }
    case "delete": {
      if (!findTask(action.listId, action.taskId)) return;
      update(
        action.listId,
        new FieldPath("tasks", action.taskId),
        deleteField(),
        new FieldPath("deletedTasks", action.taskId),
        now,
      );
      return;
    }
    case "clear-completed": {
      const list = lists.find((l) => l.id === action.listId);
      const done = list ? Object.values(list.tasks).filter((t) => t.done) : [];
      if (!done.length) return;
      const pairs = done.flatMap((t) => [new FieldPath("tasks", t.id), deleteField(), new FieldPath("deletedTasks", t.id), now]);
      update(action.listId, ...pairs);
      return;
    }
  }
}

// -------------------------------------------------------------- list writes

/**
 * A new list, written whole in the shape the phone writes. It gives the account's list order no
 * position: a list the order does not mention goes last, which is where the phone puts a new one.
 */
function createList(input: ListSettings) {
  if (phase.kind !== "linked" || lists.length >= MAX_LISTS) return;
  const now = Date.now();
  const id = crypto.randomUUID();
  setDoc(listRef(id), {
    schema: 1,
    name: cleanListName(input.name),
    accent: ((input.accent % ACCENT_COUNT) + ACCENT_COUNT) % ACCENT_COUNT,
    createdAt: now,
    daily: input.daily,
    resetDay: input.daily ? dayOf(now) : 0,
    updatedAt: now,
    order: [],
    orderUpdatedAt: 0,
    tasks: {},
    deletedTasks: {},
    serverUpdatedAt: serverTimestamp(),
  }).catch((e) => console.warn("Create failed", e));
  // Made on the PC, so most likely wanted on the PC: straight onto the desktop.
  setPinned(id, true);
}

/**
 * Name, colour and the morning reset are one unit on both sides ("the list's settings", stamped
 * by updatedAt), so they are written together. Turning the reset on stamps today, as the phone
 * does, so the first reset is tomorrow morning's rather than this instant.
 */
function updateList(listId: string, input: ListSettings) {
  const list = lists.find((l) => l.id === listId);
  if (phase.kind !== "linked" || !list) return;
  const name = cleanListName(input.name);
  const accent = ((input.accent % ACCENT_COUNT) + ACCENT_COUNT) % ACCENT_COUNT;
  if (name === list.name && accent === list.accent && input.daily === list.daily) return;
  const now = Date.now();
  const resetDay = input.daily ? (list.daily ? list.resetDay : dayOf(now)) : 0;
  update(listId, "name", name, "accent", accent, "daily", input.daily, "resetDay", resetDay, "updatedAt", now);
}

/**
 * Deleting is a tombstone, the same as on the phone: the document stays, emptied and stamped, so
 * a phone that still has the list learns it was deleted instead of uploading it again. A task
 * added on the phone after this moment brings the list back — the newer intent wins.
 */
function deleteList(listId: string) {
  if (phase.kind !== "linked" || !lists.some((l) => l.id === listId)) return;
  const now = Date.now();
  setPinned(listId, false);
  setDoc(listRef(listId), { schema: 1, deletedAt: now, updatedAt: now, serverUpdatedAt: serverTimestamp() }).catch((e) =>
    console.warn("Delete failed", e),
  );
}

/**
 * "Reset every morning" lists untick at 4 am here as well as on the phone, so the desktop is right
 * even when the phone is off. Both do the same thing, so whichever gets there first, they agree.
 */
function runDailyResets() {
  if (phase.kind !== "linked") return;
  const now = Date.now();
  const today = dayOf(now);
  for (const list of lists) {
    if (!list.daily || list.resetDay >= today) continue;
    const key = `${list.id}:${today}`;
    if (resetting.has(key)) continue;
    resetting.add(key);
    const unticked = Object.values(list.tasks)
      .filter((t) => t.done)
      .flatMap((t) => [new FieldPath("tasks", t.id), stored({ ...t, done: false, completedAt: null, updatedAt: now })]);
    update(list.id, "resetDay", today, "updatedAt", now, ...unticked);
  }
}

void main();
