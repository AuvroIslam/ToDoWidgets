/**
 * One list on the desktop. A thin view: it draws what the hub sends and asks the hub to do things.
 * It never talks to the cloud itself, which keeps each widget window small.
 *
 * Laid out like the phone's widget: the list's pastel colour as a header band (drag it to move
 * the widget), open tasks, then the completed ones, and an input at the bottom.
 */
import { emitTo, listen } from "@tauri-apps/api/event";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { openUrl } from "@tauri-apps/plugin-opener";
import { ACCENT_INKS, ACCENTS, type HubState, LIMITS, linkHost, ON_ACCENT, type Task, type ViewList, type WidgetAction } from "./model.ts";

const win = getCurrentWindow();
const listId = win.label.replace(/^widget-/, "");
const root = document.getElementById("app")!;

let state: HubState | null = null;
let shown = false;
let editing: string | null = null;
let showCompleted = localStorage.getItem(`showDone:${listId}`) !== "0";

const send = (action: WidgetAction) => void emitTo("main", "widget-action", action);

const icons = {
  check: '<svg viewBox="0 0 24 24"><path d="M9 16.2 4.8 12l-1.4 1.4L9 19 21 7l-1.4-1.4z"/></svg>',
  close: '<svg viewBox="0 0 24 24"><path d="M19 6.4 17.6 5 12 10.6 6.4 5 5 6.4 10.6 12 5 17.6 6.4 19 12 13.4 17.6 19 19 17.6 13.4 12z"/></svg>',
  eye: '<svg viewBox="0 0 24 24"><path d="M12 5C7 5 2.7 8.1 1 12.5 2.7 16.9 7 20 12 20s9.3-3.1 11-7.5C21.3 8.1 17 5 12 5zm0 12.5a5 5 0 1 1 0-10 5 5 0 0 1 0 10zm0-8a3 3 0 1 0 0 6 3 3 0 0 0 0-6z"/></svg>',
  eyeOff:
    '<svg viewBox="0 0 24 24"><path d="M12 7a5 5 0 0 1 5 5c0 .6-.1 1.3-.4 1.8l2.9 2.9A11.8 11.8 0 0 0 23 12.5C21.3 8.1 17 5 12 5c-1.4 0-2.7.3-4 .7l2.2 2.2c.5-.2 1.1-.4 1.8-.4zM2 3.3l2.3 2.3.5.5A11.8 11.8 0 0 0 1 12.5C2.7 16.9 7 20 12 20c1.5 0 3-.3 4.4-.8l.4.4 2.9 2.9 1.3-1.3L3.3 2 2 3.3zm5.5 5.5 1.6 1.6c0 .2-.1.4-.1.6a3 3 0 0 0 3 3c.2 0 .4 0 .6-.1l1.6 1.6A5 5 0 0 1 7.5 8.8zm4.3-.8 3.2 3.2V12a3 3 0 0 0-3-3h-.2z"/></svg>',
  open: '<svg viewBox="0 0 24 24"><path d="M12 8a2 2 0 1 0 0-4 2 2 0 0 0 0 4zm0 2a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm0 6a2 2 0 1 0 0 4 2 2 0 0 0 0-4z"/></svg>',
  plus: '<svg viewBox="0 0 24 24"><path d="M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6z"/></svg>',
  sweep:
    '<svg viewBox="0 0 24 24"><path d="M15 16h4v2h-4zm0-8h7v2h-7zm0 4h6v2h-6zM3 18c0 1.1.9 2 2 2h6c1.1 0 2-.9 2-2V8H3v10zM14 5h-3l-1-1H6L5 5H2v2h12z"/></svg>',
};

function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
}

function list(): ViewList | undefined {
  return state?.lists.find((l) => l.id === listId);
}

function taskRow(t: Task): string {
  const chip = t.url ? `<button class="chip" data-act="link" data-url="${escapeHtml(t.url)}">${escapeHtml(linkHost(t.url))}</button>` : "";
  const title =
    editing === t.id
      ? `<input class="edit" data-id="${escapeHtml(t.id)}" maxlength="${LIMITS.taskTitle}" value="${escapeHtml(t.title)}" />`
      : `<span class="title" data-act="edit" title="Double-click to edit">${escapeHtml(t.title)}</span>`;
  return `<li class="task${t.done ? " done" : ""}" data-id="${escapeHtml(t.id)}">
    <button class="check" data-act="toggle" aria-label="${t.done ? "Mark as not done" : "Mark as done"}">${icons.check}</button>
    <div class="text">${title}${chip}</div>
    <button class="icon del" data-act="delete" aria-label="Delete task">${icons.close}</button>
  </li>`;
}

function render() {
  const l = list();
  if (!l) {
    root.innerHTML = `<div class="widget missing"><header class="band" data-tauri-drag-region>
      <span class="name" data-tauri-drag-region>TodoWidget</span>
      <button class="icon" data-act="unpin" aria-label="Remove from desktop">${icons.close}</button></header>
      <div class="empty">${state?.linked === false ? "This PC is not connected." : "Loading…"}</div></div>`;
    return;
  }
  const active = l.tasks.filter((t) => !t.done);
  const completed = l.tasks.filter((t) => t.done).sort((a, b) => (b.completedAt ?? 0) - (a.completedAt ?? 0));
  const draft = (root.querySelector(".composer input") as HTMLInputElement | null)?.value ?? "";
  const composerFocused = document.activeElement?.matches(".composer input") ?? false;
  const scroll = root.querySelector(".body")?.scrollTop ?? 0;

  root.innerHTML = `<div class="widget" style="--accent:${ACCENTS[l.accent]};--ink:${ACCENT_INKS[l.accent]};--on-accent:${ON_ACCENT}">
    <header class="band" data-tauri-drag-region>
      <span class="name" data-tauri-drag-region>${escapeHtml(l.name)}</span>
      <span class="count" data-tauri-drag-region>${active.length || "✓"}</span>
      ${state && !state.online ? '<span class="offline" data-tauri-drag-region title="Offline: changes will sync later">offline</span>' : ""}
      <span class="spacer" data-tauri-drag-region></span>
      ${completed.length ? `<button class="icon" data-act="eye" aria-label="${showCompleted ? "Hide" : "Show"} completed">${showCompleted ? icons.eye : icons.eyeOff}</button>` : ""}
      <button class="icon" data-act="manager" aria-label="Open TodoWidget">${icons.open}</button>
      <button class="icon" data-act="unpin" aria-label="Remove from desktop">${icons.close}</button>
    </header>
    <div class="body">
      ${active.length ? `<ul class="tasks">${active.map(taskRow).join("")}</ul>` : `<div class="empty">${completed.length ? "All done. Nice." : "Nothing here yet."}</div>`}
      ${
        completed.length && showCompleted
          ? `<div class="section"><span>Completed (${completed.length})</span>
               <button class="icon small" data-act="clear" aria-label="Clear completed" title="Clear completed">${icons.sweep}</button></div>
             <ul class="tasks">${completed.map(taskRow).join("")}</ul>`
          : ""
      }
    </div>
    <form class="composer">
      <input placeholder="Add a task" maxlength="${LIMITS.taskTitle}" aria-label="Add a task" />
      <button type="submit" aria-label="Add">${icons.plus}</button>
    </form>
  </div>`;

  const input = root.querySelector(".composer input") as HTMLInputElement;
  input.value = draft;
  if (composerFocused) input.focus();
  root.querySelector(".body")!.scrollTop = scroll;
  const edit = root.querySelector("input.edit") as HTMLInputElement | null;
  if (edit) {
    edit.focus();
    edit.setSelectionRange(edit.value.length, edit.value.length);
  }
}

root.addEventListener("click", (e) => {
  const target = (e.target as HTMLElement).closest<HTMLElement>("[data-act]");
  if (!target) return;
  const taskId = target.closest<HTMLElement>(".task")?.dataset.id;
  switch (target.dataset.act) {
    case "toggle":
      if (taskId) send({ type: "toggle", listId, taskId });
      break;
    case "delete":
      if (taskId) send({ type: "delete", listId, taskId });
      break;
    case "link":
      e.stopPropagation();
      if (target.dataset.url) void openUrl(target.dataset.url);
      break;
    case "eye":
      showCompleted = !showCompleted;
      localStorage.setItem(`showDone:${listId}`, showCompleted ? "1" : "0");
      render();
      break;
    case "clear":
      send({ type: "clear-completed", listId });
      break;
    case "manager":
      send({ type: "open-manager" });
      break;
    case "unpin":
      send({ type: "unpin", listId });
      break;
  }
});

root.addEventListener("dblclick", (e) => {
  const title = (e.target as HTMLElement).closest(".title");
  const taskId = title?.closest<HTMLElement>(".task")?.dataset.id;
  if (!taskId) return;
  editing = taskId;
  render();
});

function finishEdit(input: HTMLInputElement, save: boolean) {
  const taskId = input.dataset.id!;
  const original = list()?.tasks.find((t) => t.id === taskId)?.title;
  editing = null;
  const text = input.value.trim();
  if (save && text && text !== original) send({ type: "edit", listId, taskId, text });
  render();
}

root.addEventListener("keydown", (e) => {
  const input = e.target as HTMLInputElement;
  if (!input.matches?.("input.edit")) return;
  if (e.key === "Enter") finishEdit(input, true);
  if (e.key === "Escape") finishEdit(input, false);
});

root.addEventListener(
  "blur",
  (e) => {
    const input = e.target as HTMLInputElement;
    if (input.matches?.("input.edit") && editing) finishEdit(input, true);
  },
  true,
);

root.addEventListener("submit", (e) => {
  e.preventDefault();
  const input = root.querySelector(".composer input") as HTMLInputElement;
  const text = input.value.trim();
  if (!text) return;
  send({ type: "add", listId, text });
  input.value = "";
});

// Remembered so the widget comes back where it was left, at the size it was left.
let saveTimer: number | undefined;
function saveGeometry() {
  clearTimeout(saveTimer);
  saveTimer = window.setTimeout(async () => {
    const [pos, size, scale] = await Promise.all([win.outerPosition(), win.innerSize(), win.scaleFactor()]);
    localStorage.setItem(
      `geom:${listId}`,
      JSON.stringify({ x: pos.x / scale, y: pos.y / scale, width: size.width / scale, height: size.height / scale }),
    );
  }, 400);
}
void win.onMoved(saveGeometry);
void win.onResized(saveGeometry);

await listen<HubState>("hub-state", (e) => {
  state = e.payload;
  // A refresh must not throw away a title half re-typed.
  if (!editing) render();
  if (!shown) {
    shown = true;
    void win.show();
  }
});
render();
void emitTo("main", "widget-ready", { listId });
