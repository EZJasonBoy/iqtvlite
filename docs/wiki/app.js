(function () {
  "use strict";

  var state = { lang: "zh", pageId: "home", section: "" };
  var openGroups = {};
  var searchIndexes = {};
  var searchActive = 0;
  var latestVersion = "";
  var THEME_KEY = "wiki-theme";

  var $ = function (id) { return document.getElementById(id); };
  var articleBody = $("articleBody");
  var nav = $("sidebarNav");
  var sidebar = $("sidebar");
  var sidebarScrim = $("sidebarScrim");
  var menuToggle = $("menuToggle");
  var sidebarClose = $("sidebarClose");
  var mobileSearch = $("mobileSearch");
  var langToggle = $("langToggle");
  var searchOpen = $("searchOpen");
  var searchTriggerText = $("searchTriggerText");
  var searchKbd = $("searchKbd");
  var searchOverlay = $("searchOverlay");
  var searchInput = $("searchInput");
  var searchHits = $("searchHits");
  var searchClose = $("searchClose");
  var themeToggle = $("themeToggle");
  var brandLink = $("brandLink");
  var brandLogo = $("brandLogo");
  var brandName = $("brandName");
  var repoLink = $("repoLink");
  var releaseLink = $("releaseLink");
  var dlDropdown = $("dlDropdown");
  var dlToggle = $("topDlToggle");
  var dlMenu = $("topDlMenu");
  var navHeading = $("navHeading");
  var altReadmeLink = $("altReadmeLink");
  var issuesLink = $("issuesLink");
  var footerDisclaimer = $("footerDisclaimer");
  var pagerLinks = $("pagerLinks");
  var mobilePrev = $("mobilePrev");
  var mobileNext = $("mobileNext");
  var mobileNavBtn = $("mobileNavBtn");
  var lightbox = $("lightbox");
  var lightboxImg = $("lightboxImg");
  var lightboxCaption = $("lightboxCaption");
  var lightboxClose = $("lightboxClose");
  var metaDescription = $("metaDescription");
  var favicon = $("favicon");

  /* ---------------------------------------------------------
     Icons — monochrome line icons, 24×24, stroke: currentColor
     --------------------------------------------------------- */
  var ICON_PATHS = {
    home: '<path d="M4 10.5 12 4l8 6.5V20a1 1 0 0 1-1 1h-4.5v-6h-5v6H5a1 1 0 0 1-1-1z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>',
    download: '<path d="M12 4v10m0 0 4-4m-4 4-4-4M5 19h14" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    broadcast: '<circle cx="12" cy="12" r="2.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M7.8 7.8a6 6 0 0 0 0 8.4M16.2 7.8a6 6 0 0 1 0 8.4M4.8 4.8a10 10 0 0 0 0 14.4M19.2 4.8a10 10 0 0 1 0 14.4" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/>',
    calendar: '<rect x="4" y="5" width="16" height="15" rx="1.5" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M4 9.5h16M8 3.5v3M16 3.5v3" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    gamepad: '<path d="M7 8h10a4 4 0 0 1 3.8 5.2l-.8 3A2.4 2.4 0 0 1 15.9 17l-1.2-1.4h-5.4L8.1 17a2.4 2.4 0 0 1-4.1-.8l-.8-3A4 4 0 0 1 7 8Z" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round"/><path d="M8 11v2M7 12h2M15.5 11.5h.01M17 13h.01" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/>',
    play: '<circle cx="12" cy="12" r="8.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="m10 8.8 5 3.2-5 3.2z" fill="currentColor"/>',
    volume: '<path d="M4 10v4h3l4 3V7l-4 3H4Z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/><path d="M15 9a4 4 0 0 1 0 6M17.5 6.5a8 8 0 0 1 0 11" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    key: '<circle cx="8" cy="12" r="3.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M11.2 12H20M17 12v3M14 12v2" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    globe: '<circle cx="12" cy="12" r="8.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M3.8 12h16.4M12 3.8c2.4 2.3 3.6 5 3.6 8.2s-1.2 5.9-3.6 8.2c-2.4-2.3-3.6-5-3.6-8.2s1.2-5.9 3.6-8.2Z" fill="none" stroke="currentColor" stroke-width="1.5"/>',
    phone: '<rect x="7" y="3" width="10" height="18" rx="2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M10.5 18h3" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    activity: '<path d="M3.5 12h4l2.2-6 4.2 12 2.2-6h4.4" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    settings: '<circle cx="12" cy="12" r="3" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M12 3.6v2M12 18.4v2M3.6 12h2M18.4 12h2M6.1 6.1l1.4 1.4M16.5 16.5l1.4 1.4M17.9 6.1l-1.4 1.4M7.5 16.5l-1.4 1.4" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/>',
    refresh: '<path d="M19.5 9A8 8 0 1 0 20 12" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><path d="M20 4.5V9h-4.5" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    help: '<circle cx="12" cy="12" r="8.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M9.7 9.4a2.5 2.5 0 1 1 3.4 2.3c-.8.4-1.1.9-1.1 1.8" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><path d="M12 16.8h.01" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>',
    search: '<circle cx="11" cy="11" r="6.5" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="m16 16 4.2 4.2" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    book: '<path d="M5 4.5h6a2 2 0 0 1 2 2V20a2.5 2.5 0 0 0-2.5-2.5H5z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/><path d="M19 4.5h-6a2 2 0 0 0-2 2V20a2.5 2.5 0 0 1 2.5-2.5H19z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>',
    shield: '<path d="M12 3.5 19 6v5.5c0 4.2-2.8 7.3-7 9-4.2-1.7-7-4.8-7-9V6z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/><path d="m9.2 12 2 2 3.8-4" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    server: '<rect x="4" y="4" width="16" height="6" rx="1.5" fill="none" stroke="currentColor" stroke-width="1.7"/><rect x="4" y="14" width="16" height="6" rx="1.5" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M7.5 7h.01M7.5 17h.01M11 7h5M11 17h5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/>',
    terminal: '<rect x="3.5" y="4.5" width="17" height="15" rx="2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="m7 9 3 3-3 3M12.5 15H17" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    layers: '<path d="m12 3.5 8 4.2-8 4.2-8-4.2z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/><path d="m4 12 8 4.2 8-4.2M4 16.2l8 4.2 8-4.2" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>',
    tv: '<rect x="3.5" y="5" width="17" height="11.5" rx="1.5" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M8 20h8M12 16.5V20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    list: '<path d="M8 6h12M8 12h12M8 18h12" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><path d="M4 6h.01M4 12h.01M4 18h.01" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>',
    sliders: '<path d="M4 7h10M18 7h2M4 17h2M10 17h10" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><circle cx="16" cy="7" r="2" fill="none" stroke="currentColor" stroke-width="1.7"/><circle cx="8" cy="17" r="2" fill="none" stroke="currentColor" stroke-width="1.7"/>',
    wifi: '<path d="M4.5 9.5a12 12 0 0 1 15 0M7 12.5a8 8 0 0 1 10 0M9.5 15.5a4 4 0 0 1 5 0" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><path d="M12 19h.01" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"/>',
    archive: '<rect x="4" y="4" width="16" height="5" rx="1" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M5.5 9v10h13V9M9.5 13h5" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>',
    code: '<path d="m8.5 8-4 4 4 4M15.5 8l4 4-4 4M13.5 5l-3 14" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    info: '<circle cx="12" cy="12" r="8.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M12 11v5M12 8h.01" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/>',
    star: '<path d="m12 4 2.3 4.7 5.2.8-3.8 3.7.9 5.2-4.6-2.4-4.6 2.4.9-5.2L4.5 9.5l5.2-.8z" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round"/>',
    clock: '<circle cx="12" cy="12" r="8.2" fill="none" stroke="currentColor" stroke-width="1.7"/><path d="M12 7.5V12l3 2" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>'
  };

  function iconSvg(name) {
    var p = ICON_PATHS[name] || ICON_PATHS.book;
    return '<svg viewBox="0 0 24 24" aria-hidden="true" focusable="false">' + p + "</svg>";
  }

  /* ---------------------------------------------------------
     Hash routing: #lang/page/section
     --------------------------------------------------------- */
  function parseHash() {
    var raw = (window.location.hash || "").replace(/^#/, "");
    var parts = raw.split("/").map(function (part) {
      try { return decodeURIComponent(part); } catch (e) { return part; }
    });
    state.pageId = "home";
    state.section = "";
    if (parts[0] === "zh" || parts[0] === "en") {
      state.lang = parts[0];
      if (parts[1]) state.pageId = parts[1];
      state.section = parts[2] || "";
    } else if (parts[0]) {
      state.pageId = parts[0];
      state.section = parts[1] || "";
    }
  }

  function setHash(lang, pageId, section) {
    var h = "#" + lang + "/" + pageId + (section ? "/" + encodeURIComponent(section) : "");
    if (window.location.hash === h) {
      renderAll();
      return;
    }
    window.location.hash = h;
  }

  function currentPages() {
    return (window.WIKI_DATA && window.WIKI_DATA[state.lang]) || [];
  }

  function currentPage() {
    var pages = currentPages();
    for (var i = 0; i < pages.length; i++) {
      if (pages[i].id === state.pageId) return pages[i];
    }
    return pages[0] || null;
  }

  function meta() {
    return (window.WIKI_META && window.WIKI_META[state.lang]) || {};
  }

  /* ---------------------------------------------------------
     Theme
     --------------------------------------------------------- */
  function currentTheme() {
    return document.documentElement.getAttribute("data-theme") === "light" ? "light" : "dark";
  }

  function themeLogoSrc(m, theme) {
    var t = theme || currentTheme();
    if (t === "light") return m.brandLogoLight || m.brandLogo || "";
    return m.brandLogoDark || m.brandLogo || "";
  }

  function syncThemeLogos(theme) {
    var t = theme || currentTheme();
    var m = meta();
    var src = themeLogoSrc(m, t);
    if (brandLogo && src) {
      brandLogo.src = src;
      brandLogo.alt = m.brandName || "";
    }
    if (articleBody) {
      articleBody.querySelectorAll("img[data-logo-light], img[data-logo-dark], img.hero-logo").forEach(function (img) {
        var lightSrc = img.getAttribute("data-logo-light") || m.brandLogoLight || src;
        var darkSrc = img.getAttribute("data-logo-dark") || m.brandLogoDark || src;
        var nextSrc = t === "light" ? lightSrc : darkSrc;
        if (nextSrc && img.getAttribute("src") !== nextSrc) img.setAttribute("src", nextSrc);
      });
    }
  }

  function applyTheme(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    var m = meta();
    var color = theme === "light" ? "#f4f6f8" : "#0a0d12";
    var tag = document.querySelector('meta[name="theme-color"]');
    if (tag) tag.setAttribute("content", color);
    try { localStorage.setItem(THEME_KEY, theme); } catch (e) {}
    if (themeToggle) {
      themeToggle.setAttribute("aria-label", theme === "light" ? (m.themeToDark || "切换到深色") : (m.themeToLight || "切换到浅色"));
      themeToggle.setAttribute("title", theme === "light" ? (m.themeToDark || "切换到深色") : (m.themeToLight || "切换到浅色"));
    }
    syncThemeLogos(theme);
  }

  function initTheme() {
    var saved = "";
    try { saved = localStorage.getItem(THEME_KEY) || ""; } catch (e) {}
    applyTheme(saved === "light" ? "light" : "dark");
  }

  /* ---------------------------------------------------------
     Chrome
     --------------------------------------------------------- */
  function renderChrome() {
    var m = meta();
    var page = currentPage();
    document.documentElement.lang = state.lang === "en" ? "en" : "zh-CN";

    if (brandLink) brandLink.href = "#" + state.lang + "/" + (currentPages()[0] ? currentPages()[0].id : "home");
    syncThemeLogos();
    if (brandName) brandName.textContent = m.brandShowName === false ? "" : (m.brandName || "");
    var brandTitle = m.brandTitle || m.brandName || "";
    document.title = (page ? page.title + " · " : "") + brandTitle + " Wiki";
    if (metaDescription) metaDescription.setAttribute("content", m.description || (page ? page.title : ""));
    if (favicon && m.favicon) favicon.href = m.favicon;

    if (repoLink) repoLink.href = m.repoUrl || "";
    if (altReadmeLink) {
      altReadmeLink.textContent = m.readmeLabel || "仓库主页";
      altReadmeLink.href = m.readmeHref || m.repoUrl || "";
    }
    if (issuesLink) issuesLink.href = (m.repoUrl || "") + "/issues";
    if (footerDisclaimer) footerDisclaimer.textContent = m.disclaimer || "";

    if (navHeading) navHeading.textContent = m.navHeading || "文档目录";
    if (searchTriggerText) searchTriggerText.textContent = m.searchPlaceholder || "搜索文档";
    if (searchKbd) searchKbd.textContent = "/";

    var isZh = state.lang === "zh";
    if (langToggle) {
      langToggle.textContent = m.switchToShort || (isZh ? "EN" : "中");
      var label = m.switchToLabel || (isZh ? "Switch to English" : "切换到简体中文");
      langToggle.setAttribute("title", label);
      langToggle.setAttribute("aria-label", label);
    }

    if (releaseLink) releaseLink.textContent = m.downloadLabel || "下载";
    renderDownloads(m);

    if (searchInput) searchInput.placeholder = m.searchPlaceholder || "搜索文档";
    var footSelect = $("searchFootSelect");
    var footOpen = $("searchFootOpen");
    var footClose = $("searchFootClose");
    if (footSelect) footSelect.textContent = m.searchSelect || (isZh ? "选择" : "select");
    if (footOpen) footOpen.textContent = m.searchOpenHint || (isZh ? "打开" : "open");
    if (footClose) footClose.textContent = m.searchCloseHint || (isZh ? "关闭" : "close");
    applyLatestVersion();
  }

  function renderDownloads(m) {
    if (!dlMenu) return;
    var list = m.downloads || [];
    dlMenu.innerHTML = list.map(function (d) {
      return '<a href="' + d.href + '" target="_blank" rel="noopener"><strong>' + d.label + "</strong><span>" + (d.desc || "") + "</span></a>";
    }).join("");
  }

  function applyLatestVersion() {
    if (!latestVersion) return;
    articleBody.querySelectorAll('[data-latest-version="paren"]').forEach(function (el) {
      el.textContent = "(" + latestVersion + ")";
    });
    articleBody.querySelectorAll('[data-latest-version="badge"]').forEach(function (el) {
      el.textContent = state.lang === "zh" ? "最新版本 " + latestVersion : "Latest " + latestVersion;
    });
    articleBody.querySelectorAll('[data-latest-version="text"]').forEach(function (el) {
      el.textContent = latestVersion;
    });
  }

  function syncLatestVersion() {
    var m = meta();
    if (!m.releasesApi || !window.fetch) return;
    var cached = "";
    try {
      if (Date.now() - Number(sessionStorage.getItem("wiki_latest_at")) < 300000)
        cached = sessionStorage.getItem("wiki_latest_ver") || "";
    } catch (e) {}
    if (cached) {
      latestVersion = cached;
      applyLatestVersion();
      return;
    }
    fetch(m.releasesApi, { headers: { Accept: "application/vnd.github+json" } })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (data) {
        var tag = data && typeof data.tag_name === "string" ? data.tag_name.trim() : "";
        if (!/^v?\d+\.\d+/.test(tag)) return;
        latestVersion = tag;
        try { sessionStorage.setItem("wiki_latest_ver", tag); sessionStorage.setItem("wiki_latest_at", Date.now()); } catch (e) {}
        applyLatestVersion();
      })
      .catch(function () {});
  }

  /* ---------------------------------------------------------
     Article rendering
     --------------------------------------------------------- */
  function slugify(text) {
    return String(text).trim().toLowerCase()
      .replace(/<[^>]+>/g, "")
      .replace(/[^\p{L}\p{N}\s_-]/gu, "")
      .replace(/\s+/g, "-") || "section";
  }

  function uniqueId(base, used) {
    var id = base, n = 2;
    while (used[id]) { id = base + "-" + n; n++; }
    used[id] = true;
    return id;
  }

  function wrapTables() {
    articleBody.querySelectorAll("table").forEach(function (table) {
      if (table.parentNode && table.parentNode.classList.contains("table-wrap")) return;
      var headers = [];
      var ths = table.querySelectorAll("thead th");
      for (var i = 0; i < ths.length; i++) headers.push(ths[i].textContent.replace(/\s+/g, " ").trim());
      table.querySelectorAll("tbody tr").forEach(function (tr) {
        var cells = tr.children;
        for (var c = 0; c < cells.length; c++) {
          if (cells[c].tagName === "TD") {
            cells[c].setAttribute("data-label", headers[c] || "");
          }
        }
      });
      var wrap = document.createElement("div");
      wrap.className = "table-wrap";
      table.parentNode.insertBefore(wrap, table);
      wrap.appendChild(table);
    });
  }

  function wrapCode() {
    articleBody.querySelectorAll("pre").forEach(function (pre) {
      if (pre.parentNode && pre.parentNode.classList.contains("code-block")) return;
      var code = pre.querySelector("code");
      var lang = "";
      if (code) {
        var cls = code.className || "";
        var m = cls.match(/language-([a-z0-9+#-]+)/i);
        if (m) lang = m[1];
      }
      var block = document.createElement("div");
      block.className = "code-block";
      var head = document.createElement("div");
      head.className = "code-head";
      var label = document.createElement("span");
      label.className = "code-lang";
      label.textContent = lang || "text";
      var btn = document.createElement("button");
      btn.type = "button";
      btn.className = "copy-btn";
      btn.textContent = state.lang === "zh" ? "复制" : "Copy";
      head.appendChild(label);
      head.appendChild(btn);
      pre.parentNode.insertBefore(block, pre);
      block.appendChild(head);
      block.appendChild(pre);
      btn.addEventListener("click", function () {
        copyText((code || pre).textContent || "", function (ok) {
          if (!ok) return;
          btn.classList.add("ok");
          btn.textContent = state.lang === "zh" ? "已复制" : "Copied";
          setTimeout(function () {
            btn.classList.remove("ok");
            btn.textContent = state.lang === "zh" ? "复制" : "Copy";
          }, 1500);
        });
      });
    });
  }

  function copyText(text, done) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { done(true); }, function () { legacyCopy(text, done); });
    } else {
      legacyCopy(text, done);
    }
  }

  function legacyCopy(text, done) {
    var ta = document.createElement("textarea");
    ta.value = text;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.select();
    var ok = false;
    try { ok = document.execCommand("copy"); } catch (e) { ok = false; }
    document.body.removeChild(ta);
    done(ok);
  }

  function addHeadingAnchors() {
    var used = {};
    articleBody.querySelectorAll("h2, h3").forEach(function (h) {
      // Keep links shared before stable bilingual section IDs were introduced.
      var legacyId = uniqueId(slugify(h.textContent), used);
      if (state.section === legacyId) state.section = h.id;
      var a = document.createElement("a");
      a.className = "anchor";
      a.href = "#" + state.lang + "/" + state.pageId + "/" + h.id;
      a.textContent = "#";
      a.setAttribute("aria-label", (state.lang === "zh" ? "本节链接：" : "Link to section: ") + h.textContent.trim());
      a.addEventListener("click", function (ev) {
        ev.preventDefault();
        h.scrollIntoView({ behavior: "smooth", block: "start" });
        if (history.replaceState) {
          history.replaceState(null, "", "#" + state.lang + "/" + state.pageId + "/" + h.id);
        }
        state.section = h.id;
      });
      h.appendChild(a);
    });
  }

  function setupImages() {
    articleBody.querySelectorAll("img").forEach(function (img) {
      img.setAttribute("loading", "lazy");
      img.setAttribute("decoding", "async");
    });
    articleBody.querySelectorAll(".shot-card").forEach(function (card) {
      card.addEventListener("click", function () {
        var img = card.querySelector("img");
        var cap = card.querySelector("figcaption");
        if (!img) return;
        openLightbox(img.src, img.alt || "", cap ? cap.textContent : "");
      });
    });
    articleBody.querySelectorAll("img").forEach(function (img) {
      if (img.closest("a") || img.closest(".shot-card")) return;
      img.style.cursor = "zoom-in";
      img.addEventListener("click", function () {
        openLightbox(img.src, img.alt || "", "");
      });
    });
  }

  function openLightbox(src, alt, caption) {
    if (!lightbox) return;
    lightboxImg.src = src;
    lightboxImg.alt = alt;
    lightboxCaption.textContent = caption;
    lightbox.classList.remove("hidden");
    document.body.classList.add("no-scroll");
  }

  function closeLightbox() {
    lightbox.classList.add("hidden");
    lightboxImg.src = "";
    if (!searchOverlay || searchOverlay.classList.contains("hidden")) document.body.classList.remove("no-scroll");
  }

  function renderArticle() {
    var pages = currentPages();
    var idx = -1;
    for (var i = 0; i < pages.length; i++) if (pages[i].id === state.pageId) idx = i;
    if (idx < 0) { idx = 0; state.pageId = pages[0] ? pages[0].id : "home"; }
    var page = pages[idx];
    if (!page) return;

    articleBody.innerHTML = page.html || "";
    articleBody.classList.toggle("home-page", page.id === "home");
    syncThemeLogos();
    wrapTables();
    wrapCode();
    addHeadingAnchors();
    setupImages();
    applyLatestVersion();

    var m = meta();
    var prev = idx > 0 ? pages[idx - 1] : null;
    var next = idx < pages.length - 1 ? pages[idx + 1] : null;
    var prevLabel = m.prevLabel || (state.lang === "zh" ? "上一页" : "Previous");
    var nextLabel = m.nextLabel || (state.lang === "zh" ? "下一页" : "Next");
    if (pagerLinks) {
      pagerLinks.innerHTML =
        (prev ? '<a class="prev" href="#' + state.lang + "/" + prev.id + '"><span>' + prevLabel + "</span>" + prev.title + "</a>" : "<span></span>") +
        (next ? '<a class="next" href="#' + state.lang + "/" + next.id + '"><span>' + nextLabel + "</span>" + next.title + "</a>" : "<span></span>");
    }
    if (mobilePrev) {
      mobilePrev.setAttribute("href", prev ? "#" + state.lang + "/" + prev.id : "#");
      mobilePrev.setAttribute("aria-disabled", prev ? "false" : "true");
    }
    if (mobileNext) {
      mobileNext.setAttribute("href", next ? "#" + state.lang + "/" + next.id : "#");
      mobileNext.setAttribute("aria-disabled", next ? "false" : "true");
    }

    if (state.section) {
      var target = document.getElementById(state.section);
      if (target && articleBody.contains(target)) {
        requestAnimationFrame(function () { target.scrollIntoView({ block: "start" }); });
        return;
      }
    }
    window.scrollTo({ top: 0, behavior: "instant" });
  }

  /* ---------------------------------------------------------
     Navigation
     --------------------------------------------------------- */
  function renderNav() {
    var m = meta();
    var pages = currentPages();
    if (!pages.length) return;
    var current = null;
    for (var i = 0; i < pages.length; i++) if (pages[i].id === state.pageId) current = pages[i];
    if (current && current.group != null) openGroups[current.group] = true;

    var sections = articleBody.querySelectorAll("h2");
    var secLinks = [];
    for (var s = 0; s < sections.length; s++) {
      var h = sections[s];
      var label = h.textContent.replace(/\s+/g, " ").trim();
      if (h.querySelector(".anchor")) label = label.replace(/#$/, "").trim();
      secLinks.push('<a class="nav-subitem" href="#' + state.lang + "/" + state.pageId + "/" + h.id + '" data-sec="' + h.id + '" title="' + escapeAttr(label) + '">' + escapeHtml(label) + "</a>");
    }
    var secHtml = secLinks.length ? '<div class="nav-subitems">' + secLinks.join("") + "</div>" : "";

    var groups = m.groups || [];
    nav.innerHTML = groups.map(function (gname, gi) {
      var groupPages = pages.filter(function (p) { return p.group === gi || p.group === gname; });
      if (!groupPages.length) return "";
      var isOpen = !!openGroups[gi];
      var hasActive = groupPages.some(function (p) { return p.id === state.pageId; });
      var items = groupPages.map(function (p) {
        var isActive = p.id === state.pageId;
        return '<a class="nav-item' + (isActive ? " active" : "") + '" href="#' + state.lang + "/" + p.id + '"' + (isActive ? ' aria-current="page"' : "") + '>' +
          '<span class="nav-ico">' + iconSvg(p.icon) + "</span>" +
          '<span class="nav-item-label">' + escapeHtml(p.title) + "</span>" +
          "</a>" + (isActive ? secHtml : "");
      }).join("");
      return '<div class="nav-group">' +
        '<button type="button" class="nav-group-head' + (isOpen ? " open" : "") + (hasActive ? " has-active" : "") + '" data-group="' + gi + '" aria-expanded="' + isOpen + '">' +
        '<span class="nav-group-name">' + escapeHtml(gname) + "</span>" +
        '<span class="nav-group-arrow">' + (isOpen ? "▾" : "▸") + "</span>" +
        "</button>" +
        '<div class="nav-group-items' + (isOpen ? "" : " hidden") + '">' + items + "</div>" +
        "</div>";
    }).join("");

    nav.querySelectorAll(".nav-group-head").forEach(function (btn) {
      btn.addEventListener("click", function () {
        var gi = btn.getAttribute("data-group");
        openGroups[gi] = !openGroups[gi];
        renderNav();
      });
    });

    nav.querySelectorAll(".nav-subitem").forEach(function (a) {
      a.addEventListener("click", function (ev) {
        ev.preventDefault();
        var target = document.getElementById(a.getAttribute("data-sec"));
        if (!target) return;
        target.scrollIntoView({ behavior: "smooth", block: "start" });
        state.section = a.getAttribute("data-sec");
        if (history.replaceState) {
          history.replaceState(null, "", "#" + state.lang + "/" + state.pageId + "/" + state.section);
        }
        closeSidebar();
      });
    });

    updateScrollSpy();
  }

  function updateScrollSpy() {
    var links = nav.querySelectorAll(".nav-subitem");
    if (!links.length) return;
    var current = null;
    for (var i = 0; i < links.length; i++) {
      var el = document.getElementById(links[i].getAttribute("data-sec"));
      if (!el) continue;
      if (el.getBoundingClientRect().top <= 130) current = links[i];
    }
    if (!current && links.length) current = links[0];
    for (var j = 0; j < links.length; j++) links[j].classList.toggle("active", links[j] === current);
  }

  function escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, function (c) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c];
    });
  }

  function escapeAttr(s) { return escapeHtml(s).replace(/"/g, "&quot;"); }

  /* ---------------------------------------------------------
     Search
     --------------------------------------------------------- */
  function textOf(root) {
    return (root.textContent || "").replace(/\s+/g, " ").trim();
  }

  function buildSearchIndex() {
    if (searchIndexes[state.lang]) return searchIndexes[state.lang];
    var pages = currentPages();
    var items = [];
    pages.forEach(function (page) {
      // Detached template content does not download every screenshot on the first keystroke.
      var template = document.createElement("template");
      template.innerHTML = page.html || "";
      var container = template.content;
      var title = page.title || "";
      var sections = container.querySelectorAll("h2");
      if (!sections.length) {
        items.push({
          pageId: page.id, pageTitle: title, sectionId: "", sectionTitle: title,
          text: textOf(container)
        });
        return;
      }
      sections.forEach(function (h, i) {
        var id = h.id;
        var buf = [];
        var node = h.nextElementSibling;
        while (node && node.tagName !== "H2") {
          buf.push(textOf(node));
          node = node.nextElementSibling;
        }
        items.push({
          pageId: page.id, pageTitle: title, sectionId: id, sectionTitle: h.textContent.replace(/\s+/g, " ").trim(),
          text: buf.join(" ").replace(/\s+/g, " ").trim()
        });
      });
    });
    items.forEach(function (item) {
      item.haystack = (item.pageTitle + " " + item.sectionTitle + " " + item.text).toLowerCase();
    });
    searchIndexes[state.lang] = items;
    return items;
  }

  function search(query) {
    var q = String(query || "").trim().toLowerCase();
    if (!q) return [];
    var items = buildSearchIndex();
    var terms = q.split(/\s+/).filter(Boolean);
    var hits = [];
    items.forEach(function (item) {
      var hay = item.haystack;
      var score = 0;
      var all = true;
      terms.forEach(function (t) {
        if (hay.indexOf(t) < 0) { all = false; return; }
        if (item.sectionTitle.toLowerCase().indexOf(t) >= 0) score += 6;
        else if (item.pageTitle.toLowerCase().indexOf(t) >= 0) score += 3;
        else score += 1;
      });
      if (!all) return;
      hits.push({ item: item, score: score });
    });
    hits.sort(function (a, b) { return b.score - a.score; });
    return hits.slice(0, 24).map(function (h) { return h.item; });
  }

  function highlight(text, query) {
    var raw = String(text || "");
    var q = String(query || "").trim();
    if (!q) return escapeHtml(raw);
    var terms = q.split(/\s+/).filter(Boolean).map(function (t) { return t.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"); });
    if (!terms.length) return escapeHtml(raw);
    var re = new RegExp(terms.join("|"), "ig");
    var out = "";
    var last = 0;
    var m;
    while ((m = re.exec(raw)) !== null) {
      if (m.index > last) out += escapeHtml(raw.slice(last, m.index));
      out += "<mark>" + escapeHtml(m[0]) + "</mark>";
      last = m.index + m[0].length;
      if (m[0].length === 0) re.lastIndex++;
    }
    if (last < raw.length) out += escapeHtml(raw.slice(last));
    return out;
  }

  function snippet(text, query, len) {
    var q = String(query || "").trim();
    var idx = q ? text.toLowerCase().indexOf(q.toLowerCase()) : -1;
    if (idx < 0) return text.slice(0, len);
    var start = Math.max(0, idx - 60);
    return (start > 0 ? "…" : "") + text.slice(start, start + len) + (start + len < text.length ? "…" : "");
  }

  function renderSearchResults(query) {
    var q = String(query || "").trim();
    searchActive = 0;
    if (!q) {
      searchHits.innerHTML = '<div class="search-empty">' + (state.lang === "zh" ? "输入关键词搜索全部文档" : "Type to search all pages") + "</div>";
      return;
    }
    var hits = search(q);
    if (!hits.length) {
      searchHits.innerHTML = '<div class="search-empty">' + (state.lang === "zh" ? "没有匹配结果，试试更短的关键词。" : "No matches. Try a shorter keyword.") + "</div>";
      return;
    }
    searchHits.innerHTML = hits.map(function (h, i) {
      var href = "#" + state.lang + "/" + h.pageId + (h.sectionId ? "/" + h.sectionId : "");
      return '<a class="search-hit-item' + (i === 0 ? " active" : "") + '" href="' + href + '" data-index="' + i + '" role="option">' +
        '<span class="hit-top">' + highlight(h.sectionTitle || h.pageTitle, q) + '<span class="hit-page">' + escapeHtml(h.pageTitle) + "</span></span>" +
        '<span class="hit-snippet">' + highlight(snippet(h.text, q, 150), q) + "</span>" +
        "</a>";
    }).join("");
    searchHits.querySelectorAll(".search-hit-item").forEach(function (a) {
      a.addEventListener("click", function (ev) {
        ev.preventDefault();
        var idx = Number(a.getAttribute("data-index"));
        var h = hits[idx];
        closeSearch();
        setHash(state.lang, h.pageId, h.sectionId);
      });
    });
  }

  function openSearch() {
    if (!searchOverlay) return;
    searchOverlay.classList.remove("hidden");
    document.body.classList.add("no-scroll");
    searchInput.value = "";
    renderSearchResults("");
    setTimeout(function () { searchInput.focus(); }, 20);
  }

  function closeSearch() {
    if (!searchOverlay) return;
    searchOverlay.classList.add("hidden");
    if (!lightbox || lightbox.classList.contains("hidden")) document.body.classList.remove("no-scroll");
  }

  function moveSearch(delta) {
    var items = searchHits.querySelectorAll(".search-hit-item");
    if (!items.length) return;
    searchActive = (searchActive + delta + items.length) % items.length;
    for (var i = 0; i < items.length; i++) items[i].classList.toggle("active", i === searchActive);
    items[searchActive].scrollIntoView({ block: "nearest" });
  }

  function submitSearch() {
    var items = searchHits.querySelectorAll(".search-hit-item");
    if (!items.length) return;
    items[Math.max(0, Math.min(searchActive, items.length - 1))].click();
  }

  /* ---------------------------------------------------------
     Sidebar / mobile
     --------------------------------------------------------- */
  function openSidebar() {
    sidebar.classList.add("open");
    sidebarScrim.hidden = false;
    document.body.classList.add("no-scroll");
    if (menuToggle) menuToggle.setAttribute("aria-expanded", "true");
  }

  function closeSidebar() {
    sidebar.classList.remove("open");
    sidebarScrim.hidden = true;
    if (!searchOverlay || searchOverlay.classList.contains("hidden")) {
      if (!lightbox || lightbox.classList.contains("hidden")) document.body.classList.remove("no-scroll");
    }
    if (menuToggle) menuToggle.setAttribute("aria-expanded", "false");
  }

  /* ---------------------------------------------------------
     Render all
     --------------------------------------------------------- */
  function renderAll() {
    renderChrome();
    renderArticle();
    renderNav();
    syncLatestVersion();
  }

  /* ---------------------------------------------------------
     Events
     --------------------------------------------------------- */
  if (menuToggle) menuToggle.addEventListener("click", openSidebar);
  if (mobileNavBtn) mobileNavBtn.addEventListener("click", openSidebar);
  if (sidebarClose) sidebarClose.addEventListener("click", closeSidebar);
  if (sidebarScrim) sidebarScrim.addEventListener("click", closeSidebar);

  if (langToggle) langToggle.addEventListener("click", function () {
    setHash(state.lang === "zh" ? "en" : "zh", state.pageId, state.section);
  });

  if (themeToggle) themeToggle.addEventListener("click", function () {
    var next = document.documentElement.getAttribute("data-theme") === "light" ? "dark" : "light";
    applyTheme(next);
  });

  if (searchOpen) searchOpen.addEventListener("click", openSearch);
  if (mobileSearch) mobileSearch.addEventListener("click", openSearch);
  if (searchClose) searchClose.addEventListener("click", closeSearch);
  if (searchOverlay) searchOverlay.addEventListener("click", function (ev) {
    if (ev.target === searchOverlay) closeSearch();
  });
  if (searchInput) searchInput.addEventListener("input", function () { renderSearchResults(searchInput.value); });

  function closeAllDl() {
    document.querySelectorAll(".dl-dropdown.open").forEach(function (d) { d.classList.remove("open"); });
  }

  // 事件委托：顶栏「下载」按钮 + 首页 hero「下载最新 APK」按钮都带 .dl-toggle，
  // hero 按钮是 renderArticle() 动态注入的，直接绑定会漏掉。
  document.addEventListener("click", function (ev) {
    var toggle = ev.target && ev.target.closest ? ev.target.closest(".dl-toggle") : null;
    if (toggle) {
      ev.preventDefault();
      ev.stopPropagation();
      var parent = toggle.closest(".dl-dropdown");
      var wasOpen = parent && parent.classList.contains("open");
      closeAllDl();
      if (parent && !wasOpen) parent.classList.add("open");
      return;
    }
    if (!ev.target || !ev.target.closest || !ev.target.closest(".dl-dropdown")) closeAllDl();
  });

  if (lightboxClose) lightboxClose.addEventListener("click", closeLightbox);
  if (lightbox) lightbox.addEventListener("click", function (ev) {
    if (ev.target === lightbox) closeLightbox();
  });

  document.addEventListener("keydown", function (ev) {
    var tag = (ev.target && ev.target.tagName) || "";
    var typing = tag === "INPUT" || tag === "TEXTAREA" || (ev.target && ev.target.isContentEditable);

    if ((ev.metaKey || ev.ctrlKey) && ev.key.toLowerCase() === "k") {
      ev.preventDefault();
      if (searchOverlay.classList.contains("hidden")) openSearch(); else closeSearch();
      return;
    }
    if (!typing && ev.key === "/") {
      ev.preventDefault();
      openSearch();
      return;
    }
    if (ev.key === "Escape") {
      if (searchOverlay && !searchOverlay.classList.contains("hidden")) { closeSearch(); return; }
      if (lightbox && !lightbox.classList.contains("hidden")) { closeLightbox(); return; }
      closeAllDl();
      if (sidebar.classList.contains("open")) closeSidebar();
      return;
    }
    if (searchOverlay && !searchOverlay.classList.contains("hidden")) {
      if (ev.key === "ArrowDown") { ev.preventDefault(); moveSearch(1); }
      else if (ev.key === "ArrowUp") { ev.preventDefault(); moveSearch(-1); }
      else if (ev.key === "Enter") { ev.preventDefault(); submitSearch(); }
    }
  });

  var scrollTick = false;
  window.addEventListener("scroll", function () {
    if (scrollTick) return;
    scrollTick = true;
    setTimeout(function () { updateScrollSpy(); scrollTick = false; }, 80);
  }, { passive: true });

  window.addEventListener("hashchange", function () {
    parseHash();
    closeSidebar();
    renderAll();
  });

  initTheme();
  parseHash();
  renderAll();
})();
