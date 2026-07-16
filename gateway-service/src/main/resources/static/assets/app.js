// Shared helpers for /user and /admin
window.FintechUI = (() => {
  const TOKEN_KEY = "fintech_token";

  const toastHost = (() => {
    let host = document.querySelector(".toast-host");
    if (!host) {
      host = document.createElement("div");
      host.className = "toast-host";
      document.body.appendChild(host);
    }
    return host;
  })();

  function toast(kind, title, msg) {
    const t = document.createElement("div");
    t.className = `toast ${kind || ""}`.trim();
    t.innerHTML = `
      <div class="t-dot"></div>
      <div>
        <p class="t-title">${escapeHtml(title || "Info")}</p>
        <p class="t-msg">${escapeHtml(msg || "")}</p>
      </div>
    `;
    toastHost.appendChild(t);
    setTimeout(() => t.remove(), 4200);
  }

  function escapeHtml(s) {
    return String(s)
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;")
      .replaceAll("'", "&#039;");
  }

  function getToken() {
    return localStorage.getItem(TOKEN_KEY) || "";
  }
  function setToken(token) {
    localStorage.setItem(TOKEN_KEY, token);
  }
  function clearToken() {
    localStorage.removeItem(TOKEN_KEY);
  }

  async function apiJson(path, opts = {}) {
    const res = await apiFetch(path, opts);
    const ct = res.headers.get("content-type") || "";
    const isJson = ct.includes("application/json");
    const body = isJson ? await res.json().catch(() => null) : await res.text().catch(() => "");
    if (!res.ok) {
      const msg = (body && body.message) ? body.message : (typeof body === "string" ? body : "Error");
      const code = (body && body.code) ? body.code : String(res.status);
      throw new Error(`${code}: ${msg}`);
    }
    return body;
  }

  async function apiFetch(path, opts = {}) {
    const headers = new Headers(opts.headers || {});
    if (!opts.noAuth) {
      const t = getToken();
      if (t) headers.set("Authorization", `Bearer ${t}`);
    }
    if (opts.json) headers.set("Content-Type", "application/json");

    const res = await fetch(path, {
      method: opts.method || "GET",
      headers,
      body: opts.body || undefined,
    });
    return res;
  }

  function formatMXNFromCents(cents) {
    const n = Number(cents || 0) / 100;
    return new Intl.NumberFormat("es-MX", { style: "currency", currency: "MXN" }).format(n);
  }

  function parseMxInputToNumber(str) {
    // Returns MXN number (not cents)
    const s = String(str || "").trim().replaceAll(",", "");
    const n = Number(s);
    if (!Number.isFinite(n) || n <= 0) throw new Error("Monto inválido");
    return n;
  }

  function extractCents(obj) {
    if (!obj || typeof obj !== "object") return 0;

    const candidates = [
      obj.amountCents, obj.cents, obj.deltaCents, obj.balanceCents,
      obj.amount_centavos, obj.amount_minor, obj.amount_cents
    ];

    for (let v of candidates) {
      if (typeof v === "string" && v.trim() !== "") v = Number(v);
      if (Number.isFinite(v)) return Math.trunc(v);
    }

    const mxCandidates = [obj.amountMx, obj.amountMX, obj.montoMx, obj.balanceMx, obj.amount, obj.monto];
    for (let v of mxCandidates) {
      if (typeof v === "number" && Number.isFinite(v)) return Math.round(v * 100);
      if (typeof v === "string") {
        const cleaned = v.replace(/[^0-9.-]/g, "");
        if (cleaned) {
          const n = Number(cleaned);
          if (Number.isFinite(n)) return Math.round(n * 100);
        }
      }
    }
    return 0;
  }

  function extractEpochMs(obj) {
    const cands = [
      obj.createdAtEpochMs, obj.createdAtMs, obj.epochMs, obj.tsMs,
      obj.createdAt, obj.timestamp, obj.ts
    ];
    for (let v of cands) {
      if (typeof v === "string" && v.trim() !== "") v = Number(v);
      if (Number.isFinite(v) && v > 0) return Math.trunc(v);
    }
    return 0;
  }

  function formatDate(ms) {
    if (!ms) return "—";
    try {
      const d = new Date(ms);
      return d.toLocaleString("es-MX");
    } catch {
      return "—";
    }
  }

  function sleep(ms) {
    return new Promise(r => setTimeout(r, ms));
  }

  return {
    toast, getToken, setToken, clearToken,
    apiFetch, apiJson,
    formatMXNFromCents,
    parseMxInputToNumber,
    extractCents, extractEpochMs, formatDate,
    sleep,
  };
})();
