package dev.apksim.web;

import org.json.JSONObject;

/** What apksim runs in a page, in a world of its own that the page's scripts do not see. */
final class WebScripts {
  private WebScripts() {}

  static final String WORLD = "apksim";
  static final String BINDING = "apksimSay";

  /**
   * In every frame from its start: tells the title, the size of the document, the field that has the focus (nothing of
   * what is in a password's) and a list that would open, and answers apksimHit, apksimFind and the like.
   */
  static final String ISOLATED = """
      (() => {
        const say = o => { try { apksimSay(JSON.stringify(o)); } catch (e) {} };
        const top = window === window.top, me = Math.random().toString(36).slice(2);
        if (top) {
          let title = '', size = '';
          const titled = () => { const t = document.title; if (t !== title) { title = t; say({t}); } };
          const sized = () => {
            const d = document.documentElement, s = document.scrollingElement || d, b = document.body;
            if (!s) return;
            let p = Math.ceil(d.getBoundingClientRect().height);
            if (document.compatMode === 'BackCompat' && b) {
              const r = document.createRange(); r.selectNodeContents(b);
              p = Math.ceil(r.getBoundingClientRect().bottom + s.scrollTop + (parseFloat(getComputedStyle(b).marginBottom) || 0));
            }
            const now = {w: s.scrollWidth, h: s.scrollHeight, p, vh: innerHeight}, j = JSON.stringify(now);
            if (j !== size) { size = j; say(now); }
          };
          const ready = () => {
            titled(); sized();
            new MutationObserver(titled).observe(document.head || document.documentElement, {subtree: true, childList: true, characterData: true});
            const r = new ResizeObserver(sized);
            r.observe(document.documentElement); if (document.body) r.observe(document.body);
            addEventListener('resize', sized); addEventListener('load', sized);
          };
          if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', ready); else ready();
        }
        const typed = e => e && (e.tagName === 'TEXTAREA' || e.isContentEditable || e.tagName === 'INPUT'
            && !/^(button|checkbox|radio|submit|reset|image|file|color|range|hidden)$/.test(e.type));
        let told = 'null';
        const focus = () => {
          let e = document.hasFocus() ? document.activeElement : null, f = null;
          while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
          if (typed(e) && !e.readOnly && !e.disabled) {
            const input = e.tagName === 'INPUT';
            f = {k: input ? e.type : 'textarea', m: e.inputMode || '', c: e.autocapitalize || '', b: '', s: '', a: ''};
            if (input && e.type === 'password') f.k = 'password';
            else if (e.isContentEditable) {
              const s = getSelection();
              if (s.rangeCount) {
                const r = s.getRangeAt(0), x = r.cloneRange();
                x.selectNodeContents(e); x.setEnd(r.startContainer, r.startOffset); f.b = x.toString().slice(-500);
                x.selectNodeContents(e); x.setStart(r.endContainer, r.endOffset); f.a = x.toString().slice(0, 500);
                f.s = r.toString().slice(0, 5000);
              }
            } else {
              let s = null, t = null;
              try { s = e.selectionStart; t = e.selectionEnd; } catch (x) {}
              if (s === null) s = t = e.value.length;
              f.b = e.value.slice(Math.max(0, s - 500), s); f.s = e.value.slice(s, Math.min(t, s + 5000)); f.a = e.value.slice(t, t + 500);
            }
          }
          const j = JSON.stringify(f);
          if (j !== told) { told = j; say({i: me, f}); }
        };
        for (const e of ['focusin', 'focusout', 'input', 'focus', 'blur']) addEventListener(e, () => setTimeout(focus), true);
        document.addEventListener('selectionchange', focus);
        // A list opens in a window of the engine's own, which is not in the page's picture: the app's dialog instead.
        let list = null;
        const open = e => {
          const s = e.target && e.target.closest ? e.target.closest('select') : null;
          if (!s || s.disabled || s.multiple || s.size > 1 || !e.isTrusted) return;
          if (e.type === 'keydown' && !/^( |Enter|ArrowDown|ArrowUp)$/.test(e.key)) return;
          e.preventDefault(); s.focus(); list = s;
          say({l: [...s.options].map(o => [o.label, o.disabled || o.parentNode.disabled || false]), x: s.selectedIndex, i: me});
        };
        addEventListener('mousedown', open, true); addEventListener('keydown', open, true);
        window.apksimPick = (i, n) => {
          if (i !== me || !list || list.selectedIndex === n) return;
          list.selectedIndex = n;
          for (const t of ['input', 'change']) list.dispatchEvent(new Event(t, {bubbles: true, composed: t === 'input'}));
        };
        const inner = (d, x, y) => {
          const e = d.elementFromPoint(x, y);
          if (e && /^I?FRAME$/.test(e.tagName)) try {
            const r = e.getBoundingClientRect();
            if (e.contentDocument) return inner(e.contentDocument, x - r.left - e.clientLeft, y - r.top - e.clientTop) || e;
          } catch (x) {}
          return e;
        };
        window.apksimHit = (x, y) => {
          const v = visualViewport, r = {t: 0, x: null, s: 0};
          const e = inner(document, x / v.scale + v.offsetLeft, y / v.scale + v.offsetTop);
          if (!e) return r;
          const a = e.closest('a[href],area[href]'), i = e.closest('img');
          if (i) r.src = i.currentSrc || i.src;
          if (a) { r.href = String(a.href.baseVal || a.href); r.text = (a.textContent || '').trim(); }
          const h = r.href || '';
          if (typed(e.closest('input,textarea,[contenteditable]') || e)) r.t = 9;
          else if (/^tel:/i.test(h)) { r.t = 2; r.x = decodeURIComponent(h.slice(4)); }
          else if (/^mailto:/i.test(h)) { r.t = 4; r.x = h.slice(7); }
          else if (/^geo:0,0\\?q=/i.test(h)) { r.t = 3; r.x = decodeURIComponent(h.slice(10)); }
          else if (i && h) { r.t = 8; r.x = r.src; }
          else if (h) { r.t = 7; r.x = h; }
          else if (i) { r.t = 5; r.x = r.src; }
          for (let n = e; n; n = n.parentElement || (n.ownerDocument !== document && n.ownerDocument.defaultView.frameElement)) {
            const c = n.ownerDocument.defaultView.getComputedStyle(n), root = n === n.ownerDocument.scrollingElement;
            if (c.touchAction === 'none') r.s |= 15;
            if (root || /auto|scroll/.test(c.overflowX)) {
              if (n.scrollLeft > 0) r.s |= 1;
              if (n.scrollLeft + n.clientWidth < n.scrollWidth - 1) r.s |= 2;
            }
            if (root || /auto|scroll/.test(c.overflowY)) {
              if (n.scrollTop > 0) r.s |= 4;
              if (n.scrollTop + n.clientHeight < n.scrollHeight - 1) r.s |= 8;
            }
          }
          return r;
        };
        window.apksimSelected = cut => {
          let e = document.activeElement;
          while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
          if (e && (e.type === 'password' || /^I?FRAME$/.test(e.tagName)) || window !== top && !document.hasFocus()) return '';
          const v = e && /^(INPUT|TEXTAREA)$/.test(e.tagName) && e.selectionStart !== null;
          const s = v ? e.value.slice(e.selectionStart, e.selectionEnd) : String(getSelection());
          if (cut && s && typed(e)) document.execCommand('delete');
          return s;
        };
        // Through the selection, which every field has, also one whose text and offsets a script may not have.
        window.apksimDelete = (before, after, points) => {
          let e = document.hasFocus() ? document.activeElement : null;
          while (e && e.shadowRoot && e.shadowRoot.activeElement) e = e.shadowRoot.activeElement;
          if (!typed(e) || e.readOnly || e.disabled) return;
          const s = getSelection(), units = () => String(s).length, kept = units();
          const grow = (way, n, size) => {
            s.modify('extend', way, 'documentboundary');
            if (size() <= n) return;
            s.modify('move', way === 'forward' ? 'backward' : 'forward', 'character');
            for (let was = -1, now; (now = size()) < n && now !== was; was = now) s.modify('extend', way, 'character');
          };
          const drop = (way, back, n, command) => {
            if (n <= 0) return;
            if (kept) s.modify('move', way, 'character');  // to that end of the selection
            grow(way, n, points ? () => [...String(s)].length : units);
            if (units()) document.execCommand(command);
            if (kept) grow(back, kept, units);
          };
          drop('backward', 'forward', before, 'delete');
          drop('forward', 'backward', after, 'forwardDelete');
        };
        let found = [], at = 0;
        const show = () => {
          CSS.highlights.set('apksim-found', new Highlight(...found));
          CSS.highlights.set('apksim-here', new Highlight(...(found.length ? [found[at]] : [])));
          if (found.length) {
            const r = found[at].getBoundingClientRect();
            if (r.top < 0 || r.bottom > innerHeight) scrollBy(0, r.top - innerHeight / 2);
          }
          return [at, found.length];
        };
        window.apksimFind = text => {
          found = []; at = 0;
          const want = text.toLowerCase();
          if (want && document.body) {
            if (!document.adoptedStyleSheets.some(s => s.apksim)) {
              const s = new CSSStyleSheet(); s.apksim = true;
              s.replaceSync('::highlight(apksim-found){background:#ff0;color:#000}::highlight(apksim-here){background:#f90;color:#000}');
              document.adoptedStyleSheets = [...document.adoptedStyleSheets, s];
            }
            const w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
            for (let n; (n = w.nextNode()); ) {
              if (/^(SCRIPT|STYLE|NOSCRIPT)$/.test(n.parentNode.tagName) || !n.parentNode.getClientRects().length) continue;
              const t = n.data.toLowerCase();
              for (let i = t.indexOf(want); i >= 0; i = t.indexOf(want, i + want.length)) {
                const r = document.createRange(); r.setStart(n, i); r.setEnd(n, i + want.length); found.push(r);
              }
            }
          }
          return show();
        };
        window.apksimFindNext = forward => {
          if (found.length) at = (at + (forward ? 1 : found.length - 1)) % found.length;
          return show();
        };
      })()
      """;

  /** The text a device's WebView shows for a page that did not load. */
  static String errorPage(String url, String error) {
    return "(()=>{const f=()=>{const d=document,b=d.createElement('body'),h=d.createElement('h2'),p=d.createElement('p'),"
        + "q=d.createElement('p');d.title='Webpage not available';h.textContent='Webpage not available';"
        + "p.textContent='The webpage at '+" + JSONObject.quote(url) + "+' could not be loaded because:';q.textContent="
        + JSONObject.quote(error) + ";b.append(h,p,q);b.style.cssText='font-family:sans-serif;margin:16px;overflow-wrap:anywhere';"
        + "for(const s of d.querySelectorAll('style,link'))s.remove();"
        + "d.body?d.body.replaceWith(b):d.documentElement.append(b)};"
        + "document.readyState==='loading'?document.addEventListener('DOMContentLoaded',f):f()})()";
  }
}
