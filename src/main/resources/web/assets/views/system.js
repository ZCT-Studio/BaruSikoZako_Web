// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { getLanguage, setLanguage, t } from "../i18n.js";
import { icon } from "../icons.js";
import { badge, el, field, infoBar, segmented, switchControl, toast } from "../ui.js";

function settingsCard({ iconName, title, desc, action }) {
  return el("div", { class: "settings-card" },
    iconName ? el("div", { class: "settings-card-icon" }, icon(iconName, 18)) : null,
    el("div", { class: "settings-card-body" },
      el("div", { class: "settings-card-title", text: title }),
      desc ? el("div", { class: "settings-card-desc", text: desc }) : null),
    action ? el("div", { class: "settings-card-action" }, action) : null);
}

function settingsExpander({ iconName, title, desc, body, open = true }) {
  const bodyWrap = el("div", { class: "settings-expander-body", hidden: !open }, body);
  const chevron = icon("chevronDown", 15);
  chevron.classList.add("chevron");
  const head = el("button", {
    class: "settings-expander-head",
    type: "button",
    "aria-expanded": open ? "true" : "false",
  },
    iconName ? el("div", { class: "settings-card-icon" }, icon(iconName, 18)) : null,
    el("div", { class: "settings-card-body" },
      el("div", { class: "settings-card-title", text: title }),
      desc ? el("div", { class: "settings-card-desc", text: desc }) : null),
    chevron);
  const wrapper = el("div", { class: "settings-expander", dataset: { open: open ? "true" : "false" } }, head, bodyWrap);
  head.addEventListener("click", () => {
    const next = wrapper.dataset.open !== "true";
    wrapper.dataset.open = next ? "true" : "false";
    head.setAttribute("aria-expanded", next ? "true" : "false");
    bodyWrap.hidden = !next;
  });
  return wrapper;
}

export async function systemView(ctx) {
  await ctx.ensureStatus();
  const session = ctx.state.session;
  const server = ctx.state.status?.server || {};
  const security = server.security || {};
  const view = el("div", { class: "view-inner" });

  /* appearance --------------------------------------------------------- */
  const themeSwitch = switchControl(ctx.state.theme === "dark", (value) => ctx.setTheme(value ? "dark" : "light"),
    t("system.theme"));
  const languageGroup = segmented([
    { value: "zh", label: "中文" },
    { value: "en", label: "English" },
  ], getLanguage(), (value) => {
    setLanguage(value);
    ctx.persistPreferences();
    ctx.rerender(true);
  });

  const appearanceGroup = el("section", { class: "settings-group" },
    el("h3", { class: "settings-group-title", text: t("system.appearance") }),
    settingsCard({
      iconName: ctx.state.theme === "dark" ? "moon" : "sun",
      title: t("system.theme"),
      action: themeSwitch,
    }),
    settingsCard({
      iconName: "settings",
      title: t("system.language"),
      action: languageGroup,
    }));

  /* account ------------------------------------------------------------ */
  const passwordFeedback = el("div", {});
  const currentPassword = el("input", { class: "input", type: "password", autocomplete: "current-password" });
  const newPassword = el("input", { class: "input", type: "password", autocomplete: "new-password" });
  const confirmPassword = el("input", { class: "input", type: "password", autocomplete: "new-password" });
  const savePassword = el("button", { class: "btn primary", type: "button", text: t("system.save") });

  savePassword.addEventListener("click", async () => {
    passwordFeedback.replaceChildren();
    if (newPassword.value !== confirmPassword.value) {
      passwordFeedback.replaceChildren(infoBar("err", t("auth.passwordMismatch")));
      return;
    }
    savePassword.disabled = true;
    try {
      await ctx.api.post("/api/v1/password", {
        currentPassword: currentPassword.value,
        newPassword: newPassword.value,
      });
      toast("ok", t("system.passwordChanged"));
      currentPassword.value = newPassword.value = confirmPassword.value = "";
      setTimeout(() => ctx.reload(), 800);
    } catch (failure) {
      passwordFeedback.replaceChildren(infoBar("err", failure.text ? failure.text() : t("error.generic")));
    } finally {
      savePassword.disabled = false;
    }
  });

  const passwordForm = el("div", { style: { display: "flex", flexDirection: "column", gap: "12px", maxWidth: "440px" } },
    field(t("system.currentPassword"), currentPassword),
    field(t("auth.newPassword"), newPassword, t("auth.passwordPolicy")),
    field(t("auth.confirmPassword"), confirmPassword),
    passwordFeedback,
    el("div", { class: "row" }, savePassword));

  const roleText = t(`system.role.${session?.role === "admin" ? "admin" : "viewer"}`);
  const expiresText = session?.expiresAt ? `${t("system.expires")}: ${new Date(session.expiresAt).toLocaleString()}` : "";

  const signOutBtn = el("button", {
    class: "btn small", type: "button",
    onclick: async () => {
      try {
        await ctx.api.del("/api/v1/session");
      } catch {
        /* the cookie is cleared server-side regardless */
      }
      ctx.reload();
    },
  }, icon("logout", 14), t("auth.signOut"));

  const accountGroup = el("section", { class: "settings-group" },
    el("h3", { class: "settings-group-title", text: t("system.account") }),
    settingsCard({
      iconName: "user",
      title: session?.username || "—",
      desc: expiresText,
      action: el("div", { class: "row tight" },
        badge(session?.role === "admin" ? "info" : "muted", roleText),
        signOutBtn),
    }),
    settingsExpander({
      iconName: "key",
      title: t("system.changePassword"),
      desc: t("auth.passwordPolicy"),
      body: passwordForm,
      open: true,
    }));

  /* server & security -------------------------------------------------- */
  const serverCard = el("div", { class: "card" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("system.server") }),
      el("div", { class: "card-actions" }, icon("server", 16))),
    el("div", { class: "card-body" },
      el("dl", { class: "kv" },
        el("dt", { text: t("system.protocol") }),
        el("dd", { class: "mono", text: (server.protocol || "—").toUpperCase() }),
        el("dt", { text: t("system.origin") }),
        el("dd", { class: "mono", text: server.origin || "—" }),
        el("dt", { text: t("dash.workers") }),
        el("dd", { class: "mono", text: `${server.activeWorkers ?? 0} / ${server.poolSize ?? "—"}` }),
        el("dt", { text: t("dash.sessions") }),
        el("dd", { class: "mono", text: String(server.sessions ?? "—") }),
        el("dt", { text: t("dash.streams") }),
        el("dd", { class: "mono", text: String(server.streamClients ?? 0) }),
        el("dt", { text: t("system.configPath") }),
        el("dd", { class: "mono", text: server.configPath || "config/barusikozako_web/barusikozako_web.yml" }),
        el("dt", { text: t("system.userStore") }),
        el("dd", { class: "mono", text: server.userStore || "config/barusikozako_web/users.json" }))));

  const securityCard = el("div", { class: "card" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("system.security") }),
      el("div", { class: "card-actions" }, icon("shield", 16))),
    el("div", { class: "card-body", style: { display: "flex", flexDirection: "column", gap: "12px" } },
      el("dl", { class: "kv" },
        el("dt", { text: t("system.hash") }),
        el("dd", { class: "mono", text: security.algorithm || "PBKDF2WithHmacSHA256" }),
        el("dt", { text: t("system.iterations") }),
        el("dd", { class: "mono", text: String(security.iterations ?? "—") }),
        el("dt", { text: t("system.salt") }),
        el("dd", { class: "mono", text: String(security.saltBytes ?? "—") }),
        el("dt", { text: t("system.hashLength") }),
        el("dd", { class: "mono", text: String(security.hashBytes ?? "—") }),
        el("dt", { text: t("system.sessionIdle") }),
        el("dd", { class: "mono", text: `${security.idleTimeoutSeconds ?? "—"} s` }),
        el("dt", { text: t("system.sessionLifetime") }),
        el("dd", { class: "mono", text: `${security.maxLifetimeSeconds ?? "—"} s` }),
        el("dt", { text: t("system.rateLimit") }),
        el("dd", { class: "mono", text: `${security.maxAttempts ?? "—"} / ${security.windowSeconds ?? "—"} s` })),
      el("p", { class: "small muted", style: { margin: "0" }, text: t("system.securityNote") })));

  /* runtime configuration (1.1.0+ / 1.3.0) -------------------------- */
  const configGroup = el("section", { class: "settings-group" },
    el("h3", { class: "settings-group-title", text: t("system.coreConfig") }));

  function renderConfigEditor(section, scope, backendId) {
    if (!section || !section.available) {
      return infoBar("info", t("system.configUnavailable"), section?.error ? t(`error.${section.error}`) : "");
    }
    const entries = Object.entries(section.entries || {});
    if (!entries.length) {
      return el("p", { class: "small muted", style: { margin: "0" }, text: t("system.configEmpty") });
    }
    const canEdit = session?.role === "admin";
    return el("div", { class: "list" }, ...entries.map(([key, value]) => {
      const input = el("input", { class: "input mono", value: String(value), disabled: !canEdit });
      const saveBtn = canEdit
        ? el("button", {
          class: "btn small", type: "button", text: t("system.save"),
          onclick: async () => {
            saveBtn.disabled = true;
            try {
              await ctx.api.post("/api/v1/config", {
                scope, backend: backendId || undefined, key, value: input.value,
              });
              toast("ok", t("system.configSaved"), key);
            } catch (failure) {
              toast("err", failure.text ? failure.text() : t("error.generic"));
            } finally {
              saveBtn.disabled = false;
            }
          },
        })
        : null;
      return el("div", { class: "list-item" },
        el("span", { class: "mono small", style: { minWidth: "180px" }, text: key }),
        el("div", { style: { flex: "1", minWidth: "120px" } }, input),
        saveBtn);
    }));
  }

  try {
    const cfg = await ctx.api.get("/api/v1/config");
    configGroup.append(
      settingsExpander({
        iconName: "settings",
        title: t("system.coreConfig"),
        desc: t("system.coreConfigDesc"),
        body: renderConfigEditor(cfg?.core, "core"),
        open: false,
      }),
      settingsExpander({
        iconName: "database",
        title: cfg?.backend?.backendId ? `${t("system.backendConfig")} · ${cfg.backend.backendId}` : t("system.backendConfig"),
        desc: t("system.backendConfigDesc"),
        body: renderConfigEditor(cfg?.backend, "backend", cfg?.backend?.backendId),
        open: false,
      }));
  } catch {
    configGroup.append(infoBar("info", t("system.configUnavailable")));
  }

  /* about ------------------------------------------------------------- */
  const aboutCard = el("div", { class: "card" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("system.about") }),
      el("div", { class: "card-actions" }, icon("info", 16))),
    el("div", { class: "card-body" },
      el("dl", { class: "kv" },
        el("dt", { text: t("app.name") }),
        el("dd", { text: server.uiVersion || "—" }),
        el("dt", { text: t("system.license") }),
        el("dd", { text: "MPL-2.0" }),
        el("dt", { text: t("dash.modVersion") }),
        el("dd", { class: "mono", text: ctx.state.status?.version?.modVersion || "—" }),
        el("dt", { text: t("dash.apiVersion") }),
        el("dd", { class: "mono", text: ctx.state.status?.version?.apiVersion || "—" })),
      el("p", { class: "small muted", style: { marginTop: "10px", marginBottom: "0" }, text: t("system.permissionsNote") })));

  view.append(
    appearanceGroup,
    accountGroup,
    configGroup,
    el("div", { class: "grid cols-2" }, serverCard, securityCard),
    aboutCard);
  return view;
}
