/* Direct Google Drive API v3 Sync — exact match with Android My Drive / eBook Lite folder */
(function (root) {
  const DRIVE_SCOPE = 'https://www.googleapis.com/auth/drive.file';
  const STATE_FILE = 'ebook_reader_state.json';

  function getSavedAuth() {
    try { return JSON.parse(localStorage.getItem('ebook_drive_auth') || 'null'); } catch (_) { return null; }
  }
  function saveAuth(auth) {
    if (auth) localStorage.setItem('ebook_drive_auth', JSON.stringify(auth));
    else localStorage.removeItem('ebook_drive_auth');
  }
  function getClientConfig() {
    try { return JSON.parse(localStorage.getItem('ebook_drive_client') || '{}'); } catch (_) { return {}; }
  }
  function saveClientConfig(cfg) {
    localStorage.setItem('ebook_drive_client', JSON.stringify(cfg));
  }

  async function ensureFreshToken() {
    const auth = getSavedAuth();
    if (!auth) throw new Error('Not signed in');
    if (auth.accessToken && auth.expiresAt && Date.now() < auth.expiresAt - 60000) {
      return auth.accessToken;
    }
    const cfg = getClientConfig();
    if (auth.refreshToken && cfg.clientId) {
      const params = new URLSearchParams({
        client_id: cfg.clientId,
        refresh_token: auth.refreshToken,
        grant_type: 'refresh_token'
      });
      if (cfg.clientSecret) params.set('client_secret', cfg.clientSecret);
      const resp = await fetch('https://oauth2.googleapis.com/token', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: params.toString()
      });
      if (resp.ok) {
        const j = await resp.json();
        auth.accessToken = j.access_token;
        auth.expiresAt = Date.now() + (j.expires_in || 3600) * 1000;
        saveAuth(auth);
        return auth.accessToken;
      }
    }
    throw new Error('Session expired — please sign in again');
  }

  async function signInDesktop(clientId, clientSecret) {
    if (!window.desktopAPI || !window.desktopAPI.googleOAuthLoopback) {
      throw new Error('Google Drive loopback sign-in requires the desktop app.');
    }
    saveClientConfig({ clientId: clientId.trim(), clientSecret: (clientSecret || '').trim() });
    const res = await window.desktopAPI.googleOAuthLoopback({
      clientId: clientId.trim(),
      clientSecret: (clientSecret || '').trim(),
      scope: DRIVE_SCOPE
    });
    const auth = {
      accessToken: res.accessToken,
      refreshToken: res.refreshToken,
      expiresAt: Date.now() + (res.expiresIn || 3600) * 1000,
      email: res.email,
      name: res.name
    };
    saveAuth(auth);
    if (window.EBookStorage) {
      const hash = res.email.toLowerCase().replace(/[^a-z0-9]/g, '').slice(0, 16);
      window.EBookStorage.setActiveProfile(hash || 'google');
    }
    return auth;
  }

  function signOut() {
    saveAuth(null);
    if (window.EBookStorage) window.EBookStorage.setActiveProfile('local');
  }

  async function findOrCreateFolder(token, name, parentId) {
    const parentQ = parentId ? ` and '${parentId}' in parents` : ` and 'root' in parents`;
    const q = encodeURIComponent(`name='${name}' and mimeType='application/vnd.google-apps.folder' and trashed=false${parentQ}`);
    const r = await fetch(`https://www.googleapis.com/drive/v3/files?q=${q}&fields=files(id,name)`, {
      headers: { Authorization: `Bearer ${token}` }
    });
    if (!r.ok) throw new Error(`Drive API HTTP ${r.status}`);
    const j = await r.json();
    if (j.files && j.files.length) return j.files[0].id;

    const meta = { name, mimeType: 'application/vnd.google-apps.folder' };
    if (parentId) meta.parents = [parentId];
    const c = await fetch('https://www.googleapis.com/drive/v3/files', {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: JSON.stringify(meta)
    });
    if (!c.ok) throw new Error(`Cannot create Drive folder "${name}" (HTTP ${c.status})`);
    return (await c.json()).id;
  }

  async function listFilesInFolder(token, parentId) {
    const q = encodeURIComponent(`'${parentId}' in parents and trashed=false`);
    const r = await fetch(`https://www.googleapis.com/drive/v3/files?q=${q}&pageSize=200&fields=files(id,name)`, {
      headers: { Authorization: `Bearer ${token}` }
    });
    if (!r.ok) return {};
    const j = await r.json();
    const map = {};
    (j.files || []).forEach((f) => { map[f.name] = f.id; });
    return map;
  }

  async function uploadMultipart(token, name, parentId, mimeType, dataBytes) {
    const boundary = `===ebook_lite_${Date.now()}===`;
    const meta = JSON.stringify({ name, parents: [parentId] });
    const enc = new TextEncoder();
    const header = enc.encode(`--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${meta}\r\n--${boundary}\r\nContent-Type: ${mimeType}\r\n\r\n`);
    const footer = enc.encode(`\r\n--${boundary}--\r\n`);
    const body = new Blob([header, dataBytes, footer], { type: `multipart/related; boundary=${boundary}` });
    const r = await fetch('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart', {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}` },
      body
    });
    if (!r.ok) throw new Error(`Upload "${name}" failed (HTTP ${r.status})`);
  }

  async function syncNow() {
    const token = await ensureFreshToken();
    const storage = window.EBookStorage;
    const rootId = await findOrCreateFolder(token, 'eBook Lite', null);
    const booksId = await findOrCreateFolder(token, 'books', rootId);
    const rootFiles = await listFilesInFolder(token, rootId);
    const bookFiles = await listFilesInFolder(token, booksId);

    // 1. Download & merge remote state JSON
    let remoteBooks = [];
    if (rootFiles[STATE_FILE]) {
      const r = await fetch(`https://www.googleapis.com/drive/v3/files/${rootFiles[STATE_FILE]}?alt=media`, {
        headers: { Authorization: `Bearer ${token}` }
      });
      if (r.ok) {
        const remote = await r.json();
        remoteBooks = remote.books || [];
        storage.mergeStateJson(remote);
      }
    }

    // 2. Download missing books from Drive -> IndexedDB
    let downloaded = 0;
    const localBooks = storage.loadBooks();
    for (const ro of remoteBooks) {
      const fileName = ro.fileName || `${ro.id}.${(ro.format || 'epub').toLowerCase()}`;
      const existingFile = await storage.getFile(ro.id);
      if (!existingFile && bookFiles[fileName]) {
        const dr = await fetch(`https://www.googleapis.com/drive/v3/files/${bookFiles[fileName]}?alt=media`, {
          headers: { Authorization: `Bearer ${token}` }
        });
        if (dr.ok) {
          const ab = await dr.arrayBuffer();
          await storage.putFile(ro.id, ab);
          downloaded++;
          if (!localBooks.some((l) => l.id === ro.id)) {
            localBooks.push({
              id: ro.id,
              title: ro.title || 'Book',
              author: ro.author || 'Unknown',
              format: (ro.format || 'EPUB').toUpperCase(),
              fileSize: ab.byteLength,
              chapterCount: ro.chapterCount || 1,
              currentChapter: ro.currentChapter || 0,
              scrollFraction: ro.scrollFraction || 0,
              overallProgress: ro.overallProgress || 0,
              isFinished: !!ro.isFinished,
              shelfName: ro.shelfName || '',
              totalReadingSeconds: ro.totalReadingSeconds || 0,
              lastSnippet: ro.lastSnippet || '',
              addedAt: ro.addedAt || Date.now(),
              lastReadAt: ro.lastReadAt || 0
            });
          }
        }
      }
    }
    if (downloaded > 0) storage.saveBooks(localBooks);

    // 3. Upload local books missing on Drive
    let uploaded = 0;
    for (const b of storage.loadBooks()) {
      const fileName = `${b.id}.${b.format.toLowerCase()}`;
      if (!bookFiles[fileName]) {
        const ab = await storage.getFile(b.id);
        if (ab) {
          const mime = ({ EPUB: 'application/epub+zip', MOBI: 'application/x-mobipocket-ebook', PDF: 'application/pdf', TXT: 'text/plain' })[b.format] || 'application/octet-stream';
          await uploadMultipart(token, fileName, booksId, mime, new Uint8Array(ab));
          uploaded++;
        }
      }
    }

    // 4. Upload merged state JSON
    const stateBytes = new TextEncoder().encode(JSON.stringify(storage.buildStateJson(), null, 2));
    if (rootFiles[STATE_FILE]) {
      const u = await fetch(`https://www.googleapis.com/upload/drive/v3/files/${rootFiles[STATE_FILE]}?uploadType=media`, {
        method: 'PATCH',
        headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json; charset=UTF-8' },
        body: stateBytes
      });
      if (!u.ok) throw new Error(`Update state failed (HTTP ${u.status})`);
    } else {
      await uploadMultipart(token, STATE_FILE, rootId, 'application/json; charset=UTF-8', stateBytes);
    }

    return { total: storage.loadBooks().length, uploaded, downloaded };
  }

  root.EBookSync = { getSavedAuth, getClientConfig, saveClientConfig, signInDesktop, signOut, syncNow, DRIVE_SCOPE };
})(window);
