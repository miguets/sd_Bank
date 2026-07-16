(() => {
  const UI = window.FintechUI;

  const el = (id) => document.getElementById(id);

  const dotSession = el("dotSession");
  const sessionTxt = el("sessionTxt");
  const curpTxt = el("curpTxt");
  const roleTxt = el("roleTxt");
  const adminLink = el("adminLink");

  const balanceTxt = el("balanceTxt");
  const balanceAt = el("balanceAt");

  const txBody = el("txBody");
  const limitTx = el("limitTx");

  function requireTokenOrGoLogin() {
    const t = UI.getToken();
    if (!t) {
      location.href = "/user/login.html";
      return false;
    }
    return true;
  }

  async function validateSession() {
    const v = await UI.apiJson("/api/auth/validate");
    dotSession.classList.add("ok");
    sessionTxt.textContent = "Sesión activa";
    curpTxt.textContent = v.curp || "—";
    roleTxt.textContent = v.role || "—";
    if (v.role === "ADMIN") adminLink.style.display = "inline-flex";
    return v;
  }

  async function refreshBalance() {
    const b = await UI.apiJson("/api/account/balance");
    // Soporta balanceCents/balanceMx con fallback
    const cents = (typeof b.balanceCents !== "undefined") ? Number(b.balanceCents) : UI.extractCents(b);
    balanceTxt.textContent = UI.formatMXNFromCents(cents);
    balanceAt.textContent = new Date().toLocaleString("es-MX");
  }

  function statusBadge(status) {
    const s = String(status || "UNKNOWN").toUpperCase();
    if (s.includes("CONFIRM") || s.includes("OK")) return `<span class="badge ok">CONFIRMED</span>`;
    if (s.includes("PEND")) return `<span class="badge warn">PENDING</span>`;
    if (s.includes("FAIL") || s.includes("ERROR")) return `<span class="badge bad">FAILED</span>`;
    return `<span class="badge">${escapeHtml(s)}</span>`;
  }

  function escapeHtml(s) {
    return String(s)
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;")
      .replaceAll("'", "&#039;");
  }

  function normalizeTxList(payload) {
    if (!payload) return [];
    if (Array.isArray(payload)) return payload;
    // comunes: {items:[...]} / {transactions:[...]} / {data:[...]}
    return payload.items || payload.transactions || payload.data || [];
  }

  function txType(tx) {
    return (tx.type || tx.txType || tx.kind || tx.event || "—").toString().toUpperCase();
  }

  function txRef(tx) {
    return tx.reference || tx.ref || tx.txId || tx.id || "—";
  }

  function txAmountCents(tx) {
    let cents = UI.extractCents(tx);
    // Si el tipo sugiere egreso, mostrar negativo (solo visual)
    const t = txType(tx);
    if (t.includes("WITHDRAW") || t.includes("W-") || t.includes("DEBIT")) cents = -Math.abs(cents);
    return cents;
  }

  async function refreshTransactions() {
    const limit = Math.max(1, Math.min(200, Number(limitTx.value || 25)));
    const payload = await UI.apiJson(`/api/account/transactions?limit=${encodeURIComponent(limit)}`);
    const list = normalizeTxList(payload);

    if (!list.length) {
      txBody.innerHTML = `<tr><td colspan="5" style="color:rgba(234,240,255,.65)">Sin movimientos</td></tr>`;
      return;
    }

    txBody.innerHTML = list.map(tx => {
      const whenMs = UI.extractEpochMs(tx);
      const when = UI.formatDate(whenMs);
      const type = txType(tx);
      const amount = UI.formatMXNFromCents(txAmountCents(tx));
      const status = statusBadge(tx.status || tx.state);
      const ref = escapeHtml(txRef(tx));
      return `
        <tr>
          <td>${escapeHtml(when)}</td>
          <td>${escapeHtml(type)}</td>
          <td><b>${escapeHtml(amount)}</b></td>
          <td>${status}</td>
          <td style="font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Liberation Mono', monospace;">${ref}</td>
        </tr>
      `;
    }).join("");
  }

  async function postAction(path, bodyObj, successMsg) {
    const resp = await UI.apiJson(path, {
      method: "POST",
      json: true,
      body: JSON.stringify(bodyObj)
    });

    UI.toast("ok", "Acción enviada", `${successMsg}${resp && resp.txId ? ` (txId: ${resp.txId})` : ""}`);

    // Refresco inmediato + pequeño “poll” (porque a veces el historial tarda por Pub/Sub)
    await refreshBalance().catch(() => {});
    await refreshTransactions().catch(() => {});
    await UI.sleep(1200);
    await refreshBalance().catch(() => {});
    await refreshTransactions().catch(() => {});
    await UI.sleep(1800);
    await refreshBalance().catch(() => {});
    await refreshTransactions().catch(() => {});
  }

  function wireEvents() {
    el("logoutBtn").addEventListener("click", () => {
      UI.clearToken();
      location.href = "/user/login.html";
    });

    el("refreshBalBtn").addEventListener("click", async () => {
      try { await refreshBalance(); UI.toast("ok","Saldo actualizado",""); }
      catch(e){ UI.toast("bad","Error saldo", e.message || String(e)); }
    });

    const refreshTx = async () => {
      try { await refreshTransactions(); UI.toast("ok","Historial actualizado",""); }
      catch(e){ UI.toast("bad","Error historial", e.message || String(e)); }
    };
    el("refreshTxBtn").addEventListener("click", refreshTx);
    el("refreshTxBtn2").addEventListener("click", refreshTx);

    el("depositForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        const amount = UI.parseMxInputToNumber(el("depAmount").value);
        await postAction("/api/account/deposit", { amount }, `Depósito MXN ${amount}`);
        el("depAmount").value = "";
      } catch (err) {
        UI.toast("bad", "Depósito falló", err.message || String(err));
      }
    });

    el("withdrawForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        const amount = UI.parseMxInputToNumber(el("wdAmount").value);
        await postAction("/api/account/withdraw", { amount }, `Retiro MXN ${amount}`);
        el("wdAmount").value = "";
      } catch (err) {
        UI.toast("bad", "Retiro falló", err.message || String(err));
      }
    });

    el("transferForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        const toCurp = el("toCurp").value.trim().toUpperCase();
        const amount = UI.parseMxInputToNumber(el("trAmount").value);

        // (Casi siempre el backend espera toCurp + amount)
        await postAction("/api/account/transfer", { toCurp, amount }, `Transferencia a ${toCurp} por MXN ${amount}`);

        el("toCurp").value = "";
        el("trAmount").value = "";
      } catch (err) {
        UI.toast("bad", "Transferencia falló", err.message || String(err));
      }
    });
  }

  async function main() {
    if (!requireTokenOrGoLogin()) return;

    try {
      await validateSession();
    } catch (e) {
      dotSession.classList.add("bad");
      sessionTxt.textContent = "Sesión inválida";
      UI.clearToken();
      location.href = "/user/login.html";
      return;
    }

    wireEvents();

    try { await refreshBalance(); } catch (e) { UI.toast("bad","No se pudo cargar saldo", e.message || String(e)); }
    try { await refreshTransactions(); } catch (e) { UI.toast("bad","No se pudo cargar historial", e.message || String(e)); }
  }

  main();
})();
