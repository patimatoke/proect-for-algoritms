/* ArtСфера Studio — Клиентское приложение (Java 21 + SQLite + Подтверждение почты + Эскроу) */
(function () {
  "use strict";

  const CATEGORIES = [
    "all",
    "Концепт-арт и Фэнтези",
    "Акварель",
    "Портреты",
    "Традиционная живопись",
    "Аниме и Персонажи",
    "Цифровая живопись"
  ];

  const STATUS_LABELS = {
    AWAITING_PAYMENT: "Ожидает оплаты",
    ESCROW_PAID: "Оплачен • В Эскроу",
    IN_PROGRESS: "Художник рисует",
    DELIVERED: "Сдан на проверку",
    COMPLETED: "Заказ выполнен",
    CANCELLED: "Отменён • Возврат"
  };

  // ==================== НАДЁЖНОЕ ХРАНЕНИЕ СЕССИИ ВО ВСЕХ БРАУЗЕРАХ И IFRAME ====================
  const SessionStore = {
    KEY_TOKEN: "artsfera_token",
    KEY_USER: "artsfera_user_cache",
    WIN_PREFIX: "__ARTSFERA_SESSION__:",

    readWindowState() {
      try {
        if (typeof window.name === "string" && window.name.startsWith(this.WIN_PREFIX)) {
          return JSON.parse(window.name.slice(this.WIN_PREFIX.length));
        }
      } catch (_) {}
      return null;
    },

    writeWindowState(obj) {
      try {
        window.name = obj ? this.WIN_PREFIX + JSON.stringify(obj) : "";
      } catch (_) {}
    },

    save(token, user) {
      if (token) {
        try { localStorage.setItem(this.KEY_TOKEN, token); } catch (_) {}
        try { sessionStorage.setItem(this.KEY_TOKEN, token); } catch (_) {}
      }
      if (user) {
        const serialized = JSON.stringify(user);
        try { localStorage.setItem(this.KEY_USER, serialized); } catch (_) {}
        try { sessionStorage.setItem(this.KEY_USER, serialized); } catch (_) {}
      }
      this.writeWindowState({ token: token || "", user: user || null });
    },

    load() {
      let token = "";
      let user = null;
      try { token = localStorage.getItem(this.KEY_TOKEN) || ""; } catch (_) {}
      if (!token) {
        try { token = sessionStorage.getItem(this.KEY_TOKEN) || ""; } catch (_) {}
      }
      try {
        const rawUser = localStorage.getItem(this.KEY_USER) || sessionStorage.getItem(this.KEY_USER);
        if (rawUser) user = JSON.parse(rawUser);
      } catch (_) {}

      const winState = this.readWindowState();
      if (!token && winState && winState.token) {
        token = winState.token;
      }
      if (!user && winState && winState.user) {
        user = winState.user;
      }
      return { token, user };
    },

    clear() {
      try { localStorage.removeItem(this.KEY_TOKEN); localStorage.removeItem(this.KEY_USER); } catch (_) {}
      try { sessionStorage.removeItem(this.KEY_TOKEN); sessionStorage.removeItem(this.KEY_USER); } catch (_) {}
      this.writeWindowState(null);
    }
  };

  const initialCached = SessionStore.load();
  let deferredInstallPrompt = null;

  const state = {
    token: initialCached.token || "",
    user: initialCached.user || null,
    unreadMessages: 0,
    gallery: {
      q: "",
      category: "all",
      sort: "recommended",
      forSale: false,
      liked: false,
      artworks: [],
      stats: { artworksCount: 8, artistsCount: 4, ordersCount: 3 }
    },
    pendingVerification: null, // { verificationId, email, mailPreview }
    chatPollTimer: null,
    activeChatPartnerId: null,
    pendingChatArtworkId: ""
  };

  // ==================== УТИЛИТЫ ====================

  function escapeHtml(str) {
    if (str === null || str === undefined) return "";
    return String(str)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function formatMoney(amount) {
    const num = Number(amount || 0);
    return num.toLocaleString("ru-RU") + " ₽";
  }

  function formatDateTime(ts) {
    if (!ts) return "—";
    return new Date(Number(ts)).toLocaleString("ru-RU", {
      day: "2-digit",
      month: "short",
      year: "numeric",
      hour: "2-digit",
      minute: "2-digit"
    });
  }

  function formatShortTime(ts) {
    if (!ts) return "";
    return new Date(Number(ts)).toLocaleTimeString("ru-RU", {
      hour: "2-digit",
      minute: "2-digit"
    });
  }

  function getInitials(name) {
    if (!name) return "А";
    const parts = String(name).trim().split(/\s+/);
    if (parts.length >= 2) {
      return (parts[0][0] + parts[1][0]).toUpperCase();
    }
    return parts[0].slice(0, 2).toUpperCase();
  }

  function renderAvatar(user, sizeClass = "") {
    if (!user) return `<span class="avatar ${sizeClass}" style="background:#334155">?</span>`;
    if (user.avatarUrl) {
      return `<span class="avatar ${sizeClass}"><img src="${escapeHtml(user.avatarUrl)}" alt="${escapeHtml(user.name)}" /></span>`;
    }
    const bg = user.avatarColor || "#5B4BFF";
    return `<span class="avatar ${sizeClass}" style="background:${escapeHtml(bg)}">${escapeHtml(getInitials(user.name))}</span>`;
  }

  function toast(message, type = "default") {
    const box = document.getElementById("toastContainer");
    const el = document.createElement("div");
    el.className = `toast ${type}`;
    el.textContent = message;
    box.appendChild(el);
    setTimeout(() => el.remove(), 4200);
  }

  async function api(path, options = {}) {
    const baseHeaders = Object.assign({ Accept: "application/json" }, options.headers || {});
    let body = options.body;
    if (body && typeof body === "object" && !(body instanceof FormData)) {
      baseHeaders["Content-Type"] = "application/json";
      body = JSON.stringify(body);
    }

    const requestOnce = (token) => {
      const headers = Object.assign({}, baseHeaders);
      if (token) headers.Authorization = "Bearer " + token;
      else delete headers.Authorization;
      return fetch(path, Object.assign({}, options, {
        body,
        credentials: "include",
        headers
      }));
    };

    let resp = await requestOnce(state.token);
    // Восстанавливаем постоянную сессию через Cookie при устаревшем токене из старого localStorage.
    // Важно: не очищаем вход и не теряем отправляемый файл/заказ до проверки Cookie.
    if (resp.status === 401 && !path.startsWith("/api/auth/")) {
      try {
        const meHeaders = { Accept: "application/json" };
        const meResp = await fetch("/api/auth/me", {
          method: "GET",
          credentials: "include",
          headers: meHeaders
        });
        if (meResp.ok) {
          const meData = await meResp.json().catch(() => ({}));
          if (meData.user) {
            state.user = meData.user;
            if (meData.token) state.token = meData.token;
            state.unreadMessages = meData.unreadMessages || 0;
            SessionStore.save(state.token, state.user);
            renderHeader();
            resp = await requestOnce(state.token);
          }
        }
      } catch (_) {}
    }

    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) {
      const message = data.error || `Ошибка запроса (${resp.status})`;
      if (resp.status === 401 && !path.startsWith("/api/auth/")) {
        throw new Error("Сессия аккаунта не подтверждена сервером. Обновите страницу; если ошибка повторится, выйдите и войдите снова.");
      }
      throw new Error(message);
    }
    return data;
  }

  function fileToDataUrl(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result);
      reader.onerror = () => reject(new Error("Не удалось прочитать файл"));
      reader.readAsDataURL(file);
    });
  }

  async function uploadImageFile(file) {
    const dataUrl = await fileToDataUrl(file);
    const res = await api("/api/uploads", {
      method: "POST",
      body: { dataUrl, fileName: file.name }
    });
    return res.url;
  }

  function checkLuhnClient(digits) {
    if (!digits || digits.length < 16 || digits.length > 19) return false;
    let sum = 0;
    let alt = false;
    for (let i = digits.length - 1; i >= 0; i--) {
      let n = parseInt(digits[i], 10);
      if (Number.isNaN(n)) return false;
      if (alt) {
        n *= 2;
        if (n > 9) n -= 9;
      }
      sum += n;
      alt = !alt;
    }
    return sum % 10 === 0;
  }

  function detectBrandClient(digits) {
    if (!digits) return "МИР / VISA";
    if (/^220[0-4]/.test(digits)) return "МИР";
    if (digits.startsWith("4")) return "VISA";
    if (/^(5[1-5]|222[1-9]|22[3-9]|2[3-6]|27[01]|2720)/.test(digits)) return "MASTERCARD";
    return "КАРТА БАНКА";
  }

  function bindPasswordToggle(btnId, inputId) {
    const btn = document.getElementById(btnId);
    const inp = document.getElementById(inputId);
    if (!btn || !inp) return;
    btn.addEventListener("click", () => {
      const isPwd = inp.type === "password";
      inp.type = isPwd ? "text" : "password";
      btn.textContent = isPwd ? "🙈" : "👁";
    });
  }

  // ==================== СЕССИЯ И ВЕРХНЯЯ ПАНЕЛЬ ====================

  function saveAuth(authData) {
    state.token = authData.token || state.token;
    state.user = authData.user;
    state.unreadMessages = authData.unreadMessages || 0;
    SessionStore.save(state.token, state.user);
    renderHeader();
  }

  async function logout() {
    try {
      await api("/api/auth/logout", { method: "POST" });
    } catch (_) {}
    state.token = "";
    state.user = null;
    state.unreadMessages = 0;
    SessionStore.clear();
    renderHeader();
    toast("Вы вышли из аккаунта");
    navigate("gallery");
  }

  async function restoreSession() {
    renderHeader();
    let definitiveUnauthorized = false;
    try {
      // Сначала восстанавливаем из серверной Cookie без возможного устаревшего Bearer.
      let response = await fetch("/api/auth/me", {
        method: "GET",
        credentials: "include",
        headers: { Accept: "application/json" }
      });

      // Для старых API-клиентов без Cookie используем сохранённый Bearer как fallback.
      if (response.status === 401 && state.token) {
        response = await fetch("/api/auth/me", {
          method: "GET",
          credentials: "include",
          headers: { Accept: "application/json", Authorization: "Bearer " + state.token }
        });
      }

      if (response.ok) {
        const res = await response.json().catch(() => ({}));
        if (res && res.user) {
          state.user = res.user;
          if (res.token) state.token = res.token;
          state.unreadMessages = res.unreadMessages || 0;
          SessionStore.save(state.token, state.user);
          definitiveUnauthorized = false;
        }
      } else if (response.status === 401) {
        definitiveUnauthorized = true;
      }
    } catch (_) {
      // Сетевой сбой/перезапуск сервера не должен разлогинивать пользователя локально.
    }

    if (definitiveUnauthorized) {
      state.token = "";
      state.user = null;
      SessionStore.clear();
    }
    renderHeader();
  }

  async function refreshFooterDbBadge() {
    try {
      const health = await api("/api/health");
      if (health && health.database) {
        const db = health.database;
        const t = db.tables || {};
        const el = document.getElementById("footerDbInfo");
        if (el) {
          el.textContent = `${db.engine} (${db.databaseFile}) • Пользователей: ${t.users || 0} • Работ: ${t.artworks || 0} • Заказов: ${t.orders || 0}`;
        }
      }
    } catch (_) {}
  }

  function installButtonHtml() {
    const standalone = window.matchMedia?.("(display-mode: standalone)").matches || window.navigator.standalone === true;
    return standalone ? "" : `<button type="button" class="btn btn-sm btn-outline" id="installAppBtn" title="Установить ArtСферу как приложение">⬇ Установить</button>`;
  }

  function renderHeader() {
    const controls = document.getElementById("userControls");
    const badge = document.getElementById("navUnreadBadge");

    if (state.unreadMessages > 0) {
      badge.textContent = String(state.unreadMessages);
      badge.classList.remove("hidden");
    } else {
      badge.classList.add("hidden");
    }

    if (state.user) {
      const roleLabel = state.user.role === "ARTIST" ? "Художник" : "Заказчик";
      controls.innerHTML = `
        <button type="button" class="wallet-pill" data-nav="profile" title="Кошелёк и выплаты">
          <span>👛</span>
          <strong>${formatMoney(state.user.walletBalance)}</strong>
        </button>
        <button type="button" class="user-chip" data-nav="profile" title="Личный кабинет">
          ${renderAvatar(state.user, "sm")}
          <span style="text-align:left;line-height:1.15;min-width:0">
            <span class="user-chip-name">${escapeHtml(state.user.name)}</span>
            <small style="font-size:0.7rem;color:var(--ink-muted)">${roleLabel} ${state.user.emailVerified ? "✓" : ""}</small>
          </span>
        </button>
        <button type="button" class="btn btn-sm btn-outline" id="logoutBtn">Выйти</button>
        ${installButtonHtml()}
      `;
      document.getElementById("logoutBtn").addEventListener("click", logout);
    } else {
      controls.innerHTML = `
        <button type="button" class="btn btn-sm btn-outline" data-nav="auth">Войти</button>
        <button type="button" class="btn btn-sm btn-primary" data-nav="auth-register">Регистрация</button>
        ${installButtonHtml()}
      `;
    }
  }

  window.addEventListener("beforeinstallprompt", (event) => {
    event.preventDefault();
    deferredInstallPrompt = event;
  });

  window.addEventListener("appinstalled", () => {
    deferredInstallPrompt = null;
    toast("ArtСфера установлена как приложение", "success");
    renderHeader();
  });

  document.addEventListener("click", async (event) => {
    if (!event.target.closest("#installAppBtn")) return;
    if (!window.isSecureContext) {
      toast("Для установки приложения нужен защищённый адрес HTTPS", "error");
      return;
    }
    if (deferredInstallPrompt) {
      deferredInstallPrompt.prompt();
      await deferredInstallPrompt.userChoice;
      deferredInstallPrompt = null;
      renderHeader();
    } else {
      toast("Откройте меню браузера и выберите «Установить приложение» или «Добавить на главный экран».");
    }
  });

  // Мобильное меню
  document.getElementById("mobileMenuToggle").addEventListener("click", () => {
    document.getElementById("mainNav").classList.toggle("mobile-open");
  });

  // ==================== МАРШРУТИЗАЦИЯ БЕЗ СБРОСА СЕССИИ ====================

  function navigate(route) {
    document.getElementById("mainNav").classList.remove("mobile-open");
    const targetHash = "#" + route;
    if (window.location.hash === targetHash) {
      handleRoute();
    } else {
      window.location.hash = targetHash;
    }
  }

  function updateActiveNav(routeBase) {
    document.querySelectorAll("#mainNav .nav-link").forEach((btn) => {
      const target = btn.getAttribute("data-nav");
      btn.classList.toggle("active", target === routeBase);
    });
  }

  async function handleRoute() {
    if (state.chatPollTimer) {
      clearInterval(state.chatPollTimer);
      state.chatPollTimer = null;
    }

    const rawHash = (window.location.hash || "#gallery").replace(/^#/, "");
    const [base, param] = rawHash.split("/");

    // Мгновенно отрисовываем шапку с сохранённым пользователем при любом перелистывании
    renderHeader();

    if (base === "artists") {
      updateActiveNav("artists");
      await renderArtistsPage();
    } else if (base === "artist" && param) {
      updateActiveNav("artists");
      await renderArtistProfilePage(param);
    } else if (base === "publish") {
      updateActiveNav("publish");
      renderPublishPage();
    } else if (base === "messages") {
      updateActiveNav("messages");
      await renderMessagesPage(param || state.activeChatPartnerId);
    } else if (base === "orders") {
      updateActiveNav("orders");
      await renderOrdersPage();
    } else if (base === "checkout" && param) {
      updateActiveNav("orders");
      await renderCheckoutPage(param);
    } else if (base === "receipt" && param) {
      updateActiveNav("orders");
      await renderReceiptPage(param);
    } else if (base === "verify-email") {
      updateActiveNav("");
      renderEmailVerifyPage();
    } else if (base === "auth" || base === "auth-register") {
      updateActiveNav("");
      renderAuthPage(base === "auth-register" ? "register" : "login");
    } else if (base === "profile") {
      updateActiveNav("");
      await renderProfilePage();
    } else {
      updateActiveNav("gallery");
      await renderGalleryPage();
    }
  }

  document.addEventListener("click", (e) => {
    const navEl = e.target.closest("[data-nav]");
    if (navEl) {
      e.preventDefault();
      navigate(navEl.getAttribute("data-nav"));
    }
  });

  // ==================== 1. ГАЛЕРЕЯ РИСУНКОВ ====================

  async function renderGalleryPage() {
    const root = document.getElementById("appRoot");
    root.innerHTML = `
      <section class="hero-banner">
        <div class="container">
          <div class="hero-card">
            <div>
              <span class="hero-eyebrow">✦ ArtСфера Studio • Авторские работы и заказы с Эскроу</span>
              <h1>Откройте мир живой иллюстрации и заказывайте арт напрямую у авторов</h1>
              <p>Рассматривайте картины в полном разрешении, общайтесь с художниками в чате, покупайте готовые работы и оформляйте индивидуальные заказы с защитой Безопасной сделки.</p>
              <div class="hero-actions">
                <button type="button" class="btn btn-primary btn-lg" data-nav="artists">Найти художника</button>
                <button type="button" class="btn btn-outline btn-lg" style="background:rgba(255,255,255,0.1);color:#fff;border-color:rgba(255,255,255,0.25)" data-nav="publish">✦ Выложить свой рисунок</button>
              </div>
            </div>
            <div class="hero-stats">
              <div class="stat-box"><strong id="statArtworks">${state.gallery.stats.artworksCount}</strong><span>работ в БД</span></div>
              <div class="stat-box"><strong id="statArtists">${state.gallery.stats.artistsCount}</strong><span>художников</span></div>
              <div class="stat-box"><strong>SQLite</strong><span>надёжное хранение</span></div>
            </div>
          </div>
        </div>
      </section>

      <section class="container">
        <div class="toolbar-panel">
          <div class="toolbar-top">
            <div class="search-wrap">
              <span class="search-icon">🔍</span>
              <input type="search" id="gallerySearchInput" class="search-input"
                placeholder="Поиск по названию, стилю, тегам или имени автора..."
                value="${escapeHtml(state.gallery.q)}" autocomplete="off" />
              <div id="searchSuggestBox" class="suggest-dropdown hidden"></div>
            </div>

            <select id="gallerySortSelect" class="select-control" aria-label="Сортировка">
              <option value="recommended" ${state.gallery.sort === "recommended" ? "selected" : ""}>Рекомендуемые</option>
              <option value="popular" ${state.gallery.sort === "popular" ? "selected" : ""}>Популярные</option>
              <option value="newest" ${state.gallery.sort === "newest" ? "selected" : ""}>Сначала новые</option>
              <option value="price_asc" ${state.gallery.sort === "price_asc" ? "selected" : ""}>Сначала дешевле</option>
              <option value="price_desc" ${state.gallery.sort === "price_desc" ? "selected" : ""}>Сначала дороже</option>
            </select>

            <label class="check-pill">
              <input type="checkbox" id="filterForSale" ${state.gallery.forSale ? "checked" : ""} />
              <span>В продаже</span>
            </label>

            <label class="check-pill">
              <input type="checkbox" id="filterLiked" ${state.gallery.liked ? "checked" : ""} />
              <span>Избранное ♥</span>
            </label>
          </div>

          <div class="category-pills" id="categoryPills">
            ${CATEGORIES.map((cat) => `
              <button type="button" class="cat-pill ${state.gallery.category === cat ? "active" : ""}" data-cat="${escapeHtml(cat)}">
                ${cat === "all" ? "Все направления" : escapeHtml(cat)}
              </button>
            `).join("")}
          </div>
        </div>

        <div id="artworkGridContainer">
          <div class="empty-state">Загрузка галереи из базы данных...</div>
        </div>
      </section>
    `;

    bindGalleryControls();
    await loadAndRenderArtworks();
  }

  function bindGalleryControls() {
    const searchInput = document.getElementById("gallerySearchInput");
    const suggestBox = document.getElementById("searchSuggestBox");
    let debounceTimer = null;

    searchInput.addEventListener("input", () => {
      const val = searchInput.value;
      state.gallery.q = val;
      clearTimeout(debounceTimer);
      debounceTimer = setTimeout(async () => {
        if (val.trim().length >= 2) {
          try {
            const s = await api("/api/artworks/suggest?q=" + encodeURIComponent(val.trim()));
            if (s.suggestions && s.suggestions.length > 0) {
              suggestBox.innerHTML = s.suggestions.map((term) => `
                <button type="button" class="suggest-item" data-term="${escapeHtml(term)}">
                  <span>${escapeHtml(term)}</span>
                  <small style="color:var(--ink-muted)">подсказка</small>
                </button>
              `).join("");
              suggestBox.classList.remove("hidden");
            } else {
              suggestBox.classList.add("hidden");
            }
          } catch (_) {
            suggestBox.classList.add("hidden");
          }
        } else {
          suggestBox.classList.add("hidden");
        }
        await loadAndRenderArtworks();
      }, 220);
    });

    suggestBox.addEventListener("click", async (e) => {
      const btn = e.target.closest("[data-term]");
      if (!btn) return;
      const term = btn.getAttribute("data-term");
      searchInput.value = term;
      state.gallery.q = term;
      suggestBox.classList.add("hidden");
      await loadAndRenderArtworks();
    });

    document.getElementById("gallerySortSelect").addEventListener("change", async (e) => {
      state.gallery.sort = e.target.value;
      await loadAndRenderArtworks();
    });

    document.getElementById("filterForSale").addEventListener("change", async (e) => {
      state.gallery.forSale = e.target.checked;
      await loadAndRenderArtworks();
    });

    document.getElementById("filterLiked").addEventListener("change", async (e) => {
      if (e.target.checked && !state.user) {
        e.target.checked = false;
        toast("Войдите в аккаунт, чтобы просматривать избранные рисунки", "error");
        navigate("auth");
        return;
      }
      state.gallery.liked = e.target.checked;
      await loadAndRenderArtworks();
    });

    document.getElementById("categoryPills").addEventListener("click", async (e) => {
      const pill = e.target.closest("[data-cat]");
      if (!pill) return;
      state.gallery.category = pill.getAttribute("data-cat");
      document.querySelectorAll("#categoryPills .cat-pill").forEach((el) => {
        el.classList.toggle("active", el.getAttribute("data-cat") === state.gallery.category);
      });
      await loadAndRenderArtworks();
    });
  }

  async function loadAndRenderArtworks() {
    const container = document.getElementById("artworkGridContainer");
    if (!container) return;

    const params = new URLSearchParams();
    if (state.gallery.q) params.set("q", state.gallery.q);
    if (state.gallery.category && state.gallery.category !== "all") params.set("category", state.gallery.category);
    if (state.gallery.sort) params.set("sort", state.gallery.sort);
    if (state.gallery.forSale) params.set("forSale", "true");
    if (state.gallery.liked) params.set("liked", "true");

    try {
      const data = await api("/api/artworks?" + params.toString());
      state.gallery.artworks = data.artworks || [];
      if (data.stats) {
        state.gallery.stats = data.stats;
        const sa = document.getElementById("statArtworks");
        const sr = document.getElementById("statArtists");
        if (sa) sa.textContent = String(data.stats.artworksCount);
        if (sr) sr.textContent = String(data.stats.artistsCount);
      }

      if (state.gallery.artworks.length === 0) {
        container.innerHTML = `
          <div class="empty-state">
            <h3 style="margin-bottom:8px;color:var(--ink)">По выбранным фильтрам работ не найдено</h3>
            <p style="margin-bottom:16px">Попробуйте сбросить фильтры или изменить поисковый запрос.</p>
            <button type="button" class="btn btn-outline" id="resetFiltersBtn">Сбросить фильтры</button>
          </div>
        `;
        document.getElementById("resetFiltersBtn").addEventListener("click", () => {
          state.gallery.q = "";
          state.gallery.category = "all";
          state.gallery.forSale = false;
          state.gallery.liked = false;
          renderGalleryPage();
        });
        return;
      }

      container.innerHTML = `<div class="artwork-grid">${state.gallery.artworks.map(renderArtworkCardHtml).join("")}</div>`;
      bindArtworkGridEvents(container);
    } catch (err) {
      container.innerHTML = `<div class="empty-state">Ошибка загрузки каталога: ${escapeHtml(err.message)}</div>`;
    }
  }

  function renderArtworkCardHtml(art) {
    let badgeHtml = `<span class="price-tag portfolio">На заказ / Портфолио</span>`;
    if (art.sold) {
      badgeHtml = `<span class="price-tag sold">Продано</span>`;
    } else if (art.forSale && art.price > 0) {
      badgeHtml = `<span class="price-tag sale">${formatMoney(art.price)}</span>`;
    }

    const artist = art.artist || { id: art.artistId, name: "Художник", avatarColor: "#5B4BFF" };
    return `
      <article class="art-card" data-art-card="${escapeHtml(art.id)}">
        <div class="art-thumb-wrap" data-open-art="${escapeHtml(art.id)}">
          <img src="${escapeHtml(art.imageUrl)}" alt="${escapeHtml(art.title)}" loading="lazy" />
          ${badgeHtml}
          <button type="button" class="like-fab ${art.likedByMe ? "liked" : ""}" data-like-art="${escapeHtml(art.id)}" title="Нравится">
            <span>${art.likedByMe ? "♥" : "♡"}</span>
            <span class="like-count">${art.likesCount || 0}</span>
          </button>
        </div>
        <div class="art-body">
          <div class="art-cat">${escapeHtml(art.category)}</div>
          <h3 class="art-title" data-open-art="${escapeHtml(art.id)}">${escapeHtml(art.title)}</h3>
          <div class="art-footer">
            <button type="button" class="artist-mini" data-open-artist="${escapeHtml(artist.id)}">
              ${renderAvatar(artist, "sm")}
              <span>${escapeHtml(artist.name)}</span>
            </button>
            <div class="art-stats">
              <span title="Просмотры">👁 ${art.views || 0}</span>
              <span title="Комментарии">💬 ${art.commentsCount || 0}</span>
            </div>
          </div>
        </div>
      </article>
    `;
  }

  function bindArtworkGridEvents(wrapper) {
    wrapper.addEventListener("click", async (e) => {
      const likeBtn = e.target.closest("[data-like-art]");
      if (likeBtn) {
        e.stopPropagation();
        if (!state.user) {
          toast("Войдите или зарегистрируйтесь, чтобы добавлять работы в избранное", "error");
          navigate("auth");
          return;
        }
        const artId = likeBtn.getAttribute("data-like-art");
        try {
          const res = await api(`/api/artworks/${encodeURIComponent(artId)}/like`, { method: "POST" });
          likeBtn.classList.toggle("liked", res.likedByMe);
          likeBtn.innerHTML = `<span>${res.likedByMe ? "♥" : "♡"}</span><span class="like-count">${res.likesCount}</span>`;
        } catch (err) {
          toast(err.message, "error");
        }
        return;
      }

      const artistBtn = e.target.closest("[data-open-artist]");
      if (artistBtn) {
        e.stopPropagation();
        navigate("artist/" + artistBtn.getAttribute("data-open-artist"));
        return;
      }

      const openArt = e.target.closest("[data-open-art]");
      if (openArt) {
        openArtworkModal(openArt.getAttribute("data-open-art"));
      }
    });
  }

  // ==================== МОДАЛЬНОЕ ОКНО РИСУНКА ====================

  async function openArtworkModal(artworkId) {
    const modal = document.getElementById("artworkModal");
    const content = document.getElementById("artworkModalContent");
    modal.classList.remove("hidden");
    content.innerHTML = `<div style="padding:48px;text-align:center">Загрузка рисунка...</div>`;

    try {
      const art = await api(`/api/artworks/${encodeURIComponent(artworkId)}`);
      renderArtworkModalBody(art);
    } catch (err) {
      content.innerHTML = `<div style="padding:36px;text-align:center">${escapeHtml(err.message)}</div>`;
    }
  }

  function closeArtworkModal() {
    document.getElementById("artworkModal").classList.add("hidden");
  }

  function openFullZoom(src) {
    const overlay = document.getElementById("zoomOverlay");
    document.getElementById("zoomImage").src = src;
    overlay.classList.remove("hidden");
  }

  document.getElementById("zoomCloseBtn").addEventListener("click", () => {
    document.getElementById("zoomOverlay").classList.add("hidden");
  });
  document.getElementById("zoomOverlay").addEventListener("click", (e) => {
    if (e.target.id === "zoomOverlay") document.getElementById("zoomOverlay").classList.add("hidden");
  });
  document.getElementById("artworkModal").addEventListener("click", (e) => {
    if (e.target.id === "artworkModal") closeArtworkModal();
  });

  function renderArtworkModalBody(art) {
    const content = document.getElementById("artworkModalContent");
    const artist = art.artist || { id: art.artistId, name: "Художник", specialization: "", minCommissionPrice: 2500 };
    const isMyArt = state.user && state.user.id === art.artistId;

    content.innerHTML = `
      <div class="artwork-detail-layout">
        <div class="artwork-stage">
          <img src="${escapeHtml(art.imageUrl)}" alt="${escapeHtml(art.title)}" id="modalMainImage" />
          <button type="button" class="zoom-btn" id="modalZoomBtn">🔍 На весь экран</button>
        </div>

        <div class="artwork-info-pane">
          <div style="display:flex;justify-content:space-between;align-items:flex-start;gap:12px">
            <div style="min-width:0">
              <span class="art-cat">${escapeHtml(art.category)}</span>
              <h2 style="font-size:1.38rem;line-height:1.25;margin-top:3px;overflow-wrap:anywhere">${escapeHtml(art.title)}</h2>
            </div>
            <button type="button" class="modal-close-btn" id="closeArtModalBtn" title="Закрыть">✕</button>
          </div>

          <div style="display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;padding:10px 12px;background:var(--surface-tint);border-radius:12px;border:1px solid var(--border)">
            <button type="button" class="artist-mini" id="modalArtistLink">
              ${renderAvatar(artist)}
              <span>
                <strong style="display:block;color:var(--ink)">${escapeHtml(artist.name)}</strong>
                <small style="color:var(--ink-muted)">${escapeHtml(artist.specialization || "Художник")} • ★ ${artist.rating || "5.0"}</small>
              </span>
            </button>
            <button type="button" class="btn btn-sm btn-outline" id="modalLikeBtn">
              ${art.likedByMe ? "♥ В избранном" : "♡ Нравится"} (${art.likesCount || 0})
            </button>
          </div>

          <p style="font-size:0.92rem;color:var(--ink-secondary)">${escapeHtml(art.description || "Авторская работа из портфолио художника.")}</p>

          <div class="spec-grid">
            <div><small>Техника / Материалы</small><strong>${escapeHtml(art.technique || "Смешанная техника")}</strong></div>
            <div><small>Формат / Разрешение</small><strong>${escapeHtml(art.dimensions || "Высокое разрешение")}</strong></div>
            <div><small>Просмотров</small><strong>${art.views || 1}</strong></div>
            <div><small>Статус</small><strong>${art.sold ? "Продана" : (art.forSale ? "В продаже: " + formatMoney(art.price) : "Пример для заказа")}</strong></div>
          </div>

          ${art.tags && art.tags.length ? `
            <div class="tag-list">
              ${art.tags.map((t) => `<span class="tag-chip">#${escapeHtml(t)}</span>`).join("")}
            </div>
          ` : ""}

          <div class="action-stack">
            ${!isMyArt && art.forSale && !art.sold ? `
              <button type="button" class="btn btn-primary btn-lg" id="buyReadyArtBtn">
                🛡 Купить готовую работу за ${formatMoney(art.price)} (Эскроу)
              </button>
            ` : ""}

            ${!isMyArt ? `
              <button type="button" class="btn btn-dark" id="orderSimilarBtn">
                🎨 Заказать рисунок у ${escapeHtml(artist.name)} (от ${formatMoney(artist.minCommissionPrice || 2500)})
              </button>
              <button type="button" class="btn btn-outline" id="writeArtistBtn">
                💬 Написать художнику в чат
              </button>
            ` : `
              <button type="button" class="btn btn-danger-outline btn-sm" id="deleteMyArtBtn">
                Удалить эту публикацию
              </button>
            `}
          </div>

          ${art.similar && art.similar.length ? `
            <div>
              <strong style="font-size:0.84rem;color:var(--ink-secondary)">Похожие рисунки (алгоритм Жаккара):</strong>
              <div class="similar-strip">
                ${art.similar.map((s) => `
                  <div class="similar-item" data-sim-id="${escapeHtml(s.id)}">
                    <img src="${escapeHtml(s.imageUrl)}" alt="${escapeHtml(s.title)}" />
                    <span>${escapeHtml(s.title)}</span>
                  </div>
                `).join("")}
              </div>
            </div>
          ` : ""}

          <div class="comments-box">
            <strong style="display:block;margin-bottom:10px;font-size:0.93rem">Комментарии (${(art.comments || []).length})</strong>
            <form id="commentForm" style="display:flex;gap:8px;flex-wrap:wrap;margin-bottom:12px">
              <input type="text" id="commentInput" class="form-input" style="flex:1 1 180px" placeholder="Напишите комментарий к рисунку..." required />
              <button type="submit" class="btn btn-sm btn-primary">Отправить</button>
            </form>
            <div id="commentsList">
              ${(art.comments || []).length === 0
                ? `<div style="font-size:0.84rem;color:var(--ink-muted)">Пока нет комментариев — поделитесь впечатлением первым!</div>`
                : (art.comments || []).map((c) => `
                  <div class="comment-item">
                    <div class="comment-head">
                      <strong>${escapeHtml(c.authorName)}</strong>
                      <small style="color:var(--ink-muted)">${formatDateTime(c.createdAt)}</small>
                    </div>
                    <div>${escapeHtml(c.text)}</div>
                  </div>
                `).join("")}
            </div>
          </div>
        </div>
      </div>
    `;

    document.getElementById("closeArtModalBtn").addEventListener("click", closeArtworkModal);
    document.getElementById("modalZoomBtn").addEventListener("click", () => openFullZoom(art.imageUrl));
    document.getElementById("modalMainImage").addEventListener("click", () => openFullZoom(art.imageUrl));

    document.getElementById("modalArtistLink").addEventListener("click", () => {
      closeArtworkModal();
      navigate("artist/" + artist.id);
    });

    document.getElementById("modalLikeBtn").addEventListener("click", async () => {
      if (!state.user) {
        closeArtworkModal();
        toast("Войдите, чтобы ставить отметки «Нравится»", "error");
        navigate("auth");
        return;
      }
      try {
        const res = await api(`/api/artworks/${encodeURIComponent(art.id)}/like`, { method: "POST" });
        document.getElementById("modalLikeBtn").textContent =
          `${res.likedByMe ? "♥ В избранном" : "♡ Нравится"} (${res.likesCount})`;
      } catch (err) {
        toast(err.message, "error");
      }
    });

    const buyBtn = document.getElementById("buyReadyArtBtn");
    if (buyBtn) {
      buyBtn.addEventListener("click", async () => {
        if (!state.user) {
          closeArtworkModal();
          toast("Для покупки работы войдите или зарегистрируйтесь", "error");
          navigate("auth");
          return;
        }
        try {
          buyBtn.disabled = true;
          const order = await api("/api/orders", {
            method: "POST",
            body: { type: "ARTWORK_PURCHASE", artworkId: art.id }
          });
          closeArtworkModal();
          toast("Заказ оформлен! Переходим на страницу безопасной оплаты.", "success");
          navigate("checkout/" + order.id);
        } catch (err) {
          buyBtn.disabled = false;
          toast(err.message, "error");
        }
      });
    }

    const orderSimilarBtn = document.getElementById("orderSimilarBtn");
    if (orderSimilarBtn) {
      orderSimilarBtn.addEventListener("click", () => {
        if (!state.user) {
          closeArtworkModal();
          toast("Войдите или зарегистрируйтесь, чтобы заказать рисунок", "error");
          navigate("auth");
          return;
        }
        closeArtworkModal();
        openCommissionModal(artist, art);
      });
    }

    const writeBtn = document.getElementById("writeArtistBtn");
    if (writeBtn) {
      writeBtn.addEventListener("click", () => {
        if (!state.user) {
          closeArtworkModal();
          toast("Войдите, чтобы написать сообщение художнику", "error");
          navigate("auth");
          return;
        }
        state.pendingChatArtworkId = art.id;
        closeArtworkModal();
        navigate("messages/" + artist.id);
      });
    }

    const delBtn = document.getElementById("deleteMyArtBtn");
    if (delBtn) {
      delBtn.addEventListener("click", async () => {
        if (!confirm("Удалить эту работу из галереи?")) return;
        try {
          await api(`/api/artworks/${encodeURIComponent(art.id)}`, { method: "DELETE" });
          closeArtworkModal();
          toast("Публикация удалена");
          handleRoute();
        } catch (err) {
          toast(err.message, "error");
        }
      });
    }

    content.querySelectorAll("[data-sim-id]").forEach((el) => {
      el.addEventListener("click", () => openArtworkModal(el.getAttribute("data-sim-id")));
    });

    document.getElementById("commentForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      if (!state.user) {
        closeArtworkModal();
        toast("Войдите, чтобы оставить комментарий", "error");
        navigate("auth");
        return;
      }
      const input = document.getElementById("commentInput");
      const text = input.value.trim();
      if (!text) return;
      try {
        await api(`/api/artworks/${encodeURIComponent(art.id)}/comments`, {
          method: "POST",
          body: { text }
        });
        input.value = "";
        const refreshed = await api(`/api/artworks/${encodeURIComponent(art.id)}`);
        renderArtworkModalBody(refreshed);
        toast("Комментарий сохранён в базе данных", "success");
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  // ==================== МОДАЛЬНОЕ ОКНО ИНДИВИДУАЛЬНОГО ЗАКАЗА ====================

  function openCommissionModal(artist, refArtwork = null, explicitClient = null) {
    const modal = document.getElementById("commissionModal");
    const box = document.getElementById("commissionModalContent");
    modal.classList.remove("hidden");

    const isArtistCreatingOffer = state.user && state.user.id === artist.id && explicitClient;
    const defaultPrice = refArtwork && refArtwork.price > 0
      ? refArtwork.price
      : (artist.minCommissionPrice || 3000);
    const defaultTitle = refArtwork
      ? `Рисунок по мотивам «${refArtwork.title}»`
      : `Индивидуальная иллюстрация на заказ`;

    box.innerHTML = `
      <div style="display:flex;justify-content:space-between;align-items:center;gap:10px;margin-bottom:14px">
        <h3 style="font-size:1.15rem">${isArtistCreatingOffer
          ? `Выставить счёт на заказ для ${escapeHtml(explicitClient.name)}`
          : `Заказать рисунок у ${escapeHtml(artist.name)}`}</h3>
        <button type="button" class="modal-close-btn" id="closeCommModalBtn">✕</button>
      </div>

      <p style="font-size:0.86rem;color:var(--ink-secondary);margin-bottom:16px">
        Оплата защищена <strong>Безопасной сделкой (Эскроу)</strong>: средства резервируются и переводятся художнику только после приёмки готовой работы.
      </p>

      <form id="commissionForm">
        <div class="form-group">
          <label class="form-label">Название заказа *</label>
          <input type="text" id="commTitle" class="form-input" value="${escapeHtml(defaultTitle)}" required />
        </div>

        <div class="form-group">
          <label class="form-label">Описание идеи, стиля и деталей *</label>
          <textarea id="commDesc" class="form-textarea" placeholder="Опишите сюжет, цветовую гамму, нужное разрешение..." required></textarea>
        </div>

        <div class="form-row">
          <div class="form-group">
            <label class="form-label">Бюджет (₽) *</label>
            <input type="number" id="commPrice" class="form-input" min="300" step="100" value="${defaultPrice}" required />
          </div>
          <div class="form-group">
            <label class="form-label">Срок (дней) *</label>
            <input type="number" id="commDays" class="form-input" min="1" max="90" value="7" required />
          </div>
        </div>

        <div class="form-group">
          <label class="form-label">Референс-изображение (необязательно)</label>
          <input type="file" id="commRefFile" accept="image/*" class="form-input" />
        </div>

        <div style="display:flex;gap:10px;justify-content:flex-end;flex-wrap:wrap;margin-top:18px">
          <button type="button" class="btn btn-outline" id="cancelCommBtn">Отмена</button>
          <button type="submit" class="btn btn-primary" id="submitCommBtn">
            ${isArtistCreatingOffer ? "Отправить счёт в чат" : "Создать заказ и перейти к оплате"}
          </button>
        </div>
      </form>
    `;

    const close = () => modal.classList.add("hidden");
    document.getElementById("closeCommModalBtn").addEventListener("click", close);
    document.getElementById("cancelCommBtn").addEventListener("click", close);
    modal.onclick = (e) => { if (e.target === modal) close(); };

    document.getElementById("commissionForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      const submitBtn = document.getElementById("submitCommBtn");
      submitBtn.disabled = true;
      try {
        let refUrl = refArtwork ? refArtwork.imageUrl : "";
        const fileInput = document.getElementById("commRefFile");
        if (fileInput.files && fileInput.files[0]) {
          refUrl = await uploadImageFile(fileInput.files[0]);
        }

        const created = await api("/api/orders", {
          method: "POST",
          body: {
            type: "CUSTOM_COMMISSION",
            artistId: artist.id,
            clientId: explicitClient ? explicitClient.id : state.user.id,
            artworkId: refArtwork ? refArtwork.id : "",
            title: document.getElementById("commTitle").value.trim(),
            description: document.getElementById("commDesc").value.trim(),
            price: Number(document.getElementById("commPrice").value),
            deadlineDays: Number(document.getElementById("commDays").value),
            referenceImageUrl: refUrl
          }
        });
        close();
        if (isArtistCreatingOffer) {
          toast("Счёт на заказ отправлен собеседнику в чат!", "success");
          navigate("messages/" + explicitClient.id);
        } else {
          toast("Заказ #" + created.orderNumber + " создан! Переходим к оплате.", "success");
          navigate("checkout/" + created.id);
        }
      } catch (err) {
        submitBtn.disabled = false;
        toast(err.message, "error");
      }
    });
  }

  // ==================== 2. КАТАЛОГ И ПОРТФОЛИО ХУДОЖНИКОВ ====================

  async function renderArtistsPage() {
    const root = document.getElementById("appRoot");
    root.innerHTML = `
      <div class="container">
        <div class="section-header">
          <div>
            <h1>Художники и иллюстраторы</h1>
            <p>Выберите мастера по стилю, посмотрите портфолио, напишите в чат или закажите индивидуальный рисунок</p>
          </div>
          <div style="display:flex;gap:10px;flex-wrap:wrap;width:min(100%, 460px)">
            <input type="search" id="artistSearchInput" class="form-input" style="flex:1 1 200px;background:#fff" placeholder="Имя, город или стиль..." />
            <label class="check-pill" style="background:#fff">
              <input type="checkbox" id="artistOpenOnly" />
              <span>Открыты к заказам</span>
            </label>
          </div>
        </div>
        <div id="artistsListContainer">
          <div class="empty-state">Загрузка художников...</div>
        </div>
      </div>
    `;

    const load = async () => {
      const q = document.getElementById("artistSearchInput").value.trim();
      const open = document.getElementById("artistOpenOnly").checked;
      const params = new URLSearchParams();
      if (q) params.set("q", q);
      if (open) params.set("open", "true");
      try {
        const data = await api("/api/artists?" + params.toString());
        const list = data.artists || [];
        const box = document.getElementById("artistsListContainer");
        if (!list.length) {
          box.innerHTML = `<div class="empty-state">Художники по заданному фильтру не найдены.</div>`;
          return;
        }
        box.innerHTML = `<div class="artists-grid">${list.map(renderArtistCardHtml).join("")}</div>`;
        bindArtistsCardEvents(box, list);
      } catch (err) {
        toast(err.message, "error");
      }
    };

    document.getElementById("artistSearchInput").addEventListener("input", load);
    document.getElementById("artistOpenOnly").addEventListener("change", load);
    await load();
  }

  function renderArtistCardHtml(artist) {
    const samples = artist.sampleArtworks || [];
    return `
      <div class="artist-card">
        <div class="artist-card-head">
          ${renderAvatar(artist, "lg")}
          <div class="artist-meta">
            <h3>
              <button type="button" data-nav="artist/${escapeHtml(artist.id)}" style="background:none;border:none;font-weight:800;font-size:inherit;text-align:left;padding:0">
                ${escapeHtml(artist.name)}
              </button>
            </h3>
            <div class="artist-spec">${escapeHtml(artist.specialization || "Художник-иллюстратор")}</div>
            <div class="artist-badges">
              <span class="status-chip ${artist.acceptingCommissions ? "open" : "busy"}">
                ${artist.acceptingCommissions ? "● Открыт к заказам" : "○ Занят"}
              </span>
              <span>★ ${artist.rating} (${artist.reviewsCount} отз.)</span>
              ${artist.city ? `<span>📍 ${escapeHtml(artist.city)}</span>` : ""}
            </div>
          </div>
        </div>

        <p style="font-size:0.87rem;color:var(--ink-secondary)">${escapeHtml(artist.bio || "")}</p>

        ${samples.length ? `
          <div class="artist-samples">
            ${samples.map((s) => `<img src="${escapeHtml(s.imageUrl)}" alt="${escapeHtml(s.title)}" data-sample-art="${escapeHtml(s.id)}" title="${escapeHtml(s.title)}" />`).join("")}
          </div>
        ` : ""}

        <div style="font-size:0.84rem;color:var(--ink-secondary);display:flex;justify-content:space-between;gap:8px;flex-wrap:wrap">
          <span>Работ: <strong>${artist.artworksCount || 0}</strong></span>
          <span>Заказ от: <strong>${formatMoney(artist.minCommissionPrice || 2500)}</strong></span>
        </div>

        <div class="artist-card-actions">
          <button type="button" class="btn btn-sm btn-primary" data-order-artist="${escapeHtml(artist.id)}">Заказать</button>
          <button type="button" class="btn btn-sm btn-outline" data-msg-artist="${escapeHtml(artist.id)}">Написать</button>
          <button type="button" class="btn btn-sm btn-outline" data-nav="artist/${escapeHtml(artist.id)}">Портфолио</button>
        </div>
      </div>
    `;
  }

  function bindArtistsCardEvents(container, artists) {
    const byId = Object.fromEntries(artists.map((a) => [a.id, a]));
    container.addEventListener("click", (e) => {
      const sample = e.target.closest("[data-sample-art]");
      if (sample) {
        openArtworkModal(sample.getAttribute("data-sample-art"));
        return;
      }
      const orderBtn = e.target.closest("[data-order-artist]");
      if (orderBtn) {
        if (!state.user) {
          toast("Войдите или зарегистрируйтесь для оформления заказа", "error");
          navigate("auth");
          return;
        }
        const a = byId[orderBtn.getAttribute("data-order-artist")];
        if (state.user.id === a.id) {
          toast("Это ваш собственный профиль художника");
          return;
        }
        openCommissionModal(a);
        return;
      }
      const msgBtn = e.target.closest("[data-msg-artist]");
      if (msgBtn) {
        if (!state.user) {
          toast("Войдите, чтобы написать художнику", "error");
          navigate("auth");
          return;
        }
        const id = msgBtn.getAttribute("data-msg-artist");
        if (state.user.id === id) {
          navigate("messages");
          return;
        }
        navigate("messages/" + id);
      }
    });
  }

  async function renderArtistProfilePage(artistId) {
    const root = document.getElementById("appRoot");
    root.innerHTML = `<div class="container" style="padding-top:32px"><div class="empty-state">Загрузка портфолио...</div></div>`;
    try {
      const artist = await api(`/api/artists/${encodeURIComponent(artistId)}`);
      const isMe = state.user && state.user.id === artist.id;
      const works = artist.artworks || [];
      const reviews = artist.reviews || [];

      root.innerHTML = `
        <div class="container" style="padding-top:26px">
          <div class="panel-card" style="margin-bottom:26px">
            <div style="display:flex;justify-content:space-between;align-items:flex-start;gap:18px;flex-wrap:wrap">
              <div style="display:flex;gap:16px;align-items:center;flex-wrap:wrap">
                ${renderAvatar(artist, "lg")}
                <div>
                  <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">
                    <h1 style="font-size:clamp(1.35rem,2.5vw,1.75rem)">${escapeHtml(artist.name)}</h1>
                    <span class="status-chip ${artist.acceptingCommissions ? "open" : "busy"}">
                      ${artist.acceptingCommissions ? "● Открыт к заказам" : "○ Временно не берёт заказы"}
                    </span>
                  </div>
                  <div class="artist-spec" style="margin-top:3px">
                    @${escapeHtml(artist.username)} • ${escapeHtml(artist.specialization)} ${artist.city ? " • 📍 " + escapeHtml(artist.city) : ""}
                  </div>
                  <div style="font-size:0.86rem;color:var(--ink-secondary);margin-top:6px">
                    Рейтинг: <strong>★ ${artist.rating}</strong> (${artist.reviewsCount} отзывов) • Заказ от <strong>${formatMoney(artist.minCommissionPrice || 2500)}</strong>
                  </div>
                </div>
              </div>

              <div style="display:flex;gap:10px;flex-wrap:wrap">
                ${!isMe ? `
                  <button type="button" class="btn btn-primary" id="profOrderBtn">🎨 Заказать рисунок</button>
                  <button type="button" class="btn btn-outline" id="profMsgBtn">💬 Написать сообщение</button>
                ` : `
                  <button type="button" class="btn btn-primary" data-nav="publish">✦ Выложить новую работу</button>
                  <button type="button" class="btn btn-outline" data-nav="profile">Настройки профиля</button>
                `}
              </div>
            </div>
            ${artist.bio ? `<p style="margin-top:14px;color:var(--ink-secondary);max-width:840px">${escapeHtml(artist.bio)}</p>` : ""}
          </div>

          <h2 style="margin-bottom:14px">Работы в портфолио (${works.length})</h2>
          <div id="artistWorksWrap" style="margin-bottom:32px">
            ${works.length
              ? `<div class="artwork-grid">${works.map(renderArtworkCardHtml).join("")}</div>`
              : `<div class="empty-state">У художника пока нет опубликованных работ.</div>`}
          </div>

          <h2 style="margin-bottom:14px">Отзывы заказчиков (${reviews.length})</h2>
          <div style="display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,300px),1fr));gap:16px">
            ${reviews.length === 0
              ? `<div class="empty-state" style="grid-column:1/-1">Отзывы появятся после завершения первых заказов.</div>`
              : reviews.map((r) => `
                <div class="panel-card" style="padding:18px 20px">
                  <div style="display:flex;justify-content:space-between;margin-bottom:6px">
                    <strong>${escapeHtml(r.clientName)}</strong>
                    <span style="color:var(--amber);font-weight:700">${"★".repeat(r.rating || 5)}</span>
                  </div>
                  <div style="font-size:0.79rem;color:var(--ink-muted);margin-bottom:8px">Заказ #${escapeHtml(r.orderNumber)}: ${escapeHtml(r.orderTitle)}</div>
                  <p style="font-size:0.89rem">${escapeHtml(r.comment)}</p>
                </div>
              `).join("")}
          </div>
        </div>
      `;

      bindArtworkGridEvents(document.getElementById("artistWorksWrap"));

      const orderBtn = document.getElementById("profOrderBtn");
      if (orderBtn) {
        orderBtn.addEventListener("click", () => {
          if (!state.user) {
            toast("Войдите или зарегистрируйтесь для оформления заказа", "error");
            navigate("auth");
            return;
          }
          openCommissionModal(artist);
        });
      }
      const msgBtn = document.getElementById("profMsgBtn");
      if (msgBtn) {
        msgBtn.addEventListener("click", () => {
          if (!state.user) {
            toast("Войдите, чтобы написать художнику", "error");
            navigate("auth");
            return;
          }
          navigate("messages/" + artist.id);
        });
      }
    } catch (err) {
      root.innerHTML = `<div class="container" style="padding-top:32px"><div class="empty-state">${escapeHtml(err.message)}</div></div>`;
    }
  }

  // ==================== 3. АДАПТИВНАЯ СТУДИЯ ПУБЛИКАЦИИ РИСУНКА ====================

  function renderPublishPage() {
    const root = document.getElementById("appRoot");
    if (!state.user) {
      root.innerHTML = `
        <div class="container" style="padding-top:36px">
          <div class="empty-state" style="max-width:600px;margin:0 auto">
            <h2 style="color:var(--ink);margin-bottom:10px">Публикация рисунков в галерее ArtСфера</h2>
            <p style="margin-bottom:20px">Войдите в свой аккаунт или зарегистрируйтесь, чтобы загружать иллюстрации, рисовать скетчи и получать заказы.</p>
            <div style="display:flex;gap:10px;justify-content:center;flex-wrap:wrap">
              <button type="button" class="btn btn-primary" data-nav="auth-register">Создать аккаунт художника</button>
              <button type="button" class="btn btn-outline" id="quickDemoArtistPublish">Демо-вход Художника</button>
            </div>
          </div>
        </div>
      `;
      document.getElementById("quickDemoArtistPublish").addEventListener("click", async () => {
        const auth = await api("/api/auth/demo", { method: "POST", body: { role: "artist" } });
        saveAuth(auth);
        toast("Вы вошли как художник Алина Морозова", "success");
        renderPublishPage();
      });
      return;
    }

    let uploadedUrl = "";
    let mode = "upload";

    root.innerHTML = `
      <div class="container">
        <div class="section-header">
          <div>
            <h1>Студия публикации работы</h1>
            <p>Загрузите готовый рисунок с устройства или создайте эскиз на встроенном холсте</p>
          </div>
        </div>

        <div class="publish-grid">
          <!-- Левая колонка: Медиа / Холст -->
          <div class="panel-card">
            <div class="tab-switcher">
              <button type="button" class="tab-btn active" id="modeUploadBtn">📁 Файл с устройства</button>
              <button type="button" class="tab-btn" id="modeSketchBtn">🖌 Нарисовать на холсте</button>
            </div>

            <div id="uploadPane">
              <label class="dropzone" id="dropzoneLabel">
                <input type="file" id="artFileInput" accept="image/png,image/jpeg,image/webp,image/gif" class="hidden" />
                <div style="font-size:2.1rem;margin-bottom:8px">🖼</div>
                <strong style="display:block;font-size:0.98rem;margin-bottom:4px">Перетащите изображение сюда или нажмите для выбора</strong>
                <span style="font-size:0.82rem;color:var(--ink-muted)">PNG, JPG, WebP или GIF до 12 МБ</span>
              </label>
              <div id="uploadPreviewWrap" class="upload-preview hidden">
                <img id="uploadPreviewImg" src="" alt="Предпросмотр загруженного рисунка" />
              </div>
            </div>

            <div id="sketchPane" class="sketchpad-wrap hidden">
              <div class="sketch-toolbar">
                <div class="sketch-tool-group">
                  <label style="display:inline-flex;align-items:center;gap:6px;font-size:0.83rem;font-weight:700">
                    Цвет <input type="color" id="brushColor" value="#5B4BFF" style="width:30px;height:28px;border:none;background:none" />
                  </label>
                  <label style="display:inline-flex;align-items:center;gap:6px;font-size:0.83rem;font-weight:700">
                    Кисть <input type="range" id="brushSize" min="2" max="36" value="6" style="width:84px" />
                  </label>
                </div>
                <div class="sketch-tool-group">
                  <button type="button" class="btn btn-sm btn-outline" id="sketchEraserBtn">Ластик</button>
                  <button type="button" class="btn btn-sm btn-outline" id="sketchClearBtn">Очистить</button>
                </div>
              </div>
              <canvas id="sketchCanvas" class="sketch-canvas" width="800" height="600"></canvas>
              <small style="color:var(--ink-muted);font-size:0.8rem">Рисуйте мышью, тачпадом или стилусом — холст автоматически масштабируется под любой экран.</small>
            </div>
          </div>

          <!-- Правая колонка: Параметры работы -->
          <form class="panel-card" id="publishArtworkForm">
            <h3 style="margin-bottom:16px;font-size:1.15rem">Информация о рисунке</h3>

            <div class="form-group">
              <label class="form-label">Название работы *</label>
              <input type="text" id="pubTitle" class="form-input" placeholder="Например: Звёздный маяк над облаками" required />
            </div>

            <div class="form-row">
              <div class="form-group">
                <label class="form-label">Направление</label>
                <select id="pubCategory" class="form-select">
                  ${CATEGORIES.filter((c) => c !== "all").map((c) => `<option value="${escapeHtml(c)}">${escapeHtml(c)}</option>`).join("")}
                </select>
              </div>
              <div class="form-group">
                <label class="form-label">Техника / материалы</label>
                <input type="text" id="pubTechnique" class="form-input" value="Цифровая иллюстрация" />
              </div>
            </div>

            <div class="form-row">
              <div class="form-group">
                <label class="form-label">Формат / разрешение</label>
                <input type="text" id="pubDimensions" class="form-input" value="4000 × 3000 px" />
              </div>
              <div class="form-group">
                <label class="form-label">Теги (через запятую)</label>
                <input type="text" id="pubTags" class="form-input" placeholder="иллюстрация, свет, концепт" />
              </div>
            </div>

            <div class="form-group">
              <label class="form-label">Описание работы</label>
              <textarea id="pubDescription" class="form-textarea" placeholder="Расскажите об идее, технике и деталях..."></textarea>
            </div>

            <div class="sale-toggle-card">
              <label style="display:flex;align-items:flex-start;gap:10px;font-weight:700;font-size:0.9rem;cursor:pointer">
                <input type="checkbox" id="pubForSale" checked style="accent-color:var(--primary);width:18px;height:18px;margin-top:2px;flex-shrink:0" />
                <span>Выставить готовую работу на продажу через Безопасную сделку</span>
              </label>
              <div id="pubPriceRow" style="margin-top:12px">
                <label class="form-label">Цена готовой работы (₽)</label>
                <input type="number" id="pubPrice" class="form-input" min="300" step="100" value="4500" />
              </div>
            </div>

            <button type="submit" class="btn btn-primary btn-lg" style="width:100%" id="pubSubmitBtn">
              ✦ Опубликовать в галерею
            </button>
          </form>
        </div>
      </div>
    `;

    const uploadPane = document.getElementById("uploadPane");
    const sketchPane = document.getElementById("sketchPane");
    const btnUp = document.getElementById("modeUploadBtn");
    const btnSk = document.getElementById("modeSketchBtn");

    btnUp.addEventListener("click", () => {
      mode = "upload";
      btnUp.classList.add("active");
      btnSk.classList.remove("active");
      uploadPane.classList.remove("hidden");
      sketchPane.classList.add("hidden");
    });

    btnSk.addEventListener("click", () => {
      mode = "sketch";
      btnSk.classList.add("active");
      btnUp.classList.remove("active");
      sketchPane.classList.remove("hidden");
      uploadPane.classList.add("hidden");
    });

    const fileInput = document.getElementById("artFileInput");
    const dropzone = document.getElementById("dropzoneLabel");
    const handleSelectedFile = async (file) => {
      if (!file) return;
      try {
        toast("Загружаем изображение на сервер...");
        uploadedUrl = await uploadImageFile(file);
        document.getElementById("uploadPreviewImg").src = uploadedUrl;
        document.getElementById("uploadPreviewWrap").classList.remove("hidden");
        toast("Изображение загружено!", "success");
      } catch (err) {
        toast(err.message, "error");
      }
    };

    fileInput.addEventListener("change", () => handleSelectedFile(fileInput.files[0]));
    dropzone.addEventListener("dragover", (e) => e.preventDefault());
    dropzone.addEventListener("drop", (e) => {
      e.preventDefault();
      if (e.dataTransfer.files && e.dataTransfer.files[0]) {
        handleSelectedFile(e.dataTransfer.files[0]);
      }
    });

    const canvas = document.getElementById("sketchCanvas");
    const ctx = canvas.getContext("2d");
    const resetCanvasBg = () => {
      ctx.fillStyle = "#FFFFFF";
      ctx.fillRect(0, 0, canvas.width, canvas.height);
    };
    resetCanvasBg();

    let drawing = false;
    let erasing = false;
    let hasSketchStrokes = false;

    const getCanvasPos = (ev) => {
      const rect = canvas.getBoundingClientRect();
      return {
        x: (ev.clientX - rect.left) * (canvas.width / rect.width),
        y: (ev.clientY - rect.top) * (canvas.height / rect.height)
      };
    };

    canvas.addEventListener("pointerdown", (ev) => {
      drawing = true;
      hasSketchStrokes = true;
      const p = getCanvasPos(ev);
      ctx.beginPath();
      ctx.moveTo(p.x, p.y);
    });

    canvas.addEventListener("pointermove", (ev) => {
      if (!drawing) return;
      const p = getCanvasPos(ev);
      ctx.lineCap = "round";
      ctx.lineJoin = "round";
      ctx.lineWidth = Number(document.getElementById("brushSize").value);
      ctx.strokeStyle = erasing ? "#FFFFFF" : document.getElementById("brushColor").value;
      ctx.lineTo(p.x, p.y);
      ctx.stroke();
    });

    const stopDraw = () => { drawing = false; };
    canvas.addEventListener("pointerup", stopDraw);
    canvas.addEventListener("pointerleave", stopDraw);

    document.getElementById("sketchEraserBtn").addEventListener("click", (e) => {
      erasing = !erasing;
      e.currentTarget.textContent = erasing ? "Кисть" : "Ластик";
    });
    document.getElementById("sketchClearBtn").addEventListener("click", () => {
      resetCanvasBg();
      hasSketchStrokes = false;
    });

    document.getElementById("pubForSale").addEventListener("change", (e) => {
      document.getElementById("pubPriceRow").classList.toggle("hidden", !e.target.checked);
    });

    document.getElementById("publishArtworkForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      const submitBtn = document.getElementById("pubSubmitBtn");
      submitBtn.disabled = true;

      try {
        let finalImageUrl = uploadedUrl;
        if (mode === "sketch") {
          if (!hasSketchStrokes) {
            throw new Error("Нарисуйте эскиз на холсте или переключитесь на загрузку файла");
          }
          const dataUrl = canvas.toDataURL("image/png");
          const up = await api("/api/uploads", { method: "POST", body: { dataUrl } });
          finalImageUrl = up.url;
        }
        if (!finalImageUrl) {
          throw new Error("Пожалуйста, загрузите файл рисунка");
        }

        const created = await api("/api/artworks", {
          method: "POST",
          body: {
            title: document.getElementById("pubTitle").value.trim(),
            category: document.getElementById("pubCategory").value,
            technique: document.getElementById("pubTechnique").value.trim(),
            dimensions: document.getElementById("pubDimensions").value.trim(),
            tags: document.getElementById("pubTags").value.trim(),
            description: document.getElementById("pubDescription").value.trim(),
            forSale: document.getElementById("pubForSale").checked,
            price: Number(document.getElementById("pubPrice").value || 0),
            imageUrl: finalImageUrl
          }
        });

        await restoreSession();
        refreshFooterDbBadge();
        toast("Рисунок «" + created.title + "» сохранён в БД и опубликован!", "success");
        navigate("gallery");
      } catch (err) {
        submitBtn.disabled = false;
        toast(err.message, "error");
      }
    });
  }

  // ==================== 4. МЕССЕНДЖЕР ====================

  async function renderMessagesPage(partnerIdParam) {
    const root = document.getElementById("appRoot");
    if (!state.user) {
      root.innerHTML = `
        <div class="container" style="padding-top:36px">
          <div class="empty-state" style="max-width:560px;margin:0 auto">
            <h2 style="color:var(--ink);margin-bottom:8px">Личные сообщения с художниками</h2>
            <p style="margin-bottom:18px">Войдите или зарегистрируйтесь, чтобы обсуждать детали рисунков, отправлять референсы и заказывать работы.</p>
            <button type="button" class="btn btn-primary" data-nav="auth">Войти / Регистрация</button>
          </div>
        </div>
      `;
      return;
    }

    try {
      const convData = await api("/api/messages/conversations");
      const conversations = convData.conversations || [];
      state.unreadMessages = convData.unreadTotal || 0;
      renderHeader();

      let activePartnerId = partnerIdParam || (conversations[0] && conversations[0].partner.id) || "";
      state.activeChatPartnerId = activePartnerId;

      root.innerHTML = `
        <div class="container">
          <div class="chat-shell">
            <aside class="chat-sidebar">
              <div class="chat-sidebar-header">Диалоги (${conversations.length})</div>
              <div id="convListContainer">
                ${conversations.length === 0 && !activePartnerId
                  ? `<div style="padding:20px 16px;font-size:0.86rem;color:var(--ink-muted)">Пока нет диалогов. Откройте любого художника и нажмите «Написать»!</div>`
                  : conversations.map((c) => `
                    <button type="button" class="conv-item ${c.partner.id === activePartnerId ? "active" : ""}" data-partner-id="${escapeHtml(c.partner.id)}">
                      ${renderAvatar(c.partner)}
                      <div class="conv-info">
                        <div style="display:flex;justify-content:space-between;align-items:center;gap:6px">
                          <strong>${escapeHtml(c.partner.name)}</strong>
                          ${c.unreadCount > 0 ? `<span class="badge">${c.unreadCount}</span>` : ""}
                        </div>
                        <span class="conv-snippet">${escapeHtml(c.lastMessage ? c.lastMessage.text : "")}</span>
                      </div>
                    </button>
                  `).join("")}
              </div>
            </aside>

            <section class="chat-main" id="chatMainPane">
              <div style="margin:auto;color:var(--ink-muted);padding:24px;text-align:center">
                ${activePartnerId ? "Загрузка переписки..." : "Выберите диалог слева или напишите любому художнику из каталога."}
              </div>
            </section>
          </div>
        </div>
      `;

      document.getElementById("convListContainer").addEventListener("click", (e) => {
        const btn = e.target.closest("[data-partner-id]");
        if (btn) navigate("messages/" + btn.getAttribute("data-partner-id"));
      });

      if (activePartnerId) {
        await loadChatThread(activePartnerId);
        state.chatPollTimer = setInterval(() => refreshChatMessagesOnly(activePartnerId), 4500);
      }
    } catch (err) {
      root.innerHTML = `<div class="container" style="padding-top:32px"><div class="empty-state">${escapeHtml(err.message)}</div></div>`;
    }
  }

  async function loadChatThread(partnerId) {
    const pane = document.getElementById("chatMainPane");
    if (!pane) return;
    const thread = await api(`/api/messages/${encodeURIComponent(partnerId)}`);
    const partner = thread.partner;
    const msgs = thread.messages || [];

    restoreSession();

    const partnerIsArtist = partner.role === "ARTIST";
    const meIsArtist = state.user && state.user.role === "ARTIST";

    pane.innerHTML = `
      <div class="chat-header">
        <div style="display:flex;align-items:center;gap:10px;min-width:0">
          ${renderAvatar(partner)}
          <div style="min-width:0">
            <strong style="display:block">${escapeHtml(partner.name)}</strong>
            <small style="color:var(--ink-muted)">
              @${escapeHtml(partner.username)} • ${partnerIsArtist ? escapeHtml(partner.specialization || "Художник") : "Заказчик"}
            </small>
          </div>
        </div>
        <div style="display:flex;gap:8px;flex-wrap:wrap">
          ${partnerIsArtist ? `
            <button type="button" class="btn btn-sm btn-outline" data-nav="artist/${escapeHtml(partner.id)}">Портфолио</button>
            <button type="button" class="btn btn-sm btn-primary" id="chatCreateOrderBtn">🎨 Оформить заказ</button>
          ` : ""}
          ${!partnerIsArtist && meIsArtist ? `
            <button type="button" class="btn btn-sm btn-primary" id="chatArtistOfferBtn">📄 Выставить счёт</button>
          ` : ""}
        </div>
      </div>

      <div class="chat-messages" id="chatMessagesScroll">
        ${renderMessagesListHtml(msgs)}
      </div>

      <form class="chat-composer" id="chatSendForm">
        <label class="btn btn-sm btn-outline" title="Прикрепить картинку / референс">
          📎 Файл
          <input type="file" id="chatAttachFile" accept="image/*" class="hidden" />
        </label>
        <input type="text" id="chatTextInput" class="form-input" style="background:var(--bg)"
          placeholder="Напишите сообщение..." autocomplete="off" />
        <button type="submit" class="btn btn-primary">Отправить</button>
      </form>
    `;

    const scrollBox = document.getElementById("chatMessagesScroll");
    scrollBox.scrollTop = scrollBox.scrollHeight;
    bindChatBubbleEvents(scrollBox);

    const createOrderBtn = document.getElementById("chatCreateOrderBtn");
    if (createOrderBtn) createOrderBtn.addEventListener("click", () => openCommissionModal(partner));

    const offerBtn = document.getElementById("chatArtistOfferBtn");
    if (offerBtn) offerBtn.addEventListener("click", () => openCommissionModal(state.user, null, partner));

    let attachedUrl = "";
    const fileInput = document.getElementById("chatAttachFile");
    fileInput.addEventListener("change", async () => {
      if (fileInput.files && fileInput.files[0]) {
        try {
          toast("Прикрепляем изображение...");
          attachedUrl = await uploadImageFile(fileInput.files[0]);
          toast("Изображение готово к отправке!", "success");
        } catch (err) {
          toast(err.message, "error");
        }
      }
    });

    document.getElementById("chatSendForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      const input = document.getElementById("chatTextInput");
      const text = input.value.trim();
      if (!text && !attachedUrl) return;
      try {
        await api("/api/messages", {
          method: "POST",
          body: {
            recipientId: partner.id,
            text,
            attachmentUrl: attachedUrl,
            relatedArtworkId: state.pendingChatArtworkId || ""
          }
        });
        state.pendingChatArtworkId = "";
        attachedUrl = "";
        input.value = "";
        fileInput.value = "";
        await refreshChatMessagesOnly(partner.id, true);
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  function renderMessagesListHtml(msgs) {
    if (!msgs.length) {
      return `<div style="margin:auto;color:var(--ink-muted);text-align:center;font-size:0.88rem">Напишите сообщение: опишите идею рисунка или задайте вопрос автору!</div>`;
    }
    return msgs.map((m) => {
      const mine = state.user && m.senderId === state.user.id;
      const ord = m.relatedOrder;
      const art = m.relatedArtwork;
      return `
        <div class="msg-bubble ${mine ? "mine" : "theirs"}">
          ${m.text ? `<div>${escapeHtml(m.text)}</div>` : ""}
          ${m.attachmentUrl ? `<img src="${escapeHtml(m.attachmentUrl)}" class="msg-attachment" data-zoom-img="${escapeHtml(m.attachmentUrl)}" alt="Вложение" />` : ""}
          ${art ? `
            <div style="margin-top:8px;font-size:0.79rem;opacity:0.92">
              Работа: <button type="button" data-msg-open-art="${escapeHtml(art.id)}" style="background:none;border:none;color:inherit;font-weight:700;text-decoration:underline;padding:0">${escapeHtml(art.title)}</button>
            </div>
          ` : ""}
          ${ord ? `
            <div class="msg-order-card">
              <strong>Заказ #${escapeHtml(ord.orderNumber)}: ${escapeHtml(ord.title)}</strong>
              <div>Сумма: ${formatMoney(ord.price)} • ${escapeHtml(STATUS_LABELS[ord.status] || ord.status)}</div>
              <div style="margin-top:6px;display:flex;gap:8px;flex-wrap:wrap">
                ${ord.status === "AWAITING_PAYMENT" && state.user && state.user.id === ord.clientId
                  ? `<button type="button" class="btn btn-sm btn-primary" data-nav="checkout/${escapeHtml(ord.id)}">Оплатить заказ</button>`
                  : `<button type="button" class="btn btn-sm btn-outline" data-nav="orders">К заказу</button>`}
              </div>
            </div>
          ` : ""}
          <span class="msg-time">${formatShortTime(m.createdAt)}</span>
        </div>
      `;
    }).join("");
  }

  function bindChatBubbleEvents(scrollBox) {
    scrollBox.onclick = (e) => {
      const zoomImg = e.target.closest("[data-zoom-img]");
      if (zoomImg) {
        openFullZoom(zoomImg.getAttribute("data-zoom-img"));
        return;
      }
      const artLink = e.target.closest("[data-msg-open-art]");
      if (artLink) {
        e.preventDefault();
        openArtworkModal(artLink.getAttribute("data-msg-open-art"));
      }
    };
  }

  async function refreshChatMessagesOnly(partnerId, forceScroll = false) {
    const scrollBox = document.getElementById("chatMessagesScroll");
    if (!scrollBox) return;
    try {
      const nearBottom = scrollBox.scrollHeight - scrollBox.scrollTop - scrollBox.clientHeight < 90;
      const thread = await api(`/api/messages/${encodeURIComponent(partnerId)}`);
      scrollBox.innerHTML = renderMessagesListHtml(thread.messages || []);
      if (forceScroll || nearBottom) scrollBox.scrollTop = scrollBox.scrollHeight;
    } catch (_) {}
  }

  // ==================== 5. ЗАКАЗЫ И БЕЗОПАСНАЯ СДЕЛКА ====================

  async function renderOrdersPage() {
    const root = document.getElementById("appRoot");
    if (!state.user) {
      root.innerHTML = `
        <div class="container" style="padding-top:36px">
          <div class="empty-state" style="max-width:560px;margin:0 auto">
            <h2 style="color:var(--ink);margin-bottom:8px">Мои заказы и Эскроу</h2>
            <p style="margin-bottom:18px">Войдите в аккаунт, чтобы управлять заказами, оплачивать работы и скачивать чеки.</p>
            <button type="button" class="btn btn-primary" data-nav="auth">Войти / Регистрация</button>
          </div>
        </div>
      `;
      return;
    }

    root.innerHTML = `<div class="container" style="padding-top:30px"><div class="empty-state">Загрузка заказов из БД...</div></div>`;
    try {
      const data = await api("/api/orders");
      const orders = data.orders || [];

      root.innerHTML = `
        <div class="container">
          <div class="section-header">
            <div>
              <h1>Заказы и Безопасная сделка</h1>
              <p>Средства надёжно хранятся на эскроу-счёте до загрузки и подтверждения готового рисунка</p>
            </div>
            <button type="button" class="btn btn-outline" data-nav="artists">+ Новый заказ у художника</button>
          </div>

          ${orders.length === 0
            ? `<div class="empty-state">
                <h3 style="color:var(--ink);margin-bottom:8px">У вас пока нет заказов</h3>
                <p style="margin-bottom:16px">Выберите картину в галерее или закажите индивидуальный рисунок у художника.</p>
                <button type="button" class="btn btn-primary" data-nav="gallery">Перейти в галерею</button>
              </div>`
            : `<div class="orders-list" id="ordersListWrap">${orders.map(renderOrderCardHtml).join("")}</div>`}
        </div>
      `;

      const wrap = document.getElementById("ordersListWrap");
      if (wrap) bindOrdersEvents(wrap);
    } catch (err) {
      root.innerHTML = `<div class="container" style="padding-top:30px"><div class="empty-state">${escapeHtml(err.message)}</div></div>`;
    }
  }

  function renderEscrowStepper(status) {
    if (status === "CANCELLED") {
      return `<div class="escrow-steps"><div class="escrow-step" style="grid-column:1/-1;color:var(--danger);background:#FEE2E2">Заказ отменён • Средства возвращены заказчику</div></div>`;
    }
    const orderStages = ["AWAITING_PAYMENT", "ESCROW_PAID", "IN_PROGRESS", "DELIVERED", "COMPLETED"];
    const idx = orderStages.indexOf(status);
    const stepClass = (targetIdx) => {
      if (status === "COMPLETED") return "done";
      if (idx > targetIdx) return "done";
      if (idx === targetIdx) return "current";
      return "";
    };
    return `
      <div class="escrow-steps">
        <div class="escrow-step ${stepClass(0)}">1. Оформление</div>
        <div class="escrow-step ${idx >= 1 ? (idx === 1 ? "current" : "done") : ""}">2. Резерв в Эскроу</div>
        <div class="escrow-step ${idx === 2 ? "current" : (idx > 2 ? "done" : "")}">3. Рисование и сдача</div>
        <div class="escrow-step ${status === "DELIVERED" ? "current" : (status === "COMPLETED" ? "done" : "")}">4. Приёмка и выплата</div>
      </div>
    `;
  }

  function renderOrderCardHtml(o) {
    const isClient = state.user && state.user.id === o.clientId;
    const isArtist = state.user && state.user.id === o.artistId;
    const partner = isClient ? o.artist : o.client;

    return `
      <div class="order-card" data-order-id="${escapeHtml(o.id)}">
        <div class="order-top">
          <div>
            <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:4px">
              <span style="font-weight:800;color:var(--primary)">#${escapeHtml(o.orderNumber)}</span>
              <span class="order-status-badge st-${escapeHtml(o.status)}">${escapeHtml(STATUS_LABELS[o.status] || o.status)}</span>
              <small style="color:var(--ink-muted)">${formatDateTime(o.createdAt)} • Срок: ${o.deadlineDays} дн.</small>
            </div>
            <h3 style="font-size:1.12rem">${escapeHtml(o.title)}</h3>
          </div>
          <div>
            <strong style="font-size:1.2rem;display:block">${formatMoney(o.price)}</strong>
            <small style="color:var(--ink-muted)">С защитой Эскроу: ${formatMoney(o.totalAmount)}</small>
          </div>
        </div>

        <p style="font-size:0.89rem;color:var(--ink-secondary)">${escapeHtml(o.description)}</p>

        ${renderEscrowStepper(o.status)}

        ${o.deliveredImageUrl ? `
          <div class="delivery-box">
            <img src="${escapeHtml(o.deliveredImageUrl)}" alt="Готовая работа" data-zoom-delivery="${escapeHtml(o.deliveredImageUrl)}" />
            <div style="flex:1;min-width:200px">
              <strong style="display:block;color:var(--emerald);margin-bottom:4px">✓ Готовая работа загружена художником</strong>
              <p style="font-size:0.86rem;color:var(--ink-secondary)">${escapeHtml(o.deliveryNote || "Нажмите на изображение для полноэкранного просмотра.")}</p>
            </div>
          </div>
        ` : ""}

        ${o.reviewRating > 0 ? `
          <div style="margin-top:12px;padding:10px 14px;background:var(--amber-soft);border-radius:10px;font-size:0.85rem">
            <strong>Отзыв заказчика (${"★".repeat(o.reviewRating)}):</strong> ${escapeHtml(o.reviewComment)}
          </div>
        ` : ""}

        <div style="margin-top:14px;padding-top:12px;border-top:1px solid var(--surface-soft);display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap">
          <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap">
            ${partner ? renderAvatar(partner, "sm") : ""}
            <span style="font-size:0.86rem">
              ${isClient ? "Художник:" : "Заказчик:"} <strong>${escapeHtml(partner ? partner.name : "Участник")}</strong>
            </span>
            ${partner ? `<button type="button" class="btn btn-sm btn-outline" data-nav="messages/${escapeHtml(partner.id)}">💬 Чат</button>` : ""}
          </div>

          <div style="display:flex;gap:8px;flex-wrap:wrap">
            ${isClient && o.status === "AWAITING_PAYMENT" ? `
              <button type="button" class="btn btn-primary" data-nav="checkout/${escapeHtml(o.id)}">💳 Оплатить (${formatMoney(o.totalAmount)})</button>
            ` : ""}

            ${isArtist && o.status === "ESCROW_PAID" ? `
              <button type="button" class="btn btn-dark btn-sm" data-action="START_WORK" data-oid="${escapeHtml(o.id)}">Принять в работу</button>
            ` : ""}

            ${isArtist && (o.status === "ESCROW_PAID" || o.status === "IN_PROGRESS") ? `
              <label class="btn btn-primary btn-sm">
                📤 Сдать готовую работу
                <input type="file" accept="image/*" class="hidden" data-deliver-file="${escapeHtml(o.id)}" />
              </label>
            ` : ""}

            ${isClient && o.status === "DELIVERED" ? `
              <button type="button" class="btn btn-emerald" data-approve-oid="${escapeHtml(o.id)}">✓ Принять работу и выплатить</button>
            ` : ""}

            ${o.receiptNumber ? `
              <button type="button" class="btn btn-sm btn-outline" data-nav="receipt/${escapeHtml(o.id)}">🧾 Чек ${escapeHtml(o.receiptNumber)}</button>
            ` : ""}

            ${o.status !== "COMPLETED" && o.status !== "CANCELLED" ? `
              <button type="button" class="btn btn-sm btn-danger-outline" data-cancel-oid="${escapeHtml(o.id)}">Отменить</button>
            ` : ""}
          </div>
        </div>
      </div>
    `;
  }

  function bindOrdersEvents(wrap) {
    wrap.addEventListener("click", async (e) => {
      const zoomEl = e.target.closest("[data-zoom-delivery]");
      if (zoomEl) {
        openFullZoom(zoomEl.getAttribute("data-zoom-delivery"));
        return;
      }

      const startBtn = e.target.closest("[data-action='START_WORK']");
      if (startBtn) {
        const oid = startBtn.getAttribute("data-oid");
        try {
          await api(`/api/orders/${encodeURIComponent(oid)}/status`, {
            method: "POST",
            body: { action: "START_WORK" }
          });
          toast("Заказ переведён в статус «Художник рисует»", "success");
          renderOrdersPage();
        } catch (err) {
          toast(err.message, "error");
        }
        return;
      }

      const approveBtn = e.target.closest("[data-approve-oid]");
      if (approveBtn) {
        openApproveReviewPrompt(approveBtn.getAttribute("data-approve-oid"));
        return;
      }

      const cancelBtn = e.target.closest("[data-cancel-oid]");
      if (cancelBtn) {
        const oid = cancelBtn.getAttribute("data-cancel-oid");
        if (!confirm("Отменить заказ? Оплаченные средства из Эскроу вернутся на ваш кошелёк.")) return;
        try {
          await api(`/api/orders/${encodeURIComponent(oid)}/status`, {
            method: "POST",
            body: { action: "CANCEL" }
          });
          await restoreSession();
          toast("Заказ отменён");
          renderOrdersPage();
        } catch (err) {
          toast(err.message, "error");
        }
      }
    });

    wrap.querySelectorAll("[data-deliver-file]").forEach((input) => {
      input.addEventListener("change", async () => {
        if (!input.files || !input.files[0]) return;
        const oid = input.getAttribute("data-deliver-file");
        const note = prompt("Комментарий для заказчика:", "Финальный рисунок готов! Посмотрите, пожалуйста.") || "Готовая работа загружена.";
        try {
          toast("Загружаем готовый рисунок...");
          const url = await uploadImageFile(input.files[0]);
          await api(`/api/orders/${encodeURIComponent(oid)}/status`, {
            method: "POST",
            body: { action: "DELIVER", deliveredImageUrl: url, deliveryNote: note }
          });
          toast("Работа сдана на проверку!", "success");
          renderOrdersPage();
        } catch (err) {
          toast(err.message, "error");
        }
      });
    });
  }

  function openApproveReviewPrompt(orderId) {
    const modal = document.getElementById("commissionModal");
    const box = document.getElementById("commissionModalContent");
    modal.classList.remove("hidden");

    box.innerHTML = `
      <h3 style="margin-bottom:10px">Приёмка работы и отзыв художнику</h3>
      <p style="font-size:0.86rem;color:var(--ink-secondary);margin-bottom:16px">
        Средства из Безопасной сделки будут переведены на счёт художника сразу после подтверждения.
      </p>
      <form id="approveOrderForm">
        <div class="form-group">
          <label class="form-label">Оценка работы</label>
          <select id="revRating" class="form-select">
            <option value="5">★★★★★ — Великолепно (5)</option>
            <option value="4">★★★★☆ — Хорошо (4)</option>
            <option value="3">★★★☆☆ — Нормально (3)</option>
          </select>
        </div>
        <div class="form-group">
          <label class="form-label">Ваш отзыв</label>
          <textarea id="revText" class="form-textarea" required>Потрясающий рисунок! Всё выполнено точно по ТЗ и в срок, спасибо большое!</textarea>
        </div>
        <div style="display:flex;gap:10px;justify-content:flex-end;flex-wrap:wrap">
          <button type="button" class="btn btn-outline" id="cancelApproveBtn">Отмена</button>
          <button type="submit" class="btn btn-emerald">Подтвердить и выплатить</button>
        </div>
      </form>
    `;

    const close = () => modal.classList.add("hidden");
    document.getElementById("cancelApproveBtn").addEventListener("click", close);
    document.getElementById("approveOrderForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        await api(`/api/orders/${encodeURIComponent(orderId)}/status`, {
          method: "POST",
          body: {
            action: "APPROVE_AND_COMPLETE",
            rating: Number(document.getElementById("revRating").value),
            reviewComment: document.getElementById("revText").value.trim()
          }
        });
        close();
        await restoreSession();
        toast("Заказ завершён! Оплата переведена художнику.", "success");
        renderOrdersPage();
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  // ==================== 6. СТРАНИЦА БЕЗОПАСНОЙ ОПЛАТЫ ====================

  async function renderCheckoutPage(orderId) {
    const root = document.getElementById("appRoot");
    if (!state.user) {
      navigate("auth");
      return;
    }

    root.innerHTML = `<div class="container" style="padding-top:32px"><div class="empty-state">Подготовка защищённой платёжной страницы...</div></div>`;
    try {
      const order = await api(`/api/orders/${encodeURIComponent(orderId)}`);
      if (order.status !== "AWAITING_PAYMENT") {
        navigate("receipt/" + order.id);
        return;
      }

      let selectedMethod = "CARD";

      root.innerHTML = `
        <div class="container" style="padding-top:22px">
          <button type="button" class="link-btn" data-nav="orders">← К списку моих заказов</button>
          <div class="section-header" style="padding-top:10px">
            <div>
              <h1>Безопасная оплата заказа #${escapeHtml(order.orderNumber)}</h1>
              <p>Проверка карты по алгоритму Луна, СБП и резервирование средств в Эскроу</p>
            </div>
          </div>

          <div class="checkout-layout">
            <div class="panel-card">
              <div class="pay-methods" id="payMethodTabs">
                <button type="button" class="pay-method-btn active" data-method="CARD">💳 Банковская карта</button>
                <button type="button" class="pay-method-btn" data-method="SBP">📱 СБП (QR-код)</button>
                <button type="button" class="pay-method-btn" data-method="WALLET">👛 Кошелёк (${formatMoney(state.user.walletBalance)})</button>
              </div>

              <div id="methodCardPane">
                <div class="bank-card-visual">
                  <div class="card-top-row">
                    <div class="card-chip"></div>
                    <div class="card-brand-label" id="liveCardBrand">МИР</div>
                  </div>
                  <div class="card-number-display" id="liveCardNumber">•••• •••• •••• ••••</div>
                  <div class="card-bottom-row">
                    <div>
                      <small style="display:block;opacity:0.7;font-size:0.66rem">Держатель</small>
                      <span id="liveCardHolder">${escapeHtml(state.user.name.toUpperCase())}</span>
                    </div>
                    <div>
                      <small style="display:block;opacity:0.7;font-size:0.66rem">Срок</small>
                      <span id="liveCardExpiry">12/28</span>
                    </div>
                  </div>
                </div>

                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;flex-wrap:wrap;gap:8px">
                  <span style="font-size:0.82rem;color:var(--ink-secondary)">Демо-режим: реальные средства не списываются</span>
                  <button type="button" class="btn btn-sm btn-outline" id="fillDemoCardBtn">✨ Тестовая карта МИР</button>
                </div>

                <div class="form-group">
                  <label class="form-label">Номер карты *</label>
                  <input type="text" id="cardNumberInput" class="form-input" maxlength="23" placeholder="2202 2061 8425 4402" />
                  <small id="luhnHint" style="font-size:0.77rem;color:var(--ink-muted)">Проверка контрольной суммы Луна</small>
                </div>

                <div class="form-row">
                  <div class="form-group">
                    <label class="form-label">Срок (ММ/ГГ) *</label>
                    <input type="text" id="cardExpiryInput" class="form-input" maxlength="5" value="12/28" />
                  </div>
                  <div class="form-group">
                    <label class="form-label">CVV / CVC *</label>
                    <input type="password" id="cardCvvInput" class="form-input" maxlength="4" value="742" />
                  </div>
                </div>

                <div class="form-group">
                  <label class="form-label">Имя владельца</label>
                  <input type="text" id="cardHolderInput" class="form-input" value="${escapeHtml(state.user.name)}" />
                </div>
              </div>

              <div id="methodSbpPane" class="hidden">
                <div class="sbp-qr-box">
                  <strong style="font-size:1.02rem">Система быстрых платежей (СБП)</strong>
                  <p style="font-size:0.84rem;color:var(--ink-secondary);margin-top:4px">Отсканируйте демо-QR или выберите банк для подтверждения</p>
                  <div class="sbp-qr-svg">
                    <svg viewBox="0 0 120 120" width="100%" height="100%">
                      <rect x="6" y="6" width="32" height="32" fill="none" stroke="#0F172A" stroke-width="6"/>
                      <rect x="16" y="16" width="12" height="12" fill="#5B4BFF"/>
                      <rect x="82" y="6" width="32" height="32" fill="none" stroke="#0F172A" stroke-width="6"/>
                      <rect x="92" y="16" width="12" height="12" fill="#0D9467"/>
                      <rect x="6" y="82" width="32" height="32" fill="none" stroke="#0F172A" stroke-width="6"/>
                      <rect x="16" y="92" width="12" height="12" fill="#7C3AED"/>
                      <path d="M50 12h8v16h-8zM66 12h8v8h-8zM50 36h24v8H50zM12 50h24v8H12zM44 52h16v16H44zM68 48h12v20H68zM88 50h22v8H88zM50 76h10v34H50zM68 78h16v12H68zM92 74h18v18H92zM72 98h38v12H72z" fill="#0F172A"/>
                    </svg>
                  </div>
                  <div class="form-group" style="max-width:300px;margin:0 auto;text-align:left">
                    <label class="form-label">Банк плательщика</label>
                    <select id="sbpBankSelect" class="form-select">
                      <option value="СберБанк Онлайн">СберБанк Онлайн</option>
                      <option value="Т-Банк">Т-Банк</option>
                      <option value="Альфа-Банк">Альфа-Банк</option>
                      <option value="ВТБ Онлайн">ВТБ Онлайн</option>
                    </select>
                  </div>
                </div>
              </div>

              <div id="methodWalletPane" class="hidden">
                <div style="padding:18px;border-radius:14px;background:var(--surface-tint);border:1px solid var(--border);margin-bottom:18px">
                  <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;margin-bottom:8px">
                    <span>Доступно на кошельке:</span>
                    <strong style="font-size:1.2rem">${formatMoney(state.user.walletBalance)}</strong>
                  </div>
                  <div style="display:flex;justify-content:space-between;align-items:center;gap:8px">
                    <span>К оплате:</span>
                    <strong>${formatMoney(order.totalAmount)}</strong>
                  </div>
                  ${state.user.walletBalance < order.totalAmount ? `
                    <div style="margin-top:12px;color:var(--danger);font-size:0.84rem">
                      Недостаточно средств.
                      <button type="button" class="btn btn-sm btn-outline" id="quickTopupCheckoutBtn" style="margin-top:6px">+ Пополнить кошелёк на 10 000 ₽</button>
                    </div>
                  ` : ""}
                </div>
              </div>

              <button type="button" class="btn btn-emerald btn-lg" style="width:100%" id="confirmPaymentBtn">
                🔒 Оплатить ${formatMoney(order.totalAmount)} в Безопасную сделку
              </button>
            </div>

            <div class="panel-card">
              <h3 style="margin-bottom:14px">Детали заказа</h3>
              ${order.referenceImageUrl ? `
                <img src="${escapeHtml(order.referenceImageUrl)}" alt="Референс" style="width:100%;max-height:185px;object-fit:cover;border-radius:12px;margin-bottom:14px" />
              ` : ""}
              <div style="font-weight:700;margin-bottom:4px">${escapeHtml(order.title)}</div>
              <div style="font-size:0.85rem;color:var(--ink-secondary);margin-bottom:14px">${escapeHtml(order.description)}</div>

              <div class="summary-line"><span>Исполнитель</span><strong>${escapeHtml(order.artist ? order.artist.name : "Художник")}</strong></div>
              <div class="summary-line"><span>Срок выполнения</span><strong>${order.deadlineDays} дн.</strong></div>
              <div class="summary-line"><span>Работа художника</span><strong>${formatMoney(order.price)}</strong></div>
              <div class="summary-line"><span>Защита Эскроу (5%)</span><strong>${formatMoney(order.escrowFee)}</strong></div>
              <div class="summary-total"><span>Итого</span><span>${formatMoney(order.totalAmount)}</span></div>

              <div class="escrow-guarantee-box">
                <strong>🛡 Безопасная сделка ArtСфера</strong>
                <p style="margin-top:4px">Деньги замораживаются в системе и поступают художнику только после того, как вы проверите и примете готовый рисунок.</p>
              </div>
            </div>
          </div>
        </div>
      `;

      document.getElementById("payMethodTabs").addEventListener("click", (e) => {
        const btn = e.target.closest("[data-method]");
        if (!btn) return;
        selectedMethod = btn.getAttribute("data-method");
        document.querySelectorAll("#payMethodTabs .pay-method-btn").forEach((b) => {
          b.classList.toggle("active", b.getAttribute("data-method") === selectedMethod);
        });
        document.getElementById("methodCardPane").classList.toggle("hidden", selectedMethod !== "CARD");
        document.getElementById("methodSbpPane").classList.toggle("hidden", selectedMethod !== "SBP");
        document.getElementById("methodWalletPane").classList.toggle("hidden", selectedMethod !== "WALLET");
      });

      const numInput = document.getElementById("cardNumberInput");
      const expInput = document.getElementById("cardExpiryInput");
      const holderInput = document.getElementById("cardHolderInput");
      const luhnHint = document.getElementById("luhnHint");

      const syncCardVisual = () => {
        const digits = numInput.value.replace(/\D/g, "").slice(0, 19);
        const formatted = digits.replace(/(\d{4})(?=\d)/g, "$1 ");
        numInput.value = formatted;
        document.getElementById("liveCardNumber").textContent = formatted || "•••• •••• •••• ••••";
        document.getElementById("liveCardBrand").textContent = detectBrandClient(digits);
        document.getElementById("liveCardExpiry").textContent = expInput.value || "12/28";
        document.getElementById("liveCardHolder").textContent = (holderInput.value || "USER").toUpperCase();

        if (digits.length >= 16) {
          if (checkLuhnClient(digits)) {
            luhnHint.textContent = "✓ Номер карты корректен (алгоритм Луна пройден)";
            luhnHint.style.color = "var(--emerald)";
          } else {
            luhnHint.textContent = "✕ Ошибка контрольной цифры номера карты";
            luhnHint.style.color = "var(--danger)";
          }
        } else {
          luhnHint.textContent = "Введите 16 цифр номера карты";
          luhnHint.style.color = "var(--ink-muted)";
        }
      };

      numInput.addEventListener("input", syncCardVisual);
      expInput.addEventListener("input", (e) => {
        let v = e.target.value.replace(/\D/g, "").slice(0, 4);
        if (v.length >= 3) v = v.slice(0, 2) + "/" + v.slice(2);
        e.target.value = v;
        syncCardVisual();
      });
      holderInput.addEventListener("input", syncCardVisual);

      document.getElementById("fillDemoCardBtn").addEventListener("click", () => {
        numInput.value = "2202 2061 8425 4402";
        expInput.value = "12/28";
        document.getElementById("cardCvvInput").value = "742";
        syncCardVisual();
      });

      numInput.value = "2202 2061 8425 4402";
      syncCardVisual();

      const quickTopup = document.getElementById("quickTopupCheckoutBtn");
      if (quickTopup) {
        quickTopup.addEventListener("click", async () => {
          const r = await api("/api/wallet/topup", { method: "POST", body: { amount: 10000 } });
          saveAuth({ user: r.user, token: state.token, unreadMessages: state.unreadMessages });
          toast("Кошелёк пополнен на 10 000 ₽!", "success");
          renderCheckoutPage(orderId);
        });
      }

      document.getElementById("confirmPaymentBtn").addEventListener("click", async (e) => {
        const btn = e.currentTarget;
        btn.disabled = true;
        try {
          await api(`/api/orders/${encodeURIComponent(order.id)}/pay`, {
            method: "POST",
            body: {
              method: selectedMethod,
              cardNumber: numInput.value,
              expiry: expInput.value,
              cvv: document.getElementById("cardCvvInput").value,
              cardHolder: holderInput.value,
              bankName: document.getElementById("sbpBankSelect").value
            }
          });
          await restoreSession();
          toast("Оплата проведена! Сформирован электронный чек.", "success");
          navigate("receipt/" + order.id);
        } catch (err) {
          btn.disabled = false;
          toast(err.message, "error");
        }
      });
    } catch (err) {
      root.innerHTML = `<div class="container" style="padding-top:32px"><div class="empty-state">${escapeHtml(err.message)}</div></div>`;
    }
  }

  // ==================== 7. ЭЛЕКТРОННЫЙ ЧЕК ====================

  async function renderReceiptPage(orderId) {
    const root = document.getElementById("appRoot");
    if (!state.user) {
      navigate("auth");
      return;
    }

    try {
      const receipt = await api(`/api/receipts/${encodeURIComponent(orderId)}`);
      const escrowLabel = receipt.escrowStatus === "RELEASED_TO_ARTIST"
        ? "Выплачено художнику (заказ принят)"
        : receipt.escrowStatus === "REFUNDED_TO_CLIENT"
          ? "Возвращено плательщику"
          : "Зарезервировано в Безопасной сделке";

      root.innerHTML = `
        <div class="container" style="padding-top:22px">
          <div class="no-print" style="max-width:640px;margin:0 auto 14px;display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px">
            <button type="button" class="link-btn" data-nav="orders">← К списку заказов</button>
            <button type="button" class="btn btn-sm btn-outline" id="printReceiptBtn">🖨 Распечатать / PDF</button>
          </div>

          <div class="receipt-sheet">
            <div style="display:flex;justify-content:space-between;align-items:flex-start;gap:12px;flex-wrap:wrap;border-bottom:2px dashed var(--border);padding-bottom:16px;margin-bottom:16px">
              <div>
                <strong style="font-size:1.28rem;display:block">ArtСфера Studio • Эскроу</strong>
                <small style="color:var(--ink-muted)">Электронный чек № ${escapeHtml(receipt.receiptNumber)}</small>
              </div>
              <span class="receipt-stamp">ОПЛАЧЕНО</span>
            </div>

            <div class="summary-line"><span>Дата и время</span><strong>${formatDateTime(receipt.createdAt)}</strong></div>
            <div class="summary-line"><span>Номер заказа</span><strong>#${escapeHtml(receipt.orderNumber)}</strong></div>
            <div class="summary-line"><span>Предмет заказа</span><strong>${escapeHtml(receipt.orderTitle)}</strong></div>
            <div class="summary-line"><span>Плательщик</span><strong>${escapeHtml(receipt.payerName)}</strong></div>
            <div class="summary-line"><span>Художник</span><strong>${escapeHtml(receipt.artistName)}</strong></div>
            <div class="summary-line"><span>Способ оплаты</span><strong>${escapeHtml(receipt.maskedAccount)}</strong></div>
            <div class="summary-line"><span>Статус Эскроу</span><strong style="color:var(--emerald)">${escrowLabel}</strong></div>
            <div class="summary-line"><span>Сумма работы</span><strong>${formatMoney(receipt.itemPrice)}</strong></div>
            <div class="summary-line"><span>Сбор защиты сделки</span><strong>${formatMoney(receipt.escrowFee)}</strong></div>

            <div class="summary-total" style="border-top:2px dashed var(--border);margin-top:10px">
              <span>ИТОГО ОПЛАЧЕНО</span>
              <span>${formatMoney(receipt.totalPaid)}</span>
            </div>

            <div class="no-print" style="margin-top:24px;display:flex;gap:10px;justify-content:center;flex-wrap:wrap">
              <button type="button" class="btn btn-primary" data-nav="orders">К управлению заказом</button>
              <button type="button" class="btn btn-outline" data-nav="messages/${escapeHtml(receipt.artistId)}">Чат с художником</button>
            </div>
          </div>
        </div>
      `;

      document.getElementById("printReceiptBtn").addEventListener("click", () => window.print());
    } catch (err) {
      root.innerHTML = `<div class="container" style="padding-top:32px"><div class="empty-state">${escapeHtml(err.message)}</div></div>`;
    }
  }

  // ==================== 8. ВХОД, РЕГИСТРАЦИЯ И ПОДТВЕРЖДЕНИЕ ПОЧТЫ ПО КОДУ ====================

  function renderAuthPage(initialTab = "login") {
    const root = document.getElementById("appRoot");
    let tab = initialTab;
    let role = "ARTIST";

    root.innerHTML = `
      <div class="container">
        <div class="auth-wrapper">
          <div class="panel-card">
            <div class="tab-switcher">
              <button type="button" class="tab-btn ${tab === "login" ? "active" : ""}" id="tabLoginBtn">Вход в аккаунт</button>
              <button type="button" class="tab-btn ${tab === "register" ? "active" : ""}" id="tabRegisterBtn">Регистрация с кодом</button>
            </div>

            <!-- ВХОД -->
            <form id="loginForm" class="${tab === "login" ? "" : "hidden"}">
              <div class="form-group">
                <label class="form-label">Email, логин или имя/псевдоним *</label>
                <input type="text" id="loginIdentifier" class="form-input"
                  placeholder="Почта, @логин или ваше имя при регистрации" required />
              </div>
              <div class="form-group">
                <label class="form-label">Пароль *</label>
                <div class="password-field-wrap">
                  <input type="password" id="loginPassword" class="form-input" placeholder="Введите ваш пароль" required />
                  <button type="button" class="pwd-eye-btn" id="toggleLoginPwd" title="Показать пароль">👁</button>
                </div>
              </div>
              <button type="submit" class="btn btn-primary btn-lg" style="width:100%" id="loginSubmitBtn">
                Войти в аккаунт
              </button>
            </form>

            <!-- РЕГИСТРАЦИЯ -->
            <form id="registerForm" class="${tab === "register" ? "" : "hidden"}">
              <label class="form-label">Выберите тип аккаунта</label>
              <div class="role-selector" id="roleSelector">
                <div class="role-option selected" data-role="ARTIST">
                  <strong>🎨 Я Художник</strong>
                  <small>Выкладывать рисунки и принимать заказы</small>
                </div>
                <div class="role-option" data-role="CLIENT">
                  <strong>🖼 Я Заказчик</strong>
                  <small>Покупать картины и заказывать арт</small>
                </div>
              </div>

              <div class="form-row">
                <div class="form-group">
                  <label class="form-label">Имя или псевдоним *</label>
                  <input type="text" id="regName" class="form-input" placeholder="Например: Патимат" required />
                </div>
                <div class="form-group">
                  <label class="form-label">Логин (никнейм)</label>
                  <input type="text" id="regUsername" class="form-input" placeholder="Автоматически из почты" />
                </div>
              </div>

              <div class="form-row">
                <div class="form-group">
                  <label class="form-label">Электронная почта (Email) *</label>
                  <input type="email" id="regEmail" class="form-input" placeholder="name@gmail.com" required />
                </div>
                <div class="form-group">
                  <label class="form-label">Пароль (от 6 символов) *</label>
                  <div class="password-field-wrap">
                    <input type="password" id="regPassword" class="form-input" minlength="6" placeholder="Минимум 6 символов" required />
                    <button type="button" class="pwd-eye-btn" id="toggleRegPwd" title="Показать пароль">👁</button>
                  </div>
                </div>
              </div>

              <div class="form-group">
                <label class="form-label">Город</label>
                <input type="text" id="regCity" class="form-input" placeholder="Махачкала / Москва / Санкт-Петербург" />
              </div>

              <div id="artistExtraFields">
                <div class="form-row">
                  <div class="form-group">
                    <label class="form-label">Направление творчества</label>
                    <input type="text" id="regSpec" class="form-input" value="Цифровая иллюстрация и портреты" />
                  </div>
                  <div class="form-group">
                    <label class="form-label">Заказ от (₽)</label>
                    <input type="number" id="regMinPrice" class="form-input" value="2500" min="300" step="100" />
                  </div>
                </div>
                <div class="form-group">
                  <label class="form-label">О себе</label>
                  <textarea id="regBio" class="form-textarea" style="min-height:70px" placeholder="Расскажите о вашем стиле и какие заказы вы принимаете..."></textarea>
                </div>
              </div>

              <button type="submit" class="btn btn-primary btn-lg" style="width:100%" id="regSubmitBtn">
                ✉ Получить код подтверждения почты
              </button>
            </form>

            <div class="demo-login-box">
              <p>Или используйте быстрый демо-вход в 1 клик:</p>
              <div class="demo-grid-btns">
                <button type="button" class="btn btn-outline btn-sm" id="demoClientBtn">👤 Демо-Заказчик</button>
                <button type="button" class="btn btn-outline btn-sm" id="demoArtistBtn">🎨 Демо-Художник</button>
              </div>
            </div>
          </div>
        </div>
      </div>
    `;

    bindPasswordToggle("toggleLoginPwd", "loginPassword");
    bindPasswordToggle("toggleRegPwd", "regPassword");

    const loginForm = document.getElementById("loginForm");
    const regForm = document.getElementById("registerForm");
    const tabLoginBtn = document.getElementById("tabLoginBtn");
    const tabRegBtn = document.getElementById("tabRegisterBtn");

    tabLoginBtn.addEventListener("click", () => {
      tabLoginBtn.classList.add("active");
      tabRegBtn.classList.remove("active");
      loginForm.classList.remove("hidden");
      regForm.classList.add("hidden");
    });

    tabRegBtn.addEventListener("click", () => {
      tabRegBtn.classList.add("active");
      tabLoginBtn.classList.remove("active");
      regForm.classList.remove("hidden");
      loginForm.classList.add("hidden");
    });

    document.getElementById("roleSelector").addEventListener("click", (e) => {
      const card = e.target.closest("[data-role]");
      if (!card) return;
      role = card.getAttribute("data-role");
      document.querySelectorAll("#roleSelector .role-option").forEach((el) => {
        el.classList.toggle("selected", el.getAttribute("data-role") === role);
      });
      document.getElementById("artistExtraFields").classList.toggle("hidden", role !== "ARTIST");
    });

    loginForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      const btn = document.getElementById("loginSubmitBtn");
      btn.disabled = true;
      try {
        const res = await api("/api/auth/login", {
          method: "POST",
          body: {
            identifier: document.getElementById("loginIdentifier").value.trim(),
            password: document.getElementById("loginPassword").value
          }
        });
        if (res.verificationRequired) {
          state.pendingVerification = res;
          toast(res.message || "Подтвердите почту 6-значным кодом", "default");
          navigate("verify-email");
          return;
        }
        saveAuth(res);
        toast("Рады видеть вас, " + res.user.name + "!", "success");
        navigate("gallery");
      } catch (err) {
        btn.disabled = false;
        toast(err.message, "error");
      }
    });

    regForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      const btn = document.getElementById("regSubmitBtn");
      btn.disabled = true;
      try {
        const res = await api("/api/auth/register/start", {
          method: "POST",
          body: {
            name: document.getElementById("regName").value.trim(),
            username: document.getElementById("regUsername").value.trim(),
            city: document.getElementById("regCity").value.trim(),
            email: document.getElementById("regEmail").value.trim(),
            password: document.getElementById("regPassword").value,
            role,
            specialization: document.getElementById("regSpec").value.trim(),
            minCommissionPrice: Number(document.getElementById("regMinPrice").value || 2500),
            bio: document.getElementById("regBio").value.trim()
          }
        });
        state.pendingVerification = res;
        toast("Код подтверждения отправлен на " + res.email, "success");
        navigate("verify-email");
      } catch (err) {
        btn.disabled = false;
        toast(err.message, "error");
      }
    });

    document.getElementById("demoClientBtn").addEventListener("click", async () => {
      const res = await api("/api/auth/demo", { method: "POST", body: { role: "client" } });
      saveAuth(res);
      toast("Вы вошли как покупатель Максим Волков", "success");
      navigate("orders");
    });

    document.getElementById("demoArtistBtn").addEventListener("click", async () => {
      const res = await api("/api/auth/demo", { method: "POST", body: { role: "artist" } });
      saveAuth(res);
      toast("Вы вошли как художник Алина Морозова", "success");
      navigate("gallery");
    });
  }

  // Экран ввода 6-значного кода подтверждения электронной почты
  function renderEmailVerifyPage() {
    const root = document.getElementById("appRoot");
    const pv = state.pendingVerification;
    if (!pv || !pv.email) {
      navigate("auth-register");
      return;
    }

    const demoCode = pv.mailPreview && pv.mailPreview.code ? String(pv.mailPreview.code) : "";

    root.innerHTML = `
      <div class="container">
        <div class="auth-wrapper">
          <div class="panel-card" style="text-align:center">
            <div style="font-size:2.4rem;margin-bottom:6px">📩</div>
            <h2 style="font-size:1.45rem;margin-bottom:6px">Подтверждение электронной почты</h2>
            <p style="font-size:0.9rem;color:var(--ink-secondary);margin-bottom:18px">
              Мы отправили 6-значный код подтверждения на адрес <strong>${escapeHtml(pv.email)}</strong>
            </p>

            ${demoCode ? `
              <div class="otp-mail-preview" style="text-align:left">
                <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
                  <strong style="font-size:0.84rem;color:var(--primary)">✉ Входящее письмо (Демо-почта ArtСфера)</strong>
                  <button type="button" class="btn btn-sm btn-outline" id="autofillOtpBtn">Подставить код</button>
                </div>
                <div style="font-size:0.82rem;color:var(--ink-secondary);margin-top:4px">
                  Тема: <em>${escapeHtml(pv.mailPreview.subject || "")}</em>
                </div>
                <div style="text-align:center;margin-top:6px">
                  <span class="otp-code-pill" id="demoCodeDisplay">${escapeHtml(demoCode)}</span>
                </div>
              </div>
            ` : ""}

            <form id="otpVerifyForm">
              <div class="otp-inputs-row" id="otpInputsRow">
                <input type="text" inputmode="numeric" maxlength="1" class="otp-digit" data-idx="0" autocomplete="one-time-code" />
                <input type="text" inputmode="numeric" maxlength="1" class="otp-digit" data-idx="1" />
                <input type="text" inputmode="numeric" maxlength="1" class="otp-digit" data-idx="2" />
                <input type="text" inputmode="numeric" maxlength="1" class="otp-digit" data-idx="3" />
                <input type="text" inputmode="numeric" maxlength="1" class="otp-digit" data-idx="4" />
                <input type="text" inputmode="numeric" maxlength="1" class="otp-digit" data-idx="5" />
              </div>

              <button type="submit" class="btn btn-primary btn-lg" style="width:100%" id="verifyCodeSubmitBtn">
                ✓ Подтвердить почту и войти в аккаунт
              </button>
            </form>

            <div style="margin-top:18px;display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap">
              <button type="button" class="link-btn" data-nav="auth-register">← Изменить email</button>
              <button type="button" class="link-btn" id="resendCodeBtn">Отправить новый код повторно</button>
            </div>
          </div>
        </div>
      </div>
    `;

    const digits = Array.from(document.querySelectorAll("#otpInputsRow .otp-digit"));
    if (digits[0]) digits[0].focus();

    const fillDigits = (str) => {
      const clean = String(str).replace(/\D/g, "").slice(0, 6);
      digits.forEach((inp, i) => {
        inp.value = clean[i] || "";
      });
      if (clean.length === 6 && digits[5]) digits[5].focus();
    };

    digits.forEach((inp, idx) => {
      inp.addEventListener("input", () => {
        const v = inp.value.replace(/\D/g, "");
        inp.value = v.slice(-1);
        if (inp.value && idx < 5) {
          digits[idx + 1].focus();
        }
      });
      inp.addEventListener("keydown", (e) => {
        if (e.key === "Backspace" && !inp.value && idx > 0) {
          digits[idx - 1].focus();
        }
      });
      inp.addEventListener("paste", (e) => {
        e.preventDefault();
        const pasted = (e.clipboardData || window.clipboardData).getData("text");
        fillDigits(pasted);
      });
    });

    const autoBtn = document.getElementById("autofillOtpBtn");
    if (autoBtn) {
      autoBtn.addEventListener("click", () => fillDigits(demoCode));
    }

    document.getElementById("resendCodeBtn").addEventListener("click", async () => {
      try {
        const resent = await api("/api/auth/register/resend", {
          method: "POST",
          body: { verificationId: pv.verificationId, email: pv.email }
        });
        state.pendingVerification = resent;
        toast("Отправлен новый 6-значный код подтверждения!", "success");
        renderEmailVerifyPage();
      } catch (err) {
        toast(err.message, "error");
      }
    });

    document.getElementById("otpVerifyForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      const code = digits.map((d) => d.value).join("");
      if (code.length < 6) {
        toast("Введите все 6 цифр кода подтверждения", "error");
        return;
      }
      const btn = document.getElementById("verifyCodeSubmitBtn");
      btn.disabled = true;
      try {
        const auth = await api("/api/auth/register/verify", {
          method: "POST",
          body: {
            verificationId: pv.verificationId,
            email: pv.email,
            code
          }
        });
        state.pendingVerification = null;
        saveAuth(auth);
        refreshFooterDbBadge();
        toast("Почта подтверждена! Добро пожаловать, " + auth.user.name + "!", "success");
        navigate(auth.user.role === "ARTIST" ? "publish" : "gallery");
      } catch (err) {
        btn.disabled = false;
        toast(err.message, "error");
      }
    });
  }

  // ==================== 9. ПРОФИЛЬ, КОШЕЛЁК И SQL-ИСТОРИЯ ОПЕРАЦИЙ ====================

  async function renderProfilePage() {
    const root = document.getElementById("appRoot");
    if (!state.user) {
      navigate("auth");
      return;
    }

    await restoreSession();
    if (!state.user) {
      navigate("auth");
      return;
    }

    const u = state.user;
    const isArtist = u.role === "ARTIST";
    let txs = [];
    try {
      const txData = await api("/api/wallet/transactions");
      txs = txData.transactions || [];
    } catch (_) {}

    root.innerHTML = `
      <div class="container" style="padding-top:26px">
        <div class="section-header" style="padding-top:0">
          <div>
            <h1>Личный кабинет и кошелёк</h1>
            <p>Данные аккаунта, подтверждённая почта и история транзакций в SQLite</p>
          </div>
          ${isArtist ? `<button type="button" class="btn btn-outline" data-nav="artist/${escapeHtml(u.id)}">Моё публичное портфолио</button>` : ""}
        </div>

        <div class="publish-grid">
          <form class="panel-card" id="profileForm">
            <div style="display:flex;align-items:center;gap:16px;flex-wrap:wrap;margin-bottom:20px">
              ${renderAvatar(u, "lg")}
              <div style="min-width:0">
                <h3 style="font-size:1.22rem">${escapeHtml(u.name)}</h3>
                <div style="font-size:0.84rem;color:var(--ink-muted)">
                  @${escapeHtml(u.username)} • ${escapeHtml(u.email)}
                </div>
                <div style="margin-top:5px;display:flex;gap:8px;flex-wrap:wrap;align-items:center">
                  <span class="status-chip open">✓ Почта подтверждена</span>
                  <label class="btn btn-sm btn-outline">
                    Сменить аватар
                    <input type="file" id="avatarUploadInput" accept="image/*" class="hidden" />
                  </label>
                </div>
              </div>
            </div>

            <div class="form-row">
              <div class="form-group">
                <label class="form-label">Имя / псевдоним</label>
                <input type="text" id="profName" class="form-input" value="${escapeHtml(u.name)}" required />
              </div>
              <div class="form-group">
                <label class="form-label">Логин (@username)</label>
                <input type="text" id="profUsername" class="form-input" value="${escapeHtml(u.username)}" required />
              </div>
            </div>

            <div class="form-row">
              <div class="form-group">
                <label class="form-label">Город</label>
                <input type="text" id="profCity" class="form-input" value="${escapeHtml(u.city)}" />
              </div>
              <div class="form-group">
                <label class="form-label">Специализация</label>
                <input type="text" id="profSpec" class="form-input" value="${escapeHtml(u.specialization)}" />
              </div>
            </div>

            ${isArtist ? `
              <div class="form-group">
                <label class="form-label">Минимальная цена заказа (₽)</label>
                <input type="number" id="profMinPrice" class="form-input" value="${u.minCommissionPrice}" min="300" step="100" />
              </div>
            ` : ""}

            <div class="form-group">
              <label class="form-label">О себе</label>
              <textarea id="profBio" class="form-textarea">${escapeHtml(u.bio)}</textarea>
            </div>

            ${isArtist ? `
              <label style="display:flex;align-items:center;gap:9px;margin-bottom:16px;font-weight:700;font-size:0.9rem;cursor:pointer">
                <input type="checkbox" id="profOpenComm" ${u.acceptingCommissions ? "checked" : ""} style="accent-color:var(--primary);width:17px;height:17px" />
                <span>Открыт(а) для приёма новых заказов</span>
              </label>
            ` : ""}

            <button type="submit" class="btn btn-primary">Сохранить изменения</button>
          </form>

          <div class="panel-card">
            <h3 style="margin-bottom:8px">Кошелёк ArtСфера</h3>
            <p style="font-size:0.85rem;color:var(--ink-secondary);margin-bottom:16px">
              Все операции сохраняются в таблице <code>wallet_transactions</code> базы данных SQLite.
            </p>

            <div style="background:linear-gradient(135deg,var(--primary),var(--violet));color:#fff;padding:20px 22px;border-radius:16px;margin-bottom:18px">
              <small style="opacity:0.85">Текущий доступный баланс</small>
              <div style="font-size:1.95rem;font-weight:800;margin-top:4px">${formatMoney(u.walletBalance)}</div>
            </div>

            <div class="form-group">
              <label class="form-label">Демо-пополнение баланса (₽)</label>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                <input type="number" id="topupAmountInput" class="form-input" style="flex:1 1 140px" value="5000" min="100" step="500" />
                <button type="button" class="btn btn-emerald" id="doTopupBtn">+ Пополнить</button>
              </div>
            </div>

            <div class="form-group" style="margin-top:16px;padding-top:16px;border-top:1px solid var(--border)">
              <label class="form-label">Вывод на карту МИР / СБП (₽)</label>
              <div style="display:flex;gap:8px;flex-wrap:wrap">
                <input type="number" id="payoutAmountInput" class="form-input" style="flex:1 1 140px" value="${Math.max(500, Math.min(u.walletBalance || 1000, 5000))}" min="500" step="500" />
                <button type="button" class="btn btn-outline" id="doPayoutBtn">Вывести средства</button>
              </div>
            </div>

            <div style="margin-top:20px;padding-top:16px;border-top:1px solid var(--border)">
              <strong style="display:block;font-size:0.9rem;margin-bottom:10px">Последние операции по счёту</strong>
              ${txs.length === 0
                ? `<div style="font-size:0.83rem;color:var(--ink-muted)">Операций пока не было.</div>`
                : txs.slice(0, 8).map((tx) => `
                  <div class="summary-line" style="font-size:0.83rem">
                    <span>${escapeHtml(tx.description)}</span>
                    <strong style="color:${Number(tx.amount) >= 0 ? "var(--emerald)" : "var(--ink)"}">
                      ${Number(tx.amount) >= 0 ? "+" : ""}${formatMoney(tx.amount)}
                    </strong>
                  </div>
                `).join("")}
            </div>
          </div>
        </div>
      </div>
    `;

    document.getElementById("avatarUploadInput").addEventListener("change", async (e) => {
      if (e.target.files && e.target.files[0]) {
        try {
          const url = await uploadImageFile(e.target.files[0]);
          const upd = await api("/api/auth/profile", { method: "PUT", body: { avatarUrl: url } });
          saveAuth({ user: upd.user, token: state.token, unreadMessages: state.unreadMessages });
          toast("Аватар обновлён!", "success");
          renderProfilePage();
        } catch (err) {
          toast(err.message, "error");
        }
      }
    });

    document.getElementById("profileForm").addEventListener("submit", async (e) => {
      e.preventDefault();
      try {
        const body = {
          name: document.getElementById("profName").value.trim(),
          username: document.getElementById("profUsername").value.trim(),
          city: document.getElementById("profCity").value.trim(),
          specialization: document.getElementById("profSpec").value.trim(),
          bio: document.getElementById("profBio").value.trim()
        };
        if (isArtist) {
          body.minCommissionPrice = Number(document.getElementById("profMinPrice").value || 2500);
          body.acceptingCommissions = document.getElementById("profOpenComm").checked;
        }
        const res = await api("/api/auth/profile", { method: "PUT", body });
        saveAuth({ user: res.user, token: state.token, unreadMessages: state.unreadMessages });
        toast("Профиль сохранён в базе данных!", "success");
      } catch (err) {
        toast(err.message, "error");
      }
    });

    document.getElementById("doTopupBtn").addEventListener("click", async () => {
      try {
        const amount = Number(document.getElementById("topupAmountInput").value);
        const res = await api("/api/wallet/topup", { method: "POST", body: { amount } });
        saveAuth({ user: res.user, token: state.token, unreadMessages: state.unreadMessages });
        toast(res.message, "success");
        renderProfilePage();
      } catch (err) {
        toast(err.message, "error");
      }
    });

    document.getElementById("doPayoutBtn").addEventListener("click", async () => {
      try {
        const amount = Number(document.getElementById("payoutAmountInput").value);
        const res = await api("/api/wallet/payout", { method: "POST", body: { amount } });
        saveAuth({ user: res.user, token: state.token, unreadMessages: state.unreadMessages });
        toast(res.message, "success");
        renderProfilePage();
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  // ==================== ИНИЦИАЛИЗАЦИЯ ====================

  window.addEventListener("hashchange", handleRoute);

  (async function init() {
    if ("serviceWorker" in navigator && window.isSecureContext) {
      navigator.serviceWorker.register("/sw.js", { scope: "/" }).catch((err) => {
        console.warn("ArtСфера: не удалось включить режим устанавливаемого приложения", err);
      });
    }
    await restoreSession();
    await handleRoute();
    refreshFooterDbBadge();
  })();
})();
