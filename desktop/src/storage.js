/* IndexedDB persistence + Android-compatible JSON state builder/merger */
(function (root) {
  const DB_NAME = 'ebook_lite_desktop_db';
  const DB_VERSION = 1;

  function openDb() {
    return new Promise((resolve, reject) => {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains('files')) db.createObjectStore('files');
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  }

  async function putFile(key, arrayBuffer) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction('files', 'readwrite');
      tx.objectStore('files').put(arrayBuffer, key);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  }

  async function getFile(key) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction('files', 'readonly');
      const req = tx.objectStore('files').get(key);
      req.onsuccess = () => resolve(req.result || null);
      req.onerror = () => reject(req.error);
    });
  }

  async function deleteFile(key) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction('files', 'readwrite');
      tx.objectStore('files').delete(key);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  }

  function getActiveProfile() {
    return localStorage.getItem('ebook_active_profile') || 'local';
  }

  function setActiveProfile(id) {
    localStorage.setItem('ebook_active_profile', id || 'local');
  }

  function profileKey(name) {
    return `ebook_p_${getActiveProfile()}_${name}`;
  }

  function loadBooks() {
    try { return JSON.parse(localStorage.getItem(profileKey('books')) || '[]'); } catch (_) { return []; }
  }

  function saveBooks(books) {
    localStorage.setItem(profileKey('books'), JSON.stringify(books));
  }

  function loadShelves() {
    try { return JSON.parse(localStorage.getItem(profileKey('shelves')) || '[]'); } catch (_) { return []; }
  }

  function saveShelves(shelves) {
    localStorage.setItem(profileKey('shelves'), JSON.stringify(Array.from(new Set(shelves.map((s) => s.trim()).filter(Boolean)))));
  }

  function loadBookmarks(bookId) {
    try { return JSON.parse(localStorage.getItem(profileKey(`bm_${bookId}`)) || '[]'); } catch (_) { return []; }
  }

  function saveBookmarks(bookId, items) {
    localStorage.setItem(profileKey(`bm_${bookId}`), JSON.stringify(items));
  }

  function loadPrefs() {
    const defaults = {
      theme: 'sepia',
      font: 'serif',
      fontSize: 19,
      lineHeight: 1.45,
      margin: 28,
      justify: true,
      pageMode: 'spread', // scroll | single | spread
      ttsRate: 1.0,
      ttsLang: 'vi-VN',
      ttsVoice: '',
      ttsStopOnTurn: true,
      hideFinished: true,
      viewMode: 'grid'
    };
    try {
      return { ...defaults, ...JSON.parse(localStorage.getItem('ebook_prefs') || '{}') };
    } catch (_) {
      return defaults;
    }
  }

  function savePrefs(p) {
    localStorage.setItem('ebook_prefs', JSON.stringify(p));
  }

  // Matches Android SyncManager.buildStateJson() format EXACTLY!
  function buildStateJson() {
    const books = loadBooks();
    const bookmarksObj = {};
    const booksOut = books.map((b) => {
      const bms = loadBookmarks(b.id);
      if (bms.length) bookmarksObj[b.id] = bms;
      return {
        id: b.id,
        title: b.title,
        author: b.author,
        format: b.format,
        fileName: `${b.id}.${b.format.toLowerCase()}`,
        coverFileName: '',
        fileSize: b.fileSize || 0,
        chapterCount: b.chapterCount || 1,
        currentChapter: b.currentChapter || 0,
        scrollFraction: b.scrollFraction || 0,
        overallProgress: b.overallProgress || 0,
        isFinished: !!b.isFinished,
        shelfName: b.shelfName || '',
        totalReadingSeconds: b.totalReadingSeconds || 0,
        lastSnippet: b.lastSnippet || '',
        addedAt: b.addedAt || Date.now(),
        lastReadAt: b.lastReadAt || 0
      };
    });
    return {
      version: 1,
      updatedAt: Date.now(),
      books: booksOut,
      shelves: loadShelves(),
      bookmarks: bookmarksObj
    };
  }

  // Matches Android SyncManager.mergeStateJson() (newest lastReadAt wins!)
  function mergeStateJson(remote, booksArrOverride) {
    const localBooks = booksArrOverride || loadBooks();
    let merged = 0;

    if (Array.isArray(remote.shelves)) {
      const localShelves = loadShelves();
      remote.shelves.forEach((s) => {
        if (s && !localShelves.some((x) => x.toLowerCase() === s.toLowerCase())) localShelves.push(s);
      });
      if (!booksArrOverride) saveShelves(localShelves);
    }

    if (Array.isArray(remote.books)) {
      remote.books.forEach((ro) => {
        const idx = localBooks.findIndex(
          (l) => l.id === ro.id || (ro.title && l.title.toLowerCase() === ro.title.toLowerCase() && l.format.toLowerCase() === (ro.format || '').toLowerCase())
        );
        if (idx >= 0) {
          const local = localBooks[idx];
          const takeRemote = (ro.lastReadAt || 0) > (local.lastReadAt || 0);
          localBooks[idx] = {
            ...local,
            currentChapter: takeRemote ? (ro.currentChapter ?? local.currentChapter) : local.currentChapter,
            scrollFraction: takeRemote ? (ro.scrollFraction ?? local.scrollFraction) : local.scrollFraction,
            overallProgress: takeRemote ? (ro.overallProgress ?? local.overallProgress) : local.overallProgress,
            lastSnippet: takeRemote ? (ro.lastSnippet || local.lastSnippet || '') : (local.lastSnippet || ''),
            isFinished: !!(local.isFinished || ro.isFinished),
            shelfName: local.shelfName || ro.shelfName || '',
            totalReadingSeconds: Math.max(local.totalReadingSeconds || 0, ro.totalReadingSeconds || 0),
            lastReadAt: Math.max(local.lastReadAt || 0, ro.lastReadAt || 0)
          };
          merged++;
        }
      });
      if (!booksArrOverride) saveBooks(localBooks);
    }

    if (!booksArrOverride && remote.bookmarks && typeof remote.bookmarks === 'object') {
      Object.keys(remote.bookmarks).forEach((bookId) => {
        const arr = remote.bookmarks[bookId];
        if (!Array.isArray(arr)) return;
        const existing = loadBookmarks(bookId);
        let changed = false;
        arr.forEach((bm) => {
          if (bm && !existing.some((x) => x.id === bm.id)) {
            existing.push(bm);
            changed = true;
          }
        });
        if (changed) saveBookmarks(bookId, existing);
      });
    }
    return merged;
  }

  const api = {
    putFile, getFile, deleteFile,
    getActiveProfile, setActiveProfile,
    loadBooks, saveBooks, loadShelves, saveShelves,
    loadBookmarks, saveBookmarks, loadPrefs, savePrefs,
    buildStateJson, mergeStateJson
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.EBookStorage = api;
})(typeof window !== 'undefined' ? window : globalThis);
