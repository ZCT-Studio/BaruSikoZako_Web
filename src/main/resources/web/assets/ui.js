// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { icon } from "./icons.js";
import { t } from "./i18n.js";

const SVG_ONLY = new Set(["svg", "path"]);

/** Minimal hyperscript helper. Never interprets strings as markup. */
export function el(tag, props, ...children) {
  const node = document.createElement(tag);
  if (props) {
    for (const [key, value] of Object.entries(props)) {
      if (value === null || value === undefined || value === false) continue;
      if (key === "class") node.className = value;
      else if (key === "text") node.textContent = value;
      else if (key === "dataset") Object.assign(node.dataset, value);
      else if (key === "style") Object.assign(node.style, value);
      else if (key.startsWith("on") && typeof value === "function") {
        node.addEventListener(key.slice(2).toLowerCase(), value);
      } else if (key === "html") {
        node.innerHTML = value;
      } else {
        node.setAttribute(key, value === true ? "" : String(value));
      }
    }
  }
  append(node, children);
  return node;
}

function append(node, children) {
  for (const child of children.flat(4)) {
    if (child === null || child === undefined || child === false) continue;
    node.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
}

export function frag(...children) {
  const fragment = document.createDocumentFragment();
  append(fragment, children);
  return fragment;
}

export function clear(node) {
  while (node.firstChild) node.removeChild(node.firstChild);
  return node;
}

/* ------------------------------------------------------------------ formatting */

export function bytes(value) {
  if (value === null || value === undefined) return "—";
  const units = ["B", "KiB", "MiB", "GiB", "TiB"];
  let size = Number(value);
  let unit = 0;
  while (size >= 1024 && unit < units.length - 1) {
    size /= 1024;
    unit++;
  }
  const digits = unit === 0 ? 0 : size >= 100 ? 0 : size >= 10 ? 1 : 2;
  return `${size.toFixed(digits)} ${units[unit]}`;
}

export function duration(millis) {
  if (millis === null || millis === undefined) return "—";
  const value = Number(millis);
  if (value < 1000) return `${value} ms`;
  const seconds = value / 1000;
  if (seconds < 60) return `${seconds.toFixed(1)} s`;
  const minutes = Math.floor(seconds / 60);
  const rest = Math.round(seconds % 60);
  if (minutes < 60) return `${minutes}m ${rest}s`;
  const hours = Math.floor(minutes / 60);
  return `${hours}h ${minutes % 60}m`;
}

export function dateTime(iso) {
  if (!iso) return "—";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "—";
  return new Intl.DateTimeFormat(undefined, {
    year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit", second: "2-digit",
  }).format(date);
}

export function relative(iso) {
  if (!iso) return "—";
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "—";
  const diff = Date.now() - date.getTime();
  const minute = 60_000;
  if (diff < minute) return "<1m";
  if (diff < 60 * minute) return `${Math.floor(diff / minute)}m`;
  if (diff < 24 * 60 * minute) return `${Math.floor(diff / (60 * minute))}h`;
  return `${Math.floor(diff / (24 * 60 * minute))}d`;
}

export function shortId(id) {
  if (!id) return "—";
  const clean = String(id);
  return clean.length <= 12 ? clean : clean.slice(0, 8);
}

export function percent(processed, total) {
  if (!total || total <= 0) return null;
  return Math.max(0, Math.min(100, Math.round((processed / total) * 100)));
}

/* ------------------------------------------------------------------ components */

export function badge(kind, text) {
  return el("span", { class: `badge ${kind}` }, el("span", { class: "dot" }), text);
}

export function statTile(label, value, hint, options = {}) {
  const pct = typeof options.progress === "number" ? Math.max(0, Math.min(100, options.progress)) : null;
  return el("div", { class: "card" },
    el("div", { class: "stat" },
      el("div", { class: "stat-head" },
        el("span", { class: "stat-label", text: label }),
        options.icon ? el("span", { class: "stat-icon" }, icon(options.icon, 14)) : null),
      el("span", { class: "stat-value", text: value }),
      hint ? el("span", { class: "stat-hint", text: hint }) : null,
      pct !== null ? el("div", { class: "stat-bar" }, el("span", { style: { width: `${pct}%` } })) : null));
}

export function emptyState(iconName, title, hint) {
  return el("div", { class: "empty" },
    icon(iconName, 32),
    el("strong", { text: title }),
    hint ? el("span", { class: "small", text: hint }) : null);
}

export function skeleton(width = "60%") {
  return el("div", { class: "skeleton", style: { width } });
}

export function infoBar(kind, title, message, extra) {
  return el("div", { class: `infobar ${kind}` },
    icon(kind === "err" ? "alert" : kind === "warn" ? "alert" : kind === "ok" ? "check" : "info", 18),
    el("div", { class: "body" },
      el("strong", { text: title }),
      message ? el("p", { text: message }) : null,
      extra || null));
}

export function copyButton(text) {
  const button = el("button", {
    class: "btn small ghost", type: "button", title: t("common.copy"),
    onclick: async (event) => {
      event.stopPropagation();
      try {
        await navigator.clipboard.writeText(text);
        toast("ok", t("common.copied"));
      } catch {
        toast("err", t("error.generic"));
      }
    },
  }, icon("copy", 14));
  return button;
}

/* ------------------------------------------------------------------ toasts */

export function toast(kind, title, detail) {
  const root = document.getElementById("toasts");
  let removed = false;
  const dismiss = () => {
    if (removed) return;
    removed = true;
    clearTimeout(timer);
    node.style.opacity = "0";
    node.style.transform = "translateY(6px)";
    node.style.transition = "opacity 160ms ease, transform 160ms ease";
    setTimeout(() => node.remove(), 180);
  };
  const iconName = kind === "ok" ? "check" : (kind === "err" || kind === "warn") ? "alert" : "info";
  const node = el("div", { class: `toast ${kind}` },
    icon(iconName, 16),
    el("div", { class: "text" },
      el("b", { text: title }),
      detail ? el("span", { text: detail }) : null),
    el("button", {
      class: "toast-close", type: "button", "aria-label": t("common.close"),
      onclick: dismiss,
    }, icon("x", 14)));
  root.append(node);
  const timer = setTimeout(dismiss, kind === "err" ? 6500 : 4200);
}

/* ------------------------------------------------------------------ overlay */

let overlayCleanup = null;

function overlayRoot() {
  return document.getElementById("overlay");
}

export function closeOverlay() {
  const root = overlayRoot();
  root.hidden = true;
  clear(root);
  if (overlayCleanup) {
    const cleanup = overlayCleanup;
    overlayCleanup = null;
    cleanup();
  }
}

function trapOverlayKeys(container, onEscape) {
  const focusableSelector = "a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex='-1'])";
  return (event) => {
    if (event.key === "Escape") {
      event.preventDefault();
      onEscape();
      return;
    }
    if (event.key !== "Tab") return;
    const focusables = Array.from(container.querySelectorAll(focusableSelector))
      .filter((node) => node.offsetParent !== null || node === document.activeElement);
    if (!focusables.length) return;
    const first = focusables[0];
    const last = focusables[focusables.length - 1];
    if (event.shiftKey && (document.activeElement === first || !container.contains(document.activeElement))) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  };
}

function attachOverlay(container, { dismissible = true, onDismiss = null, initialFocus = null } = {}) {
  const root = overlayRoot();
  if (overlayCleanup) closeOverlay();
  const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  clear(root);
  root.append(container);
  root.hidden = false;
  root.onclick = (event) => {
    if (event.target === root && dismissible) closeOverlay();
  };
  const keyHandler = trapOverlayKeys(container, closeOverlay);
  document.addEventListener("keydown", keyHandler);
  overlayCleanup = () => {
    document.removeEventListener("keydown", keyHandler);
    root.onclick = null;
    if (onDismiss) onDismiss();
    if (previousFocus && previousFocus.isConnected) previousFocus.focus();
  };
  if (initialFocus) initialFocus.focus();
}

/**
 * Shows a modal. Buttons can be marked primary/danger; a button returning false keeps
 * the dialog open.
 */
export function dialog(options) {
  const buttonRow = el("div", { class: "dialog-foot" });
  const box = el("div", { class: `dialog${options.wide ? " wide" : ""}`, role: "dialog", "aria-modal": "true" },
    el("div", { class: "dialog-head", text: options.title }),
    el("div", { class: "dialog-body" }, options.content || null),
    buttonRow);

  for (const action of options.actions || []) {
    if (action.spacer) {
      buttonRow.append(el("div", { class: "spacer" }));
      continue;
    }
    const button = el("button", {
      class: `btn${action.kind ? " " + action.kind : ""}`,
      type: "button",
      text: action.label,
      disabled: action.disabled === true,
      onclick: async () => {
        if (!action.onClick) {
          closeOverlay();
          return;
        }
        button.disabled = true;
        try {
          const keepOpen = await action.onClick();
          if (keepOpen !== false) closeOverlay();
        } finally {
          button.disabled = false;
        }
      },
    });
    if (action.ref) action.ref(button);
    buttonRow.append(button);
  }

  const focusTarget = box.querySelector("input, button.primary, button");
  attachOverlay(box, {
    dismissible: options.dismissible !== false,
    onDismiss: options.onDismiss,
    initialFocus: focusTarget,
  });
  return box;
}

export function drawer(options) {
  const closeBtn = el("button", {
    class: "btn icon-only ghost", type: "button", "aria-label": t("common.close"),
    onclick: closeOverlay,
  }, icon("x", 16));
  const panel = el("aside", { class: "drawer", role: "dialog", "aria-modal": "true" },
    el("div", { class: "drawer-head" },
      el("div", { style: { flex: "1", minWidth: "0" } },
        el("h3", { text: options.title }),
        options.subtitle ? el("div", { class: "small muted", text: options.subtitle }) : null),
      closeBtn),
    el("div", { class: "drawer-body" }, options.content || null),
    options.footer ? el("div", { class: "drawer-foot" }, options.footer) : null);

  attachOverlay(panel, { initialFocus: closeBtn });
  return panel;
}

/** Two-step confirmation dialog; resolves to true only when confirmed. */
export function confirmDialog(options) {
  return new Promise((resolve) => {
    let settled = false;
    const settle = (value) => {
      if (settled) return;
      settled = true;
      resolve(value);
    };
    const actions = (options.actions || []).map((action) => ({
      ...action,
      onClick: async () => {
        const allowed = action.onClick ? await action.onClick() : true;
        if (allowed === false) return false;
        settle(Boolean(action.onClick));
        return true;
      },
    }));
    dialog({
      title: options.title,
      content: options.content,
      wide: options.wide,
      actions,
      onDismiss: () => settle(false),
    });
  });
}

export function field(label, control, hint, error) {
  return el("div", { class: "field" },
    el("label", { text: label }),
    control,
    hint ? el("span", { class: "hint", text: hint }) : null,
    error ? el("span", { class: "error", text: error }) : null);
}

export function switchControl(checked, onChange, label) {
  const button = el("button", {
    class: "switch", type: "button", role: "switch",
    "aria-checked": checked ? "true" : "false",
    "aria-label": label || "",
    onclick: () => {
      const next = button.getAttribute("aria-checked") !== "true";
      button.setAttribute("aria-checked", next ? "true" : "false");
      onChange(next);
    },
  });
  return button;
}

export function segmented(options, value, onChange) {
  const group = el("div", { class: "segmented", role: "group" });
  for (const option of options) {
    const button = el("button", {
      type: "button",
      text: option.label,
      "aria-pressed": option.value === value ? "true" : "false",
      onclick: () => {
        for (const child of group.children) child.setAttribute("aria-pressed", "false");
        button.setAttribute("aria-pressed", "true");
        onChange(option.value);
      },
    });
    group.append(button);
  }
  return group;
}

export function debounce(fn, wait) {
  let timer = null;
  return (...args) => {
    if (timer) clearTimeout(timer);
    timer = setTimeout(() => fn(...args), wait);
  };
}
