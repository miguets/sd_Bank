(() => {
  const UI = window.FintechUI;
  const el = (id) => document.getElementById(id);

  const dotAdmin = el("dotAdmin");
  const adminTxt = el("adminTxt");
  const curpAdmin = el("curpAdmin");
  const roleAdmin = el("roleAdmin");

  const totalMoney = el("totalMoney");
  const totalUsers = el("totalUsers");

  const usersBody = el("usersBody");
  const searchCurp = el("searchCurp");
  const usersLimit = el("usersLimit");

  const selectedUser = el("selectedUser");
  const userTxBody = el("userTxBody");
  const txLimit = el("txLimit");

  let cachedUsers = [];
  let currentCurp = "";

  function requireTokenOrGoLogin() {
    const t = UI.getToken();
    if (!t) { location.href = "/user/login.html"; return false; }
    return true;
  }

  async function validateAdmin() {
    const v = await UI.apiJson("/api/auth/validate");
    dotAdmin.classList.add("ok");
    adminTxt.textContent = "Sesión activa";
    curpAdmin.textContent = v.curp || "—";
    roleAdmin.textContent = v.role || "—";

    if (v.role !== "ADMIN") {
      UI.toast("bad", "Acceso denegado", "Solo ADMIN puede ver este panel.");
      // Redirige al panel usuario
      setTimeout(() => location.href = "/user/", 800);
      throw new Error("NOT_ADMIN");
    }
    return v;
  }

  function normalizeList(payload) {
    if (!payload) return [];
    if (Array.isArray(payload)) return payload;
    return payload.items || payload.users || payload.data || [];
  }

  function escapeHtml(s) {
    return String(s)
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;")
      .replaceAll("'", "&#039;");
  }

  function statusBadge(status) {
    const s = String(status || "UNKNOWN").toUpperCase();
    if (s.includes("CONFIRM") || s.includes("OK")) return `<span class="badge ok">CONFIRMED</span>`;
    if (s.includes("PEND")) return `<span class="badge warn">PENDING</span>`;
    if (s.includes("FAIL") || s.includes("ERROR")) return `<span class="badge bad">FAILED</span>`;
    return `<span class="badge">${escapeHtml(s)}</span>`;
  }

  function txType(tx) {
    return (tx.type || tx.txType || tx.kind || tx.event || "—").toString().toUpperCase();
  }
  function txRef(tx) {
    return tx.reference || tx.ref || tx.txId || tx.id || "—";
  }

  async function loadTotal() {
    // Mostramos lo que exista (sin asumir esquema fijo)
    const t = await UI.apiJson("/api/admin/total");
    const cents = UI.extractCents(t);
    totalMoney.textContent = UI.formatMXNFromCents(cents);

    const nUsers = t.totalUsers ?? t.users ?? t.userCount ?? t.countUsers;
    if (typeof nUsers !== "undefined") totalUsers.textContent = String(nUsers);
  }

  async function loadUsers() {
    const limit = Math.max(1, Math.min(500, Number(usersLimit.value || 100)));
    const payload = await UI.apiJson(`/api/admin/users?limit=${encodeURIComponent(limit)}`);
    const list = normalizeList(payload);

    cachedUsers = list.map(u => ({
      curp: (u.curp || u.id || "").toString(),
      role: (u.role || u.type || "USER").toString(),
      cents: UI.extractCents(u),
    }));

    renderUsers();
  }

  function renderUsers() {
    const q = searchCurp.value.trim().toUpperCase();
    const filtered = cachedUsers.filter(u => !q || u.curp.includes(q));

    if (!filtered.length) {
      usersBody.innerHTML = `<tr><td colspan="3" style="color:rgba(234,240,255,.65)">Sin resultados</td></tr>`;
      return;
    }

    usersBody.innerHTML = filtered.map(u => `
      <tr data-curp="${escapeHtml(u.curp)}" style="cursor:pointer;">
        <td style="font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Liberation Mono', monospace;">
          ${escapeHtml(u.curp)}
        </td>
        <td><b>${escapeHtml(UI.formatMXNFromCents(u.cents))}</b></td>
        <td>${escapeHtml(u.role.toUpperCase())}</td>
      </tr>
    `).join("");

    [...usersBody.querySelectorAll("tr[data-curp]")].forEach(tr => {
      tr.addEventListener("click", async () => {
        const c = tr.getAttribute("data-curp");
        currentCurp = c;
        selectedUser.textContent = `CURP: ${c}`;
        await loadUserTransactions().catch(e => UI.toast("bad","Historial falló", e.message || String(e)));
      });
    });
  }

  async function loadUserTransactions() {
    if (!currentCurp) return;

    const limit = Math.max(1, Math.min(200, Number(txLimit.value || 50)));
    const payload = await UI.apiJson(`/api/admin/user/transactions?curp=${encodeURIComponent(currentCurp)}&limit=${encodeURIComponent(limit)}`);
    const list = normalizeList(payload);

    if (!list.length) {
      userTxBody.innerHTML = `<tr><td colspan="5" style="color:rgba(234,240,255,.65)">Sin movimientos</td></tr>`;
      return;
    }

    userTxBody.innerHTML = list.map(tx => {
      const whenMs = UI.extractEpochMs(tx);
      const when = UI.formatDate(whenMs);
      const type = txType(tx);
      const cents = UI.extractCents(tx);
      const amount = UI.formatMXNFromCents(cents);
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

  function wireEvents() {
    el("logoutBtn").addEventListener("click", () => {
      UI.clearToken();
      location.href = "/user/login.html";
    });

    el("refreshAllBtn").addEventListener("click", async () => {
      try {
        await loadTotal();
        await loadUsers();
        if (currentCurp) await loadUserTransactions();
        UI.toast("ok","Actualizado","Panel admin refrescado");
      } catch (e) {
        UI.toast("bad","Error admin", e.message || String(e));
      }
    });

    el("refreshUsersBtn").addEventListener("click", async () => {
      try { await loadUsers(); UI.toast("ok","Usuarios","Lista actualizada"); }
      catch(e){ UI.toast("bad","Usuarios falló", e.message || String(e)); }
    });

    el("refreshUserTxBtn").addEventListener("click", async () => {
      try { await loadUserTransactions(); UI.toast("ok","Historial","Actualizado"); }
      catch(e){ UI.toast("bad","Historial falló", e.message || String(e)); }
    });

    searchCurp.addEventListener("input", renderUsers);
  }

  async function main() {
    if (!requireTokenOrGoLogin()) return;

    try {
      await validateAdmin();
    } catch {
      return;
    }

    wireEvents();

    try { await loadTotal(); } catch (e) { UI.toast("bad","Total falló", e.message || String(e)); }
    try { await loadUsers(); } catch (e) { UI.toast("bad","Usuarios falló", e.message || String(e)); }
  }

  main();
})();
