const { app, BrowserWindow, ipcMain, shell } = require('electron');
const path = require('path');
const http = require('http');

let mainWindow = null;

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1120,
    height: 760,
    minWidth: 720,
    minHeight: 520,
    title: 'eBook Lite',
    autoHideMenuBar: true,
    backgroundColor: '#F6F7FB',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      webSecurity: true
    }
  });

  mainWindow.loadFile(path.join(__dirname, 'src', 'index.html'));
  mainWindow.on('closed', () => {
    mainWindow = null;
  });
}

// Toggle fullscreen from renderer (F11 / button)
ipcMain.handle('toggle-fullscreen', () => {
  if (!mainWindow) return false;
  const next = !mainWindow.isFullScreen();
  mainWindow.setFullScreen(next);
  return next;
});

ipcMain.handle('open-external', async (_ev, url) => {
  if (typeof url === 'string' && /^https?:\/\//i.test(url)) {
    await shell.openExternal(url);
  }
});

// Native desktop OAuth 2.0 loopback flow for Google Drive (uses Desktop App Client ID)
ipcMain.handle('google-oauth-loopback', async (_ev, { clientId, clientSecret, scope }) => {
  return new Promise((resolve, reject) => {
    if (!clientId) {
      reject(new Error('Missing Google Desktop Client ID'));
      return;
    }

    const server = http.createServer(async (req, res) => {
      try {
        const reqUrl = new URL(req.url, 'http://127.0.0.1');
        const code = reqUrl.searchParams.get('code');
        const err = reqUrl.searchParams.get('error');
        if (err) {
          res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
          res.end('<h2>Sign-in cancelled. You can close this tab.</h2>');
          server.close();
          reject(new Error(`OAuth error: ${err}`));
          return;
        }
        if (!code) {
          res.writeHead(400);
          res.end('Missing code');
          return;
        }

        const port = server.address().port;
        const redirectUri = `http://127.0.0.1:${port}`;
        const params = new URLSearchParams({
          code,
          client_id: clientId,
          redirect_uri: redirectUri,
          grant_type: 'authorization_code'
        });
        if (clientSecret) params.set('client_secret', clientSecret);

        const tokenResp = await fetch('https://oauth2.googleapis.com/token', {
          method: 'POST',
          headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
          body: params.toString()
        });
        const tokenJson = await tokenResp.json();
        if (!tokenResp.ok || !tokenJson.access_token) {
          throw new Error(tokenJson.error_description || tokenJson.error || `HTTP ${tokenResp.status}`);
        }

        // Fetch user email for isolated multi-account profile
        let email = 'google-user';
        let name = 'Google User';
        try {
          const infoResp = await fetch('https://www.googleapis.com/oauth2/v2/userinfo', {
            headers: { Authorization: `Bearer ${tokenJson.access_token}` }
          });
          if (infoResp.ok) {
            const info = await infoResp.json();
            email = info.email || email;
            name = info.name || email;
          }
        } catch (_) {}

        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end('<h2>eBook Lite signed in successfully! You can close this browser tab.</h2>');
        server.close();
        resolve({
          accessToken: tokenJson.access_token,
          refreshToken: tokenJson.refresh_token || '',
          expiresIn: tokenJson.expires_in || 3600,
          email,
          name
        });
      } catch (e) {
        res.writeHead(500, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end(`<h2>Error: ${String(e.message || e)}</h2>`);
        server.close();
        reject(e);
      }
    });

    server.listen(0, '127.0.0.1', () => {
      const port = server.address().port;
      const redirectUri = `http://127.0.0.1:${port}`;
      const authUrl =
        'https://accounts.google.com/o/oauth2/v2/auth?' +
        new URLSearchParams({
          client_id: clientId,
          redirect_uri: redirectUri,
          response_type: 'code',
          scope: `${scope} email profile`,
          access_type: 'offline',
          prompt: 'consent'
        }).toString();
      shell.openExternal(authUrl);
    });

    // Safety timeout: 3 minutes
    setTimeout(() => {
      try { server.close(); } catch (_) {}
      reject(new Error('OAuth timeout'));
    }, 180000);
  });
});

app.whenReady().then(() => {
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
