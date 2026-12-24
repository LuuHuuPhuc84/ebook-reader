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
                overflow: hidden !important;
                margin: 0 !important;
                padding: 0 !important;
                overscroll-behavior: none !important;
            }
            #__ebook_wrap {
                box-sizing: border-box;
                height: 100vh;
                padding: 8px ${prefs.marginDp}px;
                column-gap: ${prefs.marginDp * 2}px;
                column-fill: auto;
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
                padding-left: 0 !important;
                padding-right: 0 !important;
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
            }
            mark.__hl {
                background-color: #FFD166 !important;
                color: #1F2329 !important;
                border-radius: 3px;
                padding: 0 2px;
            }
            #__bottom_mask {
                position: fixed !important;
                left: 0 !important;
                right: 0 !important;
                bottom: 0 !important;
                height: 0;
                background-color: ${t.bgHex} !important;
                pointer-events: none !important;
                z-index: 2147483647 !important;
            }
        </style>
        """.trimIndent()

        val js = """
        <script id="__reader_js">
        (function() {
            var paged = false;
            var curPage = 0;
            var totalPages = 1;
            var pageWidth = window.innerWidth || 360;
            var verticalPageMode = ${if (isVerticalPage) "true" else "false"};
            var marginPx = ${prefs.marginDp};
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
                setWrapTransform(-curPage * pageWidth + dxCssPx, false);
            };

            window.__readerSnapBack = function() {
                if (!paged) return;
                setWrapTransform(-curPage * pageWidth, true);
            };

            function scrollToAnchorOrFrac(startFrac, anchorId, animate) {
                var targetEl = null;
                if (anchorId && anchorId.length > 0) {
                    targetEl = document.getElementById(anchorId) || (document.getElementsByName(anchorId) || [])[0];
                }
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) {
                        pageWidth = window.innerWidth || 360;
                        wrap.style.columnWidth = Math.max(100, pageWidth - marginPx * 2) + 'px';
                        wrap.style.width = '100%';
                        var sw = wrap.scrollWidth;
                        totalPages = Math.max(1, Math.round(sw / pageWidth));
                        if (targetEl) {
                            var rect = targetEl.getBoundingClientRect();
                            var wrapRect = wrap.getBoundingClientRect();
                            var offsetX = rect.left - wrapRect.left;
                            curPage = Math.min(totalPages - 1, Math.max(0, Math.floor(offsetX / pageWidth)));
                        } else {
                            curPage = Math.min(totalPages - 1, Math.max(0, Math.round(startFrac * (totalPages - 1))));
                        }
                        setWrapTransform(-curPage * pageWidth, !!animate);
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
                                    curPage = Math.min(totalPages - 1, Math.max(0, Math.floor((nr.left - wr.left) / pageWidth)));
                                    setWrapTransform(-curPage * pageWidth, false);
                                }
                            } else {
                                nodes[i].scrollIntoView({ behavior: 'auto', block: 'start' });
                            }
                            break;
                        }
                    }
                }
                setTimeout(reportProgress, 200);
                setTimeout(updateBottomMask, 220);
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
                var span = ttsSpans[ttsSpanIdx];
                span.classList.add('__tts_active');
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) {
                        var rect = span.getBoundingClientRect();
                        var wrapRect = wrap.getBoundingClientRect();
                        var targetPage = Math.min(totalPages - 1, Math.max(0, Math.floor((rect.left - wrapRect.left) / pageWidth)));
                        if (targetPage !== curPage) {
                            curPage = targetPage;
                            setWrapTransform(-curPage * pageWidth, true);
                        }
                    }
                } else {
                    span.scrollIntoView({ behavior: 'smooth', block: 'center' });
                }
                reportProgress();
                var txt = (span.innerText || span.textContent || '').trim();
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
                    var mn = curPage * pageWidth;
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
                clearTtsHighlight();
            };

            function findFirstOverflowLine() {
                var vh = window.innerHeight || 640;
                var cutoff = vh - 6; // single source of truth for both mask & scroll
                var blocks = document.querySelectorAll('p,h1,h2,h3,h4,li,blockquote,div');
                var bestTop = -1;
                var bestBottom = -1;
                for (var i = 0; i < blocks.length; i++) {
                    var el = blocks[i];
                    if (el.id === '__ebook_wrap' || el.id === '__bottom_mask') continue;
                    var r = el.getBoundingClientRect();
                    if (r.top < vh && r.bottom > cutoff) {
                        try {
                            var walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, null, false);
                            var tn;
                            while ((tn = walker.nextNode())) {
                                if (!(tn.nodeValue || '').trim()) continue;
                                var range = document.createRange();
                                range.selectNodeContents(tn);
                                var rects = range.getClientRects();
                                for (var k = 0; k < rects.length; k++) {
                                    var lr = rects[k];
                                    if (lr.height > 4 && lr.bottom > cutoff && lr.top < vh && lr.top > vh * 0.4) {
                                        if (bestTop < 0 || lr.top < bestTop) {
                                            bestTop = lr.top;
                                            bestBottom = lr.bottom;
                                        }
                                    }
                                }
                            }
                        } catch (e) {}
                    }
                }
                return { top: bestTop, bottom: bestBottom };
            }

            function updateBottomMask() {
                if (paged) return;
                var mask = document.getElementById('__bottom_mask');
                if (!mask) {
                    mask = document.createElement('div');
                    mask.id = '__bottom_mask';
                    mask.style.setProperty('background-color', '${t.bgHex}', 'important');
                    document.body.appendChild(mask);
                }
                var vh = window.innerHeight || 640;
                var ov = findFirstOverflowLine();
                if (ov.top > 0 && ov.top < vh) {
                    mask.style.height = Math.ceil(vh - ov.top + 4) + 'px';
                } else {
                    mask.style.height = '0px';
                }
            }

            function getSmartNextScrollY() {
                var vh = window.innerHeight || 640;
                var ov = findFirstOverflowLine();
                if (ov.top > 0 && ov.top < vh) {
                    // Scroll strictly to the masked line's top -> zero repeat, zero lost text!
                    return Math.max(1, Math.floor(ov.top));
                }
                // Paragraph gap landed right at bottom edge -> advance full viewport height (never repeat last line!)
                return vh;
            }

            window.__readerNextPage = function() {
                if (paged) {
                    if (curPage >= totalPages - 1) return true;
                    curPage++;
                    setWrapTransform(-curPage * pageWidth, true);
                    reportProgress();
                    return false;
                } else {
                    var maxScroll = document.documentElement.scrollHeight - window.innerHeight;
                    if (window.scrollY >= maxScroll - 8) return true;
                    window.scrollBy(0, getSmartNextScrollY());
                    updateBottomMask();
                    setTimeout(updateBottomMask, 60);
                    reportProgress();
                    return false;
                }
            };

            window.__readerPrevPage = function() {
                if (paged) {
                    if (curPage <= 0) return true;
                    curPage--;
                    setWrapTransform(-curPage * pageWidth, true);
                    reportProgress();
                    return false;
                } else {
                    if (window.scrollY <= 8) return true;
                    window.scrollBy(0, -getVerticalStep());
                    updateBottomMask();
                    setTimeout(updateBottomMask, 60);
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
                scrollTimer = setTimeout(function() {
                    updateBottomMask();
                    reportProgress();
                }, 90);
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
                html = html.substring(0, closeMatch.range.first) + "</div>" + html.substring(closeMatch.range.first)
                html = html.substring(0, openMatch.range.last + 1) + "<div id=\"__ebook_wrap\">" + html.substring(openMatch.range.last + 1)
            } else {
                html = "<div id=\"__ebook_wrap\">$html</div>"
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
