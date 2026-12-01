// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { newIdempotencyKey } from "./api.js";
import { t } from "./i18n.js";
import { icon } from "./icons.js";
import {
  badge, bytes, clear, confirmDialog, copyButton, dateTime, dialog, duration, el, percent, shortId, toast,
} from "./ui.js";

export const enc = encodeURIComponent;

export function capabilityChips(capabilities) {
  const row = el("div", { class: "row tight" });
  for (const kind of ["BACKUP", "VERIFY", "RESTORE", "DELETE"]) {
    const state = capabilities?.[kind];
    const variant = state === "AVAILABLE" ? "ok" : state === "UNSUPPORTED" ? "muted" : "warn";
    row.append(badge(variant, t(`dash.capability.${kind}`)));
  }
  return row;
}

export function phaseBadge(task) {
  const phase = task.phase || "QUEUED";
  const variant = phase === "TERMINAL" ? "muted"
    : phase === "COMMITTING" ? "info"
      : phase === "RUNNING" ? "info" : "warn";
  return badge(variant, t(`tasks.phase.${phase}`));
}

export function resultBadge(result) {
  if (!result) return null;
  const mapping = {
    backup_committed: "ok", verification_complete: "ok", restored: "ok", deleted: "ok",
    restore_queued: "info", failed: "err", cancelled: "muted", commit_uncertain: "warn",
  };
  return badge(mapping[result.type] || "muted", t(`tasks.result.${result.type}`));
}

export function progressBar(task) {
  const value = percent(task.processedBytes, task.totalBytes);
  if (task.phase === "TERMINAL") return null;
  return el("div", { class: `progress${value === null ? " indeterminate" : ""}` },
    el("span", { style: value === null ? {} : { width: `${value}%` } }));
}

export function taskRow(ctx, task, options = {}) {
  const title = el("div", { class: "task-title" },
    el("span", { class: "badge info", text: t(`tasks.kind.${task.kind}`) }),
    phaseBadge(task),
    el("span", { class: "mono muted", text: shortId(task.id) }));
  const meta = el("div", { class: "task-meta" },
    [
      task.operator ? `${t("tasks.operator")}: ${task.operator}` : null,
      task.submittedAt ? `${t("tasks.submitted")} ${dateTime(task.submittedAt)}` : null,
      task.elapsedMillis !== null && task.elapsedMillis !== undefined
        ? `${t("tasks.elapsed")}: ${duration(task.elapsedMillis)}` : null,
    ].filter(Boolean).join("  ·  "));

  const body = el("div", { class: "task-body" }, title, meta);
  if (task.phase !== "TERMINAL") {
    body.append(progressBar(task));
    const detail = task.totalBytes
      ? `${bytes(task.processedBytes)} / ${bytes(task.totalBytes)}`
      : `${bytes(task.processedBytes)}`;
    body.append(el("div", { class: "small muted", text: detail }));
  }

  const side = el("div", { class: "task-side" });
  const result = resultBadge(task.result);
  if (result) side.append(result);
  if (options.onOpen) {
    side.append(el("button", {
      class: "btn small ghost", type: "button", title: t("tasks.resultTitle"),
      onclick: (event) => {
        event.stopPropagation();
        options.onOpen(task);
      },
    }, icon("chevronRight", 14)));
  }
  if (options.onCancel && task.phase !== "TERMINAL" && ctx.state.session?.role === "admin") {
    side.append(el("button", {
      class: "btn small ghost", type: "button", title: t("tasks.cancel"),
      onclick: async (event) => {
        event.stopPropagation();
        await cancelTask(ctx, task);
      },
    }, icon("x", 14)));
  }
  return el("div", { class: "list-item" }, body, side);
}

export async function cancelTask(ctx, task) {
  try {
    const response = await ctx.api.post(`/api/v1/tasks/${enc(task.id)}/cancel`, {});
    if (response?.status === "REQUESTED") toast("info", t("tasks.cancelledHint"));
    else if (response?.status === "TOO_LATE") toast("warn", t("tasks.result.commit_uncertain"));
    else toast("warn", t("error.task_not_found"));
  } catch (failure) {
    toast("err", failure.text ? failure.text() : t("error.generic"));
  }
}

export function resultPanel(task) {
  const result = task.result;
  const container = el("div", { class: "card" });
  const head = el("div", { class: "card-head" },
    el("h3", { class: "card-title", text: t("tasks.resultTitle") }),
    el("div", { class: "card-actions" }, result ? resultBadge(result) : badge("warn", t("common.unknown"))));
  const body = el("div", { class: "card-body" });
  const list = el("dl", { class: "kv" });
  const add = (label, value, { mono = false, copy = false } = {}) => {
    if (value === null || value === undefined || value === "") return;
    const text = String(value);
    const dd = el("dd", { class: mono ? "mono" : null },
      copy ? el("span", { class: "kv-copy" }, el("span", { text }), copyButton(text)) : text);
    list.append(el("dt", { text: label }), dd);
  };
  add(t("snap.id"), task.id, { mono: true, copy: true });
  add(t("tasks.phase.TERMINAL"), t(`tasks.phase.${task.phase}`));
  add(t("tasks.elapsed"), duration(task.elapsedMillis));
  add(t("tasks.operator"), task.operator);
  if (result) {
    add(t("tasks.resultType"), t(`tasks.result.${result.type}`));
    add(t("snap.id"), result.snapshotId, { mono: true, copy: true });
    add(t("dash.restoreTarget"), result.targetId);
    add(t("snap.logical"), result.logicalBytes === null ? null : bytes(result.logicalBytes));
    add(t("snap.archive"), result.archiveBytes === null ? null : bytes(result.archiveBytes));
    add(t("tasks.level"), result.level);
    add(t("tasks.entries"), result.entries);
    add(t("tasks.bytes"), result.bytes === null ? null : bytes(result.bytes));
    add(t("tasks.relaxedFiles"), result.relaxedFiles);
    add(t("tasks.failure"), result.failure);
  }
  if (result?.type === "restore_queued") {
    body.append(el("div", { class: "bar" }, icon("info", 14), t("tasks.restartHint")));
  }
  body.append(list);
  container.append(head, body);
  return container;
}

export function openResult(ctx, task) {
  dialog({
    title: t("tasks.resultTitle"),
    wide: true,
    content: resultPanel(task),
    actions: [{ label: t("common.close") }],
  });
}

/* ------------------------------------------------------------------ operations */

async function requestConfirmation(ctx, action, snapshot, targetId) {
  return ctx.api.post("/api/v1/confirmations", {
    action,
    repositoryId: snapshot.repositoryId,
    snapshotId: snapshot.id,
    targetId: targetId || undefined,
  });
}

export async function submitVerify(ctx, snapshot, level) {
  try {
    const response = await ctx.api.post(
      `/api/v1/snapshots/${enc(snapshot.repositoryId)}/${enc(snapshot.id)}/verify`,
      { level },
      { idempotencyKey: newIdempotencyKey() });
    toast("ok", t("snap.verifyAccepted"), response?.taskId ? shortId(response.taskId) : null);
    ctx.afterMutation();
  } catch (failure) {
    toast("err", failure.text ? failure.text() : t("error.generic"));
  }
}

export function openVerify(ctx, snapshot) {
  let level = "FULL";
  const group = el("div", { class: "segmented" });
  for (const value of ["QUICK", "FULL"]) {
    const button = el("button", {
      type: "button",
      text: value === "QUICK" ? "Quick" : "Full",
      "aria-pressed": value === level ? "true" : "false",
      onclick: () => {
        level = value;
        for (const child of group.children) child.setAttribute("aria-pressed", "false");
        button.setAttribute("aria-pressed", "true");
      },
    });
    group.append(button);
  }
  dialog({
    title: t("snap.verify"),
    content: el("div", { class: "field" },
      el("p", { class: "small muted", text: t("snap.id") + ": " + snapshot.id }),
      group),
    actions: [
      { label: t("common.cancel") },
      { label: t("common.confirm"), kind: "primary", onClick: async () => {
        await submitVerify(ctx, snapshot, level);
        return true;
      } },
    ],
  });
}

export async function confirmDelete(ctx, snapshot) {
  const expected = snapshot.id.slice(0, 8).toLowerCase();
  const input = el("input", { class: "input", autocomplete: "off", spellcheck: "false" });
  const errorEl = el("span", { class: "error hidden" });
  let deleteBtn = null;

  input.addEventListener("input", () => {
    input.classList.remove("invalid");
    errorEl.classList.add("hidden");
    errorEl.textContent = "";
  });
  input.addEventListener("keydown", (event) => {
    if (event.key === "Enter") {
      event.preventDefault();
      if (deleteBtn && !deleteBtn.disabled) deleteBtn.click();
    }
  });

  const content = el("div", { class: "field" },
    el("p", { class: "small", text: t("confirm.deleteBody", { id: shortId(snapshot.id) }) }),
    el("p", { class: "small muted", text: t("confirm.deleteHint") }),
    input,
    errorEl);

  await confirmDialog({
    title: t("confirm.deleteTitle"),
    content,
    actions: [
      { label: t("common.cancel") },
      {
        label: t("confirm.deleteAction"),
        kind: "danger",
        ref: (btn) => { deleteBtn = btn; },
        onClick: async () => {
          if (input.value.trim().toLowerCase() !== expected) {
            input.classList.add("invalid");
            errorEl.textContent = t("confirm.mismatch");
            errorEl.classList.remove("hidden");
            input.focus();
            return false;
          }
          try {
            const confirmation = await requestConfirmation(ctx, "delete", snapshot);
            await ctx.api.del(
              `/api/v1/snapshots/${enc(snapshot.repositoryId)}/${enc(snapshot.id)}`,
              { confirmToken: confirmation.token, idempotencyKey: newIdempotencyKey() });
            toast("ok", t("snap.deleteAccepted"), shortId(snapshot.id));
            ctx.afterMutation();
            return true;
          } catch (failure) {
            const msg = failure.text ? failure.text() : t("error.generic");
            errorEl.textContent = msg;
            errorEl.classList.remove("hidden");
            toast("err", msg);
            return false;
          }
        },
      },
    ],
  });
}

export async function confirmRestore(ctx, snapshot) {
  let acknowledged = false;
  const game = ctx.state.game;
  const onlinePlayers = game?.available ? (game.onlinePlayerCount || 0) : 0;
  let announcePlayers = onlinePlayers > 0;

  const target = el("input", { class: "input", value: ctx.state.status?.integration?.restoreTargetId || "world" });
  const checkbox = el("input", { type: "checkbox", id: "restore-ack" });
  const announceCheckbox = el("input", { type: "checkbox", checked: announcePlayers });
  announceCheckbox.addEventListener("change", () => { announcePlayers = announceCheckbox.checked; });
  const errorEl = el("span", { class: "error hidden" });
  checkbox.addEventListener("change", () => {
    acknowledged = checkbox.checked;
    if (acknowledged) {
      errorEl.classList.add("hidden");
      errorEl.textContent = "";
    }
  });
  const content = el("div", { class: "field" },
    el("div", { class: "infobar warn" }, icon("alert", 18),
      el("div", { class: "body" },
        el("strong", { text: t("confirm.restoreTitle") }),
        el("p", { text: t("confirm.restoreWarning") }))),
    onlinePlayers > 0
      ? el("div", { class: "infobar err" }, icon("user", 18),
        el("div", { class: "body" },
          el("strong", { text: t("dash.players") + `: ${onlinePlayers}` }),
          el("p", { text: t("confirm.restorePlayersOnline", { count: onlinePlayers }) })))
      : null,
    el("p", { class: "small", text: t("confirm.restoreBody", { id: shortId(snapshot.id) }) }),
    el("label", { class: "small muted", text: t("confirm.restoreTarget") }),
    target,
    el("label", { class: "row tight small" }, checkbox, el("span", { text: t("confirm.restoreAck") })),
    onlinePlayers > 0
      ? el("label", { class: "row tight small" }, announceCheckbox, el("span", { text: t("confirm.restoreAnnounce") }))
      : null,
    errorEl);

  await confirmDialog({
    title: t("confirm.restoreTitle"),
    wide: true,
    content,
    actions: [
      { label: t("common.cancel") },
      {
        label: t("confirm.restoreAction"),
        kind: "primary",
        onClick: async () => {
          if (!acknowledged) {
            errorEl.textContent = t("confirm.restoreAck");
            errorEl.classList.remove("hidden");
            checkbox.focus();
            return false;
          }
          try {
            const value = target.value.trim() || "world";
            const confirmation = await requestConfirmation(ctx, "restore", snapshot, value);
            const response = await ctx.api.post(
              `/api/v1/snapshots/${enc(snapshot.repositoryId)}/${enc(snapshot.id)}/restore`,
              { targetId: value },
              { confirmToken: confirmation.token, idempotencyKey: newIdempotencyKey() });
            if (announcePlayers) {
              try {
                await ctx.api.post("/api/v1/messages", {
                  target: "PLAYERS",
                  message: `[BaruSikoZako Web] Restore queued for snapshot ${shortId(snapshot.id)}. Restart required.`,
                });
              } catch { /* non-fatal */ }
            }
            toast("ok", t("snap.restoreAccepted"), response?.taskId ? shortId(response.taskId) : null);
            ctx.afterMutation();
            return true;
          } catch (failure) {
            const msg = failure.text ? failure.text() : t("error.generic");
            errorEl.textContent = msg;
            errorEl.classList.remove("hidden");
            toast("err", msg);
            return false;
          }
        },
      },
    ],
  });
}

export function snapshotActions(ctx, snapshot, { compact = false } = {}) {
  const row = el("div", { class: "row tight" });
  const admin = ctx.state.session?.role === "admin";
  const capabilities = ctx.state.status?.capabilities || {};
  const disabled = (kind) => !admin || capabilities[kind] === "UNSUPPORTED";

  row.append(el("button", {
    class: compact ? "btn small ghost" : "btn small", type: "button",
    title: t("snap.verify"), disabled: disabled("VERIFY"),
    onclick: (event) => { event.stopPropagation(); openVerify(ctx, snapshot); },
  }, icon("shield", 14), compact ? null : t("snap.verify")));

  row.append(el("button", {
    class: compact ? "btn small ghost" : "btn small", type: "button",
    title: t("snap.restore"), disabled: disabled("RESTORE"),
    onclick: (event) => { event.stopPropagation(); confirmRestore(ctx, snapshot); },
  }, icon("rotate", 14), compact ? null : t("snap.restore")));

  row.append(el("button", {
    class: compact ? "btn small ghost danger" : "btn small danger", type: "button",
    title: t("snap.delete"), disabled: disabled("DELETE"),
    onclick: (event) => { event.stopPropagation(); confirmDelete(ctx, snapshot); },
  }, icon("trash", 14), compact ? null : t("snap.delete")));

  return row;
}

export function snapshotDrawer(ctx, snapshot) {
  const detail = el("dl", { class: "kv" });
  const add = (label, value, mono, copy = false) => {
    if (value === null || value === undefined || value === "") return;
    const text = String(value);
    const dd = el("dd", { class: mono ? "mono" : null },
      copy ? el("span", { class: "kv-copy" }, el("span", { text }), copyButton(text)) : text);
    detail.append(el("dt", { text: label }), dd);
  };
  add(t("snap.id"), snapshot.id, true, true);
  add(t("snap.repository"), snapshot.repositoryId, true, true);
  add(t("snap.time"), dateTime(snapshot.createdAt));
  add(t("snap.source"), snapshot.sourceId);
  add(t("snap.consistency"), snapshot.consistency === "RELAXED" ? t("snap.relaxed") : t("snap.strict"));
  add(t("snap.layout"), snapshot.layout);
  add(t("snap.archive"), snapshot.archiveBytes === null ? null : bytes(snapshot.archiveBytes));
  add(t("snap.logical"), snapshot.logicalBytes === null ? null : bytes(snapshot.logicalBytes));
  add(t("snap.elapsed"), duration(snapshot.elapsedMillis));
  add(t("snap.operator"), snapshot.operator);
  add(t("snap.folder"), snapshot.folderName, true, true);
  add(t("snap.trigger"), [snapshot.trigger?.source, snapshot.trigger?.reason].filter(Boolean).join(" · "));
  // The note lives in trigger metadata, which only the detail response carries.
  add(t("snap.note"), snapshot.trigger?.metadata?.note);

  const metadata = snapshot.trigger?.metadata || {};
  // Fixed order for the fields the host always records, then the rest alphabetically.
  const order = ["gameVersion", "modVersion", "backendVersion", "operator", "operatorUuid"];
  const labels = {
    gameVersion: t("meta.gameVersion"),
    modVersion: t("meta.modVersion"),
    backendVersion: t("meta.backendVersion"),
    operator: t("meta.operator"),
    operatorUuid: t("meta.operatorUuid"),
  };
  const rank = (key) => {
    const index = order.indexOf(key);
    return index < 0 ? order.length : index;
  };
  const metaRows = Object.entries(metadata)
    .filter(([key, value]) => value && key !== "note" && key !== "interface")
    .sort(([left], [right]) => rank(left) - rank(right) || left.localeCompare(right));
  const metadataBlock = metaRows.length
    ? el("div", { class: "field" },
      el("label", { text: t("snap.metadata") }),
      el("div", { class: "list" }, ...metaRows.map(([key, value]) =>
        el("div", { class: "bar" }, el("span", { text: labels[key] || key }), el("span", { class: "spacer" }),
          el("span", { class: "mono", text: String(value) })))))
    : null;

  const panel = el("div", { class: "field" }, detail, metadataBlock);
  return panel;
}

export function renderInto(container, ...children) {
  clear(container);
  for (const child of children.flat()) if (child) container.append(child);
  return container;
}
