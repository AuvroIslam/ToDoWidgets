/**
 * The PC's main screen: the phone app's home screen, on a desktop. Lists are chips across the top,
 * tasks are cards below in "Tasks" and "Completed" sections, and the input sits at the bottom,
 * always in reach. Desktop widgets and settings are one click away behind the gear.
 *
 * Drawn with templates and one set of delegated listeners, like the widgets, and careful to keep
 * what is being typed, the focus and the scroll position across redraws: the hub redraws this
 * whenever anything changes in the cloud, which can be while someone is mid-sentence.
 */
import { ACCENT_INKS, ACCENTS, LIMITS, linkHost, ON_ACCENT, type Task, type ViewList, type WidgetAction } from "./model.ts";
import catPounce from "./assets/cat_jump.png";
import logo from "./assets/app_logo.png";

export interface TasksView {
  lists: ViewList[];
  pinned: Set<string>;
  online: boolean;
}

export interface TasksActions {
  act(action: WidgetAction): void;
  restore(listId: string, task: Task): void;
  togglePin(listId: string, on: boolean): void;
  editList(listId: string): void;
  newList(): void;
  settings(): void;
}

// ------------------------------------------------------------------ screen state

let selected: string | null = localStorage.getItem("app:selected");
let target: string | null = null;
let activeCollapsed = false;
let completedCollapsed = false;
let editing: string | null = null;
let undo: { listId: string; task: Task; timer: number } | null = null;
let lastView: TasksView | null = null;
let lastActions: TasksActions | null = null;
let root: HTMLElement | null = null;

const icons = {
  check: '<svg viewBox="0 0 24 24"><path d="M9 16.2 4.8 12l-1.4 1.4L9 19 21 7l-1.4-1.4z"/></svg>',
  close: '<svg viewBox="0 0 24 24"><path d="M19 6.4 17.6 5 12 10.6 6.4 5 5 6.4 10.6 12 5 17.6 6.4 19 12 13.4 17.6 19 19 17.6 13.4 12z"/></svg>',
  copy: '<svg viewBox="0 0 24 24"><path d="M16 1H4a2 2 0 0 0-2 2v14h2V3h12V1zm3 4H8a2 2 0 0 0-2 2v14c0 1.1.9 2 2 2h11a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2zm0 16H8V7h11v14z"/></svg>',
  gear: '<svg viewBox="0 0 24 24"><path d="M19.4 13c.04-.3.06-.6.06-1s-.02-.7-.06-1l2.1-1.6a.5.5 0 0 0 .12-.64l-2-3.46a.5.5 0 0 0-.6-.22l-2.5 1a7.3 7.3 0 0 0-1.7-1l-.4-2.65A.5.5 0 0 0 14 2h-4a.5.5 0 0 0-.5.42l-.38 2.65c-.6.25-1.17.6-1.7 1l-2.5-1a.5.5 0 0 0-.6.22l-2 3.46a.5.5 0 0 0 .12.64L4.56 11a7.9 7.9 0 0 0 0 2l-2.1 1.65a.5.5 0 0 0-.12.64l2 3.46c.12.22.38.3.6.22l2.5-1c.53.4 1.1.74 1.7 1l.38 2.65c.04.24.25.42.5.42h4c.25 0 .46-.18.5-.42l.38-2.65c.6-.26 1.17-.6 1.7-1l2.5 1c.22.08.48 0 .6-.22l2-3.46a.5.5 0 0 0-.12-.64L19.4 13zM12 15.5a3.5 3.5 0 1 1 0-7 3.5 3.5 0 0 1 0 7z"/></svg>',
  edit: '<svg viewBox="0 0 24 24"><path d="M3 17.25V21h3.75L17.8 9.94l-3.75-3.75L3 17.25zM20.7 7.04a1 1 0 0 0 0-1.41l-2.34-2.34a1 1 0 0 0-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z"/></svg>',
  pin: '<svg viewBox="0 0 24 24"><path d="M4 4h16v12H4zM2 18h20v2H2zM6 6v8h12V6z"/></svg>',
  sweep:
    '<svg viewBox="0 0 24 24"><path d="M15 16h4v2h-4zm0-8h7v2h-7zm0 4h6v2h-6zM3 18c0 1.1.9 2 2 2h6c1.1 0 2-.9 2-2V8H3v10zM14 5h-3l-1-1H6L5 5H2v2h12z"/></svg>',
  send: '<svg viewBox="0 0 24 24"><path d="M2 21 23 12 2 3v7l15 2-15 2z"/></svg>',
  chevron: '<svg viewBox="0 0 24 24"><path d="M7.4 8.6 12 13.2l4.6-4.6L18 10l-6 6-6-6z"/></svg>',
};

function esc(text: string): string {
  return text.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
}

// ---------------------------------------------------------------------- render

export function renderTasks(container: HTMLElement, view: TasksView, actions: TasksActions) {
  lastView = view;
  lastActions = actions;
  if (root !== container) {
    root = container;
    wire(container);
  }
  const lists = view.lists;
  if (selected && !lists.some((l) => l.id === selected)) selected = null;
  const list = lists.find((l) => l.id === selected) ?? null;
  const scope = list ? [list] : lists;
  const named = !list && lists.length > 1;

  const active = scope.flatMap((l) => l.tasks.filter((t) => !t.done).map((t) => ({ l, t })));
  const completed = scope
    .flatMap((l) => l.tasks.filter((t) => t.done).map((t) => ({ l, t })))
    .sort((a, b) => (b.t.completedAt ?? b.t.createdAt) - (a.t.completedAt ?? a.t.createdAt));

  if (target && !lists.some((l) => l.id === target)) target = null;
  const composeTo = list ?? lists.find((l) => l.id === target) ?? lists[0] ?? null;

  // Kept across the redraw.
  const draft = (container.querySelector("#composer-input") as HTMLInputElement | null)?.value ?? "";
  const focused = document.activeElement?.id === "composer-input";
  const scroll = container.querySelector(".task-scroll")?.scrollTop ?? 0;

  const accent = list ? list.accent : 0;
  const card = (l: ViewList, t: Task) => {
    const title =
      editing === t.id
        ? `<input class="edit" data-edit="${esc(t.id)}" maxlength="${LIMITS.taskTitle}" value="${esc(t.title)}" />`
        : `<span class="title" title="Double-click to edit">${esc(t.title)}</span>`;
    const chip = t.url ? `<button class="chip" data-act="link" data-url="${esc(t.url)}">${esc(linkHost(t.url))}</button>` : "";
    const owner = named ? `<span class="owner" style="--dot:${ACCENTS[l.accent]}">${esc(l.name)}</span>` : "";
    return `<li class="card-task${t.done ? " done" : ""}" data-id="${esc(t.id)}" data-list="${esc(l.id)}" style="--accent:${ACCENTS[l.accent]};--on-accent:${ON_ACCENT}">
      <button class="check" data-act="toggle" aria-label="${t.done ? "Mark as not done" : "Mark as done"}">${icons.check}</button>
      <div class="text">${title}<div class="meta">${chip}${owner}</div></div>
      <div class="hover-actions">
        <button class="icon" data-act="copy" aria-label="Copy" title="Copy">${icons.copy}</button>
        <button class="icon" data-act="delete" aria-label="Delete" title="Delete">${icons.close}</button>
      </div>
    </li>`;
  };

  const chips = [
    `<button class="lchip${list ? "" : " on"}" data-act="select" data-list="" style="--fill:${ACCENTS[0]}">All</button>`,
    ...lists.map(
      (l) =>
        `<button class="lchip${l.id === selected ? " on" : ""}" data-act="select" data-list="${esc(l.id)}" style="--fill:${ACCENTS[l.accent]}" title="${esc(l.name)}">
          <span class="dot" style="background:${ACCENTS[l.accent]}"></span>${esc(l.name)}<span class="n">${l.tasks.filter((t) => !t.done).length || ""}</span></button>`,
    ),
    `<button class="lchip add" data-act="new-list" aria-label="New list" title="New list">+</button>`,
  ].join("");

  const listBar = list
    ? `<div class="list-bar">
        <span class="list-title" style="color:var(--ink-${list.accent})">${esc(list.name)}${list.daily ? ' <span class="badge">resets every morning</span>' : ""}</span>
        <span class="grow"></span>
        <button class="pill${view.pinned.has(list.id) ? " on" : ""}" data-act="pin" title="Show this list as a widget on the desktop">${icons.pin}${view.pinned.has(list.id) ? "On desktop" : "Pin to desktop"}</button>
        <button class="icon" data-act="edit-list" aria-label="Edit list" title="Rename, colour, delete">${icons.edit}</button>
      </div>`
    : "";

  const empty = !lists.length
    ? `<div class="empty-state"><img src="${catPounce}" alt="" /><p>No lists yet.</p><button class="pill on" data-act="new-list">Make your first list</button></div>`
    : !active.length && !completed.length
      ? `<div class="empty-state"><img src="${catPounce}" alt="" /><p>${list ? "Nothing here yet. What's next?" : "Nothing to do. What's next?"}</p></div>`
      : "";

  const section = (key: "active" | "completed", label: string, count: number, collapsed: boolean, extra = "") =>
    `<div class="section-head"><button class="section-toggle${collapsed ? " collapsed" : ""}" data-act="collapse-${key}">${icons.chevron}${label} (${count})</button>${extra}</div>`;

  container.innerHTML = `<div class="app-shell" style="${ACCENT_INKS.map((c, i) => `--ink-${i}:${c}`).join(";")}">
    <header class="app-top">
      <img src="${logo}" alt="" width="30" height="30" />
      <span class="app-name">TodoWidget</span>
      <span class="status ${view.online ? "on" : "off"}" title="${view.online ? "Up to date" : "Offline: changes sync when you're back online"}"></span>
      <span class="grow"></span>
      <button class="icon" data-act="settings" aria-label="Desktop widgets and settings" title="Desktop widgets and settings">${icons.gear}</button>
    </header>
    <nav class="chips">${chips}</nav>
    ${listBar}
    <div class="task-scroll">
      ${empty}
      ${active.length ? section("active", "Tasks", active.length, activeCollapsed) + (activeCollapsed ? "" : `<ul class="cards">${active.map(({ l, t }) => card(l, t)).join("")}</ul>`) : ""}
      ${
        completed.length
          ? section(
              "completed",
              "Completed",
              completed.length,
              completedCollapsed,
              list ? `<button class="icon small" data-act="clear" aria-label="Clear completed" title="Clear completed">${icons.sweep}</button>` : "",
            ) + (completedCollapsed ? "" : `<ul class="cards">${completed.map(({ l, t }) => card(l, t)).join("")}</ul>`)
          : ""
      }
    </div>
    ${
      undo
        ? `<div class="toast">Task deleted<button data-act="undo">Undo</button></div>`
        : ""
    }
    ${
      composeTo
        ? `<form class="composer-bar" style="--accent:${ACCENTS[composeTo.accent]}">
            ${
              list
                ? ""
                : `<select id="composer-target" aria-label="Add to list">${lists
                    .map((l) => `<option value="${esc(l.id)}"${l.id === composeTo.id ? " selected" : ""}>${esc(l.name)}</option>`)
                    .join("")}</select>`
            }
            <input id="composer-input" placeholder="What's next?" maxlength="${LIMITS.taskTitle}" autocomplete="off" aria-label="New task" />
            <button type="submit" class="send" aria-label="Add task">${icons.send}</button>
          </form>`
        : ""
    }
  </div>`;

  const input = container.querySelector("#composer-input") as HTMLInputElement | null;
  if (input) {
    input.value = draft;
    if (focused) input.focus();
  }
  const scroller = container.querySelector(".task-scroll");
  if (scroller) scroller.scrollTop = scroll;
  const edit = container.querySelector("input.edit") as HTMLInputElement | null;
  if (edit) {
    edit.focus();
    edit.setSelectionRange(edit.value.length, edit.value.length);
  }
  void accent;
}

function redraw() {
  if (root && lastView && lastActions) renderTasks(root, lastView, lastActions);
}

function find(listId: string, taskId: string): Task | undefined {
  return lastView?.lists.find((l) => l.id === listId)?.tasks.find((t) => t.id === taskId);
}

// ---------------------------------------------------------------------- events

function wire(container: HTMLElement) {
  container.addEventListener("click", (e) => {
    const el = (e.target as HTMLElement).closest<HTMLElement>("[data-act]");
    if (!el || !lastActions) return;
    const card = el.closest<HTMLElement>(".card-task");
    const listId = card?.dataset.list ?? "";
    const taskId = card?.dataset.id ?? "";
    const a = lastActions;
    switch (el.dataset.act) {
      case "select":
        selected = el.dataset.list || null;
        if (selected) localStorage.setItem("app:selected", selected);
        else localStorage.removeItem("app:selected");
        editing = null;
        redraw();
        break;
      case "toggle":
        a.act({ type: "toggle", listId, taskId });
        break;
      case "delete": {
        const task = find(listId, taskId);
        if (!task) return;
        a.act({ type: "delete", listId, taskId });
        if (undo) clearTimeout(undo.timer);
        undo = { listId, task, timer: window.setTimeout(() => ((undo = null), redraw()), 6000) };
        redraw();
        break;
      }
      case "undo":
        if (undo) {
          clearTimeout(undo.timer);
          a.restore(undo.listId, undo.task);
          undo = null;
          redraw();
        }
        break;
      case "copy": {
        const task = find(listId, taskId);
        if (task) void navigator.clipboard.writeText(task.url ? `${task.title} ${task.url}` : task.title);
        break;
      }
      case "link":
        e.stopPropagation();
        if (el.dataset.url) a.act({ type: "open-url", url: el.dataset.url });
        break;
      case "clear":
        if (selected) a.act({ type: "clear-completed", listId: selected });
        break;
      case "collapse-active":
        activeCollapsed = !activeCollapsed;
        redraw();
        break;
      case "collapse-completed":
        completedCollapsed = !completedCollapsed;
        redraw();
        break;
      case "pin":
        if (selected) a.togglePin(selected, !lastView!.pinned.has(selected));
        break;
      case "edit-list":
        if (selected) a.editList(selected);
        break;
      case "new-list":
        a.newList();
        break;
      case "settings":
        a.settings();
        break;
    }
  });

  container.addEventListener("dblclick", (e) => {
    const title = (e.target as HTMLElement).closest(".title");
    const card = title?.closest<HTMLElement>(".card-task");
    if (!card) return;
    editing = card.dataset.id!;
    redraw();
  });

  const finishEdit = (input: HTMLInputElement, save: boolean) => {
    const card = input.closest<HTMLElement>(".card-task")!;
    const listId = card.dataset.list!;
    const taskId = input.dataset.edit!;
    const before = find(listId, taskId)?.title;
    editing = null;
    const text = input.value.trim();
    if (save && text && text !== before) lastActions?.act({ type: "edit", listId, taskId, text });
    redraw();
  };

  container.addEventListener("keydown", (e) => {
    const input = e.target as HTMLInputElement;
    if (input.matches?.("input.edit")) {
      if (e.key === "Enter") finishEdit(input, true);
      if (e.key === "Escape") finishEdit(input, false);
    }
  });
  container.addEventListener(
    "blur",
    (e) => {
      const input = e.target as HTMLInputElement;
      if (input.matches?.("input.edit") && editing) finishEdit(input, true);
    },
    true,
  );

  container.addEventListener("change", (e) => {
    const select = e.target as HTMLSelectElement;
    if (select.id === "composer-target") {
      target = select.value;
      redraw();
    }
  });

  container.addEventListener("submit", (e) => {
    e.preventDefault();
    const input = container.querySelector("#composer-input") as HTMLInputElement;
    const text = input.value.trim();
    const listId =
      selected ?? (container.querySelector("#composer-target") as HTMLSelectElement | null)?.value ?? lastView?.lists[0]?.id;
    if (!text || !listId) return;
    lastActions?.act({ type: "add", listId, text });
    input.value = "";
    input.focus();
  });

  // Ctrl+N: straight to typing a task, from anywhere in the window.
  window.addEventListener("keydown", (e) => {
    if (e.ctrlKey && e.key.toLowerCase() === "n" && root?.isConnected) {
      e.preventDefault();
      (root.querySelector("#composer-input") as HTMLInputElement | null)?.focus();
    }
  });
}
