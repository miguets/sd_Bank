(() => {
  const UI = window.FintechUI;

  function $(id) { return document.getElementById(id); }

  async function redirectIfSession() {
    const t = UI.getToken();
    if (!t) return;

    try {
      const v = await UI.apiJson("/api/auth/validate");
      if (v && v.role === "ADMIN") location.href = "/admin/";
      else location.href = "/user/";
    } catch {
      // token inválido, quedarse en login
    }
  }

  function bindForms() {
    const loginForm = $("loginForm");
    const regForm = $("regForm");

    loginForm?.addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        const curp = $("lCurp").value.trim().toUpperCase();
        const password = $("lPass").value;

        const resp = await UI.apiJson("/api/auth/login", {
          method: "POST",
          json: true,
          noAuth: true,
          body: JSON.stringify({ curp, password })
        });

        if (!resp || !resp.token) throw new Error("No se recibió token");
        UI.setToken(resp.token);

        const v = await UI.apiJson("/api/auth/validate");
        UI.toast("ok", "Sesión iniciada", `Rol: ${v.role} — ${v.curp}`);

        location.href = (v.role === "ADMIN") ? "/admin/" : "/user/";
      } catch (err) {
        UI.toast("bad", "Login falló", err.message || String(err));
      }
    });

    regForm?.addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        const curp = $("rCurp").value.trim().toUpperCase();
        const password = $("rPass").value;

        await UI.apiJson("/api/auth/register", {
          method: "POST",
          json: true,
          noAuth: true,
          body: JSON.stringify({ curp, password })
        });

        UI.toast("ok", "Cuenta creada", "Ahora inicia sesión.");
        $("lCurp").value = curp;
        $("lPass").focus();
      } catch (err) {
        UI.toast("bad", "Registro falló", err.message || String(err));
      }
    });
  }

  document.addEventListener("DOMContentLoaded", async () => {
    await redirectIfSession();
    bindForms();
  });
})();
