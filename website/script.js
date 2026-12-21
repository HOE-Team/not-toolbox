(() => {
  "use strict";

  document.documentElement.classList.add("js-ready");

  const prefersReducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const header = document.querySelector(".site-header");
  const menuToggle = document.querySelector(".menu-toggle");
  const mobileNav = document.querySelector(".mobile-nav");
  const siteBanner = document.querySelector("[data-site-banner]");
  const bannerClose = document.querySelector("[data-banner-close]");
  const BANNER_STORAGE_KEY = "not-toolbox-banner-dismissed";

  /* -----------------------------------------------------------------------
     Dismissible announcement banner
     ----------------------------------------------------------------------- */
  if (siteBanner && document.documentElement.classList.contains("banner-dismissed")) {
    siteBanner.hidden = true;
  }

  bannerClose?.addEventListener("click", () => {
    if (!siteBanner) return;
    siteBanner.hidden = true;
    document.documentElement.classList.add("banner-dismissed");
    try {
      window.localStorage.setItem(BANNER_STORAGE_KEY, "1");
    } catch (_) {}
  });

  /* -----------------------------------------------------------------------
     Header and mobile navigation
     ----------------------------------------------------------------------- */
  const updateHeaderState = () => {
    header?.classList.toggle("is-scrolled", window.scrollY > 8);
  };

  updateHeaderState();
  window.addEventListener("scroll", updateHeaderState, { passive: true });

  const setMobileMenu = (open) => {
    if (!header || !menuToggle) return;
    header.classList.toggle("menu-open", open);
    document.body.classList.toggle("menu-open", open);
    menuToggle.setAttribute("aria-expanded", String(open));
    menuToggle.setAttribute("aria-label", open ? "关闭导航菜单" : "打开导航菜单");
  };

  menuToggle?.addEventListener("click", () => {
    const isOpen = menuToggle.getAttribute("aria-expanded") === "true";
    setMobileMenu(!isOpen);
  });

  mobileNav?.querySelectorAll("a").forEach((link) => {
    link.addEventListener("click", () => setMobileMenu(false));
  });

  document.addEventListener("click", (event) => {
    if (!header?.classList.contains("menu-open")) return;
    if (event.target instanceof Node && !header.contains(event.target)) {
      setMobileMenu(false);
    }
  });

  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && header?.classList.contains("menu-open")) {
      setMobileMenu(false);
      menuToggle?.focus();
    }
  });

  window.addEventListener("resize", () => {
    if (window.innerWidth > 1040 && header?.classList.contains("menu-open")) {
      setMobileMenu(false);
    }
  });

  /* -----------------------------------------------------------------------
     Reveal elements on scroll
     ----------------------------------------------------------------------- */
  const revealElements = Array.from(document.querySelectorAll(".reveal"));

  if (prefersReducedMotion || !("IntersectionObserver" in window)) {
    revealElements.forEach((element) => element.classList.add("is-visible"));
  } else {
    const revealObserver = new IntersectionObserver(
      (entries, observer) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          entry.target.classList.add("is-visible");
          observer.unobserve(entry.target);
        });
      },
      { rootMargin: "0px 0px -48px 0px", threshold: 0.08 }
    );

    revealElements.forEach((element) => revealObserver.observe(element));
  }

  /* -----------------------------------------------------------------------
     Copy to clipboard and toast feedback
     ----------------------------------------------------------------------- */
  const toast = document.querySelector(".toast");
  let toastTimer = null;

  const showToast = (message) => {
    if (!toast) return;
    window.clearTimeout(toastTimer);
    toast.textContent = message;
    toast.classList.add("is-visible");
    toastTimer = window.setTimeout(() => toast.classList.remove("is-visible"), 2200);
  };

  const writeToClipboard = async (text) => {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return;
    }

    const textarea = document.createElement("textarea");
    textarea.value = text;
    textarea.setAttribute("readonly", "");
    textarea.style.position = "fixed";
    textarea.style.opacity = "0";
    document.body.appendChild(textarea);
    textarea.select();
    const copied = document.execCommand("copy");
    textarea.remove();
    if (!copied) throw new Error("Copy failed");
  };

  const copyButtons = Array.from(document.querySelectorAll("[data-copy]"));

  copyButtons.forEach((button) => {
    button.addEventListener("click", async () => {
      const text = button.getAttribute("data-copy") || "";
      if (!text) return;

      const label = button.querySelector("span:not(.icon)");
      const previousLabel = label?.textContent || "";

      try {
        await writeToClipboard(text);
        if (label) label.textContent = "已复制";
        showToast("内容已复制到剪贴板");
      } catch {
        showToast("复制失败，请手动选择内容进行复制");
      }

      if (label) {
        window.setTimeout(() => {
          label.textContent = previousLabel || "复制";
        }, 1700);
      }
    });
  });
})();
