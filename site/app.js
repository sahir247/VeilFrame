(() => {
  const prefersReducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
  document.documentElement.classList.add('js-ready');

  /* ==================== Toast ==================== */
  const toastEl = document.getElementById('toast');
  const toastText = document.getElementById('toast-text');
  let toastTimer = null;

  function showToast(message) {
    if (!toastEl || !toastText) return;
    toastText.textContent = message;
    toastEl.classList.add('is-visible');
    clearTimeout(toastTimer);
    toastTimer = window.setTimeout(() => {
      toastEl.classList.remove('is-visible');
    }, 2600);
  }

  /* ==================== Scroll Progress Fallback ==================== */
  if (!CSS.supports('animation-timeline', 'scroll()')) {
    let ticking = false;
    const update = () => {
      const max = document.documentElement.scrollHeight - window.innerHeight;
      const p = max > 0 ? Math.min(1, Math.max(0, window.scrollY / max)) : 0;
      document.documentElement.style.setProperty('--scroll-progress', p.toFixed(4));
      ticking = false;
    };
    window.addEventListener('scroll', () => {
      if (!ticking) {
        ticking = true;
        window.requestAnimationFrame(update);
      }
    }, { passive: true });
    update();
  }

  /* ==================== Scroll Reveals ==================== */
  const revealItems = document.querySelectorAll('.reveal');
  const sizeBar = document.getElementById('size-bar');

  if ('IntersectionObserver' in window && !prefersReducedMotion.matches) {
    const io = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            entry.target.classList.add('is-visible');
            if (sizeBar && entry.target.contains(sizeBar)) {
              sizeBar.classList.add('is-grown');
            }
            io.unobserve(entry.target);
          }
        }
      },
      { threshold: 0.12, rootMargin: '0px 0px -32px 0px' }
    );
    revealItems.forEach((el) => io.observe(el));
  } else {
    revealItems.forEach((el) => el.classList.add('is-visible'));
    if (sizeBar) sizeBar.classList.add('is-grown');
  }

  /* ==================== Hero Phone Screen Switcher ==================== */
  const shotBtns = Array.from(document.querySelectorAll('.shot-btn'));
  const shotImgs = Array.from(document.querySelectorAll('.app-shot'));

  shotBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const targetId = `shot-${btn.dataset.shot}`;
      shotBtns.forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-pressed', String(active));
      });
      shotImgs.forEach((img) => {
        img.classList.toggle('is-active', img.id === targetId);
      });
    });
  });

  /* ==================== Live Showcase Set Switcher + Carousel + Lightbox ==================== */
  const liveSwitch = document.querySelector('.live-mode-switch');
  const liveModeBtns = Array.from(document.querySelectorAll('.live-mode-btn'));
  const liveRows = {
    docs: document.getElementById('live-row-docs'),
    qr: document.getElementById('live-row-qr'),
  };
  const liveDotsEl = document.getElementById('live-dots');
  const liveCountEl = document.getElementById('live-count');
  const isMobileLive = () => window.matchMedia('(max-width: 760px)').matches;
  const pad2 = (n) => String(n).padStart(2, '0');

  let activeLiveGroup = 'docs';
  let activeLiveSlide = 0;

  const getRowItems = (group) => {
    const row = liveRows[group];
    return row ? Array.from(row.querySelectorAll('.mini-phone')) : [];
  };

  const syncLiveDotsAndCount = () => {
    const items = getRowItems(activeLiveGroup);
    if (!items.length) return;
    if (liveCountEl) {
      liveCountEl.textContent = isMobileLive()
        ? `${pad2(activeLiveSlide + 1)} / ${pad2(items.length)}`
        : `${items.length} screens`;
    }
    if (liveDotsEl) {
      Array.from(liveDotsEl.children).forEach((dot, i) => {
        const active = i === activeLiveSlide;
        dot.classList.toggle('is-active', active);
        dot.setAttribute('aria-current', active ? 'true' : 'false');
      });
    }
  };

  const buildLiveDots = () => {
    if (!liveDotsEl) return;
    const items = getRowItems(activeLiveGroup);
    liveDotsEl.textContent = '';
    items.forEach((item, i) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = `live-dot${i === activeLiveSlide ? ' is-active' : ''}`;
      const label = item.querySelector('figcaption strong')?.textContent?.trim() || `screen ${i + 1}`;
      btn.setAttribute('aria-label', `Show ${label}`);
      btn.setAttribute('aria-current', i === activeLiveSlide ? 'true' : 'false');
      btn.addEventListener('click', () => {
        const row = liveRows[activeLiveGroup];
        if (!row) return;
        activeLiveSlide = i;
        syncLiveDotsAndCount();
        row.scrollTo({
          left: Math.max(0, item.offsetLeft - row.offsetLeft),
          behavior: prefersReducedMotion.matches ? 'auto' : 'smooth',
        });
      });
      liveDotsEl.appendChild(btn);
    });
  };

  const setLiveGroup = (group, options = {}) => {
    if (!liveRows[group]) return;
    const idx = Math.max(0, liveModeBtns.findIndex((b) => b.dataset.liveGroup === group));
    activeLiveGroup = group;
    activeLiveSlide = 0;

    if (liveSwitch) liveSwitch.style.setProperty('--active-idx', String(idx));
    liveModeBtns.forEach((b, i) => {
      const active = i === idx;
      b.classList.toggle('is-active', active);
      b.setAttribute('aria-selected', String(active));
      b.setAttribute('tabindex', active ? '0' : '-1');
      if (active && options.focus) b.focus();
    });

    Object.entries(liveRows).forEach(([k, el]) => {
      if (!el) return;
      if (k === group) {
        el.hidden = false;
        el.scrollLeft = 0;
        if (!prefersReducedMotion.matches && options.animate !== false) {
          el.classList.add('is-entering');
          window.requestAnimationFrame(() => {
            window.requestAnimationFrame(() => el.classList.remove('is-entering'));
          });
        } else {
          el.classList.remove('is-entering');
        }
      } else {
        el.hidden = true;
        el.classList.remove('is-entering');
      }
    });

    buildLiveDots();
    syncLiveDotsAndCount();
  };

  liveModeBtns.forEach((btn, i) => {
    btn.addEventListener('click', () => setLiveGroup(btn.dataset.liveGroup));
    btn.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowRight' || e.key === 'ArrowDown') {
        e.preventDefault();
        const next = liveModeBtns[(i + 1) % liveModeBtns.length];
        setLiveGroup(next.dataset.liveGroup, { focus: true });
      } else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') {
        e.preventDefault();
        const prev = liveModeBtns[(i - 1 + liveModeBtns.length) % liveModeBtns.length];
        setLiveGroup(prev.dataset.liveGroup, { focus: true });
      } else if (e.key === 'Home') {
        e.preventDefault();
        setLiveGroup(liveModeBtns[0].dataset.liveGroup, { focus: true });
      } else if (e.key === 'End') {
        e.preventDefault();
        setLiveGroup(liveModeBtns[liveModeBtns.length - 1].dataset.liveGroup, { focus: true });
      }
    });
  });

  Object.entries(liveRows).forEach(([group, row]) => {
    if (!row) return;
    let ticking = false;
    row.addEventListener('scroll', () => {
      if (group !== activeLiveGroup || !isMobileLive() || ticking) return;
      ticking = true;
      window.requestAnimationFrame(() => {
        const items = getRowItems(group);
        const rowLeft = row.getBoundingClientRect().left;
        let bestIdx = activeLiveSlide;
        let bestDist = Infinity;
        items.forEach((item, i) => {
          const dist = Math.abs(item.getBoundingClientRect().left - rowLeft);
          if (dist < bestDist) {
            bestDist = dist;
            bestIdx = i;
          }
        });
        if (bestIdx !== activeLiveSlide) {
          activeLiveSlide = bestIdx;
          syncLiveDotsAndCount();
        }
        ticking = false;
      });
    }, { passive: true });
  });

  const liveMedia = window.matchMedia('(max-width: 760px)');
  if (typeof liveMedia.addEventListener === 'function') {
    liveMedia.addEventListener('change', syncLiveDotsAndCount);
  }
  buildLiveDots();
  syncLiveDotsAndCount();

  /* Screenshot Lightbox (<dialog>) */
  const shotLightbox = document.getElementById('shot-lightbox');
  const shotLbTitle = document.getElementById('shot-lightbox-title');
  const shotLbDesc = document.getElementById('shot-lightbox-desc');
  const shotLbCount = document.getElementById('shot-lightbox-count');
  const shotLbAvif = document.getElementById('shot-lb-avif');
  const shotLbWebp = document.getElementById('shot-lb-webp');
  const shotLbImg = document.getElementById('shot-lb-img');
  const shotLbClose = document.getElementById('shot-lightbox-close');
  const shotLbPrev = document.getElementById('shot-lightbox-prev');
  const shotLbNext = document.getElementById('shot-lightbox-next');

  if (shotLightbox && shotLbImg) {
    let lbTriggers = [];
    let lbIdx = 0;
    let lastTrigger = null;
    let closingTimer = 0;

    const renderLightboxShot = (index) => {
      if (!lbTriggers.length) return;
      lbIdx = ((index % lbTriggers.length) + lbTriggers.length) % lbTriggers.length;
      const btn = lbTriggers[lbIdx];
      const title = btn.dataset.shotTitle || 'Screenshot';
      const desc = btn.dataset.shotDesc || '';
      const srcImg = btn.querySelector('img');
      if (shotLbTitle) shotLbTitle.textContent = title;
      if (shotLbDesc) shotLbDesc.textContent = desc;
      if (shotLbCount) shotLbCount.textContent = `${pad2(lbIdx + 1)} / ${pad2(lbTriggers.length)}`;
      if (shotLbAvif) shotLbAvif.setAttribute('srcset', btn.dataset.shotAvif || '');
      if (shotLbWebp) shotLbWebp.setAttribute('srcset', btn.dataset.shotWebp || '');
      shotLbImg.src = btn.dataset.shotPng || '';
      shotLbImg.alt = srcImg ? srcImg.alt : title;
    };

    const closeLightbox = () => {
      if (!shotLightbox.open) return;
      const finish = () => {
        shotLightbox.classList.remove('is-closing');
        shotLightbox.close();
        if (lastTrigger && typeof lastTrigger.focus === 'function') {
          lastTrigger.focus({ preventScroll: true });
        }
      };
      if (prefersReducedMotion.matches) {
        finish();
        return;
      }
      window.clearTimeout(closingTimer);
      shotLightbox.classList.add('is-closing');
      closingTimer = window.setTimeout(finish, 125);
    };

    document.querySelectorAll('[data-shot-open]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const row = btn.closest('.live-screens-row');
        lbTriggers = row ? Array.from(row.querySelectorAll('[data-shot-open]')) : [btn];
        const idx = Math.max(0, lbTriggers.indexOf(btn));
        lastTrigger = btn;
        window.clearTimeout(closingTimer);
        shotLightbox.classList.remove('is-closing');
        renderLightboxShot(idx);
        if (typeof shotLightbox.showModal === 'function') {
          shotLightbox.showModal();
        } else {
          shotLightbox.setAttribute('open', '');
        }
        if (shotLbClose) shotLbClose.focus({ preventScroll: true });
      });
    });

    if (shotLbClose) shotLbClose.addEventListener('click', closeLightbox);
    if (shotLbPrev) shotLbPrev.addEventListener('click', () => renderLightboxShot(lbIdx - 1));
    if (shotLbNext) shotLbNext.addEventListener('click', () => renderLightboxShot(lbIdx + 1));

    shotLightbox.addEventListener('click', (e) => {
      if (e.target === shotLightbox) closeLightbox();
    });

    shotLightbox.addEventListener('cancel', (e) => {
      e.preventDefault();
      closeLightbox();
    });

    shotLightbox.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowLeft') {
        e.preventDefault();
        renderLightboxShot(lbIdx - 1);
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        renderLightboxShot(lbIdx + 1);
      }
    });
  }

  /* ==================== Before / After Sliders (Upscaler & BG Remover) ==================== */
  [
    ['ba-stage', 'ba-range'],
    ['bg-stage', 'bg-range'],
  ].forEach(([stageId, rangeId]) => {
    const stage = document.getElementById(stageId);
    const range = document.getElementById(rangeId);
    if (!stage || !range) return;
    const syncSplit = () => {
      stage.style.setProperty('--split', `${range.value}%`);
    };
    range.addEventListener('input', syncSplit);
    syncSplit();
  });

  /* ==================== Animated QR Preview Play / Pause ==================== */
  const animQrVideo = document.getElementById('anim-qr-video');
  const animQrToggle = document.getElementById('anim-qr-toggle');
  if (animQrVideo && animQrToggle) {
    const setToggleState = (paused) => {
      animQrToggle.textContent = paused ? 'Play' : 'Pause';
      animQrToggle.setAttribute('aria-pressed', String(paused));
      animQrToggle.setAttribute('aria-label', paused ? 'Play animated QR preview' : 'Pause animated QR preview');
    };
    if (prefersReducedMotion.matches) {
      animQrVideo.pause();
      setToggleState(true);
    }
    animQrToggle.addEventListener('click', () => {
      if (animQrVideo.paused) {
        const p = animQrVideo.play();
        if (p && typeof p.catch === 'function') p.catch(() => {});
        setToggleState(false);
      } else {
        animQrVideo.pause();
        setToggleState(true);
      }
    });
    animQrVideo.addEventListener('pause', () => setToggleState(true));
    animQrVideo.addEventListener('play', () => setToggleState(false));
  }

  /* ==================== Studio Filter Tabs ==================== */
  const tabBar = document.getElementById('studio-tabs');
  const tabIndicator = document.getElementById('tab-indicator');
  const tabs = Array.from(document.querySelectorAll('.tab-btn'));
  const studioCards = Array.from(document.querySelectorAll('.studio-card'));
  const studiosGrid = document.getElementById('studios-grid');
  const filterStatusText = document.getElementById('filter-status-text');

  const FILTER_LABELS = {
    all: 'ALL',
    documents: 'DOCUMENTS',
    media: 'MEDIA',
    ai: 'AI & VISION',
    privacy: 'PRIVACY',
    dev: 'DEV & ANALYZE',
  };

  const totalStudios = studioCards.length;
  document.querySelectorAll('[data-count-for]').forEach((el) => {
    const key = el.getAttribute('data-count-for');
    if (key === 'all') {
      el.textContent = String(totalStudios);
    } else {
      const count = studioCards.filter((card) => (card.dataset.category || '').split(' ').includes(key)).length;
      el.textContent = String(count);
    }
  });

  function moveTabIndicator(activeBtn) {
    if (!tabBar || !tabIndicator || !activeBtn) return;
    tabIndicator.style.width = `${activeBtn.offsetWidth}px`;
    tabIndicator.style.transform = `translateX(${activeBtn.offsetLeft}px)`;
  }

  function applyFilter(filter) {
    if (studiosGrid) studiosGrid.classList.toggle('is-filtered', filter !== 'all');
    let visibleIdx = 0;
    studioCards.forEach((card) => {
      const cats = (card.dataset.category || '').split(' ');
      const show = filter === 'all' || cats.includes(filter);
      card.classList.toggle('is-hidden', !show);
      card.classList.remove('is-entering');
      if (show) {
        void card.offsetWidth;
        card.style.setProperty('--card-delay', `${Math.min(visibleIdx, 6) * 35}ms`);
        card.classList.add('is-entering');
        visibleIdx += 1;
      }
    });
    if (filterStatusText) {
      filterStatusText.textContent = `${String(visibleIdx).padStart(2, '0')} / ${String(totalStudios).padStart(2, '0')} · ${FILTER_LABELS[filter] || 'STUDIOS'}`;
    }
  }

  function selectTab(btn, shouldFocus = false) {
    tabs.forEach((t) => {
      const selected = t === btn;
      t.setAttribute('aria-selected', String(selected));
      t.tabIndex = selected ? 0 : -1;
    });
    moveTabIndicator(btn);
    applyFilter(btn.dataset.filter || 'all');
    if (shouldFocus) btn.focus();
    btn.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }

  tabs.forEach((btn, idx) => {
    btn.tabIndex = btn.getAttribute('aria-selected') === 'true' ? 0 : -1;
    btn.addEventListener('click', () => selectTab(btn));
    btn.addEventListener('keydown', (e) => {
      let targetIdx = -1;
      if (e.key === 'ArrowRight') targetIdx = (idx + 1) % tabs.length;
      else if (e.key === 'ArrowLeft') targetIdx = (idx - 1 + tabs.length) % tabs.length;
      else if (e.key === 'Home') targetIdx = 0;
      else if (e.key === 'End') targetIdx = tabs.length - 1;
      if (targetIdx >= 0) {
        e.preventDefault();
        selectTab(tabs[targetIdx], true);
      }
    });
  });

  const activeInitial = () => tabs.find((t) => t.getAttribute('aria-selected') === 'true') || tabs[0];
  window.addEventListener('load', () => moveTabIndicator(activeInitial()));
  window.addEventListener('resize', () => moveTabIndicator(activeInitial()));
  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(() => moveTabIndicator(activeInitial()));
  }
  moveTabIndicator(activeInitial());

  /* ==================== Runtime Size Bar Highlight ==================== */
  const sizeSegs = Array.from(document.querySelectorAll('.size-seg'));
  const legendRows = Array.from(document.querySelectorAll('.legend-row'));
  let pinnedSeg = null;

  function focusSeg(key) {
    if (!sizeBar) return;
    if (!key) {
      sizeBar.classList.remove('has-focus');
      sizeSegs.forEach((s) => s.classList.remove('is-focused'));
      legendRows.forEach((r) => r.classList.remove('is-focused'));
      return;
    }
    sizeBar.classList.add('has-focus');
    sizeSegs.forEach((s) => s.classList.toggle('is-focused', s.dataset.seg === key));
    legendRows.forEach((r) => r.classList.toggle('is-focused', r.dataset.seg === key));
  }

  [...sizeSegs, ...legendRows].forEach((el) => {
    const key = el.dataset.seg;
    el.addEventListener('pointerenter', () => focusSeg(key));
    el.addEventListener('pointerleave', () => focusSeg(pinnedSeg));
    el.addEventListener('focus', () => focusSeg(key));
    el.addEventListener('blur', () => focusSeg(pinnedSeg));
    el.addEventListener('click', () => {
      pinnedSeg = pinnedSeg === key ? null : key;
      legendRows.forEach((r) => r.setAttribute('aria-pressed', String(r.dataset.seg === pinnedSeg)));
      focusSeg(pinnedSeg);
    });
  });

  /* ==================== Clipboard Copy Helpers ==================== */
  async function copyText(text) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      const ok = document.execCommand('copy');
      ta.remove();
      return ok;
    }
  }

  const copyShaBtn = document.getElementById('copy-sha-btn');
  const copyShaLabel = document.getElementById('copy-sha-label');
  const shaTextEl = document.getElementById('sha256-text');
  let copyTimer = null;

  if (copyShaBtn && copyShaLabel && shaTextEl) {
    copyShaBtn.addEventListener('click', async () => {
      const ok = await copyText(shaTextEl.textContent.trim());
      if (ok) {
        copyShaBtn.classList.add('is-copied');
        copyShaLabel.textContent = 'Copied';
        showToast('SHA-256 checksum copied');
        clearTimeout(copyTimer);
        copyTimer = window.setTimeout(() => {
          copyShaBtn.classList.remove('is-copied');
          copyShaLabel.textContent = 'Copy';
        }, 2000);
      } else {
        showToast('Select the checksum manually to copy');
      }
    });
  }

  const VERIFY_COMMANDS = {
    sh: 'sha256sum -c SHA256SUMS.txt --ignore-missing',
    ps: '(Get-FileHash VeilFrame-android-arm64-v8a.apk -Algorithm SHA256).Hash.ToLower()',
  };
  const shellBtns = Array.from(document.querySelectorAll('.shell-btn'));
  const verifyCmdText = document.getElementById('verify-cmd-text');
  const copyCmdBtn = document.getElementById('copy-cmd-btn');

  shellBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const shell = btn.dataset.shell;
      shellBtns.forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-pressed', String(active));
      });
      if (verifyCmdText && VERIFY_COMMANDS[shell]) {
        verifyCmdText.textContent = VERIFY_COMMANDS[shell];
      }
    });
  });

  if (copyCmdBtn && verifyCmdText) {
    copyCmdBtn.addEventListener('click', async () => {
      const ok = await copyText(verifyCmdText.textContent.trim());
      showToast(ok ? 'Verify command copied' : 'Copy failed — select manually');
    });
  }

  /* ==================== Live 6 Launcher Icon Preview ==================== */
  const ICON_EDITIONS = {
    obsidian: {
      label: 'Obsidian',
      bg: '#121216',
      stroke: '#32323A',
      glyph:
        '<path fill="#F4F4F5" d="M30,30 L41,30 L54,64 L58.44,52.4 L69.37,52.4 L59.5,78 L48.5,78 Z" />' +
        '<path fill="#F4F4F5" d="M64.13,37.5 L75.11,37.5 L71.99,45.6 L61.04,45.6 Z" />' +
        '<path fill="#FF5520" d="M55,30 H78 V37.5 H55 Z" />',
    },
    bone: {
      label: 'Bone',
      bg: '#F0EFEA',
      stroke: '#D4D3CC',
      glyph:
        '<path fill="#111113" d="M30,30 L41,30 L54,64 L58.44,52.4 L69.37,52.4 L59.5,78 L48.5,78 Z" />' +
        '<path fill="#111113" d="M64.13,37.5 L75.11,37.5 L71.99,45.6 L61.04,45.6 Z" />' +
        '<path fill="#FF4F1F" d="M55,30 H78 V37.5 H55 Z" />',
    },
    floating: {
      label: 'Floating',
      bg: '#F0EFEA',
      stroke: '#D4D3CC',
      glyph:
        '<path fill="#111113" d="M30,30 L41,30 L54,64 L57.98,53.6 L68.9,53.6 L59.5,78 L48.5,78 Z" />' +
        '<path fill="#111113" d="M63.18,40 L74.15,40 L71.53,46.8 L60.58,46.8 Z" />' +
        '<path fill="#FF4F1F" d="M56.2,29 H76.8 A1.2,1.2 0 0,1 78,30.2 V35.3 A1.2,1.2 0 0,1 76.8,36.5 H56.2 A1.2,1.2 0 0,1 55,35.3 V30.2 A1.2,1.2 0 0,1 56.2,29 Z" />',
    },
    capsule: {
      label: 'Capsule',
      bg: '#ECECEF',
      stroke: '#D4D4D8',
      glyph:
        '<path fill="#111113" d="M30,30 L41,30 L54,64 L58.44,52.4 L69.37,52.4 L59.5,78 L48.5,78 Z" />' +
        '<path fill="#111113" d="M64.13,37.5 L75.11,37.5 L71.99,45.6 L61.04,45.6 Z" />' +
        '<path fill="#FF3B30" d="M59,29.5 H75 A4,4 0 0,1 79,33.5 V33.5 A4,4 0 0,1 75,37.5 H59 A4,4 0 0,1 55,33.5 V33.5 A4,4 0 0,1 59,29.5 Z" />',
    },
    leica: {
      label: 'Leica',
      bg: '#131317',
      stroke: '#32323A',
      glyph:
        '<path fill="#F4F4F5" d="M30,30 L41,30 L54,64 L58.44,52.4 L69.37,52.4 L59.5,78 L48.5,78 Z" />' +
        '<path fill="#F4F4F5" d="M55,30 L78,30 L71.99,45.6 L61.04,45.6 L64.13,37.5 L55,37.5 Z" />' +
        '<path fill="#FF453A" d="M73.1,49 A4.3,4.3 0 1,0 81.7,49 A4.3,4.3 0 1,0 73.1,49 Z" />',
    },
    mono: {
      label: 'Mono',
      bg: '#131317',
      stroke: '#32323A',
      glyph:
        '<path fill="#F4F4F5" d="M30,30 L41,30 L54,64 L58.44,52.4 L69.37,52.4 L59.5,78 L48.5,78 Z" />' +
        '<path fill="#F4F4F5" d="M55,30 L78,30 L71.99,45.6 L61.04,45.6 L64.13,37.5 L55,37.5 Z" />',
    },
  };

  const navBrandSvg = document.getElementById('nav-brand-svg');
  const navShield = document.getElementById('nav-icon-shield');
  const navGlyph = document.getElementById('nav-icon-glyph');
  const editionBtns = Array.from(document.querySelectorAll('.edition-chip'));

  editionBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const ed = ICON_EDITIONS[btn.dataset.edition];
      if (!ed || !navShield || !navGlyph || !navBrandSvg) return;
      editionBtns.forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-pressed', String(active));
      });
      if (!prefersReducedMotion.matches) {
        navBrandSvg.classList.add('is-swapping');
        window.setTimeout(() => {
          navShield.setAttribute('fill', ed.bg);
          navShield.setAttribute('stroke', ed.stroke);
          navGlyph.innerHTML = ed.glyph;
          navBrandSvg.classList.remove('is-swapping');
        }, 120);
      } else {
        navShield.setAttribute('fill', ed.bg);
        navShield.setAttribute('stroke', ed.stroke);
        navGlyph.innerHTML = ed.glyph;
      }
      showToast(`Previewing ${ed.label} icon edition`);
    });
  });

  /* ==================== Native Modal <dialog> Mobile Drawer ==================== */
  const drawer = document.getElementById('mobile-drawer');
  const drawerPanel = drawer ? drawer.querySelector('.mobile-panel') : null;
  const openBtn = document.getElementById('mobile-menu-open');
  const closeBtn = document.getElementById('mobile-menu-close');

  const syncDrawerState = () => {
    if (openBtn && drawer) openBtn.setAttribute('aria-expanded', String(drawer.open));
  };

  const openDrawer = () => {
    if (!drawer || drawer.open) return;
    if (typeof drawer.showModal === 'function') drawer.showModal();
    else drawer.setAttribute('open', '');
    syncDrawerState();
  };

  const closeDrawer = () => {
    if (!drawer || !drawer.open) return;
    if (typeof drawer.close === 'function') drawer.close();
    else drawer.removeAttribute('open');
    syncDrawerState();
  };

  if (openBtn) openBtn.addEventListener('click', openDrawer);
  if (closeBtn) closeBtn.addEventListener('click', closeDrawer);
  if (drawer) {
    drawer.addEventListener('close', syncDrawerState);
    drawer.addEventListener('click', (e) => {
      if (drawerPanel && !drawerPanel.contains(e.target)) closeDrawer();
    });
    drawer.querySelectorAll('a').forEach((link) => link.addEventListener('click', closeDrawer));
  }

  /* ==================== Searchable All 41 Tools Directory ==================== */
  const toolSearchInput = document.getElementById('tool-search-input');
  const toolCatBtns = Array.from(document.querySelectorAll('.tool-cat-btn'));
  const toolGroups = Array.from(document.querySelectorAll('.tools-group'));
  const toolItems = Array.from(document.querySelectorAll('.tool-item'));
  const toolMatchCount = document.getElementById('tools-match-count');
  const toolsEmpty = document.getElementById('tools-empty');
  const toolsResetBtn = document.getElementById('tools-reset-btn');
  let activeToolCat = 'all';

  function updateToolsDirectory() {
    if (!toolGroups.length) return;
    const q = (toolSearchInput ? toolSearchInput.value : '').trim().toLowerCase();
    let visibleTotal = 0;

    toolGroups.forEach((group) => {
      const gCat = group.dataset.groupCat || '';
      const catMatch = activeToolCat === 'all' || gCat === activeToolCat;
      const items = Array.from(group.querySelectorAll('.tool-item'));
      let groupVisible = 0;

      items.forEach((item) => {
        const text = item.textContent.toLowerCase();
        const show = catMatch && (!q || text.includes(q));
        item.hidden = !show;
        if (show) {
          groupVisible += 1;
          visibleTotal += 1;
        }
      });

      group.hidden = groupVisible === 0;
    });

    if (toolMatchCount) {
      toolMatchCount.textContent = `${visibleTotal} / ${toolItems.length} tools`;
    }
    if (toolsEmpty) {
      toolsEmpty.hidden = visibleTotal > 0;
    }
  }

  toolCatBtns.forEach((btn) => {
    btn.addEventListener('click', () => {
      activeToolCat = btn.dataset.toolCat || 'all';
      toolCatBtns.forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-pressed', String(active));
      });
      updateToolsDirectory();
    });
  });

  if (toolSearchInput) {
    toolSearchInput.addEventListener('input', updateToolsDirectory);
  }

  if (toolsResetBtn) {
    toolsResetBtn.addEventListener('click', () => {
      activeToolCat = 'all';
      if (toolSearchInput) toolSearchInput.value = '';
      toolCatBtns.forEach((b) => {
        const active = b.dataset.toolCat === 'all';
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-pressed', String(active));
      });
      updateToolsDirectory();
      if (toolSearchInput) toolSearchInput.focus();
    });
  }

  /* ==================== QR Expanding Image Accordion (Desktop) + Snap Carousel (Android/Mobile) ==================== */
  const qrAcc = document.getElementById('qr-accordion');
  const qrItems = qrAcc ? Array.from(qrAcc.querySelectorAll('.qr-acc-item')) : [];
  const qrChips = Array.from(document.querySelectorAll('.qr-acc-chip'));
  const qrCountEl = document.getElementById('qr-acc-count');
  const qrPrevBtn = document.getElementById('qr-acc-prev');
  const qrNextBtn = document.getElementById('qr-acc-next');
  const canHoverFine = window.matchMedia('(hover: hover) and (pointer: fine)');
  const isDesktopAcc = () => window.matchMedia('(min-width: 960px)').matches;

  if (qrAcc && qrItems.length) {
    let activeQrIdx = Math.max(0, qrItems.findIndex((el) => el.classList.contains('is-active')));

    const syncQrChrome = (idx) => {
      if (qrCountEl) {
        qrCountEl.textContent = `${String(idx + 1).padStart(2, '0')} / ${String(qrItems.length).padStart(2, '0')}`;
      }
      const group = qrItems[idx] ? qrItems[idx].dataset.qrGroup : '';
      qrChips.forEach((chip) => {
        const active = chip.dataset.qrGroup === group;
        chip.classList.toggle('is-active', active);
        chip.setAttribute('aria-pressed', String(active));
      });
    };

    const setActiveQr = (idx, options = {}) => {
      const clamped = ((idx % qrItems.length) + qrItems.length) % qrItems.length;
      activeQrIdx = clamped;
      qrItems.forEach((item, i) => {
        const active = i === clamped;
        item.classList.toggle('is-active', active);
        item.setAttribute('aria-expanded', String(active));
      });
      syncQrChrome(clamped);
      if (options.focus) qrItems[clamped].focus({ preventScroll: true });
      if (options.scroll && !isDesktopAcc()) {
        const target = qrItems[clamped];
        qrAcc.scrollTo({
          left: Math.max(0, target.offsetLeft - qrAcc.offsetLeft),
          behavior: prefersReducedMotion.matches ? 'auto' : 'smooth',
        });
      }
    };

    qrItems.forEach((item, idx) => {
      item.addEventListener('click', () => setActiveQr(idx));
      item.addEventListener('pointerenter', (e) => {
        if (canHoverFine.matches && isDesktopAcc() && e.pointerType === 'mouse') {
          setActiveQr(idx);
        }
      });
      item.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          setActiveQr(idx, { scroll: true });
        } else if (e.key === 'ArrowRight') {
          e.preventDefault();
          setActiveQr(idx + 1, { focus: true, scroll: true });
        } else if (e.key === 'ArrowLeft') {
          e.preventDefault();
          setActiveQr(idx - 1, { focus: true, scroll: true });
        } else if (e.key === 'Home') {
          e.preventDefault();
          setActiveQr(0, { focus: true, scroll: true });
        } else if (e.key === 'End') {
          e.preventDefault();
          setActiveQr(qrItems.length - 1, { focus: true, scroll: true });
        }
      });
    });

    qrChips.forEach((chip) => {
      chip.addEventListener('click', () => {
        const targetIdx = Number(chip.dataset.qrJump || 0);
        setActiveQr(targetIdx, { scroll: true });
      });
    });

    if (qrPrevBtn) qrPrevBtn.addEventListener('click', () => setActiveQr(activeQrIdx - 1, { scroll: true }));
    if (qrNextBtn) qrNextBtn.addEventListener('click', () => setActiveQr(activeQrIdx + 1, { scroll: true }));

    let qrScrollTick = false;
    qrAcc.addEventListener('scroll', () => {
      if (isDesktopAcc() || qrScrollTick) return;
      qrScrollTick = true;
      window.requestAnimationFrame(() => {
        const accLeft = qrAcc.getBoundingClientRect().left;
        let bestIdx = activeQrIdx;
        let bestDist = Infinity;
        qrItems.forEach((item, i) => {
          const dist = Math.abs(item.getBoundingClientRect().left - accLeft);
          if (dist < bestDist) {
            bestDist = dist;
            bestIdx = i;
          }
        });
        if (bestIdx !== activeQrIdx) {
          activeQrIdx = bestIdx;
          syncQrChrome(bestIdx);
        }
        qrScrollTick = false;
      });
    }, { passive: true });

    syncQrChrome(activeQrIdx);
  }
})();
