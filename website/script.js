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
     Agent workflow: auto-cycling screenshot carousel
     Hovering a capability jumps to its frame immediately; leaving resumes.
     ----------------------------------------------------------------------- */
  const workflowLayout = document.querySelector(".agent-layout");
  const workflowSteps = Array.from(document.querySelectorAll(".workflow-step[data-slide]"));
  const workflowSlides = Array.from(document.querySelectorAll("[data-workflow-slide]"));
  const workflowTrack = document.querySelector("[data-workflow-track]");
  const workflowCarousel = document.querySelector(".workflow-carousel");
  const WORKFLOW_INTERVAL_MS = 4200;

  if (workflowSteps.length && workflowSlides.length && workflowTrack) {
    let currentSlide = 0;
    let timer = null;
    let paused = false;
    const slideCount = workflowSlides.length;

    const showSlide = (index) => {
      currentSlide = ((index % slideCount) + slideCount) % slideCount;
      workflowTrack.style.transform = `translateX(-${currentSlide * 100}%)`;
      workflowSlides.forEach((slide, i) => slide.classList.toggle("is-active", i === currentSlide));
      workflowSteps.forEach((step, i) => step.classList.toggle("is-active", i === currentSlide));
    };

    const stop = () => {
      window.clearInterval(timer);
      timer = null;
    };

    const start = () => {
      stop();
      if (prefersReducedMotion) return;
      timer = window.setInterval(() => {
        if (!document.hidden && !paused) showSlide(currentSlide + 1);
      }, WORKFLOW_INTERVAL_MS);
    };

    const pauseAt = (index) => {
      paused = true;
      stop();
      showSlide(index);
    };

    const resume = () => {
      paused = false;
      start();
    };

    workflowSteps.forEach((step, index) => {
      const activate = () => pauseAt(Number(step.dataset.slide ?? index));
      step.addEventListener("mouseenter", activate);
      step.addEventListener("focusin", activate);
      step.addEventListener("click", activate);
      step.addEventListener("mouseleave", resume);
      step.addEventListener("focusout", (event) => {
        if (!workflowLayout?.contains(event.relatedTarget)) resume();
      });
    });

    workflowCarousel?.addEventListener("mouseenter", () => {
      paused = true;
      stop();
    });
    workflowCarousel?.addEventListener("mouseleave", () => {
      if (!workflowLayout?.matches(":hover")) resume();
    });
    workflowLayout?.addEventListener("mouseleave", () => {
      if (!workflowCarousel?.matches(":hover")) resume();
    });

    document.addEventListener("visibilitychange", () => {
      if (document.hidden) stop();
      else start();
    });

    showSlide(0);
    start();
  }

  /* -----------------------------------------------------------------------
     Release tag + commit hash: read metadata generated by the Pages workflow
     ----------------------------------------------------------------------- */
  const releaseHint = document.querySelector("[data-release-hint]");

  if (releaseHint) {
    const RELEASES_URL = "https://github.com/HOE-Team/not-toolbox/releases";
    const tagLink = releaseHint.querySelector("[data-release-tag]");
    const commitLink = releaseHint.querySelector("[data-release-commit]");
    const downloadLinks = Array.from(document.querySelectorAll("[data-download]"));
    const releaseLinks = Array.from(document.querySelectorAll("[data-release-link]"));
    const snapshotTags = Array.from(document.querySelectorAll("[data-snapshot-tag]"));
    const snapshotReleaseLink = document.querySelector("[data-snapshot-release]");
    const RELEASE_ASSETS = {
      "win-x64": "not_toolbox_setup_win_x86-64.exe",
      "win-arm64": "not_toolbox_setup_win_arm64.exe",
      "linux-x64": "ntb_linux_x64.tar.gz",
      "linux-arm64": "ntb_linux_arm64.tar.gz"
    };

    const setReleaseLink = (link, text, href, title) => {
      if (!link) return;
      link.textContent = text;
      link.href = href;
      if (title) link.title = title;
      else link.removeAttribute("title");
    };

    const renderRelease = (tag, commit) => {
      if (!tag) return false;
      const tagUrl = `${RELEASES_URL}/tag/${encodeURIComponent(tag)}`;
      setReleaseLink(
        tagLink,
        tag,
        tagUrl,
        tag
      );
      if (commit) {
        setReleaseLink(
          commitLink,
          commit.slice(0, 7),
          `https://github.com/HOE-Team/not-toolbox/commit/${commit}`,
          commit
        );
      } else {
        setReleaseLink(
          commitLink,
          "查看 Release",
          tagUrl,
          null
        );
      }
      const downloadBase = `${RELEASES_URL}/download/${encodeURIComponent(tag)}/`;
      downloadLinks.forEach((link) => {
        const asset = RELEASE_ASSETS[link.dataset.download];
        if (asset) link.href = `${downloadBase}${asset}`;
      });
      releaseLinks.forEach((link) => {
        link.href = tagUrl;
      });
      snapshotTags.forEach((element) => {
        element.textContent = tag;
      });
      if (snapshotReleaseLink) {
        snapshotReleaseLink.href = tagUrl;
      }
      return true;
    };

    fetch("release-info.json", { cache: "no-store" })
      .then((response) => {
        if (!response.ok) throw new Error(`Release metadata ${response.status}`);
        return response.json();
      })
      .then((info) => {
        if (!info?.tag || !renderRelease(info.tag, info.commit)) {
          throw new Error("Invalid release metadata");
        }
      })
      .catch(() => {
        // Local previews may not have the deploy-generated metadata file.
        setReleaseLink(tagLink, "查看 Release", `${RELEASES_URL}/latest`, null);
        setReleaseLink(commitLink, "查看提交", `${RELEASES_URL}/latest`, null);
        releaseLinks.forEach((link) => {
          link.href = `${RELEASES_URL}/latest`;
        });
        snapshotTags.forEach((element) => {
          element.textContent = "查看 Release";
        });
        if (snapshotReleaseLink) {
          snapshotReleaseLink.href = `${RELEASES_URL}/latest`;
        }
      });
  }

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
