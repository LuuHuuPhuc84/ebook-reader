/* Smart Web Speech TTS Engine — auto-picks Edge Natural Vietnamese voices (HoaiMy / NamMinh) */
(function (root) {
  let playing = false;
  let spans = [];
  let spanIdx = 0;
  let sleepTimerId = null;
  let onChapterEndCb = null;
  let onFocusSpanCb = null;
  let rate = 1.0;
  let lang = 'vi-VN';
  let voiceName = '';

  function getVoices() {
    if (typeof speechSynthesis === 'undefined') return [];
    return speechSynthesis.getVoices() || [];
  }

  function pickBestVoice(targetLang, preferredName) {
    const voices = getVoices();
    if (!voices.length) return null;
    if (preferredName) {
      const exact = voices.find((v) => v.name === preferredName);
      if (exact) return exact;
    }
    const langPrefix = String(targetLang || 'vi').split('-')[0].toLowerCase();
    const matching = voices.filter((v) => (v.lang || '').toLowerCase().startsWith(langPrefix));
    if (matching.length) {
      // Strongly prefer Microsoft Edge Online Natural voices (HoaiMy / NamMinh!)
      const natural = matching.find((v) => /natural|hoaimy|namminh|neural/i.test(v.name));
      return natural || matching[0];
    }
    return voices[0];
  }

  function clearHighlight() {
    document.querySelectorAll('.tts-active').forEach((el) => el.classList.remove('tts-active'));
  }

  function ensureSpans(containerEl) {
    const existing = containerEl.querySelectorAll('span.tts-sent');
    if (existing.length > 0) return Array.from(existing);
    const textNodes = [];
    const walker = document.createTreeWalker(containerEl, NodeFilter.SHOW_TEXT, null, false);
    let n;
    while ((n = walker.nextNode())) {
      const p = n.parentNode;
      if (p && /^(SCRIPT|STYLE|NOSCRIPT)$/i.test(p.tagName || '')) continue;
      if ((n.nodeValue || '').trim().length > 0) textNodes.push(n);
    }
    textNodes.forEach((tn) => {
      const parts = (tn.nodeValue || '').match(/[^.!?;…\n]+[.!?;…]*\s*/g) || [tn.nodeValue];
      const frag = document.createDocumentFragment();
      parts.forEach((p) => {
        if (!p.trim()) return;
        const sp = document.createElement('span');
        sp.className = 'tts-sent';
        sp.textContent = p;
        frag.appendChild(sp);
      });
      if (tn.parentNode) tn.parentNode.replaceChild(frag, tn);
    });
    return Array.from(containerEl.querySelectorAll('span.tts-sent'));
  }

  function speakCurrent() {
    if (!playing) return;
    while (spanIdx < spans.length && !(spans[spanIdx].innerText || '').trim()) spanIdx++;
    if (spanIdx >= spans.length) {
      clearHighlight();
      if (onChapterEndCb) onChapterEndCb();
      return;
    }
    clearHighlight();
    const span = spans[spanIdx];
    span.classList.add('tts-active');
    if (onFocusSpanCb) onFocusSpanCb(span);

    const text = (span.innerText || span.textContent || '').trim();
    const utt = new SpeechSynthesisUtterance(text);
    utt.lang = lang;
    utt.rate = rate;
    const v = pickBestVoice(lang, voiceName);
    if (v) utt.voice = v;
    utt.onend = () => {
      if (!playing) return;
      spanIdx++;
      speakCurrent();
    };
    utt.onerror = () => {
      if (!playing) return;
      spanIdx++;
      speakCurrent();
    };
    speechSynthesis.cancel();
    speechSynthesis.speak(utt);
  }

  function start(containerEl, opts) {
    if (typeof speechSynthesis === 'undefined') {
      throw new Error('Speech synthesis not supported');
    }
    rate = opts.rate || 1.0;
    lang = opts.lang || 'vi-VN';
    voiceName = opts.voiceName || '';
    onChapterEndCb = opts.onChapterEnd || null;
    onFocusSpanCb = opts.onFocusSpan || null;
    const isVisibleFn = opts.isSpanVisible || (() => true);

    spans = ensureSpans(containerEl);
    if (!spans.length) {
      if (onChapterEndCb) onChapterEndCb();
      return;
    }
    let startIdx = 0;
    for (let i = 0; i < spans.length; i++) {
      if (isVisibleFn(spans[i])) { startIdx = i; break; }
    }
    spanIdx = startIdx;
    playing = true;
    speakCurrent();
  }

  function stop() {
    playing = false;
    clearHighlight();
    if (typeof speechSynthesis !== 'undefined') speechSynthesis.cancel();
    if (sleepTimerId) { clearTimeout(sleepTimerId); sleepTimerId = null; }
  }

  function setSleepTimer(minutes, onDone) {
    if (sleepTimerId) { clearTimeout(sleepTimerId); sleepTimerId = null; }
    if (minutes > 0) {
      sleepTimerId = setTimeout(() => {
        stop();
        if (onDone) onDone();
      }, minutes * 60000);
    }
  }

  root.EBookTts = {
    getVoices,
    pickBestVoice,
    isPlaying: () => playing,
    start,
    stop,
    setRate: (r) => { rate = r; },
    setLang: (l) => { lang = l; },
    setVoiceName: (n) => { voiceName = n; },
    setSleepTimer
  };
})(window);
