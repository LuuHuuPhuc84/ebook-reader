/* Pure-JS offline e-book parsers: EPUB (ZIP + DecompressionStream), MOBI/PRC (PalmDB LZ77), TXT, PDF */
(function (root) {
  function u16LE(b, o) { return b[o] | (b[o + 1] << 8); }
  function u32LE(b, o) { return (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0; }
  function u16BE(b, o) { return (b[o] << 8) | b[o + 1]; }
  function u32BE(b, o) { return ((b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]) >>> 0; }

  const utf8Dec = new TextDecoder('utf-8', { fatal: false });
  let win1252Dec = null;
  try { win1252Dec = new TextDecoder('windows-1252', { fatal: false }); } catch (_) { win1252Dec = utf8Dec; }

  function escapeHtml(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  }

  function stripHtml(html) {
    return String(html)
      .replace(/<(script|style)[^>]*>[\s\S]*?<\/\1>/gi, ' ')
      .replace(/<[^>]+>/g, ' ')
      .replace(/&nbsp;/g, ' ')
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&amp;/g, '&')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function normalizePath(raw) {
    const parts = [];
    String(raw || '').replace(/\\/g, '/').replace(/^\/+/, '').split('/').forEach((seg) => {
      if (!seg || seg === '.') return;
      if (seg === '..') parts.pop();
      else parts.push(seg);
    });
    return parts.join('/');
  }

  function resolvePath(baseDir, href) {
    let clean = String(href || '').split('#')[0].split('?')[0];
    try { clean = decodeURIComponent(clean.replace(/\+/g, '%2B')); } catch (_) {}
    return baseDir ? normalizePath(`${baseDir}/${clean}`) : normalizePath(clean);
  }

  function guessMime(path) {
    const ext = String(path || '').split('.').pop().toLowerCase();
    return ({
      xhtml: 'text/html', html: 'text/html', htm: 'text/html',
      css: 'text/css', jpg: 'image/jpeg', jpeg: 'image/jpeg',
      png: 'image/png', gif: 'image/gif', webp: 'image/webp', svg: 'image/svg+xml'
    })[ext] || 'application/octet-stream';
  }

  // --- Minimal ZIP reader (Central Directory + native DecompressionStream deflate-raw) ---
  async function readZipEntries(arrayBuffer) {
    const bytes = new Uint8Array(arrayBuffer);
    let eocd = -1;
    const minPos = Math.max(0, bytes.length - 65558);
    for (let i = bytes.length - 22; i >= minPos; i--) {
      if (bytes[i] === 0x50 && bytes[i + 1] === 0x4b && bytes[i + 2] === 0x05 && bytes[i + 3] === 0x06) {
        eocd = i;
        break;
      }
    }
    if (eocd < 0) throw new Error('Invalid EPUB/ZIP archive');

    const totalEntries = u16LE(bytes, eocd + 10);
    const cdOffset = u32LE(bytes, eocd + 16);
    const entries = new Map();
    let pos = cdOffset;

    for (let i = 0; i < totalEntries && pos + 46 <= bytes.length; i++) {
      if (u32LE(bytes, pos) !== 0x02014b50) break;
      const method = u16LE(bytes, pos + 10);
      const compSize = u32LE(bytes, pos + 20);
      const nameLen = u16LE(bytes, pos + 28);
      const extraLen = u16LE(bytes, pos + 30);
      const commentLen = u16LE(bytes, pos + 32);
      const localOffset = u32LE(bytes, pos + 42);
      const name = normalizePath(utf8Dec.decode(bytes.subarray(pos + 46, pos + 46 + nameLen)));
      if (!name.endsWith('/')) {
        const meta = { name, method, compSize, localOffset };
        entries.set(name, meta);
        entries.set(name.toLowerCase(), meta);
      }
      pos += 46 + nameLen + extraLen + commentLen;
    }

    async function extractBytes(meta) {
      if (!meta) return null;
      const lh = meta.localOffset;
      const nameLen = u16LE(bytes, lh + 26);
      const extraLen = u16LE(bytes, lh + 28);
      const dataStart = lh + 30 + nameLen + extraLen;
      const slice = bytes.subarray(dataStart, dataStart + meta.compSize);
      if (meta.method === 0) return slice;
      if (meta.method === 8) {
        const ds = new DecompressionStream('deflate-raw');
        const writer = ds.writable.getWriter();
        writer.write(slice);
        writer.close();
        const ab = await new Response(ds.readable).arrayBuffer();
        return new Uint8Array(ab);
      }
      throw new Error(`Unsupported ZIP compression: ${meta.method}`);
    }

    return { entries, extractBytes };
  }

  function bytesToDataUrl(bytes, mime) {
    let bin = '';
    const chunk = 0x8000;
    for (let i = 0; i < bytes.length; i += chunk) {
      bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return `data:${mime};base64,${btoa(bin)}`;
  }

  // --- EPUB Parser ---
  async function parseEpub(arrayBuffer, fallbackTitle) {
    const { entries, extractBytes } = await readZipEntries(arrayBuffer);
    const getEntry = (p) => {
      const n = normalizePath(p);
      return entries.get(n) || entries.get(n.toLowerCase()) || null;
    };

    const xmlParser = new DOMParser();
    const containerMeta = getEntry('META-INF/container.xml');
    let opfPath = null;
    if (containerMeta) {
      const txt = utf8Dec.decode(await extractBytes(containerMeta));
      const doc = xmlParser.parseFromString(txt, 'application/xml');
      const rf = doc.getElementsByTagNameNS('*', 'rootfile')[0] || doc.getElementsByTagName('rootfile')[0];
      if (rf) opfPath = normalizePath(rf.getAttribute('full-path'));
    }
    if (!opfPath) {
      for (const [k, v] of entries) {
        if (k.toLowerCase().endsWith('.opf')) { opfPath = v.name; break; }
      }
    }

    let title = fallbackTitle;
    let author = 'Unknown Author';
    const manifest = new Map();
    const spinePaths = [];
    const spineIndex = new Map();
    let coverId = null;
    let navHref = null;
    let ncxId = null;

    if (opfPath && getEntry(opfPath)) {
      const opfDir = opfPath.includes('/') ? opfPath.slice(0, opfPath.lastIndexOf('/')) : '';
      const opfTxt = utf8Dec.decode(await extractBytes(getEntry(opfPath)));
      const opf = xmlParser.parseFromString(opfTxt, 'application/xml');

      const tEl = opf.getElementsByTagNameNS('*', 'title')[0];
      if (tEl && tEl.textContent.trim()) title = tEl.textContent.trim();
      const creators = Array.from(opf.getElementsByTagNameNS('*', 'creator')).map((c) => c.textContent.trim()).filter(Boolean);
      if (creators.length) author = creators.join(', ');

      Array.from(opf.getElementsByTagNameNS('*', 'meta')).forEach((m) => {
        if ((m.getAttribute('name') || '').toLowerCase() === 'cover') coverId = m.getAttribute('content');
      });

      Array.from(opf.getElementsByTagNameNS('*', 'item')).forEach((it) => {
        const id = it.getAttribute('id') || '';
        const href = resolvePath(opfDir, it.getAttribute('href') || '');
        const mediaType = it.getAttribute('media-type') || '';
        const props = it.getAttribute('properties') || '';
        if (id && href) {
          manifest.set(id, { id, href, mediaType, props });
          if (props.toLowerCase().includes('nav')) navHref = href;
          if (mediaType.toLowerCase() === 'application/x-dtbncx+xml') ncxId = id;
        }
      });

      const spineEl = opf.getElementsByTagNameNS('*', 'spine')[0];
      if (spineEl && spineEl.getAttribute('toc')) ncxId = spineEl.getAttribute('toc');
      Array.from(opf.getElementsByTagNameNS('*', 'itemref')).forEach((ref) => {
        const item = manifest.get(ref.getAttribute('idref'));
        if (item && getEntry(item.href)) {
          spinePaths.push(item.href);
        }
      });
    }

    if (spinePaths.length === 0) {
      const seen = new Set();
      Array.from(entries.values()).forEach((e) => {
        if (seen.has(e.name)) return;
        seen.add(e.name);
        if (/\.(xhtml|html|htm)$/i.test(e.name)) spinePaths.push(e.name);
      });
      spinePaths.sort();
    }

    spinePaths.forEach((p, idx) => {
      const low = normalizePath(p).toLowerCase();
      spineIndex.set(low, idx);
      const base = low.split('/').pop();
      if (!spineIndex.has(base)) spineIndex.set(base, idx);
    });

    // Cover extraction
    let coverDataUrl = null;
    const coverCandidates = [];
    if (coverId && manifest.has(coverId)) coverCandidates.push(manifest.get(coverId));
    for (const it of manifest.values()) {
      if (it.props.toLowerCase().includes('cover-image')) coverCandidates.push(it);
      else if (it.mediaType.startsWith('image/') && /cover/i.test(it.id + it.href)) coverCandidates.push(it);
    }
    for (const c of coverCandidates) {
      const e = getEntry(c.href);
      if (e) {
        const b = await extractBytes(e);
        coverDataUrl = bytesToDataUrl(b, c.mediaType || guessMime(c.href));
        break;
      }
    }

    // TOC parsing (Nav first, then NCX)
    const toc = [];
    const addToc = (label, baseDir, rawHref, depth) => {
      const [filePart, fragPart] = String(rawHref || '').split('#');
      const resolved = resolvePath(baseDir, filePart).toLowerCase();
      const idx = spineIndex.has(resolved) ? spineIndex.get(resolved) : spineIndex.get(resolved.split('/').pop());
      if (idx !== undefined) {
        toc.push({ title: label.replace(/\s+/g, ' ').trim(), chapterIndex: idx, fragment: fragPart || null, depth: depth || 0 });
      }
    };

    if (navHref && getEntry(navHref)) {
      const navDir = navHref.includes('/') ? navHref.slice(0, navHref.lastIndexOf('/')) : '';
      const navTxt = utf8Dec.decode(await extractBytes(getEntry(navHref)));
      const navDoc = xmlParser.parseFromString(navTxt, 'application/xhtml+xml');
      const navEl = Array.from(navDoc.getElementsByTagNameNS('*', 'nav'))[0];
      if (navEl) {
        Array.from(navEl.getElementsByTagNameNS('*', 'a')).forEach((a) => {
          const href = a.getAttribute('href');
          const label = a.textContent.trim();
          if (href && label) addToc(label, navDir, href, 0);
        });
      }
    }
    if (toc.length === 0 && ncxId && manifest.has(ncxId)) {
      const ncxHref = manifest.get(ncxId).href;
      const ncxDir = ncxHref.includes('/') ? ncxHref.slice(0, ncxHref.lastIndexOf('/')) : '';
      if (getEntry(ncxHref)) {
        const ncxTxt = utf8Dec.decode(await extractBytes(getEntry(ncxHref)));
        const ncxDoc = xmlParser.parseFromString(ncxTxt, 'application/xml');
        Array.from(ncxDoc.getElementsByTagNameNS('*', 'navPoint')).forEach((np) => {
          const lbl = np.getElementsByTagNameNS('*', 'text')[0]?.textContent?.trim();
          const src = np.getElementsByTagNameNS('*', 'content')[0]?.getAttribute('src');
          if (lbl && src) addToc(lbl, ncxDir, src, 0);
        });
      }
    }
    if (toc.length === 0) {
      spinePaths.forEach((p, idx) => toc.push({ title: p.split('/').pop().replace(/\.[^.]+$/, '') || `Chapter ${idx + 1}`, chapterIndex: idx, fragment: null, depth: 0 }));
    }

    return {
      title,
      author,
      format: 'EPUB',
      chapterCount: Math.max(1, spinePaths.length),
      toc,
      coverDataUrl,
      findChapterIndex(path) {
        const clean = normalizePath(String(path || '').split('#')[0]).toLowerCase();
        if (spineIndex.has(clean)) return spineIndex.get(clean);
        const base = clean.split('/').pop();
        return spineIndex.has(base) ? spineIndex.get(base) : -1;
      },
      async getChapterHtml(index) {
        const safe = Math.max(0, Math.min(spinePaths.length - 1, index));
        const chPath = spinePaths[safe];
        const chDir = chPath.includes('/') ? chPath.slice(0, chPath.lastIndexOf('/')) : '';
        const e = getEntry(chPath);
        if (!e) return '<p>Empty chapter.</p>';
        let html = utf8Dec.decode(await extractBytes(e));
        // Inline body extraction
        const bodyMatch = html.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
        if (bodyMatch) html = bodyMatch[1];
        // Rewrite local images to data URLs for seamless offline rendering
        const imgMatches = Array.from(html.matchAll(/(src|xlink:href)\s*=\s*["']([^"']+)["']/gi));
        for (const m of imgMatches) {
          const rawUrl = m[2];
          if (/^(https?:|data:|#|mailto:)/i.test(rawUrl)) continue;
          const imgPath = resolvePath(chDir, rawUrl);
          const imgEntry = getEntry(imgPath);
          if (imgEntry) {
            const imgBytes = await extractBytes(imgEntry);
            const dataUrl = bytesToDataUrl(imgBytes, guessMime(imgPath));
            html = html.replaceAll(m[0], `${m[1]}="${dataUrl}"`);
          }
        }
        return html;
      },
      async getChapterPlainText(index) {
        return stripHtml(await this.getChapterHtml(index));
      }
    };
  }

  // --- PalmDOC LZ77 Decompressor (used by MOBI & PRC) ---
  function decompressPalmDoc(src) {
    const out = [];
    let i = 0;
    while (i < src.length) {
      const c = src[i++];
      if (c === 0) out.push(0);
      else if (c >= 1 && c <= 8) {
        for (let k = 0; k < c && i < src.length; k++) out.push(src[i++]);
      } else if (c >= 9 && c <= 0x7f) {
        out.push(c);
      } else if (c >= 0x80 && c <= 0xbf) {
        if (i >= src.length) break;
        const pair = (c << 8) | src[i++];
        const dist = (pair >> 3) & 0x07ff;
        const len = (pair & 0x07) + 3;
        if (dist > 0) {
          for (let j = 0; j < len; j++) {
            const idx = out.length - dist;
            out.push(idx >= 0 ? out[idx] : 0);
          }
        }
      } else {
        out.push(0x20, c ^ 0x80);
      }
    }
    return new Uint8Array(out);
  }

  function trailingBytesSize(rec, flags) {
    if (!flags || !rec.length) return 0;
    let size = 0;
    for (let bit = 1; bit < 16; bit++) {
      if (flags & (1 << bit)) {
        let val = 0;
        let shift = 0;
        let p = rec.length - size - 1;
        for (let k = 0; k < 4 && p >= 0; k++, p--) {
          const b = rec[p];
          val |= (b & 0x7f) << shift;
          shift += 7;
          if (b & 0x80) break;
        }
        size += val;
      }
    }
    if (flags & 1) {
      const p = rec.length - size - 1;
      if (p >= 0) size += (rec[p] & 0x03) + 1;
    }
    return Math.max(0, Math.min(rec.length, size));
  }

  function parseMobi(arrayBuffer, fallbackTitle, format) {
    const data = new Uint8Array(arrayBuffer);
    if (data.length < 78) throw new Error('Invalid MOBI/PRC file');
    const nameEnd = Math.min(32, data.indexOf(0) >= 0 ? data.indexOf(0) : 32);
    let title = utf8Dec.decode(data.subarray(0, nameEnd)).replace(/_/g, ' ').trim() || fallbackTitle;
    let author = 'Unknown Author';

    const numRecords = u16BE(data, 76);
    const offsets = [];
    for (let i = 0; i < numRecords; i++) offsets.push(u32BE(data, 78 + i * 8));
    const sliceRec = (idx) => data.subarray(offsets[idx], idx + 1 < numRecords ? offsets[idx + 1] : data.length);

    const rec0 = sliceRec(0);
    const compression = u16BE(rec0, 0);
    const textRecordCount = Math.min(u16BE(rec0, 8), numRecords - 1);
    const encryption = u16BE(rec0, 12);
    if (encryption !== 0) throw new Error('This file is DRM-protected.');
    if (compression !== 1 && compression !== 2) throw new Error(`Unsupported PalmDB compression (${compression}).`);

    const hasMobi = rec0.length >= 36 && rec0[16] === 77 && rec0[17] === 79 && rec0[18] === 66 && rec0[19] === 73;
    let encoding = 65001;
    let extraFlags = 0;
    if (hasMobi) {
      const mobiLen = u32BE(rec0, 20);
      encoding = u32BE(rec0, 28);
      if (rec0.length >= 92) {
        const fnOff = u32BE(rec0, 84);
        const fnLen = u32BE(rec0, 88);
        if (fnOff + fnLen <= rec0.length && fnLen > 0) {
          const t = (encoding === 1252 ? win1252Dec : utf8Dec).decode(rec0.subarray(fnOff, fnOff + fnLen)).trim();
          if (t) title = t;
        }
      }
      if (mobiLen >= 228 && rec0.length >= 244) extraFlags = u16BE(rec0, 242);
      else if (mobiLen >= 226 && rec0.length >= 242) extraFlags = u16BE(rec0, 240);

      const exthFlags = rec0.length >= 132 ? u32BE(rec0, 128) : 0;
      const exthOff = 16 + mobiLen;
      if ((exthFlags & 0x40) && exthOff + 12 <= rec0.length && rec0[exthOff] === 69 && rec0[exthOff + 1] === 88) {
        const exthCount = u32BE(rec0, exthOff + 8);
        let p = exthOff + 12;
        const authors = [];
        for (let i = 0; i < exthCount && p + 8 <= rec0.length; i++) {
          const rType = u32BE(rec0, p);
          const rLen = u32BE(rec0, p + 4);
          if (rLen < 8 || p + rLen > rec0.length) break;
          const v = (encoding === 1252 ? win1252Dec : utf8Dec).decode(rec0.subarray(p + 8, p + rLen)).trim();
          if (rType === 100 && v) authors.push(v);
          if (rType === 503 && v) title = v;
          p += rLen;
        }
        if (authors.length) author = authors.join(', ');
      }
    }

    const chunks = [];
    let totalLen = 0;
    for (let i = 1; i <= textRecordCount; i++) {
      let rec = sliceRec(i);
      const trail = trailingBytesSize(rec, extraFlags);
      if (trail > 0 && trail < rec.length) rec = rec.subarray(0, rec.length - trail);
      const dec = compression === 2 ? decompressPalmDoc(rec) : rec;
      chunks.push(dec);
      totalLen += dec.length;
    }
    const merged = new Uint8Array(totalLen);
    let cursor = 0;
    for (const c of chunks) { merged.set(c, cursor); cursor += c.length; }

    let text = utf8Dec.decode(merged);
    if (encoding === 1252 && (text.match(/\uFFFD/g) || []).length > 0) {
      text = win1252Dec.decode(merged);
    }

    const isHtml = /<(html|body|p|div|br|mbp:pagebreak)/i.test(text.slice(0, 2000));
    let body = isHtml ? text.replace(/\0/g, '').replace(/<body[^>]*>/i, '<body>') : text.split(/\r?\n/).map((l) => l.trim() ? `<p>${escapeHtml(l.trim())}</p>` : '<br/>').join('\n');
    const bm = body.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
    if (bm) body = bm[1];

    const parts = body.split(/<mbp:pagebreak\s*\/?>/i).map((s) => s.trim()).filter(Boolean);
    const chapters = [];
    const toc = [];
    (parts.length ? parts : [body]).forEach((part, idx) => {
      const h = part.match(/<h[1-3][^>]*>([\s\S]*?)<\/h[1-3]>/i);
      chapters.push(part);
      toc.push({ title: h ? stripHtml(h[1]).slice(0, 64) : `Part ${idx + 1}`, chapterIndex: idx, fragment: null, depth: 0 });
    });

    return {
      title,
      author,
      format,
      chapterCount: Math.max(1, chapters.length),
      toc,
      coverDataUrl: null,
      findChapterIndex: () => -1,
      async getChapterHtml(idx) { return chapters[Math.max(0, Math.min(chapters.length - 1, idx))] || ''; },
      async getChapterPlainText(idx) { return stripHtml(await this.getChapterHtml(idx)); }
    };
  }

  // --- TXT Parser ---
  function parseTxt(arrayBuffer, fallbackTitle) {
    const bytes = new Uint8Array(arrayBuffer);
    let text;
    if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
      text = utf8Dec.decode(bytes.subarray(3));
    } else if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
      text = new TextDecoder('utf-16le').decode(bytes.subarray(2));
    } else if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
      text = new TextDecoder('utf-16be').decode(bytes.subarray(2));
    } else {
      text = utf8Dec.decode(bytes);
      if ((text.match(/\uFFFD/g) || []).length > text.length / 100) text = win1252Dec.decode(bytes);
    }

    const lines = text.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
    const headingRe = /^\s*(Chương|Chuong|Chapter|Hồi|Hoi|Phần|Phan|Quyển|Quyen)\s+[\dIVXLCDM]+.*$/i;
    const chapters = [];
    const toc = [];
    let htmlBuf = [];
    let chars = 0;
    let curTitle = fallbackTitle;

    const flush = () => {
      if (!htmlBuf.length) return;
      const idx = chapters.length;
      chapters.push(htmlBuf.join('\n'));
      toc.push({ title: curTitle.slice(0, 64), chapterIndex: idx, fragment: null, depth: 0 });
      htmlBuf = [];
      chars = 0;
    };

    for (const line of lines) {
      const trimmed = line.trim();
      if (!trimmed) continue;
      const isH = trimmed.length <= 90 && headingRe.test(trimmed);
      if (isH && chars > 400) { flush(); curTitle = trimmed; }
      else if (chars >= 65000) { flush(); curTitle = `Part ${chapters.length + 1}`; }
      if (isH) { curTitle = trimmed; htmlBuf.push(`<h2>${escapeHtml(trimmed)}</h2>`); }
      else htmlBuf.push(`<p>${escapeHtml(trimmed)}</p>`);
      chars += trimmed.length;
    }
    flush();
    if (!chapters.length) { chapters.push('<p></p>'); toc.push({ title: fallbackTitle, chapterIndex: 0, fragment: null, depth: 0 }); }

    return {
      title: fallbackTitle,
      author: 'TXT',
      format: 'TXT',
      chapterCount: chapters.length,
      toc,
      coverDataUrl: null,
      findChapterIndex: () => -1,
      async getChapterHtml(idx) { return chapters[Math.max(0, Math.min(chapters.length - 1, idx))] || ''; },
      async getChapterPlainText(idx) { return stripHtml(await this.getChapterHtml(idx)); }
    };
  }

  async function openBook(arrayBuffer, format, fallbackTitle) {
    const fmt = String(format || '').toUpperCase();
    if (fmt === 'EPUB') return parseEpub(arrayBuffer, fallbackTitle);
    if (fmt === 'MOBI' || fmt === 'PRC') return parseMobi(arrayBuffer, fallbackTitle, fmt);
    if (fmt === 'TXT') return parseTxt(arrayBuffer, fallbackTitle);
    if (fmt === 'PDF') {
      return {
        title: fallbackTitle,
        author: 'PDF',
        format: 'PDF',
        chapterCount: 1,
        toc: [],
        coverDataUrl: null,
        pdfBytes: arrayBuffer,
        findChapterIndex: () => -1,
        async getChapterHtml() { return ''; },
        async getChapterPlainText() { return ''; }
      };
    }
    throw new Error(`Unsupported format: ${fmt}`);
  }

  const api = { openBook, parseMobi, parseTxt, decompressPalmDoc, normalizePath, stripHtml };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.EBookParsers = api;
})(typeof window !== 'undefined' ? window : globalThis);
