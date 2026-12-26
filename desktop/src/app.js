/* eBook Lite Desktop — Library, Reader (1-page / 2-page spread / scroll), TTS & Drive Sync */
(function () {
  const I18n = window.EBookI18n;
  const Parsers = window.EBookParsers;
  const Store = window.EBookStorage;
  const Sync = window.EBookSync;
  const Tts = window.EBookTts;

  const THEMES = {
    light: { bg: '#FFFFFF', text: '#1F2329' },
    sepia: { bg: '#F4ECD8', text: '#433422' },
    gray: { bg: '#E6E7EB', text: '#26292E' },
    dark: { bg: '#16181D', text: '#D6DAE2' }
  };
  const FONTS = {
    serif: "Georgia, 'Noto Serif', 'Times New Roman', serif",
    sans: "'Segoe UI', Roboto, Arial, sans-serif",
    mono: "'Cascadia Code', Consolas, monospace"
  };
  const FMT_COLORS = { EPUB: '#2563EB', MOBI: '#7C3AED', PRC: '#D97706', PDF: '#DC2626', TXT: '#0D9488' };
  const COVER_GRADS = [
    'linear-gradient(135deg,#ff5f6d,#ffc371)', 'linear-gradient(135deg,#36d1dc,#5b86e5)',
    'linear-gradient(135deg,#8e2de2,#4a00e0)', 'linear-gradient(135deg,#11998e,#38ef7d)',
    'linear-gradient(135deg,#f2994a,#f2c94c)', 'linear-gradient(135deg,#ec008c,#fc6767)'
  ];

  const $ = (id) => document.getElementById(id);
  let prefs = Store.loadPrefs();
  let books = Store.loadBooks();
  let activeTab = 'books';
  let activeShelf = null;
  let searchQuery = '';
  let sortMode = 'recent';

  let currentBook = null;
  let currentDoc = null;
  let currentChapter = 0;
  let currentPage = 0;
  let totalPages = 1;
  let colStride = 400;
  let currentPdfUrl = null;
  let sessionStartMs = 0;

  function toast(msg) {
    const el = $('toast');
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toast._t);
    toast._t = setTimeout(() => el.classList.add('hidden'), 2400);
  }

  function applyI18n() {
    document.querySelectorAll('[data-i18n]').forEach((el) => { el.textContent = I18n.t(el.dataset.i18n); });
    document.querySelectorAll('[data-i18n-placeholder]').forEach((el) => { el.placeholder = I18n.t(el.dataset.i18nPlaceholder); });
    const sortSel = $('sortSelect');
    sortSel.innerHTML = `
      <option value="recent">${I18n.t('sortRecent')}</option>
      <option value="added">${I18n.t('sortAdded')}</option>
      <option value="title">${I18n.t('sortTitle')}</option>
      <option value="progress">${I18n.t('sortProgress')}</option>
    `;
    sortSel.value = sortMode;
    renderLibrary();
  }

  function hashCode(s) {
    let h = 0;
    for (let i = 0; i < s.length; i++) h = ((h << 5) - h + s.charCodeAt(i)) | 0;
    return Math.abs(h);
  }

  function fillCover(el, book) {
    el.innerHTML = '';
    if (book.coverDataUrl) {
      const img = document.createElement('img');
      img.src = book.coverDataUrl;
      el.appendChild(img);
    } else {
      el.style.background = COVER_GRADS[hashCode(book.title) % COVER_GRADS.length];
      el.textContent = book.title.slice(0, 20);
    }
    const badge = document.createElement('span');
    badge.className = 'fmt-badge';
    badge.style.background = FMT_COLORS[book.format] || '#4B5563';
    badge.textContent = book.format;
    el.appendChild(badge);
  }

  function renderLibrary() {
    books = Store.loadBooks();
    $('chkHideFinished').checked = prefs.hideFinished;
    $('booksContainer').className = prefs.viewMode === 'list' ? 'books-list' : 'books-grid';
    $('btnViewToggle').textContent = prefs.viewMode === 'list' ? '▦' : '☰';

    const recent = books.filter((b) => !b.isFinished).sort((a, b) => (b.lastReadAt || b.addedAt) - (a.lastReadAt || a.addedAt))[0] || books[0];
    if (recent && activeTab === 'books' && !activeShelf && !searchQuery) {
      $('recentCard').classList.remove('hidden');
      fillCover($('recentCover'), recent);
      $('recentTitle').textContent = recent.title;
      $('recentAuthor').textContent = recent.author;
      $('recentBar').style.width = `${recent.overallProgress || 0}%`;
      $('recentPercent').textContent = `${recent.overallProgress || 0}% · ${recent.format}`;
      $('btnRecentContinue').onclick = () => openBook(recent);
    } else {
      $('recentCard').classList.add('hidden');
    }

    if (activeShelf && activeTab === 'books') {
      $('filterBanner').classList.remove('hidden');
      $('filterBannerText').textContent = activeShelf.label;
    } else {
      $('filterBanner').classList.add('hidden');
    }

    if (activeTab === 'books') {
      $('shelvesContainer').classList.add('hidden');
      let list = books.slice();
      if (activeShelf) {
        if (activeShelf.key === 'READING') list = list.filter((b) => !b.isFinished && (b.overallProgress || 0) > 0);
        else if (activeShelf.key === 'UNREAD') list = list.filter((b) => !b.isFinished && (b.overallProgress || 0) === 0);
        else if (activeShelf.key === 'FINISHED') list = list.filter((b) => b.isFinished);
        else if (activeShelf.key.startsWith('FMT:')) list = list.filter((b) => b.format === activeShelf.key.slice(4));
        else if (activeShelf.key.startsWith('CUSTOM:')) list = list.filter((b) => b.shelfName === activeShelf.key.slice(7));
      } else if (prefs.hideFinished && !searchQuery) {
        list = list.filter((b) => !b.isFinished);
      }
      if (searchQuery) {
        const q = searchQuery.toLowerCase();
        list = list.filter((b) => b.title.toLowerCase().includes(q) || (b.author || '').toLowerCase().includes(q));
      }
      list.sort((a, b) => {
        if (sortMode === 'added') return (b.addedAt || 0) - (a.addedAt || 0);
        if (sortMode === 'title') return a.title.localeCompare(b.title);
        if (sortMode === 'progress') return (b.overallProgress || 0) - (a.overallProgress || 0);
        return (b.lastReadAt || b.addedAt || 0) - (a.lastReadAt || a.addedAt || 0);
      });

      const cont = $('booksContainer');
      cont.innerHTML = '';
      if (!list.length) {
        cont.classList.add('hidden');
        $('emptyState').classList.remove('hidden');
      } else {
        cont.classList.remove('hidden');
        $('emptyState').classList.add('hidden');
        list.forEach((b) => {
          const card = document.createElement('div');
          card.className = 'book-card';
          const cov = document.createElement('div');
          cov.className = 'cover-box';
          fillCover(cov, b);
          const info = document.createElement('div');
          info.className = 'book-info';
          info.innerHTML = `
            <div class="book-title"></div>
            <div class="book-sub"></div>
            <div class="progress-track"><div class="progress-fill" style="width:${b.overallProgress || 0}%"></div></div>
            <div class="book-foot"><span>${b.overallProgress || 0}%${b.isFinished ? ' ✓' : ''}</span><button class="menu-btn">⋮</button></div>
          `;
          info.querySelector('.book-title').textContent = b.title;
          info.querySelector('.book-sub').textContent = b.shelfName ? `${b.author} · ${b.shelfName}` : b.author;
          info.querySelector('.menu-btn').onclick = (e) => { e.stopPropagation(); showBookMenu(b); };
          card.onclick = () => openBook(b);
          card.append(cov, info);
          cont.appendChild(card);
        });
      }
    } else {
      $('booksContainer').classList.add('hidden');
      $('emptyState').classList.add('hidden');
      const sc = $('shelvesContainer');
      sc.classList.remove('hidden');
      sc.innerHTML = '';
      const rows = [
        { key: 'READING', label: I18n.t('shelfReading'), count: books.filter((b) => !b.isFinished && b.overallProgress > 0).length, color: '#FF3B5C' },
        { key: 'UNREAD', label: I18n.t('shelfUnread'), count: books.filter((b) => !b.isFinished && !b.overallProgress).length, color: '#6B7280' },
        { key: 'FINISHED', label: I18n.t('shelfFinished'), count: books.filter((b) => b.isFinished).length, color: '#059669' },
        ...['EPUB', 'MOBI', 'PRC', 'PDF', 'TXT'].map((f) => ({ key: `FMT:${f}`, label: f, count: books.filter((b) => b.format === f).length, color: FMT_COLORS[f] })),
        ...Store.loadShelves().map((s) => ({ key: `CUSTOM:${s}`, label: s, count: books.filter((b) => b.shelfName === s).length, color: '#EC4899' })),
        { key: 'ADD', label: I18n.t('newShelf'), count: 0, color: '#FF6B57' }
      ];
      rows.forEach((r) => {
        const el = document.createElement('div');
        el.className = 'shelf-card';
        el.innerHTML = `<div class="shelf-dot" style="background:${r.color}"></div><div class="shelf-meta"><div class="shelf-title"></div><div class="shelf-count">${r.key === 'ADD' ? '' : I18n.t('shelfCount', { n: r.count })}</div></div><span>›</span>`;
        el.querySelector('.shelf-title').textContent = r.label;
        el.onclick = () => {
          if (r.key === 'ADD') {
            const name = prompt(I18n.t('shelfPrompt'));
            if (name && name.trim()) { Store.saveShelves([...Store.loadShelves(), name.trim()]); renderLibrary(); }
          } else {
            activeShelf = r;
            activeTab = 'books';
            $('tabBooks').classList.add('active');
            $('tabShelves').classList.remove('active');
            renderLibrary();
          }
        };
        sc.appendChild(el);
      });
    }
  }

  function showBookMenu(book) {
    const choice = prompt(
      `${book.title}\n\n1: ${book.isFinished ? I18n.t('markUnread') : I18n.t('markRead')}\n2: ${I18n.t('resetProgress')}\n3: ${I18n.t('moveShelf')}\n4: ${I18n.t('editBook')}\n5: ${I18n.t('deleteBook')}`
    );
    const list = Store.loadBooks();
    const idx = list.findIndex((b) => b.id === book.id);
    if (idx < 0) return;
    if (choice === '1') { list[idx].isFinished = !list[idx].isFinished; if (list[idx].isFinished) list[idx].overallProgress = 100; Store.saveBooks(list); }
    else if (choice === '2') { Object.assign(list[idx], { currentChapter: 0, scrollFraction: 0, overallProgress: 0, isFinished: false, lastSnippet: '' }); Store.saveBooks(list); }
    else if (choice === '3') { const s = prompt(I18n.t('shelfPrompt'), list[idx].shelfName || ''); if (s !== null) { list[idx].shelfName = s.trim(); Store.saveBooks(list); if (s.trim()) Store.saveShelves([...Store.loadShelves(), s.trim()]); } }
    else if (choice === '4') { const t = prompt(I18n.t('editBook'), list[idx].title); if (t && t.trim()) { list[idx].title = t.trim(); Store.saveBooks(list); } }
    else if (choice === '5' && confirm(I18n.t('deleteConfirm', { title: book.title }))) {
      list.splice(idx, 1); Store.saveBooks(list); Store.deleteFile(book.id);
    }
    renderLibrary();
  }

  async function importFiles(fileList) {
    if (!fileList || !fileList.length) return;
    toast(I18n.t('importing'));
    const list = Store.loadBooks();
    for (const file of fileList) {
      const ext = (file.name.split('.').pop() || '').toLowerCase();
      if (!['epub', 'mobi', 'prc', 'pdf', 'txt'].includes(ext)) continue;
      const ab = await file.arrayBuffer();
      const id = (crypto.randomUUID ? crypto.randomUUID() : `b_${Date.now()}_${Math.random().toString(16).slice(2)}`);
      const fallback = file.name.replace(/\.[^.]+$/, '').replace(/_/g, ' ').trim();
      const doc = await Parsers.openBook(ab, ext.toUpperCase(), fallback);
      await Store.putFile(id, ab);
      list.unshift({
        id, title: doc.title || fallback, author: doc.author || 'Unknown',
        format: ext.toUpperCase(), coverDataUrl: doc.coverDataUrl || null,
        fileSize: ab.byteLength, chapterCount: doc.chapterCount || 1,
        currentChapter: 0, scrollFraction: 0, overallProgress: 0,
        isFinished: false, shelfName: '', totalReadingSeconds: 0, lastSnippet: '',
        addedAt: Date.now(), lastReadAt: 0
      });
    }
    Store.saveBooks(list);
    renderLibrary();
  }

  function applyReaderThemeVars() {
    const t = THEMES[prefs.theme] || THEMES.sepia;
    const r = document.documentElement.style;
    r.setProperty('--reader-bg', t.bg);
    r.setProperty('--reader-text', t.text);
    r.setProperty('--reader-font', FONTS[prefs.font] || FONTS.serif);
    r.setProperty('--reader-size', `${prefs.fontSize}px`);
    r.setProperty('--reader-lh', String(prefs.lineHeight));
    r.setProperty('--reader-margin', `${prefs.margin}px`);
    const wrap = $('ebookWrap');
    wrap.style.textAlign = prefs.justify ? 'justify' : 'left';
  }

  function measureAndPosition(startFrac, anchorId, animate) {
    const vp = $('ebookViewport');
    const wrap = $('ebookWrap');
    if (prefs.pageMode === 'scroll') {
      vp.classList.add('scroll-mode');
      wrap.style.columnCount = '';
      wrap.style.columnWidth = '';
      wrap.style.width = '';
      wrap.style.transform = 'none';
      if (anchorId) {
        const el = wrap.querySelector(`#${CSS.escape(anchorId)}, [name="${anchorId}"]`);
        if (el) { el.scrollIntoView({ block: 'start' }); return; }
      }
      const maxS = Math.max(0, vp.scrollHeight - vp.clientHeight);
      vp.scrollTop = Math.round((startFrac || 0) * maxS);
      return;
    }

    vp.classList.remove('scroll-mode');
    const innerW = Math.max(200, vp.clientWidth - prefs.margin * 2);
    const isSpread = prefs.pageMode === 'spread' && innerW >= 680;
    const gap = Math.max(24, prefs.margin * 1.5);
    const colW = isSpread ? Math.floor((innerW - gap) / 2) : innerW;
    colStride = isSpread ? (innerW + gap) : (colW + gap);
    wrap.style.columnWidth = `${colW}px`;
    wrap.style.columnGap = `${gap}px`;
    wrap.style.width = `${innerW}px`;

    const sw = wrap.scrollWidth;
    totalPages = Math.max(1, Math.round((sw + gap) / colStride));
    if (anchorId) {
      const el = wrap.querySelector(`#${CSS.escape(anchorId)}, [name="${anchorId}"]`);
      if (el) {
        const offset = el.getBoundingClientRect().left - wrap.getBoundingClientRect().left;
        currentPage = Math.min(totalPages - 1, Math.max(0, Math.floor((offset + 4) / colStride)));
      }
    } else {
      currentPage = Math.min(totalPages - 1, Math.max(0, Math.round((startFrac || 0) * (totalPages - 1))));
    }
    wrap.style.transition = animate ? 'transform 220ms cubic-bezier(0.22, 1, 0.36, 1)' : 'none';
    wrap.style.transform = `translateX(${-currentPage * colStride}px)`;
  }

  function updateReaderStatus() {
    if (!currentDoc || !currentBook) return;
    const frac = prefs.pageMode === 'scroll'
      ? Math.min(1, Math.max(0, $('ebookViewport').scrollTop / Math.max(1, $('ebookViewport').scrollHeight - $('ebookViewport').clientHeight)))
      : (totalPages > 1 ? currentPage / (totalPages - 1) : 0);
    const pct = Math.round(((currentChapter + frac) / Math.max(1, currentDoc.chapterCount)) * 100);
    $('readerStatus').textContent = `${currentChapter + 1}/${currentDoc.chapterCount} · ${pct}%`;
    $('chapterSlider').value = currentChapter;
    const marked = Store.loadBookmarks(currentBook.id).some((bm) => bm.chapterIndex === currentChapter && Math.abs(bm.scrollFraction - frac) < 0.08);
    $('btnReaderBookmark').textContent = marked ? '★' : '☆';
  }

  function saveCurrentProgress() {
    if (!currentBook || !currentDoc || currentBook.format === 'PDF') return;
    const vp = $('ebookViewport');
    const frac = prefs.pageMode === 'scroll'
      ? Math.min(1, Math.max(0, vp.scrollTop / Math.max(1, vp.scrollHeight - vp.clientHeight)))
      : (totalPages > 1 ? currentPage / (totalPages - 1) : 0);
    const list = Store.loadBooks();
    const idx = list.findIndex((b) => b.id === currentBook.id);
    if (idx < 0) return;
    const elapsed = sessionStartMs ? Math.max(0, Math.floor((Date.now() - sessionStartMs) / 1000)) : 0;
    sessionStartMs = Date.now();
    const pct = Math.min(100, Math.round(((currentChapter + frac) / Math.max(1, currentDoc.chapterCount)) * 100));
    list[idx] = {
      ...list[idx],
      currentChapter,
      scrollFraction: frac,
      overallProgress: pct,
      isFinished: list[idx].isFinished || pct >= 99,
      totalReadingSeconds: (list[idx].totalReadingSeconds || 0) + elapsed,
      lastReadAt: Date.now()
    };
    Store.saveBooks(list);
    currentBook = list[idx];
  }

  async function loadChapter(idx, startFrac, anchorId) {
    if (!currentDoc) return;
    currentChapter = Math.max(0, Math.min(currentDoc.chapterCount - 1, idx));
    $('ebookWrap').innerHTML = await currentDoc.getChapterHtml(currentChapter);
    // Route in-book HTML links inside EPUB
    $('ebookWrap').querySelectorAll('a[href]').forEach((a) => {
      a.onclick = (e) => {
        const href = a.getAttribute('href') || '';
        if (/^https?:\/\//i.test(href)) { e.preventDefault(); if (window.desktopAPI) window.desktopAPI.openExternal(href); return; }
        e.preventDefault();
        const [p, frag] = href.split('#');
        const target = p ? currentDoc.findChapterIndex(p) : currentChapter;
        if (target >= 0) loadChapter(target, 0, frag || null);
      };
    });
    measureAndPosition(startFrac || 0, anchorId || null, false);
    updateReaderStatus();
    saveCurrentProgress();
  }

  async function openBook(book) {
    try {
      const ab = await Store.getFile(book.id);
      if (!ab) { toast('File missing — try syncing from Google Drive'); return; }
      currentBook = book;
      currentDoc = await Parsers.openBook(ab, book.format, book.title);
      sessionStartMs = Date.now();

      $('libraryView').classList.remove('active');
      $('readerView').classList.add('active');
      $('readerBookTitle').textContent = book.title;
      $('chapterSlider').max = Math.max(0, currentDoc.chapterCount - 1);

      if (book.format === 'PDF') {
        if (currentPdfUrl) URL.revokeObjectURL(currentPdfUrl);
        currentPdfUrl = URL.createObjectURL(new Blob([ab], { type: 'application/pdf' }));
        $('pdfFrame').src = currentPdfUrl;
        $('pdfFrame').classList.remove('hidden');
        $('ebookViewport').classList.add('hidden');
      } else {
        $('pdfFrame').classList.add('hidden');
        $('ebookViewport').classList.remove('hidden');
        applyReaderThemeVars();
        await loadChapter(book.currentChapter || 0, book.scrollFraction || 0, null);
      }
    } catch (e) {
      toast(String(e.message || e));
    }
  }

  function closeReader() {
    Tts.stop();
    $('btnReaderTts').style.color = '';
    saveCurrentProgress();
    if (currentPdfUrl) { URL.revokeObjectURL(currentPdfUrl); currentPdfUrl = null; }
    $('readerView').classList.remove('active');
    $('libraryView').classList.add('active');
    renderLibrary();
  }

  function turnPage(delta) {
    if (Tts.isPlaying() && prefs.ttsStopOnTurn) { Tts.stop(); $('btnReaderTts').style.color = ''; }
    if (!currentDoc || currentBook.format === 'PDF') return;
    if (prefs.pageMode === 'scroll') {
      const vp = $('ebookViewport');
      vp.scrollBy(0, delta * Math.round(vp.clientHeight * 0.92));
      updateReaderStatus();
      return;
    }
    const next = currentPage + delta;
    if (next < 0) {
      if (currentChapter > 0) loadChapter(currentChapter - 1, 1);
    } else if (next >= totalPages) {
      if (currentChapter < currentDoc.chapterCount - 1) loadChapter(currentChapter + 1, 0);
      else toast(I18n.t('endOfBook'));
    } else {
      currentPage = next;
      const wrap = $('ebookWrap');
      wrap.style.transition = 'transform 220ms cubic-bezier(0.22, 1, 0.36, 1)';
      wrap.style.transform = `translateX(${-currentPage * colStride}px)`;
      updateReaderStatus();
    }
  }

  function toggleTts() {
    if (Tts.isPlaying()) {
      Tts.stop();
      $('btnReaderTts').style.color = '';
      return;
    }
    $('btnReaderTts').style.color = '#FF3B5C';
    Tts.start($('ebookWrap'), {
      rate: prefs.ttsRate,
      lang: prefs.ttsLang,
      voiceName: prefs.ttsVoice,
      isSpanVisible: (sp) => {
        const vp = $('ebookViewport').getBoundingClientRect();
        const r = sp.getBoundingClientRect();
        return r.right > vp.left + 8 && r.left < vp.right - 8 && r.bottom > vp.top + 8 && r.top < vp.bottom - 8;
      },
      onFocusSpan: (sp) => {
        if (prefs.pageMode === 'scroll') {
          sp.scrollIntoView({ behavior: 'smooth', block: 'center' });
        } else {
          const wrap = $('ebookWrap');
          const offset = sp.getBoundingClientRect().left - wrap.getBoundingClientRect().left;
          const p = Math.min(totalPages - 1, Math.max(0, Math.floor((offset + 4) / colStride)));
          if (p !== currentPage) {
            currentPage = p;
            wrap.style.transition = 'transform 220ms cubic-bezier(0.22, 1, 0.36, 1)';
            wrap.style.transform = `translateX(${-currentPage * colStride}px)`;
          }
        }
        updateReaderStatus();
      },
      onChapterEnd: async () => {
        if (!Tts.isPlaying()) return;
        if (currentDoc && currentChapter < currentDoc.chapterCount - 1) {
          await loadChapter(currentChapter + 1, 0);
          setTimeout(() => {
            if (!Tts.isPlaying() || !currentDoc) return;
            Tts.stop();
            toggleTts();
          }, 350);
        } else {
          Tts.stop();
          $('btnReaderTts').style.color = '';
          toast(I18n.t('endOfBook'));
        }
      }
    });
  }

  function populateVoices() {
    const sel = $('selTtsVoice');
    const voices = Tts.getVoices();
    const prefix = prefs.ttsLang.split('-')[0].toLowerCase();
    const filtered = voices.filter((v) => (v.lang || '').toLowerCase().startsWith(prefix));
    const list = filtered.length ? filtered : voices;
    sel.innerHTML = `<option value="">Auto (Natural AI preferred)</option>`;
    list.forEach((v) => {
      const opt = document.createElement('option');
      opt.value = v.name;
      opt.textContent = `${v.name} (${v.lang})`;
      if (v.name === prefs.ttsVoice) opt.selected = true;
      sel.appendChild(opt);
    });
  }

  function openTocDrawer(mode) {
    $('tocModal').classList.remove('hidden');
    let curTab = mode || 'toc';
    const render = () => {
      $('tocTabBtn').classList.toggle('active', curTab === 'toc');
      $('bmTabBtn').classList.toggle('active', curTab === 'bm');
      const listEl = $('tocList');
      listEl.innerHTML = '';
      const q = $('tocSearchInput').value.trim().toLowerCase();
      if (curTab === 'toc') {
        const items = (currentDoc?.toc || []).filter((t) => !q || t.title.toLowerCase().includes(q));
        if (!items.length) { listEl.innerHTML = `<div class="drawer-item">${I18n.t('noToc')}</div>`; return; }
        items.forEach((it) => {
          const d = document.createElement('div');
          d.className = `drawer-item${it.chapterIndex === currentChapter ? ' active' : ''}`;
          d.textContent = it.title;
          d.onclick = () => { $('tocModal').classList.add('hidden'); loadChapter(it.chapterIndex, 0, it.fragment); };
          listEl.appendChild(d);
        });
      } else {
        const bms = currentBook ? Store.loadBookmarks(currentBook.id) : [];
        if (!bms.length) { listEl.innerHTML = `<div class="drawer-item">${I18n.t('noBookmarks')}</div>`; return; }
        bms.forEach((bm) => {
          const d = document.createElement('div');
          d.className = 'drawer-item';
          d.textContent = `🔖 ${bm.label}`;
          d.onclick = () => { $('tocModal').classList.add('hidden'); loadChapter(bm.chapterIndex, bm.scrollFraction, null); };
          listEl.appendChild(d);
        });
      }
    };
    $('tocTabBtn').onclick = () => { curTab = 'toc'; render(); };
    $('bmTabBtn').onclick = () => { curTab = 'bm'; render(); };
    $('tocSearchInput').oninput = render;
    render();
  }

  function refreshSettingsUi() {
    document.querySelectorAll('.theme-btn').forEach((b) => b.classList.toggle('active', b.dataset.theme === prefs.theme));
    document.querySelectorAll('.font-btn').forEach((b) => b.classList.toggle('active', b.dataset.font === prefs.font));
    document.querySelectorAll('.mode-btn').forEach((b) => b.classList.toggle('active', b.dataset.mode === prefs.pageMode));
    $('rngFontSize').value = prefs.fontSize; $('lblFontSize').textContent = `${prefs.fontSize}px`;
    $('rngLineHeight').value = prefs.lineHeight; $('lblLineHeight').textContent = Number(prefs.lineHeight).toFixed(2);
    $('rngMargin').value = prefs.margin; $('lblMargin').textContent = `${prefs.margin}px`;
    $('chkJustify').checked = prefs.justify;
    $('rngTtsRate').value = prefs.ttsRate; $('lblTtsRate').textContent = `${Number(prefs.ttsRate).toFixed(1)}x`;
    $('selTtsLang').value = prefs.ttsLang;
    $('chkStopTtsOnTurn').checked = prefs.ttsStopOnTurn;
    populateVoices();
  }

  function refreshSyncUi() {
    const auth = Sync.getSavedAuth();
    const cfg = Sync.getClientConfig();
    $('inpClientId').value = cfg.clientId || '';
    $('inpClientSecret').value = cfg.clientSecret || '';
    if (auth && auth.email) {
      $('syncAccountText').textContent = I18n.t('syncProfileGoogle', { email: auth.email });
      $('btnDriveSync').textContent = I18n.t('syncNow');
      $('btnDriveSignOut').classList.remove('hidden');
    } else {
      $('syncAccountText').textContent = I18n.t('syncProfileLocal');
      $('btnDriveSync').textContent = I18n.t('syncSignIn');
      $('btnDriveSignOut').classList.add('hidden');
    }
  }

  // --- Wire Events ---
  $('btnAddBooks').onclick = () => $('fileInput').click();
  $('fileInput').onchange = (e) => { importFiles(e.target.files); e.target.value = ''; };
  $('dropZone').ondragover = (e) => e.preventDefault();
  $('dropZone').ondrop = (e) => { e.preventDefault(); importFiles(e.dataTransfer.files); };
  $('searchInput').oninput = (e) => { searchQuery = e.target.value.trim(); renderLibrary(); };
  $('sortSelect').onchange = (e) => { sortMode = e.target.value; renderLibrary(); };
  $('btnViewToggle').onclick = () => { prefs.viewMode = prefs.viewMode === 'list' ? 'grid' : 'list'; Store.savePrefs(prefs); renderLibrary(); };
  $('btnLangToggle').onclick = () => { I18n.setLang(I18n.getLang() === 'vi' ? 'en' : 'vi'); applyI18n(); };
  $('tabBooks').onclick = () => { activeTab = 'books'; $('tabBooks').classList.add('active'); $('tabShelves').classList.remove('active'); renderLibrary(); };
  $('tabShelves').onclick = () => { activeTab = 'shelves'; $('tabShelves').classList.add('active'); $('tabBooks').classList.remove('active'); renderLibrary(); };
  $('btnClearFilter').onclick = () => { activeShelf = null; renderLibrary(); };
  $('chkHideFinished').onchange = (e) => { prefs.hideFinished = e.target.checked; Store.savePrefs(prefs); renderLibrary(); };

  $('btnReaderBack').onclick = closeReader;
  $('btnReaderTts').onclick = toggleTts;
  $('btnReaderToc').onclick = () => openTocDrawer('toc');
  $('btnCloseToc').onclick = () => $('tocModal').classList.add('hidden');
  $('btnReaderSettings').onclick = () => { refreshSettingsUi(); $('settingsModal').classList.remove('hidden'); };
  $('btnCloseSettings').onclick = () => $('settingsModal').classList.add('hidden');
  $('btnReaderFullscreen').onclick = () => { if (window.desktopAPI) window.desktopAPI.toggleFullscreen(); };
  $('navPrevEdge').onclick = () => turnPage(-1);
  $('navNextEdge').onclick = () => turnPage(1);
  $('btnPrevChapter').onclick = () => loadChapter(currentChapter - 1, 0);
  $('btnNextChapter').onclick = () => loadChapter(currentChapter + 1, 0);
  $('chapterSlider').onchange = (e) => loadChapter(Number(e.target.value), 0);
  $('ebookViewport').onscroll = () => { if (prefs.pageMode === 'scroll') updateReaderStatus(); };

  $('btnReaderBookmark').onclick = () => {
    if (!currentBook) return;
    const bms = Store.loadBookmarks(currentBook.id);
    const frac = totalPages > 1 ? currentPage / (totalPages - 1) : 0;
    const ex = bms.findIndex((b) => b.chapterIndex === currentChapter && Math.abs(b.scrollFraction - frac) < 0.08);
    if (ex >= 0) { bms.splice(ex, 1); toast(I18n.t('bookmarkRemoved')); }
    else { bms.unshift({ id: `bm_${Date.now()}`, chapterIndex: currentChapter, scrollFraction: frac, label: `Ch. ${currentChapter + 1} (${Math.round(frac * 100)}%)`, createdAt: Date.now() }); toast(I18n.t('bookmarkAdded')); }
    Store.saveBookmarks(currentBook.id, bms);
    updateReaderStatus();
  };

  $('btnReaderSearch').onclick = async () => {
    if (!currentDoc) return;
    const q = prompt(I18n.t('searchPrompt'));
    if (!q || q.trim().length < 2) return;
    const low = q.trim().toLowerCase();
    for (let i = 0; i < currentDoc.chapterCount; i++) {
      const txt = await currentDoc.getChapterPlainText(i);
      if (txt.toLowerCase().includes(low)) {
        await loadChapter(i, 0, null);
        if (window.find) window.find(q.trim());
        return;
      }
    }
    toast(I18n.t('noResults'));
  };

  // Settings Tabs & Controls
  [['setTabDisplay', 'panelDisplay'], ['setTabReading', 'panelReading'], ['setTabTts', 'panelTts']].forEach(([tb, pn]) => {
    $(tb).onclick = () => {
      ['setTabDisplay', 'setTabReading', 'setTabTts'].forEach((id) => $(id).classList.toggle('active', id === tb));
      ['panelDisplay', 'panelReading', 'panelTts'].forEach((id) => $(id).classList.toggle('hidden', id !== pn));
    };
  });
  const saveAndReflow = () => { Store.savePrefs(prefs); applyReaderThemeVars(); measureAndPosition(currentBook?.scrollFraction || 0, null, false); updateReaderStatus(); };
  document.querySelectorAll('.theme-btn').forEach((b) => b.onclick = () => { prefs.theme = b.dataset.theme; refreshSettingsUi(); saveAndReflow(); });
  document.querySelectorAll('.font-btn').forEach((b) => b.onclick = () => { prefs.font = b.dataset.font; refreshSettingsUi(); saveAndReflow(); });
  document.querySelectorAll('.mode-btn').forEach((b) => b.onclick = () => { prefs.pageMode = b.dataset.mode; refreshSettingsUi(); saveAndReflow(); });
  $('rngFontSize').oninput = (e) => { prefs.fontSize = Number(e.target.value); $('lblFontSize').textContent = `${prefs.fontSize}px`; saveAndReflow(); };
  $('rngLineHeight').oninput = (e) => { prefs.lineHeight = Number(e.target.value); $('lblLineHeight').textContent = prefs.lineHeight.toFixed(2); saveAndReflow(); };
  $('rngMargin').oninput = (e) => { prefs.margin = Number(e.target.value); $('lblMargin').textContent = `${prefs.margin}px`; saveAndReflow(); };
  $('chkJustify').onchange = (e) => { prefs.justify = e.target.checked; saveAndReflow(); };
  $('rngTtsRate').oninput = (e) => { prefs.ttsRate = Number(e.target.value); $('lblTtsRate').textContent = `${prefs.ttsRate.toFixed(1)}x`; Tts.setRate(prefs.ttsRate); Store.savePrefs(prefs); };
  $('selTtsLang').onchange = (e) => { prefs.ttsLang = e.target.value; prefs.ttsVoice = ''; Tts.setLang(prefs.ttsLang); Tts.setVoiceName(''); Store.savePrefs(prefs); populateVoices(); };
  $('selTtsVoice').onchange = (e) => { prefs.ttsVoice = e.target.value; Tts.setVoiceName(prefs.ttsVoice); Store.savePrefs(prefs); };
  $('chkStopTtsOnTurn').onchange = (e) => { prefs.ttsStopOnTurn = e.target.checked; Store.savePrefs(prefs); };
  document.querySelectorAll('.sleep-btn').forEach((b) => b.onclick = () => {
    const mins = Number(b.dataset.min);
    Tts.setSleepTimer(mins, () => { $('btnReaderTts').style.color = ''; toast(I18n.t('ttsSleep')); });
    toast(mins > 0 ? `${I18n.t('ttsSleep')}: ${mins}m` : I18n.t('sleepOff'));
  });

  // Sync Modal
  $('btnOpenSync').onclick = () => { refreshSyncUi(); $('syncModal').classList.remove('hidden'); };
  $('btnCloseSync').onclick = () => $('syncModal').classList.add('hidden');
  $('btnDriveSync').onclick = async () => {
    const st = $('syncStatusText');
    try {
      st.textContent = 'Syncing…';
      if (!Sync.getSavedAuth()) {
        await Sync.signInDesktop($('inpClientId').value, $('inpClientSecret').value);
      }
      const res = await Sync.syncNow();
      refreshSyncUi();
      renderLibrary();
      st.textContent = `✓ Synced ${res.total} books (↑${res.uploaded}, ↓${res.downloaded})`;
    } catch (e) { st.textContent = `Error: ${e.message}`; }
  };
  $('btnDriveSignOut').onclick = () => { Sync.signOut(); refreshSyncUi(); renderLibrary(); $('syncStatusText').textContent = 'Signed out.'; };
  $('btnExportJson').onclick = () => {
    const blob = new Blob([JSON.stringify(Store.buildStateJson(), null, 2)], { type: 'application/json' });
    const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = 'ebook_reader_state.json'; a.click();
  };
  $('btnImportJson').onclick = () => $('importJsonInput').click();
  $('importJsonInput').onchange = async (e) => {
    const f = e.target.files[0]; if (!f) return;
    const remote = JSON.parse(await f.text());
    const n = Store.mergeStateJson(remote);
    renderLibrary();
    $('syncStatusText').textContent = `✓ Merged ${n} books`;
  };

  // Close modals on backdrop click
  document.querySelectorAll('.modal-backdrop').forEach((bd) => bd.onclick = () => bd.parentElement.classList.add('hidden'));

  // Keyboard Shortcuts
  window.addEventListener('keydown', (e) => {
    if (!$('readerView').classList.contains('active')) return;
    if (e.target.tagName === 'INPUT' || e.target.tagName === 'SELECT') return;
    if (e.key === 'ArrowRight' || e.key === ' ') { e.preventDefault(); turnPage(1); }
    else if (e.key === 'ArrowLeft') { e.preventDefault(); turnPage(-1); }
    else if (e.key === 'F11') { e.preventDefault(); if (window.desktopAPI) window.desktopAPI.toggleFullscreen(); }
    else if (e.key === 'Escape') { $('tocModal').classList.add('hidden'); $('settingsModal').classList.add('hidden'); }
    else if (e.ctrlKey && e.key.toLowerCase() === 'f') { e.preventDefault(); $('btnReaderSearch').click(); }
    else if (e.ctrlKey && (e.key === '+' || e.key === '=')) { e.preventDefault(); prefs.fontSize = Math.min(36, prefs.fontSize + 1); saveAndReflow(); }
    else if (e.ctrlKey && e.key === '-') { e.preventDefault(); prefs.fontSize = Math.max(14, prefs.fontSize - 1); saveAndReflow(); }
  });

  window.addEventListener('resize', () => {
    if ($('readerView').classList.contains('active') && currentBook?.format !== 'PDF') {
      clearTimeout(window._rsT);
      window._rsT = setTimeout(() => measureAndPosition(currentBook?.scrollFraction || 0, null, false), 120);
    }
  });
  if (typeof speechSynthesis !== 'undefined') speechSynthesis.onvoiceschanged = populateVoices;

  applyI18n();
})();
