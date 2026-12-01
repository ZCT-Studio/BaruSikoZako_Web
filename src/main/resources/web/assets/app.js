// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { api, createEventStream } from "./api.js";
import { getLanguage, setLanguage, t } from "./i18n.js";
import { icon } from "./icons.js";
import { clear, el, toast } from "./ui.js";
import { bootstrapView, loginView, sessionExpiredScreen } from "./views/auth.js";
import { dashboardView } from "./views/dashboard.js";
import { snapshotsView } from "./views/snapshots.js";
import { createView } from "./views/create.js";
import { tasksView } from "./views/tasks.js";
import { auditView } from "./views/audit.js";
import { systemView } from "./views/system.js";

const PAGE_SIZE = 50;
const PREF_THEME = "barusikozako_web.theme";
const PREF_LANG = "barusikozako_web.lang";

const state = {
  session: null,
  status: null,
  game: null,
  audit: [],
  auditSupported: false,
  selectedRepo: null,
  snapshots: { items: [], next: null, loading: false, filter: "" },
  tasks: new Map(),
  taskOrder: [],
  tasksNext: null,
  route: "dashboard",
  streamStatus: "closed",
  latencyMs: null,
  theme: localStorage.getItem(PREF_THEME) || (matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light"),
  latestSnapshotAt: null,
};

let stream = null;
let listeners = new Set();
let snapshotListeners = new Set();
let auditListeners = new Set();
let gameListeners = new Set();
let renderToken = 0;
let shellBuilt = false;

/**
 * Function declarations so the context literal below can reference them before their
 * position in the file; module-level consts would be in the temporal dead zone here.
 */
function tasksSorted() {
  return state.taskOrder.map((id) => state.tasks.get(id)).filter(Boolean);
}

function streamStatusText() {
  if (state.streamStatus === "open") return t("state.connected");
  if (state.streamStatus === "connecting") return t("state.connecting");
  return t("state.disconnected");
}

function addTaskListener(listener) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function addSnapshotListener(listener) {
  snapshotListeners.add(listener);
  return () => snapshotListeners.delete(listener);
}

function addAuditListener(listener) {
  auditListeners.add(listener);
  return () => auditListeners.delete(listener);
}

function addGameListener(listener) {
  gameListeners.add(listener);
  return () => gameListeners.delete(listener);
}

function notifyAudit() {
  for (const listener of auditListeners) {
    try { listener(); } catch (failure) { console.error(failure); }
  }
}

function notifyGame() {
  for (const listener of gameListeners) {
    try { listener(); } catch (failure) { console.error(failure); }
  }
}

function notifySnapshots() {
  for (const listener of snapshotListeners) {
    try {
      listener();
    } catch (failure) {
      console.error(failure);
    }
  }
}

/** Reloads the snapshot list and repaints whichever view is listening. */
async function refreshSnapshots() {
  await ensureSnapshots({});
  notifySnapshots();
}

function afterMutation() {
  refreshSnapshots();
  ensureTasks({});
}

function persistPreferences() {
  localStorage.setItem(PREF_THEME, state.theme);
  localStorage.setItem(PREF_LANG, getLanguage());
}

function setTheme(theme) {
  applyTheme(theme);
  if (shellBuilt) rerender(true);
}

const ctx = {
  api,
  state,
  t,
  go,
  reload: () => location.reload(),
  rerender,
  setSession,
  enterApp,
  ensureStatus,
  ensureSnapshots,
  ensureTasks,
  tasksSorted,
  streamStatusText,
  addTaskListener,
  addSnapshotListener,
  addAuditListener,
  addGameListener,
  refreshSnapshots,
  afterMutation,
  persistPreferences,
  setTheme,
};

/* ------------------------------------------------------------------ preferences */

function applyTheme(theme) {
  state.theme = theme === "dark" ? "dark" : "light";
  document.documentElement.dataset.theme = state.theme;
  localStorage.setItem(PREF_THEME, state.theme);
}

/* ------------------------------------------------------------------ data */

async function ensureStatus(force = false) {
  if (state.status && !force) return { ok: true };
  try {
    const payload = await api.get("/api/v1/status");
    state.status = payload;
    if (payload?.game) state.game = payload.game;
    state.auditSupported = Boolean(payload?.auditSupported);
    return { ok: true };
  } catch (failure) {
    return { ok: false, error: failure.text ? failure.text() : t("error.network") };
  }
}

async function ensureSnapshots(options = {}) {
  const bucket = state.snapshots;
  if (bucket.loading) return { ok: true };
  const cursor = options.more ? bucket.next : null;
  if (options.more && !cursor) return { ok: true };
  bucket.loading = true;
  try {
    const query = new URLSearchParams({ limit: String(PAGE_SIZE) });
    if (cursor) query.set("cursor", cursor);
    if (state.selectedRepo) query.set("repository", state.selectedRepo);
    const payload = await api.get(`/api/v1/snapshots?${query}`);
    const items = payload.items || [];
    bucket.items = options.more ? bucket.items.concat(items) : items;
    bucket.next = payload.next || null;
    state.latestSnapshotAt = bucket.items[0]?.createdAt || null;
    return { ok: true };
  } catch (failure) {
    return { ok: false, error: failure.text ? failure.text() : t("error.network") };
  } finally {
    bucket.loading = false;
  }
}

async function ensureTasks(options = {}) {
  const cursor = options.more ? state.tasksNext : null;
  try {
    const query = new URLSearchParams({ limit: String(PAGE_SIZE) });
    if (cursor) query.set("cursor", cursor);
    if (state.selectedRepo) query.set("repository", state.selectedRepo);
    const payload = await api.get(`/api/v1/tasks?${query}`);
    if (!options.more) {
      state.tasks.clear();
      state.taskOrder = [];
    }
    for (const task of payload.items || []) upsertTask(task, { silent: true });
    state.tasksNext = payload.next || null;
    return { ok: true };
  } catch (failure) {
    return { ok: false, error: failure.text ? failure.text() : t("error.network") };
  }
}

function upsertTask(task, options = {}) {
  if (!task || !task.id) return;
  if (!state.tasks.has(task.id)) state.taskOrder.unshift(task.id);
  state.tasks.set(task.id, task);
  if (!options.silent) notifyTasks();
}

function removeTask(id) {
  state.tasks.delete(id);
  state.taskOrder = state.taskOrder.filter((value) => value !== id);
  notifyTasks();
}

function replaceTasks(tasks) {
  state.tasks.clear();
  state.taskOrder = [];
  for (const task of tasks || []) {
    state.tasks.set(task.id, task);
    state.taskOrder.push(task.id);
  }
  notifyTasks();
}

function notifyTasks() {
  for (const listener of listeners) {
    try {
      listener();
    } catch (failure) {
      console.error(failure);
    }
  }
}

/* ------------------------------------------------------------------ session */

function setSession(session) {
  state.session = session;
  api.csrf = session?.csrfToken || null;
}

api.onUnauthorized = () => {
  if (!state.session) return;
  state.session = null;
  api.csrf = null;
  stopStream();
  mount(sessionExpiredScreen(ctx));
};

async function enterApp() {
  const result = await ensureStatus(true);
  if (!result.ok) toast("warn", result.error);
  await ensureTasks({});
  buildShell();
  startStream();
  startLatencyProbe();
  showRoute();
}

function startStream() {
  if (stream) return;
  stream = createEventStream({
    onStatus: (status) => {
      state.streamStatus = status === "open" ? "open" : status === "connecting" ? "connecting" : "disconnected";
      updateStreamChip();
      notifyTasks();
    },
    onEvent: (name, data) => {
      if (name === "snapshot") {
        replaceTasks(data.tasks);
      } else if (name === "task") {
        upsertTask(data);
        // Backup and delete change the snapshot list; repaint it once they settle.
        if (data.phase === "TERMINAL" && (data.kind === "BACKUP" || data.kind === "DELETE")) {
          refreshSnapshots();
        }
      } else if (name === "evicted") {
        removeTask(data.id);
      } else if (name === "game") {
        state.game = data;
        notifyGame();
      } else if (name === "audit") {
        state.auditSupported = true;
        state.audit = [data, ...state.audit].slice(0, 120);
        notifyAudit();
      } else if (name === "stream") {
        if (data.stream === "session-expired") {
          mount(sessionExpiredScreen(ctx));
          stopStream();
        } else if (data.stream === "overflow") {
          toast("warn", t("error.server_busy"));
        } else if (data.stream === "closed") {
          toast("warn", t("tasks.streamClosed"));
          if (stream) stream.reconnect(data.retryInMillis);
        }
      }
    },
  });
}

function stopStream() {
  if (stream) {
    stream.close();
    stream = null;
  }
  if (latencyTimer) {
    clearInterval(latencyTimer);
    latencyTimer = null;
  }
}

/* ------------------------------------------------------------------ shell */

const chrome = { title: null, subtitle: null, nav: new Map(), themeSlot: null, roleNode: null };

function navItem(route, iconName, label) {
  const labelNode = el("span", { class: "label", text: label });
  const button = el("button", {
    class: "nav-item", type: "button", dataset: { route },
    onclick: () => go(route),
  }, icon(iconName, 16), labelNode);
  chrome.nav.set(route, { button, labelNode });
  return button;
}

function buildShell() {
  const root = document.getElementById("root");
  clear(root);
  chrome.nav.clear();
  chrome.roleNode = el("div", {
    class: "user-role",
    text: t(`system.role.${state.session?.role === "admin" ? "admin" : "viewer"}`),
  });
  chrome.themeSlot = el("button", {
    class: "btn icon-only ghost", type: "button", title: t("system.theme"),
    onclick: () => ctx.setTheme(state.theme === "dark" ? "light" : "dark"),
  });
  const nav = el("aside", { class: "nav" },
    el("div", { class: "brand" },
      el("div", { class: "brand-text" },
        el("span", { class: "brand-title", text: t("app.name") }),
        el("span", { class: "brand-sub", text: t("app.subtitle") }))),
    el("div", { class: "nav-group", text: t("nav.groupMain") }),
    navItem("dashboard", "home", t("nav.dashboard")),
    navItem("snapshots", "database", t("nav.snapshots")),
    navItem("create", "plus", t("nav.create")),
    navItem("tasks", "activity", t("nav.tasks")),
    navItem("audit", "file", t("nav.audit")),
    el("div", { class: "nav-group", text: t("nav.groupSystem") }),
    navItem("system", "settings", t("nav.system")),
    el("div", { class: "nav-spacer" }),
    el("div", { class: "nav-foot" },
      el("div", { class: "user-chip" },
        el("div", { class: "avatar", text: (state.session?.username || "?").slice(0, 1).toUpperCase() }),
        el("div", { class: "text", style: { minWidth: "0" } },
          el("div", { class: "user-name", text: state.session?.username || "—" }),
          chrome.roleNode)),
      chrome.themeSlot));

  chrome.title = el("h1", { text: t(`nav.${state.route}`) });
  // The listener address is already in the settings page; the title bar shows the host mod instead.
  chrome.subtitle = el("span", { class: "sub", text: hostLabel() });
  const streamChip = el("span", { class: "chip", id: "stream-chip" });

  const content = el("div", { class: "view", id: "view" });
  const main = el("div", { class: "main" },
    el("header", { class: "titlebar" },
      chrome.title,
      chrome.subtitle,
      el("div", { class: "spacer" }),
      streamChip,
      el("button", {
        class: "btn icon-only", type: "button", title: t("common.refresh"),
        onclick: () => rerender(true),
      }, icon("refresh", 15))),
    content);

  root.append(el("div", { class: "shell" }, nav, main));
  shellBuilt = true;
  refreshChrome();
}

/** Re-labels navigation and status after a language or theme change. */
function refreshChrome() {
  if (!shellBuilt) return;
  if (chrome.title) chrome.title.textContent = t(`nav.${state.route}`);
  if (chrome.subtitle) chrome.subtitle.textContent = hostLabel();
  if (chrome.roleNode) {
    chrome.roleNode.textContent = t(`system.role.${state.session?.role === "admin" ? "admin" : "viewer"}`);
  }
  for (const [route, entry] of chrome.nav) {
    entry.labelNode.textContent = t(`nav.${route}`);
    entry.button.setAttribute("aria-current", route === state.route ? "page" : "");
  }
  if (chrome.themeSlot) {
    clear(chrome.themeSlot);
    chrome.themeSlot.append(icon(state.theme === "dark" ? "sun" : "moon", 15));
  }
  updateStreamChip();
}

function hostLabel() {
  const version = state.status?.version?.modVersion;
  return version ? `BaruSikoZako ${version}` : "BaruSikoZako";
}

function updateStreamChip() {
  const chip = document.getElementById("stream-chip");
  if (!chip) return;
  clear(chip);
  const online = state.streamStatus === "open";
  const text = !online
    ? ctx.streamStatusText()
    : state.latencyMs === null
      ? t("state.connected")
      : t("state.latency", { value: state.latencyMs });
  chip.append(icon(online ? "wifi" : "wifiOff", 13), el("span", { text }));
  chip.style.color = online ? "var(--ok)" : "var(--warn)";
}

/**
 * 延迟用一次极轻的往返测量；五秒一次，开销可以忽略。
 * 事件流断开时保留测量，但标签会回到"未连接"。
 */
let latencyTimer = null;

function startLatencyProbe() {
  if (latencyTimer) return;
  const probe = async () => {
    const started = performance.now();
    try {
      await api.get("/api/v1/ping");
      state.latencyMs = Math.max(1, Math.round(performance.now() - started));
    } catch (failure) {
      state.latencyMs = null;
    }
    updateStreamChip();
  };
  probe();
  latencyTimer = setInterval(probe, 5000);
}

/* ------------------------------------------------------------------ routing */

const VIEWS = {
  dashboard: dashboardView,
  snapshots: snapshotsView,
  create: createView,
  tasks: tasksView,
  audit: auditView,
  system: systemView,
};

function go(name) {
  const target = VIEWS[name] ? name : "dashboard";
  if (location.hash !== `#/${target}`) {
    location.hash = `#/${target}`;
    return;
  }
  state.route = target;
  showRoute();
}

function parseRoute() {
  const raw = location.hash.replace(/^#\/?/, "").split("?")[0];
  return VIEWS[raw] ? raw : "dashboard";
}

async function showRoute() {
  if (!state.session) return;
  state.route = parseRoute();
  listeners = new Set();
  snapshotListeners = new Set();
  auditListeners = new Set();
  gameListeners = new Set();
  if (!shellBuilt) buildShell();
  else refreshChrome();
  await mountView();
}

async function mountView() {
  const container = document.getElementById("view");
  if (!container) return;
  const token = ++renderToken;
  const view = VIEWS[state.route];
  container.replaceChildren(el("div", { class: "view-inner" },
    el("div", { class: "card" }, el("div", { class: "card-body" }, el("div", { class: "skeleton" })))));
  let element;
  try {
    element = await view(ctx);
  } catch (failure) {
    element = el("div", { class: "view-inner" },
      el("div", { class: "card" }, el("div", { class: "card-body", text: failure?.message || t("error.generic") })));
  }
  if (token !== renderToken) return;
  container.replaceChildren(element);
}

async function rerender(force = false) {
  if (!state.session) return;
  if (force) await ensureStatus(true);
  refreshChrome();
  await mountView();
}

function mount(element) {
  const root = document.getElementById("root");
  shellBuilt = false;
  clear(root);
  root.append(element);
}

/* ------------------------------------------------------------------ boot */

async function boot() {
  setLanguage(localStorage.getItem(PREF_LANG) || (navigator.language.startsWith("zh") ? "zh" : "en"));
  applyTheme(state.theme);
  try {
    const session = await api.get("/api/v1/session");
    if (session?.authenticated) {
      setSession(session);
      await enterApp();
      return;
    }
    if (session?.bootstrapRequired && session?.enrollmentActive) {
      mount(bootstrapView(ctx, session));
      return;
    }
    mount(loginView(ctx));
  } catch (failure) {
    mount(el("div", { class: "auth" },
      el("div", { class: "auth-card" },
        el("div", { class: "auth-brand" },
          el("div", { class: "brand-mark" }, icon("alert", 18)),
          el("div", {}, el("h1", { text: t("error.network") }),
            el("p", { text: failure?.text ? failure.text() : "" }))),
        el("button", { class: "btn primary", type: "button", text: t("common.retry"), onclick: () => location.reload() }))));
  }
}

window.addEventListener("hashchange", () => showRoute());
window.addEventListener("beforeunload", () => stopStream());
boot();
