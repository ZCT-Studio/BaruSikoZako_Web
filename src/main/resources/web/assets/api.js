// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { errorText } from "./i18n.js";

export class ApiFailure extends Error {
  constructor(status, code, message) {
    super(message || code);
    this.status = status;
    this.code = code;
  }

  text() {
    return errorText(this.code, this.message);
  }
}

/**
 * 幂等键。crypto.randomUUID() 仅在安全上下文（HTTPS 或 localhost）可用；
 * 面板服常用 http://IP:端口 明文访问，此时它是 undefined，会让所有写操作
 * 在发请求前就抛 TypeError。getRandomValues 在非安全上下文同样可用，故作为回退。
 */
export function newIdempotencyKey() {
  const source = globalThis.crypto;
  if (source && typeof source.randomUUID === "function") {
    try {
      return source.randomUUID();
    } catch {
      // 某些浏览器在非安全上下文下调用会抛错，走下面的回退
    }
  }
  const bytes = new Uint8Array(16);
  if (source && typeof source.getRandomValues === "function") {
    source.getRandomValues(bytes);
  } else {
    for (let i = 0; i < bytes.length; i += 1) bytes[i] = Math.floor(Math.random() * 256);
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

const client = {
  csrf: null,
  onUnauthorized: null,

  async request(method, path, options = {}) {
    const headers = Object.assign({ Accept: "application/json" }, options.headers || {});
    const init = { method, credentials: "same-origin", headers, cache: "no-store" };
    if (options.body !== undefined) {
      headers["Content-Type"] = "application/json";
      init.body = JSON.stringify(options.body);
    }
    if (this.csrf && method !== "GET" && method !== "HEAD") {
      headers["X-CSRF-Token"] = this.csrf;
    }
    if (options.idempotencyKey) headers["Idempotency-Key"] = options.idempotencyKey;
    if (options.confirmToken) headers["X-Confirm-Token"] = options.confirmToken;

    let response;
    try {
      response = await fetch(path, init);
    } catch (cause) {
      throw new ApiFailure(0, "network", errorText("network"));
    }
    if (response.status === 401 && this.onUnauthorized) this.onUnauthorized();
    if (response.status === 204) return null;
    let payload = null;
    const type = response.headers.get("Content-Type") || "";
    if (type.includes("application/json")) {
      try {
        payload = await response.json();
      } catch {
        payload = null;
      }
    }
    if (!response.ok) {
      const code = payload?.error?.code || `http_${response.status}`;
      const message = payload?.error?.message || response.statusText;
      throw new ApiFailure(response.status, code, message);
    }
    return payload;
  },

  get(path) {
    return this.request("GET", path);
  },

  post(path, body, extra) {
    return this.request("POST", path, Object.assign({ body }, extra));
  },

  del(path, extra) {
    return this.request("DELETE", path, extra);
  },
};

export const api = client;

/* ------------------------------------------------------------------ events */

export function createEventStream({ onEvent, onStatus }) {
  let source = null;
  let timer = null;
  let stopped = false;
  let backoff = 5000;

  function schedule(delay) {
    if (stopped) return;
    if (timer) clearTimeout(timer);
    timer = setTimeout(open, delay);
  }

  function open() {
    if (stopped) return;
    onStatus("connecting");
    try {
      source = new EventSource("/api/v1/events");
    } catch {
      onStatus("error");
      schedule(backoff);
      return;
    }
    source.onopen = () => {
      backoff = 5000;
      onStatus("open");
    };
    for (const name of ["hello", "snapshot", "task", "evicted", "stream"]) {
      source.addEventListener(name, (message) => {
        let data = null;
        try {
          data = JSON.parse(message.data);
        } catch {
          return;
        }
        onEvent(name, data);
      });
    }
    source.onerror = () => {
      onStatus("error");
      // The browser retries by itself; if it gave up, restart with backoff.
      if (source && source.readyState === EventSource.CLOSED) {
        schedule(backoff);
      }
    };
  }

  function close() {
    stopped = true;
    if (timer) clearTimeout(timer);
    if (source) source.close();
    source = null;
    onStatus("closed");
  }

  /** Used after the server reports a closed subscription with a suggested delay. */
  function reconnect(delay) {
    if (stopped) return;
    if (source) {
      source.close();
      source = null;
    }
    backoff = Math.min(60000, Math.max(2000, delay || backoff * 2));
    schedule(backoff);
  }

  open();
  return { close, reconnect };
}
