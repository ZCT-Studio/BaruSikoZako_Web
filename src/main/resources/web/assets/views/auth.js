// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { getLanguage, setLanguage, t } from "../i18n.js";
import { icon } from "../icons.js";
import { el, field, infoBar, segmented, toast } from "../ui.js";

function authShell(ctx, title, subtitle, form, onRefresh) {
  const themeBtn = el("button", {
    class: "btn icon-only", type: "button", title: t("system.theme"),
    onclick: () => {
      ctx.setTheme(ctx.state.theme === "dark" ? "light" : "dark");
      onRefresh();
    },
  }, icon(ctx.state.theme === "dark" ? "sun" : "moon", 15));

  const langGroup = segmented([
    { value: "zh", label: "中文" },
    { value: "en", label: "EN" },
  ], getLanguage(), (value) => {
    setLanguage(value);
    ctx.persistPreferences();
    onRefresh();
  });

  return el("div", { class: "auth" },
    el("div", { class: "auth-toolbar" }, langGroup, themeBtn),
    el("div", { class: "auth-card" },
      el("div", { class: "auth-brand" },
        el("h1", { text: title }),
        el("p", { text: subtitle })),
      form,
      el("p", { class: "auth-note", text: t("app.tagline") })));
}

function errorSlot() {
  return el("div", {});
}

export function loginView(ctx) {
  const error = errorSlot();
  const username = el("input", {
    class: "input", name: "username", autocomplete: "username", required: true, spellcheck: "false",
  });
  const password = el("input", {
    class: "input", name: "password", type: "password", autocomplete: "current-password", required: true,
  });
  const submit = el("button", { class: "btn primary", type: "submit", text: t("auth.signIn") });

  const form = el("form", {},
    field(t("auth.username"), username),
    field(t("auth.password"), password),
    error,
    submit);

  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    submit.disabled = true;
    submit.textContent = t("auth.signingIn");
    error.replaceChildren();
    try {
      const session = await ctx.api.post("/api/v1/session", {
        username: username.value.trim(),
        password: password.value,
      });
      ctx.setSession(session);
      await ctx.enterApp();
    } catch (failure) {
      const code = failure.code || "generic";
      const message = code === "invalid_credentials" ? t("auth.invalid")
        : code === "rate_limited" ? t("auth.rateLimited")
          : code === "bootstrap_required" ? t("auth.bootstrapRequired")
            : failure.text ? failure.text() : t("error.generic");
      error.replaceChildren(infoBar(code === "rate_limited" ? "warn" : "err", message));
      password.value = "";
      password.focus();
      toast("err", message);
    } finally {
      submit.disabled = false;
      submit.textContent = t("auth.signIn");
    }
  });

  username.focus();
  return authShell(ctx, t("app.name"), t("app.subtitle"), form, () => {
    const root = document.getElementById("root");
    root.replaceChildren(loginView(ctx));
  });
}

export function bootstrapView(ctx, session) {
  // A loopback listener can be claimed directly; only a reachable bind asks for the token.
  const tokenRequired = session?.enrollmentTokenRequired !== false;
  const error = errorSlot();
  const token = el("input", {
    class: "input", name: "token", autocomplete: "one-time-code", spellcheck: "false",
    required: tokenRequired,
  });
  const username = el("input", {
    class: "input", name: "username", autocomplete: "username", value: "admin", required: true,
  });
  const password = el("input", {
    class: "input", name: "password", type: "password", autocomplete: "new-password", required: true,
  });
  const confirm = el("input", {
    class: "input", name: "confirm", type: "password", autocomplete: "new-password", required: true,
  });
  const submit = el("button", { class: "btn primary", type: "submit", text: t("auth.createAccount") });

  const form = el("form", {},
    infoBar("info", t("auth.bootstrapHintTitle"),
      t(tokenRequired ? "auth.bootstrapIntro" : "auth.bootstrapIntroDirect")),
    tokenRequired ? field(t("auth.enrollmentToken"), token, t("auth.tokenHint")) : null,
    field(t("auth.username"), username),
    field(t("auth.newPassword"), password, t("auth.passwordPolicy")),
    field(t("auth.confirmPassword"), confirm),
    error,
    submit);

  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (password.value !== confirm.value) {
      error.replaceChildren(infoBar("err", t("auth.passwordMismatch")));
      return;
    }
    submit.disabled = true;
    error.replaceChildren();
    try {
      const payload = { username: username.value.trim(), password: password.value };
      if (tokenRequired) payload.token = token.value.trim();
      const created = await ctx.api.post("/api/v1/bootstrap", payload);
      ctx.setSession(created);
      toast("ok", t("auth.createAccount"));
      await ctx.enterApp();
    } catch (failure) {
      const message = failure.code === "enrollment_expired" ? t("auth.enrollmentExpired")
        : failure.text ? failure.text() : t("error.generic");
      error.replaceChildren(infoBar("err", message));
      toast("err", message);
    } finally {
      submit.disabled = false;
    }
  });

  (tokenRequired ? token : password).focus();
  return authShell(ctx, t("auth.bootstrapRequired"), t("app.tagline"), form, () => {
    const root = document.getElementById("root");
    root.replaceChildren(bootstrapView(ctx, session));
  });
}

export function sessionExpiredScreen(ctx) {
  const button = el("button", {
    class: "btn primary", type: "button", text: t("auth.signIn"),
    onclick: () => ctx.reload(),
  });
  return el("div", { class: "auth" },
    el("div", { class: "auth-card" },
      el("div", { class: "auth-brand" },
        el("h1", { text: t("auth.sessionExpired") })),
      button));
}
