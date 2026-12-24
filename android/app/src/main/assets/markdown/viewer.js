(function() {
  'use strict';

  let currentToc = [];
  let activeRenderId = "";
  let searchMatches = [];
  let currentSearchIndex = -1;
  let isDarkMode = true;
  let isMermaidLoading = false;
  let isMermaidLoaded = false;

  // Reading progress tracker
  window.addEventListener('scroll', function() {
    const docHeight = document.documentElement.scrollHeight - document.documentElement.clientHeight;
    const scrollPos = window.scrollY || document.documentElement.scrollTop;
    const pct = docHeight > 0 ? (scrollPos / docHeight) * 100 : 0;
    const bar = document.getElementById('reading-progress-bar');
    if (bar) {
      bar.style.width = Math.min(100, Math.max(0, pct)) + '%';
    }
    if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onScrollPositionChanged === 'function') {
      window.VeilFrameBridge.onScrollPositionChanged(scrollPos, docHeight);
    }
  }, { passive: true });

  window.VeilFrameMarkdown = {
    render: function(markdownText, baseUri, renderId = "") {
      activeRenderId = renderId;
      try {
        if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onStageChanged === 'function') {
          window.VeilFrameBridge.onStageChanged(renderId, 'RENDERING');
        }

        currentToc = [];
        searchMatches = [];
        currentSearchIndex = -1;

        const bodyEl = document.getElementById('markdown-body');
        const frontMatterEl = document.getElementById('front-matter-card');
        const emptyEl = document.getElementById('empty-state');

        if (!markdownText || !markdownText.trim()) {
          bodyEl.innerHTML = '';
          frontMatterEl.style.display = 'none';
          emptyEl.style.display = 'block';
          if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onTableOfContents === 'function') {
            window.VeilFrameBridge.onTableOfContents(renderId, '[]');
          }
          if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderFinished === 'function') {
            window.VeilFrameBridge.onRenderFinished(renderId);
          }
          return;
        }
        emptyEl.style.display = 'none';

        // 1. Parse YAML Front Matter
        let content = markdownText;
        const frontMatterMatch = content.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n?/);
        let hasValidFrontMatter = false;
        if (frontMatterMatch) {
          const yamlStr = frontMatterMatch[1];
          const lines = yamlStr.split(/\r?\n/);
          let keyCount = 0;
          let invalidLine = false;
          for (let i = 0; i < lines.length; i++) {
            const line = lines[i].trim();
            if (!line || line.startsWith('#')) continue;
            if (/^[A-Za-z0-9_-]+\s*:/.test(line)) {
              keyCount++;
            } else {
              invalidLine = true;
              break;
            }
          }
          if (keyCount > 0 && !invalidLine) {
            hasValidFrontMatter = true;
            content = content.substring(frontMatterMatch[0].length);
            renderFrontMatter(yamlStr, frontMatterEl);
          }
        }
        if (!hasValidFrontMatter) {
          frontMatterEl.style.display = 'none';
        }

        // 2. Protect Code Blocks and LaTeX Math
        const codePlaceholders = [];
        // Stash fenced code blocks (```...``` or ~~~...~~~)
        content = content.replace(/(```[\s\S]*?```|~~~[\s\S]*?~~~)/g, function(match) {
          const id = '%%%CODE_BLOCK_' + codePlaceholders.length + '%%%';
          codePlaceholders.push({ id: id, raw: match });
          return id;
        });
        // Stash inline code (`...`)
        content = content.replace(/(`+)([\s\S]*?)\1/g, function(match) {
          const id = '%%%CODE_INLINE_' + codePlaceholders.length + '%%%';
          codePlaceholders.push({ id: id, raw: match });
          return id;
        });

        const mathPlaceholders = [];
        // Display math: $$ ... $$ or \[ ... \]
        content = content.replace(/\$\$([\s\S]*?)\$\$/g, function(match, math) {
          const id = '%%%KATEX_DISPLAY_' + mathPlaceholders.length + '%%%';
          mathPlaceholders.push({ id: id, math: math.trim(), display: true });
          return id;
        });
        content = content.replace(/\\\[([\s\S]*?)\\\]/g, function(match, math) {
          const id = '%%%KATEX_DISPLAY_' + mathPlaceholders.length + '%%%';
          mathPlaceholders.push({ id: id, math: math.trim(), display: true });
          return id;
        });
        // Inline math: $ ... $ (cannot span newlines or contain unescaped $) or \( ... \)
        content = content.replace(/(^|[^\$])\$([^\s\$\n](?:[^\$\n]*?[^\s\$\n])?)\$(?!\d|\$)/g, function(match, prefix, math) {
          const id = '%%%KATEX_INLINE_' + mathPlaceholders.length + '%%%';
          mathPlaceholders.push({ id: id, math: math.trim(), display: false });
          return prefix + id;
        });
        content = content.replace(/\\\(([\s\S]*?)\\\)/g, function(match, math) {
          const id = '%%%KATEX_INLINE_' + mathPlaceholders.length + '%%%';
          mathPlaceholders.push({ id: id, math: math.trim(), display: false });
          return id;
        });

        // Restore stashed code blocks before Marked parsing
        for (let i = 0; i < codePlaceholders.length; i++) {
          content = content.split(codePlaceholders[i].id).join(codePlaceholders[i].raw);
        }

        // 3. Configure Marked.js 15 token-based Renderer
        const renderer = new marked.Renderer();

        // Custom Code & Mermaid Renderer (Marked 15 token API)
        renderer.code = function(token, legacyLang) {
          let code, lang;
          if (typeof token === 'object' && token !== null) {
            code = token.text || '';
            lang = token.lang || '';
          } else {
            code = token || '';
            lang = legacyLang || '';
          }

          const safeLang = (lang || '').trim().toLowerCase();
          if (safeLang === 'mermaid') {
            const encoded = encodeURIComponent(code);
            return '<div class="mermaid-container">' +
                     '<div class="mermaid" data-source="' + encoded + '">' +
                       '<div class="mermaid-diagram-box mermaid-pending">' +
                         '<span class="mermaid-spinner"></span> Rendering diagram...' +
                       '</div>' +
                     '</div>' +
                     '<div class="mermaid-actions">' +
                       '<button type="button" class="mermaid-copy-btn" data-code="' + encoded + '">Copy Diagram</button>' +
                     '</div>' +
                   '</div>';
          }

          let highlighted = '';
          let displayLang = safeLang || 'text';
          if (typeof hljs !== 'undefined' && safeLang && hljs.getLanguage(safeLang)) {
            try {
              highlighted = hljs.highlight(code, { language: safeLang, ignoreIllegals: true }).value;
            } catch (e) {
              highlighted = escapeHtml(code);
            }
          } else if (typeof hljs !== 'undefined' && !safeLang) {
            try {
              const autoRes = hljs.highlightAuto(code);
              highlighted = autoRes.value;
              displayLang = autoRes.language || 'text';
            } catch (e) {
              highlighted = escapeHtml(code);
            }
          } else {
            highlighted = escapeHtml(code);
          }

          const encodedCode = encodeURIComponent(code);
          return '<div class="code-block-wrapper">' +
                   '<div class="code-block-header">' +
                     '<span>' + escapeHtml(displayLang.toUpperCase()) + '</span>' +
                     '<button type="button" class="code-copy-btn" data-code="' + encodedCode + '">Copy</button>' +
                   '</div>' +
                   '<pre><code class="hljs ' + (safeLang ? 'language-' + safeLang : '') + '">' + highlighted + '</code></pre>' +
                 '</div>';
        };

        // Custom Table Renderer (wraps in responsive scroll container)
        renderer.table = function(token) {
          let tableHtml = '';
          if (typeof token === 'object' && token !== null) {
            tableHtml = marked.Renderer.prototype.table.call(this, token);
          } else {
            const header = token || '';
            const body = arguments[1] || '';
            tableHtml = '<table><thead>' + header + '</thead><tbody>' + body + '</tbody></table>';
          }
          return '<div class="table-wrapper">' + tableHtml + '</div>';
        };

        // Custom Heading Renderer (Marked 15 token API + stable slug + TOC)
        renderer.heading = function(token, legacyLevel) {
          let text, level, htmlContent;
          if (typeof token === 'object' && token !== null) {
            text = token.text || '';
            level = token.depth || 1;
            htmlContent = this.parser ? this.parser.parseInline(token.tokens) : (token.text || '');
          } else {
            text = token || '';
            level = legacyLevel || 1;
            htmlContent = text;
          }
          // Restore or clean math placeholders in TOC title
          let cleanText = extractPlainText(text);
          cleanText = cleanText.replace(/%%%KATEX_(?:DISPLAY|INLINE)_(\d+)%%%/g, function(m, idx) {
            const item = mathPlaceholders[parseInt(idx, 10)];
            return item ? item.math : '';
          });
          const slug = 'heading-' + currentToc.length + '-' + cleanText.toLowerCase().replace(/[^\w\u4e00-\u9fa5]+/g, '-').replace(/^-+|-+$/g, '');
          if (level >= 1 && level <= 4) {
            currentToc.push({ id: slug, title: cleanText, level: level });
          }
          return '<h' + level + ' id="' + slug + '">' + htmlContent + '</h' + level + '>\n';
        };

        // Custom Image Renderer (Marked 15 token API + relative asset resolution)
        renderer.image = function(token, legacyTitle, legacyText) {
          let href, title, text;
          if (typeof token === 'object' && token !== null) {
            href = token.href || '';
            title = token.title || '';
            text = token.text || '';
          } else {
            href = token || '';
            title = legacyTitle || '';
            text = legacyText || '';
          }
          let resolvedHref = href;
          if (href && !href.startsWith('http://') && !href.startsWith('https://') && !href.startsWith('data:')) {
            if (baseUri) {
              resolvedHref = '/__vf_resource__?path=' + encodeURIComponent(href) + '&base=' + encodeURIComponent(baseUri);
            }
          }
          if (!isSafeUrl(resolvedHref, true)) {
            resolvedHref = '';
          }
          const titleAttr = title ? ' title="' + escapeHtml(title) + '"' : '';
          return '<img src="' + escapeHtml(resolvedHref) + '" alt="' + escapeHtml(text || '') + '"' + titleAttr + ' loading="lazy" style="max-width: 100%; height: auto; border-radius: 6px;">';
        };

        // Custom Link Renderer (Marked 15 token API + security sandbox)
        renderer.link = function(token, legacyTitle, legacyText) {
          let href, title, content;
          if (typeof token === 'object' && token !== null) {
            href = token.href || '';
            title = token.title || '';
            content = this.parser ? this.parser.parseInline(token.tokens) : (token.text || '');
          } else {
            href = token || '';
            title = legacyTitle || '';
            content = legacyText || '';
          }
          const safeHref = isSafeUrl(href, false) ? href : '#';
          const titleAttr = title ? ' title="' + escapeHtml(title) + '"' : '';
          return '<a href="' + escapeHtml(safeHref) + '"' + titleAttr + ' target="_blank" rel="noopener noreferrer">' + content + '</a>';
        };

        // 4. Parse Markdown and sanitize decoded DOM allowlist BEFORE restoring trusted offline KaTeX math.
        const rawHtml = marked.parse(content, {
          renderer: renderer,
          gfm: true,
          breaks: true,
          pedantic: false
        });
        let html = sanitizeHtml(rawHtml);

        // 5. Restore Math with KaTeX (trust=false prevents \href{javascript:...} and \htmlData injection)
        for (let i = 0; i < mathPlaceholders.length; i++) {
          const item = mathPlaceholders[i];
          let renderedMath = '';
          if (typeof katex !== 'undefined') {
            try {
              let cleanMath = item.math;
              if (cleanMath.includes('₹')) {
                cleanMath = cleanMath.replace(/₹/g, '\\text{₹}');
              }
              renderedMath = katex.renderToString(cleanMath, {
                displayMode: item.display,
                throwOnError: false,
                strict: false,
                trust: false
              });
            } catch (e) {
              renderedMath = '<span class="katex-error">' + escapeHtml(item.math) + '</span>';
            }
          } else {
            renderedMath = escapeHtml(item.math);
          }
          html = html.split(item.id).join(renderedMath);
        }

        bodyEl.innerHTML = html;

        // Resolve relative paths in raw HTML <img> tags if baseUri is provided
        if (baseUri) {
          const rawImgs = bodyEl.querySelectorAll('img');
          for (let idx = 0; idx < rawImgs.length; idx++) {
            const img = rawImgs[idx];
            const rawSrc = img.getAttribute('src');
            if (rawSrc && !rawSrc.startsWith('http://') && !rawSrc.startsWith('https://') && !rawSrc.startsWith('data:') && !rawSrc.startsWith('/__vf_resource__')) {
              img.src = '/__vf_resource__?path=' + encodeURIComponent(rawSrc) + '&base=' + encodeURIComponent(baseUri);
            }
          }
        }

        // 6. Notify TOC to Kotlin immediately
        if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onTableOfContents === 'function') {
          window.VeilFrameBridge.onTableOfContents(renderId, JSON.stringify(currentToc));
        }

        // 7. Check for Mermaid Diagrams
        const hasMermaid = document.querySelectorAll('.mermaid').length > 0;
        if (hasMermaid) {
          renderMermaidDiagrams(renderId);
        } else {
          // No Mermaid: document is fully rendered immediately
          requestAnimationFrame(function() {
            if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderFinished === 'function') {
              window.VeilFrameBridge.onRenderFinished(renderId);
            }
          });
        }

      } catch (renderErr) {
        console.error('[MARKDOWN] Render error:', renderErr);
        if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderError === 'function') {
          window.VeilFrameBridge.onRenderError(renderId, 'RENDERING', renderErr.message || String(renderErr));
        }
      }
    },

    setTheme: function(theme, beforeRender = false) {
      isDarkMode = (theme === 'dark');
      document.body.className = document.body.className.replace(/theme-(dark|light)/g, '').trim();
      document.body.classList.add(isDarkMode ? 'theme-dark' : 'theme-light');

      const hljsTheme = document.getElementById('hljs-theme');
      if (hljsTheme) {
        hljsTheme.href = isDarkMode ? 'lib/highlightjs/github-dark.min.css' : 'lib/highlightjs/github.min.css';
      }

      if (typeof mermaid !== 'undefined' && isMermaidLoaded) {
        try {
          mermaid.initialize({
            startOnLoad: false,
            theme: isDarkMode ? 'dark' : 'default',
            securityLevel: 'strict',
            fontFamily: '-apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif'
          });
          if (!beforeRender) renderMermaidDiagrams(activeRenderId);
        } catch (e) {}
      }
    },

    setTextScale: function(scale) {
      const s = parseFloat(scale) || 1.0;
      document.documentElement.style.setProperty('--vf-body-size', (16 * s) + 'px');
      document.documentElement.style.setProperty('--vf-code-size', (14 * s) + 'px');
      document.documentElement.style.setProperty('--vf-heading-scale', s.toString());
    },

    setReadingWidth: function(mode) {
      document.body.className = document.body.className.replace(/width-(comfortable|full)/g, '').trim();
      document.body.classList.add(mode === 'full' ? 'width-full' : 'width-comfortable');
    },

    scrollToHeading: function(id) {
      const el = document.getElementById(id);
      if (el) {
        el.scrollIntoView({ behavior: 'smooth', block: 'start' });
      }
    },

    getScrollY: function() {
      return window.scrollY || document.documentElement.scrollTop || 0;
    },

    setScrollY: function(y) {
      window.scrollTo({ top: parseInt(y, 10) || 0, behavior: 'auto' });
    },

    copyCode: function(text, btnElement) {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(function() {
          showCopySuccess(btnElement);
        }).catch(function() {
          fallbackCopy(text, btnElement);
        });
      } else {
        fallbackCopy(text, btnElement);
      }
    },

    getDiagnostics: function() {
      return JSON.stringify({
        ready: !!window.VeilFrameMarkdownReady,
        marked: typeof marked !== 'undefined',
        highlight: typeof hljs !== 'undefined',
        katex: typeof katex !== 'undefined',
        mermaid: typeof mermaid !== 'undefined',
        mermaidLoaded: !!isMermaidLoaded,
        mermaidLoading: !!isMermaidLoading
      });
    },

    // Search / Find in page
    find: function(query) {
      this.clearFind();
      if (!query || !query.trim()) return 0;

      const q = query.trim().toLowerCase();
      const bodyEl = document.getElementById('markdown-body');
      highlightTextNodes(bodyEl, q);

      searchMatches = Array.from(document.querySelectorAll('mark.vf-search-highlight'));
      currentSearchIndex = -1;
      if (searchMatches.length > 0) {
        this.findNext();
      }
      return searchMatches.length;
    },

    findNext: function() {
      if (searchMatches.length === 0) return;
      if (currentSearchIndex >= 0 && currentSearchIndex < searchMatches.length) {
        searchMatches[currentSearchIndex].classList.remove('active');
      }
      currentSearchIndex = (currentSearchIndex + 1) % searchMatches.length;
      const target = searchMatches[currentSearchIndex];
      target.classList.add('active');
      target.scrollIntoView({ behavior: 'smooth', block: 'center' });
      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onSearchMatchChanged === 'function') {
        window.VeilFrameBridge.onSearchMatchChanged(currentSearchIndex + 1, searchMatches.length);
      }
    },

    findPrevious: function() {
      if (searchMatches.length === 0) return;
      if (currentSearchIndex >= 0 && currentSearchIndex < searchMatches.length) {
        searchMatches[currentSearchIndex].classList.remove('active');
      }
      currentSearchIndex = (currentSearchIndex - 1 + searchMatches.length) % searchMatches.length;
      const target = searchMatches[currentSearchIndex];
      target.classList.add('active');
      target.scrollIntoView({ behavior: 'smooth', block: 'center' });
      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onSearchMatchChanged === 'function') {
        window.VeilFrameBridge.onSearchMatchChanged(currentSearchIndex + 1, searchMatches.length);
      }
    },

    clearFind: function() {
      searchMatches = [];
      currentSearchIndex = -1;
      const marks = document.querySelectorAll('mark.vf-search-highlight');
      marks.forEach(function(m) {
        const parent = m.parentNode;
        parent.replaceChild(document.createTextNode(m.textContent), m);
        parent.normalize();
      });
      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onSearchMatchChanged === 'function') {
        window.VeilFrameBridge.onSearchMatchChanged(0, 0);
      }
    }
  };

  // Asynchronous non-blocking Mermaid loader with callback queue (no interval leak)
  let mermaidCallbacks = [];
  let mermaidLoadError = null;

  function loadMermaidAsync(renderId, callback) {
    if (typeof mermaid !== 'undefined' && isMermaidLoaded) {
      callback(null);
      return;
    }
    if (mermaidLoadError) {
      callback(mermaidLoadError);
      return;
    }
    mermaidCallbacks.push(callback);
    if (isMermaidLoading) {
      return;
    }
    isMermaidLoading = true;
    if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onStageChanged === 'function') {
      window.VeilFrameBridge.onStageChanged(renderId, 'MERMAID_LOADING');
    }

    const script = document.createElement('script');
    script.src = 'lib/mermaid/mermaid.min.js';
    script.onload = function() {
      isMermaidLoaded = true;
      isMermaidLoading = false;
      mermaidLoadError = null;
      try {
        mermaid.initialize({
          startOnLoad: false,
          theme: isDarkMode ? 'dark' : 'default',
          securityLevel: 'strict',
          fontFamily: '-apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif'
        });
      } catch (e) {
        console.warn('[MARKDOWN] Mermaid init error:', e);
      }
      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onStageChanged === 'function') {
        window.VeilFrameBridge.onStageChanged(renderId, 'MERMAID_RENDERING');
      }
      const cbs = mermaidCallbacks.slice();
      mermaidCallbacks = [];
      cbs.forEach(function(cb) { cb(null); });
    };
    script.onerror = function(err) {
      isMermaidLoading = false;
      mermaidLoadError = new Error('Failed to load local mermaid asset');
      console.error('[MARKDOWN] Failed to load local mermaid asset:', err);
      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderError === 'function') {
        window.VeilFrameBridge.onRenderError(renderId, 'MERMAID_LOADING', 'Failed to load local mermaid asset');
      }
      const cbs = mermaidCallbacks.slice();
      mermaidCallbacks = [];
      cbs.forEach(function(cb) { cb(mermaidLoadError); });
    };
    document.head.appendChild(script);
  }

  function renderMermaidDiagrams(renderId) {
    const containers = document.querySelectorAll('.mermaid');
    if (containers.length === 0) {
      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderFinished === 'function') {
        window.VeilFrameBridge.onRenderFinished(renderId);
      }
      return;
    }

    loadMermaidAsync(renderId, function(err) {
      if (renderId !== activeRenderId) return;
      if (err) {
        containers.forEach(function(el) {
          const source = el.getAttribute('data-source') ? decodeURIComponent(el.getAttribute('data-source')) : el.textContent;
          el.innerHTML = '<div class="mermaid-error">' +
                           '<div class="mermaid-error-title"><svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" style="vertical-align:text-bottom;margin-right:6px"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z"/></svg>Mermaid library could not be loaded offline</div>' +
                           '<details class="mermaid-source-details"><summary>Show source</summary><pre>' + escapeHtml(source) + '</pre></details>' +
                         '</div>';
        });
        if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderFinished === 'function') {
          window.VeilFrameBridge.onRenderFinished(renderId);
        }
        return;
      }

      if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onStageChanged === 'function') {
        window.VeilFrameBridge.onStageChanged(renderId, 'MERMAID_RENDERING');
      }

      const promises = [];
      containers.forEach(function(el, idx) {
        const source = el.getAttribute('data-source') ? decodeURIComponent(el.getAttribute('data-source')) : el.textContent;
        const uniqueId = 'mermaid-svg-' + idx + '-' + Date.now();
        const p = mermaid.render(uniqueId, source).then(function(res) {
          el.innerHTML = '<div class="mermaid-diagram-box">' + sanitizeSvgFragment(res.svg) + '</div>';
        }).catch(function(err) {
          el.innerHTML = '<div class="mermaid-error">' +
                           '<div class="mermaid-error-title"><svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" style="vertical-align:text-bottom;margin-right:6px"><path d="M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-2h2v2zm0-4h-2V7h2v6z"/></svg>Mermaid rendering error</div>' +
                           '<details class="mermaid-source-details"><summary>Show source</summary><pre>' + escapeHtml(source) + '</pre></details>' +
                         '</div>';
        });
        promises.push(p);
      });

      Promise.allSettled(promises).then(function() {
        if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onRenderFinished === 'function') {
          window.VeilFrameBridge.onRenderFinished(renderId);
        }
      });
    });
  }

  function renderFrontMatter(yamlStr, container) {
    try {
      const lines = yamlStr.split(/\r?\n/);
      const items = [];
      let title = '';
      lines.forEach(function(line) {
        const colonIdx = line.indexOf(':');
        if (colonIdx > 0) {
          const key = line.substring(0, colonIdx).trim();
          const val = line.substring(colonIdx + 1).trim().replace(/^["']|["']$/g, '');
          if (key.toLowerCase() === 'title' && !title) {
            title = val;
          } else if (key && val) {
            items.push({ key: key, val: val });
          }
        }
      });

      if (!title && items.length === 0) {
        container.style.display = 'none';
        return;
      }

      let html = '';
      if (title) {
        html += '<div class="front-matter-title">' + escapeHtml(title) + '</div>';
      }
      if (items.length > 0) {
        html += '<div class="front-matter-grid">';
        items.forEach(function(it) {
          html += '<div class="front-matter-item">' +
                    '<span class="front-matter-key">' + escapeHtml(it.key) + '</span>' +
                    '<span class="front-matter-val">' + escapeHtml(it.val) + '</span>' +
                  '</div>';
        });
        html += '</div>';
      }
      container.innerHTML = html;
      container.style.display = 'block';
    } catch (e) {
      container.style.display = 'none';
    }
  }

  function showCopySuccess(btn) {
    if (!btn) return;
    const oldText = btn.textContent;
    btn.textContent = 'Copied ✓';
    btn.classList.add('copied');
    setTimeout(function() {
      btn.textContent = oldText;
      btn.classList.remove('copied');
    }, 1500);
  }

  function fallbackCopy(text, btn) {
    try {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      document.body.appendChild(ta);
      ta.select();
      document.execCommand('copy');
      document.body.removeChild(ta);
      showCopySuccess(btn);
    } catch (e) {}
  }

  function highlightTextNodes(rootNode, query) {
    if (!rootNode || !query) return;
    const walker = document.createTreeWalker(
      rootNode,
      NodeFilter.SHOW_TEXT,
      {
        acceptNode: function(node) {
          let parent = node.parentElement;
          while (parent && parent !== rootNode) {
            const tag = parent.tagName.toLowerCase();
            if (tag === 'script' || tag === 'style' || tag === 'mark' || tag === 'textarea' ||
                tag === 'svg' || tag === 'math' ||
                parent.classList.contains('katex') || parent.classList.contains('mermaid')) {
              return NodeFilter.FILTER_REJECT;
            }
            parent = parent.parentElement;
          }
          return NodeFilter.FILTER_ACCEPT;
        }
      }
    );

    const textNodes = [];
    while (walker.nextNode()) {
      textNodes.push(walker.currentNode);
    }

    const qLen = query.length;
    textNodes.forEach(function(node) {
      let current = node;
      while (current && current.nodeValue) {
        const val = current.nodeValue;
        const pos = val.toLowerCase().indexOf(query);
        if (pos < 0) break;

        const mark = document.createElement('mark');
        mark.className = 'vf-search-highlight';
        mark.appendChild(document.createTextNode(val.substring(pos, pos + qLen)));

        const after = current.splitText(pos);
        after.nodeValue = after.nodeValue.substring(qLen);
        after.parentNode.insertBefore(mark, after);
        current = after;
      }
    });
  }

  function extractPlainText(htmlOrText) {
    if (!htmlOrText) return '';
    try {
      const parser = new DOMParser();
      const doc = parser.parseFromString(htmlOrText, 'text/html');
      const dangerousTags = doc.querySelectorAll('script, style, noscript');
      for (let i = 0; i < dangerousTags.length; i++) {
        dangerousTags[i].remove();
      }
      return (doc.body.textContent || '').trim();
    } catch (e) {
      return '';
    }
  }

  function escapeHtml(str) {
    if (!str) return '';
    return str.replace(/&/g, '&amp;')
              .replace(/</g, '&lt;')
              .replace(/>/g, '&gt;')
              .replace(/"/g, '&quot;')
              .replace(/'/g, '&#039;');
  }

  function isSafeUrl(rawUrl, allowRasterDataImage) {
    if (typeof rawUrl !== 'string') return false;
    const normalized = rawUrl.replace(/[\u0000-\u0020\u007f]+/g, '').trim();
    if (!normalized) return false;
    const lower = normalized.toLowerCase();
    if (lower.startsWith('#')) return true;
    if (lower.startsWith('/__vf_resource__?')) return allowRasterDataImage;
    if (lower.startsWith('data:')) {
      return allowRasterDataImage && /^data:image\/(png|jpe?g|gif|webp|bmp|avif);base64,/i.test(normalized);
    }
    const colonIdx = lower.indexOf(':');
    if (colonIdx < 0) {
      return !lower.startsWith('//');
    }
    const scheme = lower.substring(0, colonIdx);
    return scheme === 'http' || scheme === 'https' || scheme === 'mailto';
  }

  function sanitizeSvgFragment(rawSvg) {
    if (!rawSvg) return '';
    try {
      const parser = new DOMParser();
      const doc = parser.parseFromString(rawSvg, 'image/svg+xml');
      const root = doc.documentElement;
      if (!root || root.tagName.toLowerCase() !== 'svg') return '';
      const forbiddenSvg = doc.querySelectorAll('script, iframe, object, embed, foreignObject');
      forbiddenSvg.forEach(function(n) { n.remove(); });
      const nodes = doc.querySelectorAll('*');
      nodes.forEach(function(el) {
        Array.from(el.attributes).forEach(function(attr) {
          const n = attr.name.toLowerCase();
          if (n.startsWith('on') || n === 'href' || n === 'xlink:href') {
            if (n.startsWith('on') || !isSafeUrl(attr.value, false)) {
              el.removeAttribute(attr.name);
            }
          }
        });
      });
      return new XMLSerializer().serializeToString(root);
    } catch (e) {
      return '';
    }
  }

  function sanitizeHtml(rawHtml) {
    if (!rawHtml) return '';
    try {
      const parser = new DOMParser();
      const doc = parser.parseFromString(rawHtml, 'text/html');

      const dropWithChildren = new Set([
        'SCRIPT', 'IFRAME', 'OBJECT', 'EMBED', 'FORM', 'STYLE', 'SVG', 'MATH',
        'TEMPLATE', 'TEXTAREA', 'TITLE', 'NOSCRIPT', 'AUDIO', 'VIDEO', 'SOURCE',
        'BASE', 'META', 'LINK', 'FRAME', 'FRAMESET', 'APPLET', 'MARQUEE'
      ]);

      const allowedTags = new Set([
        'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'P', 'BR', 'HR', 'BLOCKQUOTE',
        'PRE', 'CODE', 'UL', 'OL', 'LI', 'DL', 'DT', 'DD', 'TABLE', 'THEAD',
        'TBODY', 'TFOOT', 'TR', 'TH', 'TD', 'DIV', 'SPAN', 'A', 'IMG', 'STRONG',
        'B', 'EM', 'I', 'U', 'S', 'DEL', 'INS', 'SUB', 'SUP', 'KBD', 'MARK',
        'ABBR', 'SMALL', 'DETAILS', 'SUMMARY', 'BUTTON', 'INPUT', 'CAPTION',
        'COLGROUP', 'COL', 'SECTION', 'ARTICLE', 'HEADER', 'FOOTER'
      ]);

      const globalAllowedAttrs = new Set([
        'id', 'class', 'title', 'alt', 'colspan', 'rowspan', 'align', 'loading',
        'start', 'open', 'type', 'data-source', 'data-code', 'aria-label'
      ]);

      const allElements = Array.from(doc.body.querySelectorAll('*'));
      for (let i = 0; i < allElements.length; i++) {
        const el = allElements[i];
        if (!el.parentNode) continue;
        const tag = el.tagName.toUpperCase();

        if (dropWithChildren.has(tag)) {
          el.remove();
          continue;
        }

        if (tag === 'INPUT') {
          if ((el.getAttribute('type') || '').toLowerCase() === 'checkbox') {
            el.setAttribute('type', 'checkbox');
            el.setAttribute('disabled', 'disabled');
          } else {
            el.remove();
            continue;
          }
        }

        if (!allowedTags.has(tag)) {
          el.remove();
          continue;
        }

        const attrs = Array.from(el.attributes);
        for (let j = 0; j < attrs.length; j++) {
          const attr = attrs[j];
          const name = attr.name.toLowerCase();
          const value = attr.value || '';

          if (name === 'href') {
            if (tag !== 'A' || !isSafeUrl(value, false)) {
              el.removeAttribute(attr.name);
            }
            continue;
          }
          if (name === 'src') {
            if (tag !== 'IMG' || !isSafeUrl(value, true)) {
              el.removeAttribute(attr.name);
            }
            continue;
          }
          if (name === 'target') {
            if (tag === 'A' && value === '_blank') continue;
            el.removeAttribute(attr.name);
            continue;
          }
          if (name === 'rel') {
            if (tag === 'A') el.setAttribute('rel', 'noopener noreferrer');
            else el.removeAttribute(attr.name);
            continue;
          }
          if (name === 'disabled' && tag === 'INPUT') continue;
          if (name === 'checked' && tag === 'INPUT') continue;
          if (name === 'style' && tag === 'IMG' && value.toLowerCase() === 'max-width: 100%; height: auto; border-radius: 6px;') continue;

          if (!globalAllowedAttrs.has(name)) {
            el.removeAttribute(attr.name);
          }
        }
      }

      return doc.body.innerHTML;
    } catch (e) {
      console.error('[MARKDOWN] Sanitization error, falling back to escaped HTML:', e);
      return escapeHtml(rawHtml);
    }
  }

  // Delegated click listener for Copy Code and Copy Diagram buttons
  document.addEventListener('click', function(e) {
    const btn = e.target.closest('.code-copy-btn, .mermaid-copy-btn');
    if (btn && btn.hasAttribute('data-code')) {
      const code = decodeURIComponent(btn.getAttribute('data-code') || '');
      window.VeilFrameMarkdown.copyCode(code, btn);
    }
  });

  // Signal renderer readiness immediately
  window.VeilFrameMarkdownReady = true;
  if (window.VeilFrameBridge && typeof window.VeilFrameBridge.onViewerReady === 'function') {
    window.VeilFrameBridge.onViewerReady();
  }

})();
