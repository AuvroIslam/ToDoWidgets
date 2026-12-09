/**
 * The hub window's own screens: connect (show a code), and once connected, the lists — which sit
 * on the desktop, and making, renaming, recolouring and deleting them. Plain DOM — there are three screens and a handful of controls; a framework would weigh
 * more than all of them together.
 */
import { ACCENT_COUNT, ACCENT_INKS, ACCENTS, LIMITS, ON_ACCENT, type ViewList } from "./model.ts";
import catJump from "./assets/cat_jump.png";
import catSit from "./assets/cat_sit.png";
import logo from "./assets/app_logo.png";

export type ManagerView =
  | { kind: "unconfigured" }
  | { kind: "starting"; message: string | null }
  | { kind: "pairing"; code: string | null; expiresAt: number; message: string | null }
  | {
      kind: "linked";
      ownerName: string;
      online: boolean;
      lists: ViewList[];
      pinned: Set<string>;
      autostart: boolean;
      canCreate: boolean;
    };

/** A list's own settings, as edited here. */
export interface ListSettings {
  name: string;
  accent: number;
  daily: boolean;
}

export interface ManagerActions {
  onBack(): void;
  onTogglePin(listId: string, on: boolean): void;
  onToggleAutostart(on: boolean): void;
  onDisconnect(): void;
  onGetPhoneApp(): void;
  onCreateList(settings: ListSettings): void;
  onUpdateList(listId: string, settings: ListSettings): void;
  onDeleteList(listId: string): void;
}

/**
 * The open list editor, if any. Held here rather than in the DOM because the hub redraws this
 * window whenever anything changes in the cloud, and a name half-typed must survive that.
 */
let editor: ({ listId: string | null; confirmDelete: boolean } & ListSettings) | null = null;

/** Opens the editor for [list], or for a new list when null; used from the tasks screen. */
export function openEditor(list: ({ id: string } & ListSettings) | null, listCount: number) {
  editor = list
    ? { listId: list.id, name: list.name, accent: list.accent, daily: list.daily, confirmDelete: false }
    : { listId: null, name: "", accent: listCount % ACCENT_COUNT, daily: false, confirmDelete: false };
  editorFocus = { start: editor.name.length, end: editor.name.length };
}

type Child = Node | string | null | false | undefined;

function h(tag: string, props: Record<string, unknown> = {}, ...children: Child[]): HTMLElement {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (value == null || value === false) continue;
    if (key.startsWith("on") && typeof value === "function") {
      el.addEventListener(key.slice(2).toLowerCase(), value as EventListener);
    } else if (key === "style" && typeof value === "object") {
      Object.assign(el.style, value);
    } else {
      el.setAttribute(key, value === true ? "" : String(value));
    }
  }
  for (const child of children) if (child) el.append(child);
  return el;
}

let confirmingDisconnect = false;
let editorFocus: { start: number; end: number } | null = null;
let countdown: number | undefined;

export function renderManager(root: HTMLElement, view: ManagerView, actions: ManagerActions) {
  clearInterval(countdown);
  root.replaceChildren(
    h(
      "div",
      { class: "page" },
      h(
        "header",
        { class: "brand" },
        h("img", { src: logo, alt: "", width: 30, height: 30 }),
        h("span", {}, "TodoWidget"),
      ),
      screen(view, actions),
    ),
  );
  if (editor) {
    const field = document.getElementById("list-name") as HTMLInputElement | null;
    if (field && editorFocus) {
      field.focus();
      field.setSelectionRange(editorFocus.start, editorFocus.end);
    }
  }
  if (view.kind === "pairing" && view.code) {
    const tick = () => {
      const el = document.getElementById("expires");
      if (!el) return;
      const minutes = Math.max(1, Math.ceil((view.expiresAt - Date.now()) / 60_000));
      el.textContent = `A new code appears in ${minutes} min.`;
    };
    tick();
    countdown = window.setInterval(tick, 15_000);
  }
}

function screen(view: ManagerView, actions: ManagerActions): HTMLElement {
  switch (view.kind) {
    case "unconfigured":
      return h(
        "section",
        { class: "center" },
        h("img", { class: "cat", src: catSit, alt: "" }),
        h("h1", {}, "Sync isn't set up in this build"),
        h("p", { class: "muted" }, "It needs a Firebase project. See docs/SYNC_SETUP.md in the repository."),
      );

    case "starting":
      return h(
        "section",
        { class: "center" },
        h("div", { class: "spinner" }),
        h("p", { class: "muted" }, view.message ?? "Starting…"),
      );

    case "pairing":
      return h(
        "section",
        { class: "center" },
        h("img", { class: "cat", src: catJump, alt: "" }),
        h("h1", {}, "Connect your phone"),
        view.message ? h("p", { class: "notice" }, view.message) : null,
        h(
          "ol",
          { class: "steps" },
          h("li", {}, "Open TodoWidget on your Android phone."),
          h("li", {}, "Tap ⋮ → Sync & devices, and sign in."),
          h("li", {}, "Under “Connect a PC”, type this code:"),
        ),
        view.code
          ? h("div", { class: "code", "aria-label": `Code ${view.code.split("").join(" ")}` }, view.code)
          : h("div", { class: "code pending" }, h("div", { class: "spinner small" }), "Getting a code…"),
        view.code ? h("p", { class: "muted small", id: "expires" }) : null,
        h(
          "p",
          { class: "muted small" },
          "No TodoWidget on your phone yet? ",
          h("a", { href: "#", onClick: (e: Event) => (e.preventDefault(), actions.onGetPhoneApp()) }, "Get it here"),
          ".",
        ),
      );

    case "linked":
      return linked(view, actions);
  }
}

function linked(view: Extract<ManagerView, { kind: "linked" }>, actions: ManagerActions): HTMLElement {
  const rerender = () => renderManager(document.getElementById("app")!, view, actions);
  // A list deleted elsewhere while its editor was open: nothing left to edit.
  if (editor?.listId && !view.lists.some((l) => l.id === editor!.listId)) editor = null;

  const rows = view.lists.flatMap((list) => {
    if (editor?.listId === list.id) return [listEditor(actions, rerender)];
    const active = list.tasks.filter((t) => !t.done).length;
    const on = view.pinned.has(list.id);
    return [
      h(
        "div",
        { class: "row" },
        h("span", { class: "dot", style: { background: ACCENTS[list.accent], color: ON_ACCENT } }),
        h(
          "button",
          {
            class: "grow plain",
            title: "Rename, colour or delete",
            onClick: () => {
              editor = { listId: list.id, name: list.name, accent: list.accent, daily: list.daily, confirmDelete: false };
              editorFocus = { start: list.name.length, end: list.name.length };
              rerender();
            },
          },
          h("span", { class: "name" }, list.name),
          h(
            "span",
            { class: "muted small" },
            (active === 0 ? "All done" : `${active} to do`) + (list.daily ? " · resets every morning" : ""),
          ),
        ),
        toggle(on, (value) => actions.onTogglePin(list.id, value), `Show ${list.name} on the desktop`),
      ),
    ];
  });
  if (editor && editor.listId === null) rows.push(listEditor(actions, rerender));

  const newButton =
    editor === null && view.canCreate
      ? h(
          "button",
          {
            class: "new-list",
            onClick: () => {
              editor = { listId: null, name: "", accent: view.lists.length % ACCENT_COUNT, daily: false, confirmDelete: false };
              editorFocus = { start: 0, end: 0 };
              rerender();
            },
          },
          "+ New list",
        )
      : null;

  return h(
    "section",
    { class: "stack" },
    h("button", { class: "back", onClick: () => ((editor = null), actions.onBack()) }, "← Back to tasks"),
    h(
      "div",
      { class: "account" },
      h("span", { class: `status ${view.online ? "on" : "off"}` }),
      h(
        "span",
        { class: "grow" },
        h("span", {}, view.ownerName ? `Connected to ${view.ownerName}` : "Connected"),
        h("span", { class: "muted small" }, view.online ? "Up to date" : "Offline. Changes sync when you're back online."),
      ),
    ),
    h("h2", {}, "Your lists"),
    h(
      "p",
      { class: "muted small" },
      "Switch a list on to pin it to the desktop. Click a list to rename, recolour or delete it.",
    ),
    rows.length ? h("div", { class: "card" }, ...rows) : h("div", { class: "card empty muted" }, "No lists yet. Make one here or on your phone."),
    newButton,
    h("h2", {}, "Settings"),
    h(
      "div",
      { class: "card" },
      h(
        "label",
        { class: "row" },
        h("span", { class: "grow" }, h("span", { class: "name" }, "Start with Windows"), h("span", { class: "muted small" }, "Widgets come back after a restart.")),
        toggle(view.autostart, actions.onToggleAutostart, "Start with Windows"),
      ),
    ),
    h(
      "div",
      { class: "footer" },
      confirmingDisconnect
        ? h(
            "span",
            { class: "confirm" },
            "Disconnect this PC from your phone? ",
            h("button", { class: "link danger", onClick: () => ((confirmingDisconnect = false), actions.onDisconnect()) }, "Disconnect"),
            h("button", { class: "link", onClick: () => ((confirmingDisconnect = false), rerender()) }, "Cancel"),
          )
        : h("button", { class: "link danger", onClick: () => ((confirmingDisconnect = true), rerender()) }, "Disconnect this PC"),
    ),
    h("p", { class: "muted small hint" }, "Closing this window keeps TodoWidget running in the tray."),
  );
}

/** Name, colour and "reset every morning" for a new or existing list, plus delete for the latter. */
function listEditor(actions: ManagerActions, rerender: () => void): HTMLElement {
  const e = editor!;
  const isNew = e.listId === null;
  const close = () => {
    editor = null;
    editorFocus = null;
    rerender();
  };
  const save = () => {
    const name = e.name.trim();
    if (!name) return;
    const settings = { name, accent: e.accent, daily: e.daily };
    if (isNew) actions.onCreateList(settings);
    else actions.onUpdateList(e.listId!, settings);
    close();
  };

  const input = h("input", {
    id: "list-name",
    class: "text-field",
    maxlength: LIMITS.listName,
    placeholder: "List name, e.g. Work",
    "aria-label": "List name",
    value: e.name,
  }) as HTMLInputElement;
  input.addEventListener("input", () => {
    e.name = input.value;
    editorFocus = { start: input.selectionStart ?? 0, end: input.selectionEnd ?? 0 };
    saveButton.toggleAttribute("disabled", !input.value.trim());
  });
  input.addEventListener("blur", () => (editorFocus = null));
  input.addEventListener("keydown", (ev) => {
    if (ev.key === "Enter") save();
    if (ev.key === "Escape") close();
  });

  const swatches = ACCENTS.map((color, i) =>
    h(
      "button",
      {
        class: `swatch${i === e.accent ? " picked" : ""}`,
        style: { background: color, color: ACCENT_INKS[i] },
        "aria-label": `Colour ${i + 1}`,
        "aria-pressed": i === e.accent ? "true" : "false",
        onClick: () => {
          e.accent = i;
          rerender();
        },
      },
      i === e.accent ? "✓" : "",
    ),
  );

  const daily = toggle(e.daily, (value) => (e.daily = value), "Reset every morning");
  const saveButton = h("button", { class: "button primary", disabled: !e.name.trim(), onClick: save }, isNew ? "Create" : "Save");

  const remove = isNew
    ? null
    : e.confirmDelete
      ? h(
          "span",
          { class: "confirm small" },
          "Delete it and its tasks everywhere? ",
          h("button", { class: "link danger", onClick: () => (actions.onDeleteList(e.listId!), close()) }, "Delete"),
          h("button", { class: "link", onClick: () => ((e.confirmDelete = false), rerender()) }, "Keep"),
        )
      : h("button", { class: "link danger", onClick: () => ((e.confirmDelete = true), rerender()) }, "Delete list");

  return h(
    "div",
    { class: "editor" },
    h("div", { class: "editor-title" }, isNew ? "New list" : "Edit list"),
    input,
    h("div", { class: "swatches" }, ...swatches),
    h(
      "label",
      { class: "row inline" },
      h(
        "span",
        { class: "grow" },
        h("span", { class: "name" }, "Reset every morning"),
        h("span", { class: "muted small" }, "Ticked tasks untick at 4 am. Good for routines."),
      ),
      daily,
    ),
    h("div", { class: "editor-actions" }, remove, h("span", { class: "grow" }), h("button", { class: "button", onClick: close }, "Cancel"), saveButton),
  );
}

function toggle(on: boolean, onChange: (value: boolean) => void, label: string): HTMLElement {
  const input = h("input", { type: "checkbox", role: "switch", "aria-label": label, checked: on }) as HTMLInputElement;
  input.addEventListener("change", () => onChange(input.checked));
  return h("span", { class: "switch" }, input, h("span", { class: "track" }));
}
