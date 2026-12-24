package com.example.ebookreader.reader

import com.example.ebookreader.model.ReaderPrefs
import com.example.ebookreader.model.ScrollMode

/**
 * Generates styled, paginated, TTS-ready HTML/CSS/JS for Android WebView.
 * Incorporates battle-tested fixes from Readium Kotlin & foliate-js:
 *  - Smooth animated horizontal CSS multi-column page turns
 *  - Line-height-aligned vertical paging (zero repeated or half-cut lines)
 *  - Debounced resize reflow to preserve position on bar hide/show or rotation
 *  - overscroll-behavior-x & scrollX reset guard against Android WebView drift
 *  - Universal TreeWalker text-node TTS engine with bright inline highlight
 */
object ReaderHtmlBuilder {

    fun build(rawHtml: String, prefs: ReaderPrefs): String {
        val t = prefs.theme
        val align = if (prefs.justify) "justify" else "left"
        val isVerticalPage = prefs.scrollMode == ScrollMode.VERTICAL_PAGE

        val pagedCss = if (prefs.pagedMode) {
            """
            html, body {
                height: 100vh !important;
                width: 100vw !important;
                overflow: hidden !important;
                margin: 0 !important;
                padding: 0 !important;
                overscroll-behavior: none !important;
            }
            #__ebook_viewport {
                position: fixed !important;
                top: 0 !important;
                left: 0 !important;
                right: 0 !important;
                bottom: 0 !important;
                overflow: hidden !important;
                padding: 12px ${prefs.marginDp}px 12px ${prefs.marginDp}px !important;
                background-color: ${t.bgHex} !important;
                box-sizing: border-box !important;
            }
            #__ebook_wrap {
                height: 100% !important;
                width: 100% !important;
                margin: 0 !important;
                padding: 0 !important;
                column-gap: ${prefs.marginDp * 2}px !important;
                column-fill: auto !important;
                will-change: transform;
            }
            """.trimIndent()
        } else {
            """
            html {
                margin: 0 !important;
                padding: 0 !important;
                overscroll-behavior-x: none !important;
            }
            body {
                margin: 0 !important;
                padding: 12px ${prefs.marginDp}px 18px ${prefs.marginDp}px !important;
                overflow-x: hidden !important;
            }
            """.trimIndent()
        }

        val css = """
        <style id="__reader_style">
            * {
                box-sizing: border-box !important;
            }
            html, body {
                background-color: ${t.bgHex} !important;
                color: ${t.textHex} !important;
                font-family: ${prefs.font.cssFamily} !important;
                font-size: ${prefs.fontSizeSp}px !important;
                line-height: ${prefs.lineHeight} !important;
                text-align: $align !important;
                word-wrap: break-word !important;
                -webkit-text-size-adjust: none !important;
                -webkit-user-select: none;
                user-select: none;
                -webkit-touch-callout: none;
            }
            body.__selectable, body.__selectable * {
                -webkit-user-select: text !important;
                user-select: text !important;
                -webkit-touch-callout: default !important;
            }
            $pagedCss
            div, section, article, main {
                margin-left: 0 !important;
                margin-right: 0 !important;
            }
            p {
                margin: 0.08em 0 !important;
                padding: 0 !important;
            }
            br {
                line-height: 0.45 !important;
            }
            p, div, li {
                color: ${t.textHex} !important;
                background-color: transparent !important;
                font-family: inherit !important;
                line-height: inherit !important;
            }
            span {
                color: ${t.textHex} !important;
                font-family: inherit !important;
                line-height: inherit !important;
            }
            h1, h2, h3, h4 {
                color: ${t.textHex} !important;
                line-height: 1.2 !important;
                margin: 0.4em 0 0.15em 0 !important;
                text-align: left !important;
                break-after: avoid !important;
                page-break-after: avoid !important;
            }
            body span.__tts_sent.__tts_active, .__tts_active {
                background-color: ${if (t.isDark) "#6B5B1A" else "#FFE57F"} !important;
                color: ${if (t.isDark) "#FFFFFF" else "#1F2329"} !important;
                border-radius: 3px !important;
                padding: 1px 0 !important;
            }
            a { color: ${t.linkHex} !important; }
            img, svg {
                max-width: 100% !important;
                height: auto !important;
                display: block !important;
                margin: 12px auto !important;
                break-inside: avoid !important;
                page-break-inside: avoid !important;
            }
            mark.__hl {
                background-color: #FFD166 !important;
                color: #1F2329 !important;
                border-radius: 3px;
                padding: 0 2px;
            }
        </style>
        """.trimIndent()

        val js = """
        <script id="__reader_js">
        (function() {
            var paged = false;
            var curPage = 0;
            var totalPages = 1;
            var marginPx = ${prefs.marginDp};
            var gapPx = marginPx * 2;
            var pageWidth = window.innerWidth || 360;
            var pageStride = pageWidth;
            var verticalPageMode = ${if (isVerticalPage) "true" else "false"};
            var lastFrac = 0;

            function getVisibleSnippet() {
                var nodes = document.querySelectorAll('p,h1,h2,h3,h4,li,blockquote');
                for (var i = 0; i < nodes.length; i++) {
                    var r = nodes[i].getBoundingClientRect();
                    if (paged) {
                        var wrap = document.getElementById('__ebook_wrap');
                        var wl = wrap ? wrap.getBoundingClientRect().left : 0;
                        var rl = r.left - wl;
                        var rr = r.right - wl;
                        if (rr > curPage * pageWidth + 8 && rl < (curPage + 1) * pageWidth - 8 && r.bottom > 16) {
                            return (nodes[i].innerText || '').replace(/\s+/g, ' ').trim().slice(0, 48);
                        }
                    } else {
                        if (r.top >= -12 && r.top < window.innerHeight * 0.65 && r.bottom > 16) {
                            return (nodes[i].innerText || '').replace(/\s+/g, ' ').trim().slice(0, 48);
                        }
                    }
                }
                return '';
            }

            function reportProgress() {
                if (!window.AndroidReader) return;
                var frac = 0;
                if (paged) {
                    frac = totalPages > 1 ? (curPage / (totalPages - 1)) : 0;
                } else {
                    var maxScroll = Math.max(1, document.documentElement.scrollHeight - window.innerHeight);
                    frac = Math.min(1, Math.max(0, window.scrollY / maxScroll));
                }
                lastFrac = frac;
                window.AndroidReader.onProgress(frac);
                if (window.AndroidReader.onSnippet) {
                    var sn = getVisibleSnippet();
                    if (sn.length >= 10) window.AndroidReader.onSnippet(sn);
                }
            }

            function setWrapTransform(px, animate) {
                var wrap = document.getElementById('__ebook_wrap');
                if (!wrap) return;
                wrap.style.transition = animate ? 'transform 220ms cubic-bezier(0.22, 1, 0.36, 1)' : 'none';
                wrap.style.transform = 'translateX(' + px + 'px)';
            }

            function getVerticalStep() {
                var vh = window.innerHeight || 640;
                var cs = window.getComputedStyle(document.body);
                var lh = parseFloat(cs.lineHeight);
                if (!lh || isNaN(lh) || lh < 10) {
                    lh = (parseFloat(cs.fontSize) || 18) * ${prefs.lineHeight};
                }
                if (verticalPageMode) {
                    // Exact multiple of line height -> zero repeated lines & zero half-cut lines!
                    var linesPerPage = Math.max(1, Math.floor((vh - 4) / lh));
                    return Math.round(linesPerPage * lh);
                }
                return Math.round(vh);
            }

            window.__setSelectable = function(on) {
                if (on) {
                    document.body.classList.add('__selectable');
                } else {
                    document.body.classList.remove('__selectable');
                    if (window.getSelection) window.getSelection().removeAllRanges();
                }
            };

            // Live finger drag preview in horizontal paged mode
            window.__readerDrag = function(dxCssPx) {
                if (!paged) return;
                setWrapTransform(-curPage * pageStride + dxCssPx, false);
            };

            window.__readerSnapBack = function() {
                if (!paged) return;
                setWrapTransform(-curPage * pageStride, true);
            };

            function measurePagedLayout() {
                var vp = document.getElementById('__ebook_viewport');
                var wrap = document.getElementById('__ebook_wrap');
                if (!wrap) return;
                var innerW = vp ? (vp.clientWidth - marginPx * 2) : ((window.innerWidth || 360) - marginPx * 2);
                innerW = Math.max(100, Math.floor(innerW));
                pageWidth = innerW;
                pageStride = innerW + gapPx;
                wrap.style.columnWidth = innerW + 'px';
                wrap.style.columnGap = gapPx + 'px';
                wrap.style.width = innerW + 'px';
                var sw = wrap.scrollWidth;
                totalPages = Math.max(1, Math.round((sw + gapPx) / pageStride));
            }

            function scrollToAnchorOrFrac(startFrac, anchorId, animate) {
                var targetEl = null;
                if (anchorId && anchorId.length > 0) {
                    targetEl = document.getElementById(anchorId) || (document.getElementsByName(anchorId) || [])[0];
                }
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) {
                        measurePagedLayout();
                        if (targetEl) {
                            var rect = targetEl.getBoundingClientRect();
                            var wrapRect = wrap.getBoundingClientRect();
                            var offsetX = rect.left - wrapRect.left;
                            curPage = Math.min(totalPages - 1, Math.max(0, Math.floor((offsetX + 4) / pageStride)));
                        } else {
                            curPage = Math.min(totalPages - 1, Math.max(0, Math.round(startFrac * (totalPages - 1))));
                        }
                        setWrapTransform(-curPage * pageStride, !!animate);
                    }
                } else {
                    if (targetEl) {
                        targetEl.scrollIntoView({ behavior: 'auto', block: 'start' });
                    } else {
                        var maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                        window.scrollTo(0, Math.round(startFrac * maxScroll));
                    }
                }
            }

            window.__readerInit = function(isPaged, startFrac, anchorId, restoreSnippet) {
                paged = !!isPaged;
                pageWidth = window.innerWidth || 360;
                lastFrac = startFrac || 0;
                scrollToAnchorOrFrac(lastFrac, anchorId, false);
                if (anchorId && anchorId.length > 0) {
                    setTimeout(function() { scrollToAnchorOrFrac(lastFrac, anchorId, false); }, 160);
                    setTimeout(function() { scrollToAnchorOrFrac(lastFrac, anchorId, false); }, 450);
                } else if (restoreSnippet && restoreSnippet.length >= 10) {
                    // Exact sentence/snippet position restore after font-size or rotation change!
                    var key = restoreSnippet.slice(0, 32).toLowerCase();
                    var nodes = document.querySelectorAll('p,h1,h2,h3,h4,li,blockquote');
                    for (var i = 0; i < nodes.length; i++) {
                        var txt = (nodes[i].innerText || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        if (txt.indexOf(key) >= 0) {
                            if (paged) {
                                var wrap = document.getElementById('__ebook_wrap');
                                if (wrap) {
                                    var nr = nodes[i].getBoundingClientRect();
                                    var wr = wrap.getBoundingClientRect();
                                    curPage = Math.min(totalPages - 1, Math.max(0, Math.floor((nr.left - wr.left + 4) / pageStride)));
                                    setWrapTransform(-curPage * pageStride, false);
                                }
                            } else {
                                nodes[i].scrollIntoView({ behavior: 'auto', block: 'start' });
                            }
                            break;
                        }
                    }
                }
                setTimeout(reportProgress, 200);
            };

            // Readium/foliate-js fix: guard against horizontal scroll drift on WebView
            document.addEventListener('selectionchange', function() {
                if (window.scrollX !== 0) window.scrollTo(0, window.scrollY);
            });

            // Debounced resize reflow so rotation or system-bar hide/show never cuts lines
            var resizeTimer = null;
            window.addEventListener('resize', function() {
                clearTimeout(resizeTimer);
                resizeTimer = setTimeout(function() {
                    scrollToAnchorOrFrac(lastFrac, '', false);
                    reportProgress();
                }, 120);
            });

            // --- Universal text-node TTS engine (reads EVERY word in ANY HTML structure!) ---
            var ttsSpans = [];
            var ttsSpanIdx = 0;
            var ttsFlipTimer = null;

            function cancelTtsFlipTimer() {
                if (ttsFlipTimer) {
                    clearTimeout(ttsFlipTimer);
                    ttsFlipTimer = null;
                }
            }

            function clearTtsHighlight() {
                var prev = document.querySelectorAll('.__tts_active');
                for (var i = 0; i < prev.length; i++) prev[i].classList.remove('__tts_active');
            }

            function splitSentences(text) {
                var m = text.match(/[^.!?;…\n]+[.!?;…]*\s*/g);
                if (!m) return [text];
                var out = [];
                for (var i = 0; i < m.length; i++) {
                    if (m[i].trim().length > 0) out.push(m[i]);
                }
                return out.length > 0 ? out : [text];
            }

            function isSkippableParent(node) {
                var p = node.parentNode;
                while (p && p !== document.body) {
                    var tag = (p.tagName || '').toUpperCase();
                    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'HEAD') return true;
                    p = p.parentNode;
                }
                return false;
            }

            function ensureTtsSpans() {
                var existing = document.querySelectorAll('span.__tts_sent');
                if (existing.length > 0) return existing;

                var root = document.getElementById('__ebook_wrap') || document.body;
                var textNodes = [];
                var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
                var n;
                while ((n = walker.nextNode())) {
                    if (isSkippableParent(n)) continue;
                    if ((n.nodeValue || '').trim().length > 0) textNodes.push(n);
                }

                for (var i = 0; i < textNodes.length; i++) {
                    var tn = textNodes[i];
                    var sents = splitSentences(tn.nodeValue || '');
                    var frag = document.createDocumentFragment();
                    for (var j = 0; j < sents.length; j++) {
                        var sp = document.createElement('span');
                        sp.className = '__tts_sent';
                        sp.textContent = sents[j];
                        frag.appendChild(sp);
                    }
                    if (tn.parentNode) tn.parentNode.replaceChild(frag, tn);
                }
                return document.querySelectorAll('span.__tts_sent');
            }

            function focusAndSpeakCurrent() {
                while (ttsSpanIdx < ttsSpans.length) {
                    var candTxt = (ttsSpans[ttsSpanIdx].innerText || ttsSpans[ttsSpanIdx].textContent || '').trim();
                    if (candTxt.length > 0) break;
                    ttsSpanIdx++;
                }
                if (ttsSpanIdx >= ttsSpans.length) {
                    clearTtsHighlight();
                    if (window.AndroidReader) window.AndroidReader.onTtsChapterEnd();
                    return;
                }
                clearTtsHighlight();
                cancelTtsFlipTimer();
                var span = ttsSpans[ttsSpanIdx];
                span.classList.add('__tts_active');
                var txt = (span.innerText || span.textContent || '').trim();
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) {
                        var wrapRect = wrap.getBoundingClientRect();
                        var rects = span.getClientRects ? span.getClientRects() : [];
                        var firstRect = rects.length > 0 ? rects[0] : span.getBoundingClientRect();
                        var lastRect = rects.length > 0 ? rects[rects.length - 1] : firstRect;
                        var firstPage = Math.min(totalPages - 1, Math.max(0, Math.floor((firstRect.left - wrapRect.left + 4) / pageStride)));
                        var lastPage = Math.min(totalPages - 1, Math.max(0, Math.floor((lastRect.left - wrapRect.left + 4) / pageStride)));
                        if (firstPage !== curPage) {
                            curPage = firstPage;
                            setWrapTransform(-curPage * pageStride, true);
                        }
                        // Sentence spans across 2 pages -> schedule smooth flip when voice reaches second page!
                        if (lastPage > firstPage && txt.length > 10) {
                            var firstPageArea = 0;
                            var totalArea = 0;
                            for (var ri = 0; ri < rects.length; ri++) {
                                var rr = rects[ri];
                                var w = Math.max(0, rr.width);
                                totalArea += w;
                                var rp = Math.floor((rr.left - wrapRect.left + 4) / pageStride);
                                if (rp <= firstPage) firstPageArea += w;
                            }
                            var ratio = totalArea > 0 ? Math.min(0.85, Math.max(0.15, firstPageArea / totalArea)) : 0.5;
                            // Approximate speech duration (~14 chars/sec at 1.0x)
                            var estMs = Math.max(900, Math.round((txt.length / (14 * ${prefs.ttsSpeed})) * 1000 * ratio));
                            ttsFlipTimer = setTimeout(function() {
                                if (lastPage !== curPage) {
                                    curPage = lastPage;
                                    setWrapTransform(-curPage * pageStride, true);
                                    reportProgress();
                                }
                            }, estMs);
                        }
                    }
                } else {
                    span.scrollIntoView({ behavior: 'smooth', block: 'center' });
                }
                reportProgress();
                if (window.AndroidReader) window.AndroidReader.onTtsSpeak(txt);
            }

            window.__ttsStart = function() {
                ttsSpans = ensureTtsSpans();
                if (!ttsSpans || ttsSpans.length === 0) {
                    if (window.AndroidReader) window.AndroidReader.onTtsChapterEnd();
                    return;
                }
                var startIdx = 0;
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    var wl = wrap ? wrap.getBoundingClientRect().left : 0;
                    var mn = curPage * pageStride;
                    var mx = mn + pageWidth;
                    for (var i = 0; i < ttsSpans.length; i++) {
                        var r = ttsSpans[i].getBoundingClientRect();
                        var rl = r.left - wl;
                        var rr = r.right - wl;
                        if (rr > mn + 6 && rl < mx - 6 && r.bottom > 10) {
                            startIdx = i;
                            break;
                        }
                    }
                } else {
                    for (var j = 0; j < ttsSpans.length; j++) {
                        var sr = ttsSpans[j].getBoundingClientRect();
                        if (sr.bottom > 18 && sr.top >= -4 && sr.top < window.innerHeight) {
                            startIdx = j;
                            break;
                        }
                    }
                }
                ttsSpanIdx = startIdx;
                focusAndSpeakCurrent();
            };

            window.__ttsNext = function() {
                ttsSpanIdx++;
                focusAndSpeakCurrent();
            };

            window.__ttsStop = function() {
                cancelTtsFlipTimer();
                clearTtsHighlight();
            };

            window.__readerNextPage = function() {
                if (paged) {
                    if (curPage >= totalPages - 1) return true;
                    curPage++;
                    setWrapTransform(-curPage * pageStride, true);
                    reportProgress();
                    return false;
                } else {
                    var maxScroll = document.documentElement.scrollHeight - window.innerHeight;
                    if (window.scrollY >= maxScroll - 8) return true;
                    window.scrollBy(0, Math.round(window.innerHeight * 0.90));
                    reportProgress();
                    return false;
                }
            };

            window.__readerPrevPage = function() {
                if (paged) {
                    if (curPage <= 0) return true;
                    curPage--;
                    setWrapTransform(-curPage * pageStride, true);
                    reportProgress();
                    return false;
                } else {
                    if (window.scrollY <= 8) return true;
                    window.scrollBy(0, -Math.round(window.innerHeight * 0.90));
                    reportProgress();
                    return false;
                }
            };

            window.__readerHighlight = function(query) {
                if (!query) return;
                try {
                    window.find(query, false, false, true);
                } catch(e) {}
            };

            var scrollTimer = null;
            window.addEventListener('scroll', function() {
                if (window.scrollX !== 0) window.scrollTo(0, window.scrollY);
                if (paged) return;
                clearTimeout(scrollTimer);
                scrollTimer = setTimeout(reportProgress, 150);
            });
        })();
        </script>
        """.trimIndent()

        var html = rawHtml
        if (prefs.pagedMode) {
            val bodyOpen = Regex("(?is)<body[^>]*>")
            val bodyClose = Regex("(?is)</body>")
            val openMatch = bodyOpen.find(html)
            val closeMatch = bodyClose.find(html)
            if (openMatch != null && closeMatch != null && closeMatch.range.first > openMatch.range.last) {
                html = html.substring(0, closeMatch.range.first) + "</div></div>" + html.substring(closeMatch.range.first)
                html = html.substring(0, openMatch.range.last + 1) + "<div id=\"__ebook_viewport\"><div id=\"__ebook_wrap\">" + html.substring(openMatch.range.last + 1)
            } else {
                html = "<div id=\"__ebook_viewport\"><div id=\"__ebook_wrap\">$html</div></div>"
            }
        }

        val viewport = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\"/>"
        // Plain indexOf/substring (NEVER Regex.replaceFirst) so backslashes like \n and \s in JS stay intact!
        val headCloseIdx = html.indexOf("</head>", ignoreCase = true)
        if (headCloseIdx >= 0) {
            html = html.substring(0, headCloseIdx) + viewport + "\n" + css + "\n" + html.substring(headCloseIdx)
            val bodyCloseIdx = html.lastIndexOf("</body>", ignoreCase = true)
            return if (bodyCloseIdx >= 0) {
                html.substring(0, bodyCloseIdx) + js + "\n" + html.substring(bodyCloseIdx)
            } else {
                html + "\n" + js
            }
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"/>$viewport$css</head><body>$html$js</body></html>"
    }
}
