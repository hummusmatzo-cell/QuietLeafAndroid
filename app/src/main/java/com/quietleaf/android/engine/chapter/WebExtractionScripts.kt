package com.quietleaf.android.engine.chapter

import org.json.JSONObject

/**
 * Shared read-only WebView DOM extraction scripts and snapshot JSON parser
 * used by both [com.quietleaf.android.ui.browser.BrowserScreen] and [InPlaceChapterLoader].
 */
object WebExtractionScripts {
    internal const val SHARED_DOM_TRAVERSAL_JS = """
  function qlCollectRoots() {
    var roots = [document];
    var seen = [document];
    // Iterate the discovered roots so deep open shadow trees do not exhaust the JS call stack.
    function pushRoot(r) {
      if (!r || seen.indexOf(r) >= 0) return false;
      seen.push(r);
      roots.push(r);
      return true;
    }
    function walk(root, depth) {
      if (!root) return;
      try {
        var iframes = root.querySelectorAll ? root.querySelectorAll('iframe') : [];
        for (var i = 0; i < iframes.length; i++) {
          try {
            var doc = iframes[i].contentDocument;
            if (doc && doc.documentElement) pushRoot(doc);
          } catch (e) {}
        }
      } catch (e) {}
      try {
        var all = root.querySelectorAll ? root.querySelectorAll('*') : [];
        for (var j = 0; j < all.length; j++) {
          var sr = all[j].shadowRoot;
          if (sr) pushRoot(sr);
        }
      } catch (e) {}
    }
    for (var k = 0; k < roots.length; k++) walk(roots[k], 0);
    return roots;
  }

  function qlQueryAllDeep(selector) {
    var roots = qlCollectRoots();
    var out = [];
    for (var r = 0; r < roots.length; r++) {
      try {
        var list = roots[r].querySelectorAll(selector);
        for (var i = 0; i < list.length; i++) {
          out.push(list[i]);
        }
      } catch (e) {}
    }
    return out;
  }
"""

    internal const val EXTRACT_NAV_SNAPSHOT_JS = """
  var QL_EXTERNAL_HOSTS = /(^|\.)(t\.me|telegram\.me|telegram\.dog|telegram\.org|vk\.com|vk\.me|discord\.gg|discord\.com|whatsapp\.com|wa\.me|twitter\.com|x\.com|facebook\.com|instagram\.com|youtube\.com)$/i;

  function qlSameOriginHost(h1, h2) {
    function normHost(h) {
      var s = String(h || '').toLowerCase().replace(/\.$/, '').replace(/^(www|m)\./, '');
      var parts = s.split('.');
      if (parts.length >= 3 && /^(\d{1,2}|[a-z])$/.test(parts[0])) {
        s = parts.slice(1).join('.');
      }
      return s;
    }
    var a = normHost(h1);
    var b = normHost(h2);
    if (!a || !b) return false;
    return a === b || a.endsWith('.' + b) || b.endsWith('.' + a);
  }

  function qlNormalizeNavUrl(raw, allowCurrent) {
    if (!raw) return '';
    var s = String(raw).trim();
    if (!s || s === '#' || /^(javascript|mailto|tel|sms|tg|intent|market|whatsapp|discord|vk):/i.test(s)) return '';
    try {
      var u = new URL(s, location.href);
      if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
      if (QL_EXTERNAL_HOSTS.test(u.hostname)) return '';
      if (!qlSameOriginHost(u.hostname, location.hostname)) return '';
      if (!allowCurrent && u.href === location.href) return '';
      return u.href;
    } catch (e) {
      return '';
    }
  }

  function qlGetClassStr(el) {
    if (!el) return '';
    try {
      if (el.getAttribute) {
        var c = el.getAttribute('class');
        if (typeof c === 'string' && c) return c;
      }
      return typeof el.className === 'string' ? el.className : '';
    } catch (e) {
      return '';
    }
  }

  function qlIsNoiseNavEl(el) {
    var cur = el;
    var depth = 0;
    while (cur && depth < 5) {
      var cls = qlGetClassStr(cur) + ' ' + String(cur.id || '');
      if (/(comment|recommend|related|advert|\bad-|cookie|consent|social|share)/i.test(cls)) return true;
      cur = cur.parentElement;
      depth++;
    }
    return false;
  }

  function qlInNavContainer(el) {
    var cur = el;
    var depth = 0;
    while (cur && depth < 5) {
      var tag = (cur.tagName || '').toLowerCase();
      if (tag === 'nav' || tag === 'header' || tag === 'footer') return true;
      var cls = qlGetClassStr(cur) + ' ' + String(cur.id || '');
      if (/(reader|nav|chapter|pager|paginat|control|toolbar|bottom|top-bar)/i.test(cls)) return true;
      cur = cur.parentElement;
      depth++;
    }
    return false;
  }

  function qlCssSelector(el) {
    if (!el || !el.tagName) return '';
    try {
      var id = el.id ? String(el.id).trim() : '';
      if (id && /^[A-Za-z_][A-Za-z0-9_-]*$/.test(id)) {
        var byId = document.querySelectorAll('#' + id);
        if (byId && byId.length === 1) return '#' + id;
      }
      var tag = String(el.tagName).toLowerCase();
      var name = el.getAttribute && el.getAttribute('name');
      if (name && /^[A-Za-z0-9_.-]+$/.test(name) && (tag === 'select' || tag === 'button')) {
        var selN = tag + '[name="' + name + '"]';
        var byName = document.querySelectorAll(selN);
        if (byName && byName.length === 1) return selN;
      }
      var parts = [];
      var cur = el;
      var depth = 0;
      while (cur && cur.tagName && depth < 6) {
        var ctag = String(cur.tagName).toLowerCase();
        if (ctag === 'body' || ctag === 'html') { parts.unshift(ctag); break; }
        var cid = cur.id ? String(cur.id).trim() : '';
        if (cid && /^[A-Za-z_][A-Za-z0-9_-]*$/.test(cid)) {
          parts.unshift('#' + cid);
          break;
        }
        var idx = 1;
        var sib = cur.previousElementSibling;
        while (sib) {
          if (sib.tagName === cur.tagName) idx++;
          sib = sib.previousElementSibling;
        }
        parts.unshift(ctag + ':nth-of-type(' + idx + ')');
        cur = cur.parentElement;
        depth++;
      }
      return parts.join(' > ');
    } catch (e) {
      return '';
    }
  }

  function qlEscapeRe(s) {
    var d = String.fromCharCode(36);
    var out = '';
    var src = String(s);
    for (var i = 0; i < src.length; i++) {
      var ch = src.charAt(i);
      if ('.*+?^' .indexOf(ch) >= 0 || ch === d || '{}()|[]\\'.indexOf(ch) >= 0) out += '\\' + ch;
      else out += ch;
    }
    return out;
  }

  function qlProveSelectUrl(curVal, candVal) {
    if (!curVal || !candVal) return '';
    if (!/^[A-Za-z0-9._-]+$/.test(curVal) || !/^[A-Za-z0-9._-]+$/.test(candVal)) return '';
    if (curVal === candVal) return location.href;
    var href = String(location.href || '');
    var re = new RegExp('([\\/?=&#_-])' + qlEscapeRe(curVal) + '(?=[\\/?&#]|' + String.fromCharCode(36) + ')');
    if (!re.test(href)) return '';
    var replaced = href.replace(re, function(_, p) { return p + candVal; });
    return qlNormalizeNavUrl(replaced, true);
  }

  function qlCollectNavSnapshot() {
    var domLinks = [];
    var seenDom = {};
    var totalChapterCount = 0;
    var relNodes = qlQueryAllDeep('link[rel="prev"], link[rel="next"], a[rel="prev"], a[rel="next"]');
    for (var r = 0; r < relNodes.length; r++) {
      var rn = relNodes[r];
      var ru = qlNormalizeNavUrl(rn.getAttribute('href') || '', false);
      if (!ru) continue;
      domLinks.push({
        url: ru,
        text: (rn.textContent || '').trim().slice(0, 80),
        rel: (rn.getAttribute('rel') || '').trim().toLowerCase(),
        ariaLabel: (rn.getAttribute('aria-label') || '').trim().slice(0, 80),
        title: (rn.getAttribute('title') || '').trim().slice(0, 80),
        cssMeta: (qlGetClassStr(rn) + ' ' + String(rn.id || '')).trim().slice(0, 120),
        clickSelector: '',
        chapterId: (rn.getAttribute('data-chapter-id') || rn.getAttribute('data-id') || '').trim()
      });
      seenDom[ru] = true;
    }

    var navRe = /(이전|다음|prev|next|j_next_chapter|j_prev_chapter|nextchapterlink|prevchapterlink|предыдущ|следующ|пред|след|назад|впер[её]д|дальше|далее|глав|том|上一|下一|前話|次話|前へ|次へ|←|→|«|»|‹|›|❮|❯|chap|chapter|glava|episode|chevron|arrow|angle|caret|nav-|reader-|\/v\d+\/c\d+|\/vol\d+\/\d+|\/ch(?:apter)?[-_/]?\d+|\/ep(?:isode)?[-_/]?\d+|\/read\/|[?&](?:chapter|no|ep)=\d+)/i;
    var chapPathRe = /(\/v\d+\/c\d+|\/vol\d+\/\d+|\/ch(?:apter)?[-_/]?\d+|\/ep(?:isode)?[-_/]?\d+|\/read\/|[?&](?:chapter|no|ep)=\d+)/i;
    var nodes = qlQueryAllDeep('a[href], a.j_next_chapter, a.j_prev_chapter, a.next-btn, a.prev-btn, .nextChapterLink, .prevChapterLink, a.chapter-link, button, [role="button"], [role="link"], a[onclick], [data-href], [data-url], [data-chapter-url], [data-action*="chapter"], [data-dir], [data-nav]');
    for (var i = 0; i < nodes.length && domLinks.length < 220; i++) {
      var a = nodes[i];
      if (a.disabled || (a.getAttribute && a.getAttribute('aria-disabled') === 'true')) continue;
      if (qlIsNoiseNavEl(a)) continue;
      var rawHref = (a.getAttribute && (a.getAttribute('href') || a.getAttribute('data-href') || a.getAttribute('data-url') || a.getAttribute('data-next-url') || a.getAttribute('data-prev-url') || a.getAttribute('data-chapter-url'))) || '';
      if (!rawHref) {
        var onclick = (a.getAttribute && a.getAttribute('onclick')) || '';
        var om = /(?:location\.href\s*=\s*|window\.open\(\s*|location\.assign\(\s*)['"]([^'"]+)['"]/i.exec(onclick);
        if (om && om[1]) rawHref = om[1];
      }
      var href = qlNormalizeNavUrl(rawHref, false);
      var clickSel = '';
      var chapId = (a.getAttribute && (a.getAttribute('data-chapter-id') || a.getAttribute('data-id') || '')) || '';
      var svgMeta = '';
      var icon = a.querySelector && a.querySelector('i, svg, span[class]');
      if (icon) svgMeta = qlGetClassStr(icon) + ' ' + String(icon.getAttribute('aria-label') || '');
      var txt = (a.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100);
      var aria = ((a.getAttribute && a.getAttribute('aria-label')) || '').trim().slice(0, 80);
      var ttl = ((a.getAttribute && a.getAttribute('title')) || '').trim().slice(0, 80);
      var dirMeta = ((a.getAttribute && (a.getAttribute('data-dir') || a.getAttribute('data-nav') || a.getAttribute('data-action'))) || '');
      var css = (qlGetClassStr(a) + ' ' + String(a.id || '') + ' ' + dirMeta + ' ' + svgMeta).replace(/\s+/g, ' ').trim().slice(0, 160);
      var isAngleBtn = (txt === '<' || txt === '>') && (qlInNavContainer(a) || chapPathRe.test(href));
      if (!(isAngleBtn || navRe.test(txt + ' ' + aria + ' ' + ttl + ' ' + css + ' ' + href))) continue;

      if (!href) {
        var tagLow = String(a.tagName || '').toLowerCase();
        var isInteractive = tagLow === 'button' || (a.getAttribute && (a.getAttribute('role') === 'button' || a.getAttribute('role') === 'link' || a.getAttribute('onclick') || a.getAttribute('data-dir') || a.getAttribute('data-action')));
        if (!isInteractive) continue;
        clickSel = qlCssSelector(a);
        if (!clickSel) continue;
      }
      var dedupKey = href || ('js:' + clickSel);
      if (seenDom[dedupKey]) continue;
      seenDom[dedupKey] = true;
      domLinks.push({
        url: href,
        text: txt,
        rel: ((a.getAttribute && a.getAttribute('rel')) || '').toLowerCase(),
        ariaLabel: aria,
        title: ttl,
        cssMeta: css,
        clickSelector: clickSel,
        chapterId: String(chapId || '').trim()
      });
    }

    var selectOptions = [];
    var skipSelectRe = /(page-select|page_select|pageselect|quality|theme|mode|lang|language|font|size|стр\.|страниц)/i;
    var chapSelectRe = /(chap|glav|tom|ep|vol|episode|номер|глав|chapter-list|select-chapter|chapterselector|пролог|special|экстра)/i;
    var prioritySelects = qlQueryAllDeep('#chapterSelector, select.chapterSelector, select[name*="chapter"], select[id*="chapter"], select[class*="chapter"]');
    var allSelects = qlQueryAllDeep('select');
    var selects = prioritySelects.concat(allSelects.filter(function(el) { return prioritySelects.indexOf(el) < 0; }));
    var curPathDepth = String(location.pathname || '').split('/').filter(Boolean).length;
    for (var s = 0; s < selects.length; s++) {
      var sel = selects[s];
      var opts = sel.options;
      if (!opts || opts.length < 2) continue;
      var smeta = ((sel.id || '') + ' ' + (sel.name || '') + ' ' + qlGetClassStr(sel)).toLowerCase();
      if (skipSelectRe.test(smeta) && !chapSelectRe.test(smeta)) continue;
      var idx = sel.selectedIndex >= 0 ? sel.selectedIndex : 0;
      var sampleVal = (opts[idx].getAttribute && (opts[idx].getAttribute('data-url') || opts[idx].getAttribute('data-href'))) || opts[idx].value || '';
      var sampleText = (opts[idx].textContent || '').trim();
      var looksChapter = chapSelectRe.test(smeta) || chapSelectRe.test(sampleText) || /^(https?:\/\/|\/|\?|chapter|ch|ep|glava|v\d)/i.test(sampleVal) || (/^\d+(?:\.\d+)?$/.test(String(sampleVal).trim()) && /chap|glav|том|vol|ep/i.test(sampleText + ' ' + smeta));
      if (!looksChapter) continue;

      var selSel = qlCssSelector(sel);
      var curRawVal = String(opts[idx].value || '').trim();
      var winStart = opts.length > 300 ? Math.max(0, idx - 120) : 0;
      var winEnd = opts.length > 300 ? Math.min(opts.length, idx + 121) : opts.length;
      if (opts.length > totalChapterCount) totalChapterCount = opts.length;

      var candList = [];
      var seenOpt = {};
      for (var o = winStart; o < winEnd; o++) {
        var opt = opts[o];
        var rawAttrUrl = (opt.getAttribute && (opt.getAttribute('data-url') || opt.getAttribute('data-href') || opt.getAttribute('data-link'))) || '';
        var rawVal = String(opt.value || '').trim();
        var ov = (rawAttrUrl || rawVal).trim();
        if (!ov) continue;
        var optTitle = (opt.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100);
        var optChapId = String((opt.getAttribute && (opt.getAttribute('data-chapter-id') || opt.getAttribute('data-id'))) || (/^[A-Za-z0-9._-]+$/.test(rawVal) ? rawVal : '')).trim();
        var oUrl = '';
        if (rawAttrUrl) {
          oUrl = qlNormalizeNavUrl(rawAttrUrl, true);
        } else if (/^https?:\/\//i.test(rawVal) || (rawVal.charAt(0) === '/' && !(curPathDepth >= 2 && /^\/\d+\/?$/.test(rawVal))) || rawVal.charAt(0) === '?') {
          oUrl = qlNormalizeNavUrl(rawVal, true);
        } else {
          oUrl = qlProveSelectUrl(curRawVal, rawVal);
        }
        var oKey = oUrl || ('sel:' + selSel + ':' + rawVal);
        if (seenOpt[oKey]) continue;
        seenOpt[oKey] = true;
        candList.push({
          url: oUrl,
          title: optTitle,
          isCurrent: o === sel.selectedIndex,
          chapterId: optChapId,
          selectValue: rawVal,
          selectSelector: selSel,
          clickSelector: ''
        });
      }
      if (candList.length >= 2 && candList.length > selectOptions.length) {
        selectOptions = candList;
      }
    }

    var tocLinks = [];
    var seenToc = {};
    var tocSel = '.chapter-list a[href], .chapters-list a[href], .toc a[href], #chapter-list a[href], .episode-list a[href], [data-chapter-list] a[href], .j_chapter_list a[href], .j_chapter_list [data-cid], .j_chapter_list [data-chapter-id], .catalog a[href], .volume-list a[href], .volume-item a[href], .chapter-item a[href], .chapters-link a[href], table.table_cha a[href], tr.item-row a[href], a.chapter-link[href], [role="listbox"] [role="option"], [role="menu"] [role="menuitem"], .chapter-list [data-chapter-id], .chapters-list [data-chapter-id]';
    var tNodes = qlQueryAllDeep(tocSel);
    if (tNodes.length > totalChapterCount) totalChapterCount = tNodes.length;
    var curTocIdx = -1;
    var curHrefLow = String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase();
    for (var tc = 0; tc < tNodes.length; tc++) {
      var cn = tNodes[tc];
      var cu = qlNormalizeNavUrl((cn.getAttribute && (cn.getAttribute('href') || cn.getAttribute('data-href') || cn.getAttribute('data-url'))) || '', true);
      var cuNorm = cu ? cu.split('#')[0].replace(/\/+$/, '').toLowerCase() : '';
      var cidMatch = (cn.getAttribute && cn.getAttribute('data-chapter-id')) || '';
      var isMarked = (cuNorm && cuNorm === curHrefLow) ||
        (cn.getAttribute && (cn.getAttribute('aria-current') === 'page' || cn.getAttribute('aria-selected') === 'true')) ||
        /(active|current|selected)/i.test(qlGetClassStr(cn)) ||
        (cidMatch && cidMatch.length >= 3 && curHrefLow.indexOf(cidMatch.toLowerCase()) >= 0);
      if (isMarked) { curTocIdx = tc; break; }
    }
    var tocStart = tNodes.length > 300 ? Math.max(0, (curTocIdx >= 0 ? curTocIdx : 0) - 120) : 0;
    var tocEnd = tNodes.length > 300 ? Math.min(tNodes.length, tocStart + 241) : tNodes.length;
    for (var t = tocStart; t < tocEnd; t++) {
      var tn = tNodes[t];
      var tRawUrl = (tn.getAttribute && (tn.getAttribute('href') || tn.getAttribute('data-href') || tn.getAttribute('data-url'))) || '';
      var tu = qlNormalizeNavUrl(tRawUrl, true);
      var tChapId = String((tn.getAttribute && (tn.getAttribute('data-chapter-id') || tn.getAttribute('data-id'))) || '').trim();
      var tClickSel = !tu ? qlCssSelector(tn) : '';
      if (!tu && !tClickSel) continue;
      var tKey = tu || ('toc:' + tClickSel);
      if (seenToc[tKey]) continue;
      seenToc[tKey] = true;
      tocLinks.push({
        url: tu,
        title: (tn.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100),
        isCurrent: t === curTocIdx || (tu && tu === location.href) || /(active|current|selected)/i.test(qlGetClassStr(tn)),
        chapterId: tChapId,
        selectValue: '',
        selectSelector: '',
        clickSelector: tClickSel
      });
    }

    function qlCollectSameBookDomToc() {
      if (tocLinks.length >= 2) return;
      var host = String(location.hostname || '').toLowerCase();
      var path = String(location.pathname || '');
      var anchors = qlQueryAllDeep('a[href]');
      var cands = [];
      var seenC = {};

      if (/(^|\.)webnovel\.com/.test(host)) {
        var bm = /^(\/[a-z]{2}(?:-[a-z]{2})?)?\/book\/(?:[^\/]+_)?(\d{6,})(?:\/(?:[^\/]+_)?(\d{6,}))?/i.exec(path);
        if (bm && bm[2]) {
          var locPrefix = bm[1] || '';
          var bookId = bm[2];
          var curCid = bm[3] || '';
          var modalItems = qlQueryAllDeep('#modalCatalog a[data-cid], .j_catalog_modal a[data-cid], .j_catalog_modal_body [data-cid]');
          for (var mi = 0; mi < modalItems.length; mi++) {
            var mel = modalItems[mi];
            var mCid = String(mel.getAttribute('data-cid') || '').trim();
            if (!/^\d{5,}$/.test(mCid) || seenC[mCid]) continue;
            seenC[mCid] = true;
            var mIdx = mel.getAttribute('data-index');
            var mName = String(mel.getAttribute('title') || mel.textContent || '').replace(/\s+/g, ' ').trim();
            var mLabel = mName;
            if (mIdx !== null && mIdx !== '' && /^\d+$/.test(mIdx) && !/^(?:chapter|ch\.?|глава)\s*\d/i.test(mName)) {
              mLabel = 'Chapter ' + (Number(mIdx) + 1) + (mName ? ': ' + mName : '');
            }
            var mUrl = qlNormalizeNavUrl(location.protocol + '//' + location.host + locPrefix + '/book/' + bookId + '/' + mCid, true);
            if (!mUrl) continue;
            cands.push({ url: mUrl, title: mLabel.slice(0, 100), chapterId: mCid, isCurrent: !!(curCid && mCid === curCid) });
          }
          var chapRe = new RegExp('^\\/(?:[a-z]{2}(?:-[a-z]{2})?\\/)?book\\/(?:[^\\/]+_)?' + bookId + '\\/(?:[^\\/]+_)?(\\d{6,})(?:\\/|$)', 'i');
          for (var i = 0; i < anchors.length; i++) {
            var a = anchors[i];
            if (qlIsNoiseNavEl(a)) continue;
            var nu = qlNormalizeNavUrl(a.getAttribute('href') || '', true);
            if (!nu) continue;
            var pth = '';
            try { pth = new URL(nu).pathname; } catch (e) { continue; }
            var cm = chapRe.exec(pth);
            if (!cm || !cm[1]) continue;
            var cid = cm[1];
            if (seenC[cid]) continue;
            seenC[cid] = true;
            var ttl = (a.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100);
            cands.push({ url: nu, title: ttl, chapterId: cid, isCurrent: !!(curCid && cid === curCid) });
          }
          if (cands.length >= 2) {
            if (cands.length > totalChapterCount) totalChapterCount = cands.length;
            var curIdxW = -1;
            for (var wi = 0; wi < cands.length; wi++) if (cands[wi].isCurrent) { curIdxW = wi; break; }
            var wStart = cands.length > 240 ? Math.max(0, (curIdxW >= 0 ? curIdxW : 0) - 120) : 0;
            var wEnd = cands.length > 240 ? Math.min(cands.length, wStart + 240) : cands.length;
            for (var wk = wStart; wk < wEnd; wk++) {
              var it = cands[wk];
              if (seenToc[it.url]) continue;
              seenToc[it.url] = true;
              tocLinks.push({ url: it.url, title: it.title, isCurrent: it.isCurrent, chapterId: it.chapterId, selectValue: '', selectSelector: '', clickSelector: '' });
            }
          }
          return;
        }
      }

      var segs = path.split('/').filter(Boolean);
      var genericRoots = /^(read|book|books|novel|novels|chapter|chapters|story|stories|fiction|work|works|ranobe|glava|series)$/i;
      var hasLocalePrefix = segs.length >= 2 && /^[a-z]{2}(?:-[a-z]{2})?$/i.test(segs[0]);
      var rootSegIdx = hasLocalePrefix ? 1 : 0;
      var minSegsForSameBook = hasLocalePrefix ? 4 : 3;
      if (segs.length >= 2 && (segs.length >= minSegsForSameBook || !genericRoots.test(segs[rootSegIdx]))) {
        var prefix = '/' + segs.slice(0, -1).join('/') + '/';
        var curHrefN = String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase();
        var badSegRe = /(\/api\/|comment|review|login|signin|register|search|tag|author|user|profile|share|report|page=)/i;
        for (var j = 0; j < anchors.length; j++) {
          var aj = anchors[j];
          if (qlIsNoiseNavEl(aj)) continue;
          var nuj = qlNormalizeNavUrl(aj.getAttribute('href') || '', true);
          if (!nuj) continue;
          var uj = null;
          try { uj = new URL(nuj); } catch (e) { continue; }
          if (badSegRe.test(uj.pathname + uj.search)) continue;
          if (uj.pathname.indexOf(prefix) !== 0) continue;
          var jSegs = uj.pathname.split('/').filter(Boolean);
          if (jSegs.length < segs.length) continue;
          var jKey = nuj.split('#')[0].replace(/\/+$/, '').toLowerCase();
          if (seenC[jKey]) continue;
          seenC[jKey] = true;
          var jTitle = (aj.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100);
          cands.push({ url: nuj, title: jTitle, chapterId: '', isCurrent: jKey === curHrefN });
        }
        if (cands.length >= 3) {
          if (cands.length > totalChapterCount) totalChapterCount = cands.length;
          var curIdxG = -1;
          for (var gi = 0; gi < cands.length; gi++) if (cands[gi].isCurrent) { curIdxG = gi; break; }
          var gStart = cands.length > 240 ? Math.max(0, (curIdxG >= 0 ? curIdxG : 0) - 120) : 0;
          var gEnd = cands.length > 240 ? Math.min(cands.length, gStart + 240) : cands.length;
          for (var gk = gStart; gk < gEnd; gk++) {
            var git = cands[gk];
            if (seenToc[git.url]) continue;
            seenToc[git.url] = true;
            tocLinks.push({ url: git.url, title: git.title, isCurrent: git.isCurrent, chapterId: '', selectValue: '', selectSelector: '', clickSelector: '' });
          }
        }
      }
    }
    try { qlCollectSameBookDomToc(); } catch (e) {}

    function qlCollectJsonLdNav() {
      try {
        var scripts = document.querySelectorAll('script[type="application/ld+json"]');
        for (var j = 0; j < scripts.length; j++) {
          var rawJson = (scripts[j].textContent || '').trim();
          if (!rawJson) continue;
          var parsed = JSON.parse(rawJson);
          var nodesLd = Array.isArray(parsed) ? parsed : [parsed];
          for (var k = 0; k < nodesLd.length; k++) {
            var nd = nodesLd[k];
            if (!nd || typeof nd !== 'object') continue;
            if (nd.nextItem) {
              var nu = qlNormalizeNavUrl(typeof nd.nextItem === 'string' ? nd.nextItem : (nd.nextItem.url || ''), false);
              if (nu && !seenDom[nu]) {
                seenDom[nu] = true;
                domLinks.push({ url: nu, text: (nd.nextItem.name || 'Next Chapter'), rel: 'next', ariaLabel: '', title: '', cssMeta: 'json-ld', clickSelector: '', chapterId: '' });
              }
            }
            if (nd.previousItem) {
              var pu = qlNormalizeNavUrl(typeof nd.previousItem === 'string' ? nd.previousItem : (nd.previousItem.url || ''), false);
              if (pu && !seenDom[pu]) {
                seenDom[pu] = true;
                domLinks.push({ url: pu, text: (nd.previousItem.name || 'Previous Chapter'), rel: 'prev', ariaLabel: '', title: '', cssMeta: 'json-ld', clickSelector: '', chapterId: '' });
              }
            }
            var parts = nd.hasPart || nd.itemListElement;
            if (Array.isArray(parts)) {
              if (parts.length > totalChapterCount) totalChapterCount = parts.length;
              for (var pIdx = 0; pIdx < parts.length && tocLinks.length < 400; pIdx++) {
                var part = parts[pIdx];
                if (!part) continue;
                var rawPartUrl = typeof part === 'string' ? part : (part.url || (part.item && part.item.url) || '');
                if (!rawPartUrl || /^\/\d+\/?$/.test(String(rawPartUrl).trim())) continue;
                var pUrl = qlNormalizeNavUrl(rawPartUrl, true);
                if (!pUrl || seenToc[pUrl]) continue;
                seenToc[pUrl] = true;
                tocLinks.push({
                  url: pUrl,
                  title: String((part.name || (part.item && part.item.name) || '')).trim().slice(0, 100),
                  isCurrent: pUrl === location.href,
                  chapterId: '',
                  selectValue: '',
                  selectSelector: '',
                  clickSelector: ''
                });
              }
            }
          }
        }
      } catch (e) {}
    }
    qlCollectJsonLdNav();

    function qlPushNav(url, rel, label, meta, chapterId) {
      if (!url || seenDom[url] || url === location.href) return;
      seenDom[url] = true;
      domLinks.push({ url: url, text: label, rel: rel, ariaLabel: '', title: '', cssMeta: meta, clickSelector: '', chapterId: String(chapterId || '') });
    }
    function qlPushToc(url, title, isCur, chapterId) {
      if (!url || seenToc[url] || tocLinks.length >= 400) return;
      seenToc[url] = true;
      tocLinks.push({
        url: url,
        title: String(title || '').replace(/\s+/g, ' ').trim().slice(0, 100),
        isCurrent: !!isCur,
        chapterId: String(chapterId || '').trim(),
        selectValue: '',
        selectSelector: '',
        clickSelector: ''
      });
    }
    function qlCurrentWebNovelInfo() {
      var host = String(location.hostname || '').toLowerCase();
      if (!/(^|\.)webnovel\.com/.test(host)) return null;
      var wm = /^(\/[a-z]{2}(?:-[a-z]{2})?)?\/book\/([^\/]+)(?:\/(?:[^\/]+_)?(\d{6,}))?/i.exec(location.pathname || '');
      var wi = /^(\/[a-z]{2}(?:-[a-z]{2})?)?\/book\/(?:[^\/]+_)?(\d{6,})/i.exec(location.pathname || '');
      if (!wm || !wi || !wi[2]) return null;
      return {
        locPrefix: wm[1] || '',
        bookPathSeg: wm[2] || '',
        bookId: wi[2],
        curCid: wm[3] || ''
      };
    }
    function qlCurrentWebNovelChapId() {
      var info = qlCurrentWebNovelInfo();
      return info ? info.curCid : '';
    }
    function qlBuildChapterUrlFromId(newId, curId) {
      var id = String(newId == null ? '' : newId).trim();
      if (!/^[A-Za-z0-9_-]{1,40}$/.test(id) || /^(0|-1|null|undefined|false)$/i.test(id)) return '';
      if (curId && String(curId) === id) return '';
      var wn = qlCurrentWebNovelInfo();
      if (wn && wn.curCid && wn.curCid === id) return '';
      if (wn && wn.bookId) {
        return qlNormalizeNavUrl(location.protocol + '//' + location.host + wn.locPrefix + '/book/' + wn.bookId + '/' + id, false);
      }
      if (curId) return qlProveSelectUrl(String(curId), id);
      return '';
    }
    function qlLooksSiblingChapterUrl(u) {
      try {
        var x = new URL(u, location.href);
        if (/(\/api\/|comment|review|login|signin|search|page=)/i.test(x.pathname + x.search)) return false;
        var a = String(x.pathname).split('/').filter(Boolean);
        var b = String(location.pathname).split('/').filter(Boolean);
        return a.length === b.length && a.length > 0 && a[0] === b[0];
      } catch (e) {
        return false;
      }
    }
    function qlCollectDataAttrNav() {
      var candidates = [];
      try {
        if (typeof qlFindChapterUnits === 'function' && typeof qlPickCurrentUnit === 'function') {
          var units = qlFindChapterUnits();
          var cur = units.length ? qlPickCurrentUnit(units) : null;
          if (cur && cur.el) candidates.push(cur.el);
        }
      } catch (e) {}
      var staticEls = document.querySelectorAll('main, article, .cha-content, #chapter-content');
      for (var i = 0; i < staticEls.length; i++) candidates.push(staticEls[i]);
      if (document.body) candidates.push(document.body);
      var nextUrlAttrs = ['data-next-chapter-url', 'data-next-url'];
      var prevUrlAttrs = ['data-prev-chapter-url', 'data-prev-url'];
      var nextIdAttrs = ['data-next-chapter-id', 'data-next-cid'];
      var prevIdAttrs = ['data-prev-chapter-id', 'data-pre-chapter-id', 'data-prev-cid'];
      var curIdAttrs = ['data-cid', 'data-chapter-id', 'data-chapterid'];
      for (var c = 0; c < candidates.length; c++) {
        var el = candidates[c];
        if (!el || !el.getAttribute) continue;
        var curId = '';
        for (var ci = 0; ci < curIdAttrs.length && !curId; ci++) {
          curId = String(el.getAttribute(curIdAttrs[ci]) || '').trim();
        }
        if (!curId) curId = qlCurrentWebNovelChapId();
        for (var nu = 0; nu < nextUrlAttrs.length; nu++) {
          var rawN = el.getAttribute(nextUrlAttrs[nu]);
          if (rawN) qlPushNav(qlNormalizeNavUrl(rawN, false), 'next', 'Next Chapter', 'ql-data-nav', '');
        }
        for (var pu = 0; pu < prevUrlAttrs.length; pu++) {
          var rawP = el.getAttribute(prevUrlAttrs[pu]);
          if (rawP) qlPushNav(qlNormalizeNavUrl(rawP, false), 'prev', 'Previous Chapter', 'ql-data-nav', '');
        }
        for (var ni = 0; ni < nextIdAttrs.length; ni++) {
          var idN = el.getAttribute(nextIdAttrs[ni]);
          if (idN) qlPushNav(qlBuildChapterUrlFromId(idN, curId), 'next', 'Next Chapter', 'ql-data-nav', idN);
        }
        for (var pi = 0; pi < prevIdAttrs.length; pi++) {
          var idP = el.getAttribute(prevIdAttrs[pi]);
          if (idP) qlPushNav(qlBuildChapterUrlFromId(idP, curId), 'prev', 'Previous Chapter', 'ql-data-nav', idP);
        }
      }
    }
    function qlCollectStreamNav() {
      if (typeof qlFindChapterUnits !== 'function' || typeof qlPickCurrentUnit !== 'function') return;
      var units = qlFindChapterUnits();
      if (units.length < 2) return;
      var cur = qlPickCurrentUnit(units);
      var idx = units.indexOf(cur);
      if (idx < 0) return;
      function unitUrl(u) {
        if (u.url) { var x = qlNormalizeNavUrl(u.url, false); if (x) return x; }
        var a = u.el.querySelector('h1 a[href], h2 a[href], h3 a[href], .cha-tit a[href], .chapter-title a[href]');
        if (a) { var y = qlNormalizeNavUrl(a.getAttribute('href'), false); if (y) return y; }
        return qlBuildChapterUrlFromId(u.token, cur.token);
      }
      if (idx > 0) qlPushNav(unitUrl(units[idx - 1]), 'prev', 'Previous Chapter', 'ql-stream-prev', units[idx - 1].token);
      if (idx < units.length - 1) qlPushNav(unitUrl(units[idx + 1]), 'next', 'Next Chapter', 'ql-stream-next', units[idx + 1].token);
    }
    function qlCollectStateNav() {
      var f = { next: '', prev: '', nextId: '', prevId: '', curId: '' };
      var NEXT_URL_CH = /^(nextchapterurl|nextchapterlink|nextchapterhref|nextchapterpath)$/;
      var PREV_URL_CH = /^(prevchapterurl|prechapterurl|previouschapterurl|prevchapterlink|previouschapterlink|prevchapterhref)$/;
      var NEXT_URL_GEN = /^(nexturl|nextlink|nexthref)$/;
      var PREV_URL_GEN = /^(prevurl|previousurl|prevlink|previouslink|prevhref)$/;
      var NEXT_ID = /^(nextchapterid|nextcid|nextchapid)$/;
      var PREV_ID = /^(prechapterid|prevchapterid|previouschapterid|precid|prevcid|prevchapid)$/;
      var CUR_ID = /^(chapterid|currentchapterid|curchapterid)$/;
      var NEXT_OBJ = /^(nextchapter|nextchap|next)$/;
      var PREV_OBJ = /^(prevchapter|prechapter|previouschapter|prevchap|prev|previous)$/;
      var LIST_KEY = /^(chapters|chapterlist|chapteritems|volumeitems)$/;
      var urlChapId = qlCurrentWebNovelChapId();
      var visited = 0;
      var tocCandidates = [];
      function sc(v) { return (typeof v === 'string' || typeof v === 'number') ? String(v).trim() : ''; }
      function takeUrl(raw, strict) {
        var u = qlNormalizeNavUrl(raw, false);
        if (!u) return '';
        if (!strict && !qlLooksSiblingChapterUrl(u)) return '';
        return u;
      }
      function collectTocArray(arr) {
        if (!Array.isArray(arr) || !arr.length) return;
        for (var i = 0; i < arr.length && tocCandidates.length < 1500; i++) {
          var item = arr[i];
          if (!item || typeof item !== 'object') continue;
          if (Array.isArray(item.chapters)) {
            collectTocArray(item.chapters);
            continue;
          }
          if (Array.isArray(item.chapterItems)) {
            collectTocArray(item.chapterItems);
            continue;
          }
          var cid = sc(item.chapterId || item.chapter_id || item.cid || item.id);
          var rawU = sc(item.url || item.href || item.link || item.path || item.chapterUrl);
          var title = sc(item.chapterName || item.title || item.name || item.indexTitle);
          if (!cid && !rawU) continue;
          tocCandidates.push({ cid: cid, rawUrl: rawU, title: title });
        }
      }
      function walk(o, depth) {
        if (!o || typeof o !== 'object' || depth > 7 || visited > 4000) return;
        visited++;
        var keys;
        try { keys = Object.keys(o); } catch (e) { return; }
        if (Array.isArray(o) && keys.length > 30) keys = keys.slice(0, 30);
        for (var i = 0; i < keys.length && i < 250; i++) {
          var k = keys[i], v;
          try { v = o[k]; } catch (e) { continue; }
          var nk = String(k).toLowerCase().replace(/[-_]/g, '');
          var s = sc(v);
          if (s) {
            if (!f.next && NEXT_URL_CH.test(nk)) f.next = takeUrl(s, true);
            else if (!f.prev && PREV_URL_CH.test(nk)) f.prev = takeUrl(s, true);
            else if (!f.next && NEXT_URL_GEN.test(nk)) f.next = takeUrl(s, false);
            else if (!f.prev && PREV_URL_GEN.test(nk)) f.prev = takeUrl(s, false);
            else if (!f.nextId && NEXT_ID.test(nk)) f.nextId = s;
            else if (!f.prevId && PREV_ID.test(nk)) f.prevId = s;
            else if (!f.curId && CUR_ID.test(nk)) f.curId = s;
            else if (!f.next && NEXT_OBJ.test(nk) && /^(https?:|\/)/i.test(s)) f.next = takeUrl(s, false);
            else if (!f.prev && PREV_OBJ.test(nk) && /^(https?:|\/)/i.test(s)) f.prev = takeUrl(s, false);
            continue;
          }
          if (v && typeof v === 'object') {
            if (Array.isArray(v) && LIST_KEY.test(nk)) {
              collectTocArray(v);
            }
            var isN = NEXT_OBJ.test(nk), isP = PREV_OBJ.test(nk);
            if (isN || isP) {
              var ou = sc(v.url || v.href || v.link || v.path);
              var oid = sc(v.chapterId || v.chapter_id || v.cid || v.id);
              if (isN) {
                if (!f.next && ou) f.next = takeUrl(ou, /chap/.test(nk));
                if (!f.nextId && oid && /chap/.test(nk)) f.nextId = oid;
              } else {
                if (!f.prev && ou) f.prev = takeUrl(ou, /chap/.test(nk));
                if (!f.prevId && oid && /chap/.test(nk)) f.prevId = oid;
              }
            }
            walk(v, depth + 1);
          }
        }
      }
      var roots = [];
      try { if (window.g_data) roots.push(window.g_data); } catch (e) {}
      try { if (window.__NEXT_DATA__ && window.__NEXT_DATA__.props) roots.push(window.__NEXT_DATA__.props); } catch (e) {}
      try { if (window.__NUXT__) roots.push(window.__NUXT__); } catch (e) {}
      try { if (window.__INITIAL_STATE__) roots.push(window.__INITIAL_STATE__); } catch (e) {}
      try { if (window.__PRELOADED_STATE__) roots.push(window.__PRELOADED_STATE__); } catch (e) {}
      try { if (window.__APOLLO_STATE__) roots.push(window.__APOLLO_STATE__); } catch (e) {}
      try { if (window.__REMIX_CONTEXT__) roots.push(window.__REMIX_CONTEXT__); } catch (e) {}
      for (var r = 0; r < roots.length; r++) walk(roots[r], 0);

      // Push TOC entries from state arrays (windowed around current chapter)
      if (tocCandidates.length >= 2) {
        if (tocCandidates.length > totalChapterCount) totalChapterCount = tocCandidates.length;
        var curPos = -1;
        var activeCid = urlChapId || f.curId;
        var curHrefNorm = String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase();
        for (var tp = 0; tp < tocCandidates.length; tp++) {
          var tc = tocCandidates[tp];
          var resolvedT = tc.rawUrl ? qlNormalizeNavUrl(tc.rawUrl, true) : '';
          var rNorm = resolvedT ? resolvedT.split('#')[0].replace(/\/+$/, '').toLowerCase() : '';
          if ((activeCid && tc.cid && tc.cid === activeCid) || (rNorm && rNorm === curHrefNorm)) {
            curPos = tp;
            break;
          }
        }
        var tStart = tocCandidates.length > 240 ? Math.max(0, (curPos >= 0 ? curPos : 0) - 120) : 0;
        var tEnd = tocCandidates.length > 240 ? Math.min(tocCandidates.length, tStart + 240) : tocCandidates.length;
        for (var ti = tStart; ti < tEnd; ti++) {
          var tItem = tocCandidates[ti];
          var tUrl = tItem.rawUrl ? qlNormalizeNavUrl(tItem.rawUrl, true) : '';
          if (!tUrl && tItem.cid) {
            var wnState = qlCurrentWebNovelInfo();
            if (wnState && wnState.bookId) {
              tUrl = qlNormalizeNavUrl(location.protocol + '//' + location.host + wnState.locPrefix + '/book/' + wnState.bookId + '/' + tItem.cid, true);
            } else if (activeCid) {
              tUrl = qlProveSelectUrl(String(activeCid), tItem.cid);
            }
          }
          if (!tUrl) continue;
          var isCurToc = (ti === curPos) || (activeCid && tItem.cid && tItem.cid === activeCid) || (tUrl === location.href);
          qlPushToc(tUrl, tItem.title, isCurToc, tItem.cid);
        }
      }

      // Guard against stale global state after infinite scroll changes the URL
      var isStaleGlobal = !!(urlChapId && f.curId && f.curId !== urlChapId);
      if (isStaleGlobal) {
        f.next = '';
        f.prev = '';
        f.nextId = '';
        f.prevId = '';
        f.curId = urlChapId;
      }

      if ((!f.next && !f.nextId) || (!f.prev && !f.prevId) || tocLinks.length < 2) {
        var scripts = document.querySelectorAll('script:not([src])');
        var idRe = /\\?["']?(nextChapterId|preChapterId|prevChapterId|previousChapterId|chapterId|next_chapter_id|prev_chapter_id)\\?["']?\s*[:=]\s*\\?["']?([A-Za-z0-9_-]{1,40})/g;
        var urlRe = /\\?["']?(nextChapterUrl|prevChapterUrl|preChapterUrl|previousChapterUrl|next_chapter_url|prev_chapter_url)\\?["']?\s*[:=]\s*\\?["']([^"'\\]{2,300})/g;
        var wnInline = qlCurrentWebNovelInfo();
        for (var si = 0; si < scripts.length && si < 60; si++) {
          var txt = scripts[si].textContent || '';
          if (txt.length > 1500000) continue;
          if (wnInline && tocLinks.length < 2 && wnInline.curCid && txt.indexOf(wnInline.curCid) >= 0 &&
              (txt.indexOf('chapterItems') >= 0 || txt.indexOf('volumeItems') >= 0 || txt.indexOf('"chapters"') >= 0)) {
            var inlineCands = [];
            var seenInline = {};
            var pairRe1 = /\{[^{}]{0,400}"(?:id|chapterId|cid)"\s*:\s*"?(\d{6,})"?[^{}]{0,400}"(?:name|chapterName|title)"\s*:\s*"([^"]{1,120})"/g;
            var pairRe2 = /\{[^{}]{0,400}"(?:name|chapterName|title)"\s*:\s*"([^"]{1,120})"[^{}]{0,400}"(?:id|chapterId|cid)"\s*:\s*"?(\d{6,})"?/g;
            var pm;
            while ((pm = pairRe1.exec(txt)) !== null && inlineCands.length < 1500) {
              if (!seenInline[pm[1]]) {
                seenInline[pm[1]] = true;
                inlineCands.push({ cid: pm[1], title: pm[2] });
              }
            }
            if (inlineCands.length < 2) {
              while ((pm = pairRe2.exec(txt)) !== null && inlineCands.length < 1500) {
                if (!seenInline[pm[2]]) {
                  seenInline[pm[2]] = true;
                  inlineCands.push({ cid: pm[2], title: pm[1] });
                }
              }
            }
            if (inlineCands.length >= 2) {
              if (inlineCands.length > totalChapterCount) totalChapterCount = inlineCands.length;
              var iCur = -1;
              for (var ic = 0; ic < inlineCands.length; ic++) {
                if (inlineCands[ic].cid === wnInline.curCid) { iCur = ic; break; }
              }
              var iStart = inlineCands.length > 240 ? Math.max(0, (iCur >= 0 ? iCur : 0) - 120) : 0;
              var iEnd = inlineCands.length > 240 ? Math.min(inlineCands.length, iStart + 240) : inlineCands.length;
              for (var ii = iStart; ii < iEnd; ii++) {
                var iUrl = qlNormalizeNavUrl(location.protocol + '//' + location.host + wnInline.locPrefix + '/book/' + wnInline.bookId + '/' + inlineCands[ii].cid, true);
                if (iUrl) qlPushToc(iUrl, inlineCands[ii].title, inlineCands[ii].cid === wnInline.curCid, inlineCands[ii].cid);
              }
            }
          }
          var hasIdHint = txt.indexOf('hapterId') >= 0 || txt.indexOf('chapter_id') >= 0;
          var hasUrlHint = txt.indexOf('hapterUrl') >= 0 || txt.indexOf('chapter_url') >= 0;
          if (!hasIdHint && !hasUrlHint) continue;
          var sCurId = '', sNextId = '', sPrevId = '', sNextUrl = '', sPrevUrl = '';
          if (hasIdHint) {
            var mm;
            idRe.lastIndex = 0;
            while ((mm = idRe.exec(txt)) !== null) {
              var key = mm[1].toLowerCase().replace(/[-_]/g, '');
              if (key === 'nextchapterid') { if (!sNextId) sNextId = mm[2]; }
              else if (key === 'chapterid') { if (!sCurId) sCurId = mm[2]; }
              else if (!sPrevId) sPrevId = mm[2];
            }
          }
          if (hasUrlHint) {
            var um;
            urlRe.lastIndex = 0;
            while ((um = urlRe.exec(txt)) !== null) {
              var ukey = um[1].toLowerCase().replace(/[-_]/g, '');
              var cleanedU = um[2].replace(/\\u002F/gi, '/').replace(/\\\//g, '/');
              if (ukey === 'nextchapterurl') { if (!sNextUrl) sNextUrl = takeUrl(cleanedU, true); }
              else if (!sPrevUrl) sPrevUrl = takeUrl(cleanedU, true);
            }
          }
          if (urlChapId && sCurId && sCurId !== urlChapId) continue;
          if (!f.curId && sCurId) f.curId = sCurId;
          if (!f.nextId && sNextId && sNextId !== urlChapId) f.nextId = sNextId;
          if (!f.prevId && sPrevId && sPrevId !== urlChapId) f.prevId = sPrevId;
          if (!f.next && sNextUrl) f.next = sNextUrl;
          if (!f.prev && sPrevUrl) f.prev = sPrevUrl;
        }
      }
      var effCurId = f.curId || urlChapId;
      var safeNextId = (f.nextId && f.nextId !== urlChapId) ? f.nextId : '';
      var safePrevId = (f.prevId && f.prevId !== urlChapId) ? f.prevId : '';
      var nextUrl = f.next || qlBuildChapterUrlFromId(safeNextId, effCurId);
      var prevUrl = f.prev || qlBuildChapterUrlFromId(safePrevId, effCurId);
      qlPushNav(nextUrl, 'next', 'Next Chapter', 'ql-state-nav', safeNextId);
      qlPushNav(prevUrl, 'prev', 'Previous Chapter', 'ql-state-nav', safePrevId);
    }
    try { qlCollectStreamNav(); } catch (e) {}
    try { qlCollectDataAttrNav(); } catch (e) {}
    try { qlCollectStateNav(); } catch (e) {}

    return {
      url: location.href,
      title: document.title || '',
      domLinks: domLinks,
      selectOptions: selectOptions,
      tocLinks: tocLinks,
      totalChapterCount: totalChapterCount
    };
  }
"""

    internal const val SHARED_NOVEL_HELPERS_JS = """
  var QL_NOVEL_SKIP_SEL = 'script,style,noscript,iframe,svg,header,footer,nav,aside,form,button,.ads,.ad,.comment,.comments,.sidebar,.navbar,.footer,.header,.related,.recommend,.modal,.popup,.consent,[role="dialog"],[role="progressbar"],[aria-modal="true"]';
  var QL_NOVEL_SELECTORS = [
    '.node-doc', '#novel_honbun', '#chapter-content', '#chapter_text', '.chapter-content',
    '.chapter-text', '.text-chapter', '.js-chapter-text', '.chapter__text',
    '.cha-content', '.cha-words', '.cha-word', '.j_chapter_content',
    '#chapterContent', '#chapter-container', '.chapter_content', '.chapter-body',
    '.read-content', '#chr-content', '.chr-c', '#htmlContent', '#BookText',
    '.det-text', '.reader-content', '.reading-content', '.entry-content',
    '.text-left', '.chapter-c', '.novel-body', '.reader-container',
    '.text-container', '.b-story-body-x', '[itemprop="articleBody"]',
    '[data-reader-text]', '#content', '.content', 'article', 'main'
  ];
  var QL_NOVEL_GENERIC_SEL = { 'article': 1, 'main': 1, '.entry-content': 1, '#content': 1, '.content': 1 };
  var QL_NOVEL_NOISE_SEL = 'script,style,noscript,template,iframe,svg,canvas,button,input,select,textarea,nav,aside,footer,header,h1,.cha-tit,.cha-hd,.cha-ft,.cha-info,.cha-vote,.cha-gift,.cha-hr,.cha-loader,.j_chapterLoading,.m-thou,.chapter-title,rt,rp,.ads,.ad,.adsbygoogle,.comment,.comments,.para-comment,.para-comment-num,.para-comment_num,.j_open_para_comment,.j_para_comment,.j_para_comment_count,[class*="comment-count"],[class*="comment_num"],[class*="creator-thought"],[class*="creators-thought"],[class*="author-thought"],[class*="author-words"],[class*="para-num"],[class*="j_para_num"],[class*="power-stone"],.sidebar,.navbar,.related,.recommend,.modal,.popup,.consent,.share,.social,[role="dialog"],[role="progressbar"],[aria-modal="true"],[aria-hidden="true"],pirate,.pirate';
  var QL_NOVEL_NOISE_CLASS_RE = /(^|[\s_-])(comments?|comment[-_]?(?:box|list|wrap|section|area|count|num|btn|badge|icon|trigger|bubble)|para[-_]?comment|paragraph[-_]?comment|j_para_comment|recommend(?:ed|ations?)?|related|sidebar|navbar|popup|modal|cookie|consent|banner|advert(?:isement)?|ads?|adsbygoogle|share[-_]?btn|social|pirate)($|[\s_-])/i;
  var QL_NOVEL_STRICT_NOISE_P_RE = /(para[-_]?comment|j_para_comment|comment[-_]?(?:count|num|box|list)|ads?|advert|pirate|banner|share|social)/i;
  var QL_NOVEL_WATERMARK_RE = /(find authorized novels in webnovel|faster updates, better experience|please click www\.webnovel\.com|visit webnovel\.com|read latest chapters at|this chapter (is|was) (updated|uploaded) (by|at)|support the (author|translator) by reading at|is not (the|an) official (site|source))/i;
  var QL_NOVEL_UI_LINE_RE = /^(?:creators['’]?\s*thoughts|author['’]?\s*thoughts|мысли\s+авторов|comment|comments|комментари[йяев]|vote|голос(?:овать)?|send\s+gift|отправить\s+подарок|wanna\s+gift\s+the\s+story\??\s*try\s+one\.?|\d+\s+comments?|\d+\s*(?:min|mins|minute|minutes|мин\.?|минут[аы]?)\s+(?:read|reading|чтения)|(?:[←→«»‹›<>|·•—–\-\s]*(?:(?:previous|prev\.?|next|first|last)\s+(?:chapter|chap\.?|ch\.?|page|episode|part)|table\s+of\s+contents|chapter\s+list|предыдущ(?:ая|ую)\s+глав[ау]?|пред\.?\s+глав[ау]?|следующ(?:ая|ую)\s+глав[ау]?|след\.?\s+глав[ау]?|список\s+глав|оглавление)[←→«»‹›<>|·•—–\-\s]*)+)$/i;
  var QL_CHAPTER_UNIT_SEL = '[data-cid],[data-chapter-id],[data-chapterid],[data-chapter-url],[data-id],[data-chapter],[id^="chapter-"],[id^="chapter_"],[id^="chap-"],[id^="cha-"],[id^="cha_"],[id^="cid-"],[id^="cid_"],[class*="j_chapter_"]';
  var QL_KNOWN_CHAPTER_WRAP_SEL = '.cha-content,.chapter_content,.j_chapterWrapper,.chapter-wrap,.chapter-box';
  var QL_UNIT_SKIP_TAGS = /^(a|option|li|button|select|p|span|i|em|strong|b|label)$/;

  function qlStripSafeLayoutTokens(cls) {
    return String(cls || '')
      .replace(/(?:^|[\s_-])(?:no|has|with|show|hide|fixed|sticky)[-_]?(?:header|footer|sidebar|navbar|ads?|comments?|modal|popup)s?(?=$|[\s_-])/gi, ' ')
      .replace(/(?:^|[\s_-])(?:header|footer|sidebar)[-_]?(?:fixed|sticky|hidden|visible|show|open)|ad[-_]?free|para[-_]?comment[-_]?allowed|comment[-_]?(?:allowed|enabled|disabled|open|closed)/gi, ' ');
  }

  function qlIsNoiseNovel(el) {
    var cur = el;
    var depth = 0;
    while (cur && depth < 6) {
      var tag = (cur.tagName || '').toLowerCase();
      if (tag === 'body' || tag === 'html') return false;
      if (tag === 'header' || tag === 'footer' || tag === 'nav' || tag === 'aside' || tag === 'script' || tag === 'style') return true;
      var role = String((cur.getAttribute && cur.getAttribute('role')) || '').toLowerCase();
      if (role === 'dialog' || (cur.getAttribute && cur.getAttribute('aria-modal') === 'true')) return true;
      var rawCls = ((cur.getAttribute && cur.getAttribute('class')) || (typeof cur.className === 'string' ? cur.className : '')) + ' ' + String(cur.id || '');
      var cleanCls = qlStripSafeLayoutTokens(rawCls);
      if (QL_NOVEL_NOISE_CLASS_RE.test(cleanCls)) return true;
      cur = cur.parentElement;
      depth++;
    }
    return false;
  }

  function qlIsAccessBlockedDom() {
    var titleLow = (document.title || '').toLowerCase();
    return /(код ошибки 1020|error\s+1020|error\s+1015|error\s+1009|ddos-guard|stormwall|you have been blocked|access denied.*cloudflare|cloudflare.*access denied)/i.test(titleLow);
  }

  function qlIsChallengeDom() {
    var h = (location.hostname || '').toLowerCase();
    var p = (location.pathname || '').toLowerCase();
    if (p.indexOf('/cdn-cgi/challenge') === 0 || p.indexOf('/sorry/') === 0 || p.indexOf('/showcaptcha') === 0) return true;
    if (h.indexOf('challenges.cloudflare.com') >= 0) return true;
    var titleLow = (document.title || '').toLowerCase();
    if (/(just a moment|attention required|checking your browser|verify you are human|один момент|проверка браузера|я не робот|smartcaptcha|выполнение проверки|проверк[аи] безопасности)/i.test(titleLow)) return true;
    return !!document.querySelector('#challenge-form, .cf-turnstile, iframe[src*="challenges.cloudflare.com"], iframe[src*="hcaptcha.com"]');
  }

  function qlIsSearchOrConsentDom() {
    var h = (location.hostname || '').toLowerCase();
    var p = (location.pathname || '').toLowerCase();
    if (/^(consent|accounts)\.google\./.test(h)) return true;
    if (/^(www\.)?google\./.test(h) && (p === '/' || p.indexOf('/search') === 0 || p.indexOf('/sorry') === 0)) return true;
    var titleLow = (document.title || '').toLowerCase();
    if (/(before you continue to google|прежде чем перейти к google)/i.test(titleLow)) return true;
    return qlIsChallengeDom();
  }

  function qlChapterTokenOf(el) {
    var res = { token: '', url: '' };
    if (!el || !el.getAttribute) return res;
    var attrs = ['data-cid', 'data-chapter-id', 'data-chapterid'];
    for (var i = 0; i < attrs.length; i++) {
      var v = String(el.getAttribute(attrs[i]) || '').trim();
      if (/^[A-Za-z0-9_-]{1,40}$/.test(v) && /\d/.test(v)) { res.token = v; break; }
    }
    if (!res.token) {
      var did = String(el.getAttribute('data-id') || '').trim();
      if (/^\d{5,}$/.test(did) || (/^[A-Za-z0-9_-]{4,40}$/.test(did) && /[A-Za-z]/.test(did) && /\d/.test(did))) {
        res.token = did;
      }
    }
    if (!res.token) {
      var dch = String(el.getAttribute('data-chapter') || '').trim();
      if (/^[A-Za-z0-9_-]{1,40}$/.test(dch) && /\d/.test(dch)) res.token = dch;
    }
    if (!res.token) {
      var idm = /^(?:chapter|chap|ch|cha|cid)[-_]?(\d{2,})$/i.exec(String(el.id || ''));
      if (idm) res.token = idm[1];
    }
    if (!res.token) {
      var cm = /(?:^|\s)j_chapter_(\d{3,})(?:\s|$)/.exec(String(el.getAttribute('class') || ''));
      if (cm) res.token = cm[1];
    }
    var cu = String(el.getAttribute('data-chapter-url') || '').trim();
    if (cu) { res.url = cu; if (!res.token) res.token = cu; }
    return res;
  }

  function qlFindChapterUnits() {
    var nodes = qlQueryAllDeep(QL_CHAPTER_UNIT_SEL);
    var byToken = {};
    var units = [];
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var tag = String(el.tagName || '').toLowerCase();
      if (QL_UNIT_SKIP_TAGS.test(tag)) continue;
      if (qlIsNoiseNovel(el)) continue;
      if (el.closest && el.closest('.toc,.chapter-list,.chapters-list,.catalog,[class*="catalog"],nav,aside,select,[role="listbox"],[role="menu"]')) continue;
      var info = qlChapterTokenOf(el);
      if (!info.token) continue;
      if ((el.textContent || '').trim().length < 200) continue;
      var ex = byToken[info.token];
      if (ex) {
        if (el.contains(ex.el)) ex.el = el;
        if (!ex.url && info.url) ex.url = info.url;
        continue;
      }
      var unit = { el: el, token: info.token, url: info.url };
      byToken[info.token] = unit;
      units.push(unit);
    }
    if (units.length < 2) {
      var wraps = qlQueryAllDeep(QL_KNOWN_CHAPTER_WRAP_SEL).filter(function(w) {
        return !qlIsNoiseNovel(w) && (w.textContent || '').trim().length >= 200;
      });
      var topWraps = wraps.filter(function(w) {
        for (var q = 0; q < wraps.length; q++) {
          if (wraps[q] !== w && wraps[q].contains(w)) return false;
        }
        return true;
      });
      if (topWraps.length >= 2) {
        for (var wi = 0; wi < topWraps.length; wi++) {
          var we = topWraps[wi];
          var wInfo = qlChapterTokenOf(we);
          if (!wInfo.token && we.querySelector) {
            var innerCid = we.querySelector('[data-cid],[data-chapter-id],[data-chapterid]');
            if (innerCid) wInfo = qlChapterTokenOf(innerCid);
          }
          if (!wInfo.token && we.querySelector) {
            var bookLink = we.querySelector('a[href*="/book/"]');
            if (bookLink) {
              var bHref = String(bookLink.getAttribute('href') || '');
              var bm = /\/book\/(?:[^\/]+_)?\d{6,}\/(?:[^\/]+_)?(\d{6,})/i.exec(bHref);
              if (bm && bm[1]) {
                wInfo.token = bm[1];
                wInfo.url = bHref;
              }
            }
          }
          if (!wInfo.token) continue;
          if (!byToken[wInfo.token]) {
            var wu = { el: we, token: wInfo.token, url: wInfo.url };
            byToken[wInfo.token] = wu;
            units.push(wu);
          }
        }
      }
    }
    var leaf = [];
    for (var a = 0; a < units.length; a++) {
      var wraps = false;
      for (var b = 0; b < units.length; b++) {
        if (a !== b && units[a].el !== units[b].el && units[a].el.contains(units[b].el)) {
          wraps = true;
          break;
        }
      }
      if (!wraps) leaf.push(units[a]);
    }
    leaf.sort(function(x, y) {
      try {
        var pos = x.el.compareDocumentPosition(y.el);
        if (pos & 4) return -1;
        if (pos & 2) return 1;
        return 0;
      } catch (e) {
        return 0;
      }
    });
    return leaf;
  }

  function qlPickCurrentUnit(units) {
    if (!units || !units.length) return null;
    var href = String(location.href || '').split('#')[0].replace(/\/+$/, '');
    for (var i = 0; i < units.length; i++) {
      var u = units[i];
      if (u.url) {
        try {
          if (new URL(u.url, location.href).href.split('#')[0].replace(/\/+$/, '') === href) return u;
        } catch (e) {}
      }
      if (u.token && /^[A-Za-z0-9_-]+$/.test(u.token)) {
        var re = new RegExp('(^|[^A-Za-z0-9])' + u.token + '([^A-Za-z0-9]|' + String.fromCharCode(36) + ')');
        if (re.test(href)) return u;
      }
    }
    var best = null, bestVis = 0;
    var vh = window.innerHeight || 0;
    for (var k = 0; k < units.length; k++) {
      var r = units[k].el.getBoundingClientRect ? units[k].el.getBoundingClientRect() : null;
      if (!r) continue;
      var vis = Math.min(r.bottom, vh) - Math.max(r.top, 0);
      if (vis > bestVis) { bestVis = vis; best = units[k]; }
    }
    return best || units[0];
  }

  function qlMostVisible(els) {
    var best = els[0], bestVis = 0, vh = window.innerHeight || 0;
    for (var i = 0; i < els.length; i++) {
      var r = els[i].getBoundingClientRect ? els[i].getBoundingClientRect() : null;
      if (!r) continue;
      var vis = Math.min(r.bottom, vh) - Math.max(r.top, 0);
      if (vis > bestVis) { bestVis = vis; best = els[i]; }
    }
    return best;
  }

  function qlScoreTextEl(el) {
    var txt = (el.innerText || el.textContent || '').trim();
    var len = txt.length;
    if (len < 200) return null;
    var links = el.querySelectorAll('a');
    var linkLen = 0;
    for (var i = 0; i < links.length && i < 400; i++) {
      linkLen += (links[i].innerText || links[i].textContent || '').trim().length;
    }
    var ratio = linkLen / Math.max(1, len);
    if (ratio > 0.4) return null;
    var pCount = el.querySelectorAll('p').length;
    var brCount = el.querySelectorAll('br').length;
    return { el: el, len: len, score: len * (1 - ratio) + pCount * 80 + brCount * 25 };
  }

  function qlFindNovelRoot() {
    var units = qlFindChapterUnits();
    var unit = units.length ? qlPickCurrentUnit(units) : null;
    var scope = unit ? unit.el : null;
    var bestSpec = null, bestGen = null, specSel = '';
    for (var s = 0; s < QL_NOVEL_SELECTORS.length; s++) {
      var sel = QL_NOVEL_SELECTORS[s];
      var els = scope ? Array.prototype.slice.call(scope.querySelectorAll(sel)) : qlQueryAllDeep(sel);
      if (scope && scope.matches && scope.matches(sel)) els.unshift(scope);
      for (var k = 0; k < els.length; k++) {
        if (qlIsNoiseNovel(els[k])) continue;
        var c = qlScoreTextEl(els[k]);
        if (!c) continue;
        if (QL_NOVEL_GENERIC_SEL[sel]) {
          if (!bestGen || c.score > bestGen.score) bestGen = c;
        } else if (!bestSpec || c.score > bestSpec.score) {
          bestSpec = c;
          specSel = sel;
        }
      }
    }
    var chosen = null, matchedKnown = false;
    if (bestSpec && (!bestGen || bestSpec.len >= bestGen.len * 0.5)) {
      chosen = bestSpec;
      matchedKnown = true;
    } else if (bestGen) {
      chosen = bestGen;
    }
    if (chosen && matchedKnown && !scope) {
      var peers = qlQueryAllDeep(specSel).filter(function(p) {
        return !qlIsNoiseNovel(p) && (p.innerText || p.textContent || '').trim().length >= 200;
      });
      var tops = peers.filter(function(p) {
        for (var q = 0; q < peers.length; q++) {
          if (peers[q] !== p && peers[q].contains(p)) return false;
        }
        return true;
      });
      if (tops.length >= 2) chosen = qlScoreTextEl(qlMostVisible(tops)) || chosen;
    }
    if (chosen) {
      // Tighten: prefer a more specific inner novel container (e.g. .cha-words inside .cha-content).
      for (var ts = 0; ts < QL_NOVEL_SELECTORS.length; ts++) {
        var tSel = QL_NOVEL_SELECTORS[ts];
        var isSpec = !QL_NOVEL_GENERIC_SEL[tSel];
        var minRatio = isSpec ? 0.65 : 0.85;
        var inner = chosen.el.querySelectorAll(tSel);
        for (var t = 0; t < inner.length; t++) {
          if (inner[t] === chosen.el || qlIsNoiseNovel(inner[t])) continue;
          var ic = qlScoreTextEl(inner[t]);
          if (ic && ic.len >= chosen.len * minRatio) chosen = ic;
        }
      }
    }
    var root = chosen ? chosen.el : null;
    if (!root && scope) { root = scope; matchedKnown = true; }
    if (!root) {
      var bestScore = 0;
      var blocks = document.querySelectorAll('div,section');
      for (var i = 0; i < blocks.length; i++) {
        var b = blocks[i];
        if (qlIsNoiseNovel(b)) continue;
        var ps = b.querySelectorAll(':scope > p');
        if (ps.length >= 3) {
          var len = 0;
          for (var x = 0; x < ps.length; x++) len += (ps[x].innerText || '').trim().length;
          var sc = len + ps.length * 60;
          if (sc > bestScore) { bestScore = sc; root = b; }
        }
      }
    }
    if (!root) {
      var dCandidates = [];
      var dBlocks = document.querySelectorAll('div,section,article,main');
      for (var di = 0; di < dBlocks.length; di++) {
        var db = dBlocks[di];
        if (qlIsNoiseNovel(db)) continue;
        var dTxt = (db.innerText || db.textContent || '').trim();
        var dLen = dTxt.length;
        if (dLen < 300) continue;
        var directDivs = db.querySelectorAll(':scope > div').length;
        var brs = db.querySelectorAll('br').length;
        if (directDivs < 3 && brs < 3) continue;
        var dLinks = db.querySelectorAll('a');
        var dLinkLen = 0;
        for (var li = 0; li < dLinks.length && li < 400; li++) {
          dLinkLen += (dLinks[li].innerText || dLinks[li].textContent || '').trim().length;
        }
        if (dLinkLen / Math.max(1, dLen) > 0.35) continue;
        dCandidates.push({ el: db, len: dLen });
      }
      var bestFallbackLen = -1;
      for (var fi = 0; fi < dCandidates.length; fi++) {
        var fc = dCandidates[fi];
        var hasTightChild = false;
        for (var fj = 0; fj < dCandidates.length; fj++) {
          if (fi !== fj && fc.el.contains(dCandidates[fj].el) && dCandidates[fj].len >= fc.len * 0.85) {
            hasTightChild = true;
            break;
          }
        }
        if (!hasTightChild && fc.len > bestFallbackLen) {
          bestFallbackLen = fc.len;
          root = fc.el;
        }
      }
    }
    return { root: root || document.body, matchedKnown: matchedKnown, unit: unit, units: units };
  }

  var QL_NOVEL_IMG_BAD_RE = /(spacer|pixel|blank|avatar|icon|emoji|logo|advert|banner|badge|coin|gift|button|loading|spinner|thumb_avatar)/i;

  function qlPickNovelImgUrl(im) {
    if (!im || !im.getAttribute) return '';
    var attrs = ['data-src', 'data-original', 'data-lazy-src', 'data-url', 'src'];
    var raw = '';
    for (var i = 0; i < attrs.length; i++) {
      var v = String(im.getAttribute(attrs[i]) || '').trim();
      if (v && !/^data:/i.test(v)) { raw = v; break; }
    }
    if (!raw) {
      var srcset = String(im.getAttribute('srcset') || '').trim();
      if (srcset) {
        var first = srcset.split(',')[0].trim().split(/\s+/)[0];
        if (first && !/^data:/i.test(first)) raw = first;
      }
    }
    if (!raw) return '';
    var abs = '';
    try {
      var u = new URL(raw, location.href);
      if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
      abs = u.href;
    } catch (e) {
      return '';
    }
    if (/\.svg(?:[?#]|$)/i.test(abs)) return '';
    var meta = abs + ' ' + String(im.getAttribute('class') || '') + ' ' + String(im.getAttribute('alt') || '');
    if (QL_NOVEL_IMG_BAD_RE.test(meta)) return '';
    var w = Number(im.naturalWidth || im.getAttribute('width') || im.width || 0);
    var h = Number(im.naturalHeight || im.getAttribute('height') || im.height || 0);
    if ((w > 0 && w < 80) || (h > 0 && h < 80)) return '';
    return abs;
  }

  function qlCleanClone(root) {
    var orig = root.querySelectorAll('*');
    var clone = root.cloneNode(true);
    var copy = clone.querySelectorAll('*');
    var drop = [];
    if (orig.length === copy.length) {
      var lim = Math.min(orig.length, 6000);
      var hasCs = typeof getComputedStyle === 'function';
      for (var i = 0; i < lim; i++) {
        if (orig[i].tagName === 'IMG') {
          var resolvedImg = qlPickNovelImgUrl(orig[i]);
          if (resolvedImg) copy[i].setAttribute('data-ql-img-src', resolvedImg);
          else { drop.push(copy[i]); continue; }
        }
        if (orig[i].hidden) { drop.push(copy[i]); continue; }
        if (!hasCs) continue;
        var cs = null;
        try { cs = getComputedStyle(orig[i]); } catch (e) {}
        if (!cs) continue;
        if (cs.display === 'none') { drop.push(copy[i]); continue; }
        var isLeaf = !orig[i].children || orig[i].children.length === 0;
        if (!isLeaf) continue;
        var fSize = parseFloat(cs.fontSize);
        var opac = parseFloat(cs.opacity);
        var leafLen = (orig[i].textContent || '').trim().length;
        var isClipZero = cs.clip === 'rect(0px, 0px, 0px, 0px)' || cs.clip === 'rect(0, 0, 0, 0)';
        var isTransparent = orig[i].tagName !== 'IMG' && (cs.color === 'rgba(0, 0, 0, 0)' || cs.color === 'transparent') &&
          cs.backgroundClip !== 'text' && cs.webkitBackgroundClip !== 'text';
        var isPosAbs = cs.position === 'absolute' || cs.position === 'fixed';
        var isOffScreen = isPosAbs && (parseFloat(cs.left) < -999 || parseFloat(cs.top) < -999);
        var isTinyBox = isPosAbs && cs.overflow === 'hidden' && (parseFloat(cs.width) <= 2 || parseFloat(cs.height) <= 2);
        if (cs.visibility === 'hidden' || cs.visibility === 'collapse' ||
            (orig[i].tagName !== 'IMG' && !isNaN(fSize) && fSize <= 0.5) ||
            (!isNaN(opac) && opac <= 0.01 && leafLen < 200) ||
            isClipZero || isTransparent || isOffScreen || isTinyBox) {
          drop.push(copy[i]);
        }
      }
    }
    var junk = clone.querySelectorAll(QL_NOVEL_NOISE_SEL);
    for (var j = 0; j < junk.length; j++) drop.push(junk[j]);
    var classed = clone.querySelectorAll('[class],[id]');
    for (var c = 0; c < classed.length; c++) {
      var node = classed[c];
      var meta = qlStripSafeLayoutTokens(String(node.getAttribute('class') || '') + ' ' + String(node.id || ''));
      if (!QL_NOVEL_NOISE_CLASS_RE.test(meta)) continue;
      if (node.tagName === 'P' && !QL_NOVEL_STRICT_NOISE_P_RE.test(meta) && (node.textContent || '').trim().length > 40) {
        continue;
      }
      drop.push(node);
    }
    for (var d = 0; d < drop.length; d++) {
      if (drop[d].parentNode) drop[d].parentNode.removeChild(drop[d]);
    }
    var brs = clone.querySelectorAll('br');
    for (var r = 0; r < brs.length; r++) {
      if (brs[r].parentNode) brs[r].parentNode.replaceChild(document.createTextNode('\u2029'), brs[r]);
    }
    return clone;
  }

  var QL_BLOCK_TAGS = /^(P|DIV|LI|BLOCKQUOTE|H2|H3|H4|H5|H6|PRE|SECTION|ARTICLE|TR|DD|DT|FIGCAPTION|CENTER|UL|OL|TABLE)$/;
  function qlFlushBlock(out, buf) {
    if (!buf.length) return;
    var text = buf.join('');
    buf.length = 0;
    var lines = text.split(/\u2029+/);
    for (var i = 0; i < lines.length; i++) {
      var t = lines[i]
        .replace(/[\u200b\u200c\u200d\ufeff\u00ad]/g, '')
        .replace(/[ \t\n\r\f\v\u00a0]+/g, ' ')
        .trim();
      if (t) out.push(t);
    }
  }
  function qlCollectBlocks(node, out, buf) {
    for (var c = node.firstChild; c; c = c.nextSibling) {
      if (c.nodeType === 3) { buf.push(c.nodeValue || ''); continue; }
      if (c.nodeType !== 1) continue;
      if (c.tagName === 'IMG') {
        var imgUrl = (c.getAttribute && c.getAttribute('data-ql-img-src')) || qlPickNovelImgUrl(c);
        if (imgUrl) {
          qlFlushBlock(out, buf);
          out.push('[[QL_IMG]]' + imgUrl);
        }
        continue;
      }
      if (QL_BLOCK_TAGS.test(c.tagName)) {
        qlFlushBlock(out, buf);
        qlCollectBlocks(c, out, buf);
        qlFlushBlock(out, buf);
      } else {
        qlCollectBlocks(c, out, buf);
      }
    }
  }
  function qlFilterParagraphs(list) {
    var out = [];
    for (var i = 0; i < list.length; i++) {
      var t = list[i];
      if (!t) continue;
      if (t.indexOf('[[QL_IMG]]') === 0) {
        if (out.length && out[out.length - 1] === t) continue;
        out.push(t);
        continue;
      }
      if (/^\d{1,4}$/.test(t)) continue;
      if (QL_NOVEL_UI_LINE_RE.test(t)) continue;
      if (t.length < 220 && QL_NOVEL_WATERMARK_RE.test(t)) continue;
      if (out.length && out[out.length - 1] === t && t.length > 40) continue;
      out.push(t);
    }
    return out;
  }
  function qlExtractParagraphs(root) {
    if (!root) return [];
    var blocks = [], buf = [];
    try {
      var clone = qlCleanClone(root);
      qlCollectBlocks(clone, blocks, buf);
      qlFlushBlock(blocks, buf);
    } catch (e) {
      blocks = [];
    }
    var paras = qlFilterParagraphs(blocks);
    if (paras.length < 2) {
      var legacy = [];
      var lines = (root.innerText || '').split(/\n+/);
      for (var l = 0; l < lines.length; l++) {
        var line = lines[l].trim();
        if (line.length >= 3) legacy.push(line);
      }
      legacy = qlFilterParagraphs(legacy);
      if (legacy.join('').length > paras.join('').length) paras = legacy;
    }
    return paras;
  }

  function qlDetectLocked(found) {
    var area = (found && found.unit && found.unit.el) || (found && found.root && found.root.parentElement) || document;
    try {
      if (area && area.getAttribute && area.getAttribute('data-islock') === '1') return true;
      return !!area.querySelector('[data-islock="1"],.j_locked,.cha-lock,._lock,[class*="chapter-lock"],[class*="locked-chapter"],[class*="lock-chapter"],[class*="unlock-chapter"],.j_unlock,.paywall,.chapter-locked,[data-locked="true"]');
    } catch (e) {
      return false;
    }
  }
"""

    val EXTRACT_NOVEL_JS: String by lazy {
        buildString(72_000) {
            append(
                """
(function() {
"""
            )
            append(SHARED_DOM_TRAVERSAL_JS)
            append(SHARED_NOVEL_HELPERS_JS)
            append(EXTRACT_NAV_SNAPSHOT_JS)
            append(
                """
  var blocked = qlIsAccessBlockedDom();
  var challenge = qlIsChallengeDom();
  if (blocked || challenge || qlIsSearchOrConsentDom()) {
    return JSON.stringify({ title: document.title || '', url: location.href, paragraphs: [], isChallengePage: challenge, isAccessBlocked: blocked, isLocked: false, navSnapshot: { url: location.href, title: document.title || '', domLinks: [], selectOptions: [], tocLinks: [] } });
  }
  var found = qlFindNovelRoot();
  var paras = qlExtractParagraphs(found.root);
  var totalLen = 0;
  for (var pi = 0; pi < paras.length; pi++) totalLen += paras[pi].length;
  var locked = totalLen < 1500 && qlDetectLocked(found);
  var tScope = (found.unit && found.unit.el) || null;
  var h1 = (tScope && tScope.querySelector('.cha-tit h1, h1.cha-tit, .chapter-title, h1, h2, h3')) || document.querySelector('.cha-tit h1, h1.cha-tit, .det-hd h1, h1');
  var rawTitle = h1 ? (h1.innerText || h1.textContent || '') : '';
  if (!rawTitle && tScope && tScope.getAttribute) rawTitle = tScope.getAttribute('data-chaptername') || '';
  var heading = rawTitle.replace(/\s+/g, ' ').trim() || document.title || '';
  var navSnapshot = qlCollectNavSnapshot();
  return JSON.stringify({
    title: heading,
    url: location.href,
    paragraphs: paras,
    isChallengePage: false,
    isAccessBlocked: false,
    isLocked: locked,
    navSnapshot: navSnapshot
  });
})();
"""
            )
        }
    }

    const val SPA_NAV_HOOK_JS = """
(function() {
  try {
    if (window.__qlSpaHooked) return 'ok';
    window.__qlSpaHooked = true;
    window.__qlSpaState = { seq: 0, url: location.href, title: document.title || '' };
    function qlNotifySpa() {
      try {
        window.__qlSpaState = {
          seq: (window.__qlSpaState ? window.__qlSpaState.seq : 0) + 1,
          url: location.href,
          title: document.title || ''
        };
      } catch (e) {}
    }
    var origPush = history.pushState;
    if (typeof origPush === 'function') {
      history.pushState = function() {
        var r = origPush.apply(this, arguments);
        qlNotifySpa();
        return r;
      };
    }
    var origReplace = history.replaceState;
    if (typeof origReplace === 'function') {
      history.replaceState = function() {
        var r = origReplace.apply(this, arguments);
        qlNotifySpa();
        return r;
      };
    }
    window.addEventListener('popstate', qlNotifySpa, true);
    window.addEventListener('hashchange', qlNotifySpa, true);
    return 'installed';
  } catch (e) {
    return 'err';
  }
})();
"""

    internal const val ASYNC_NAV_CORE_JS = """
(function(token) {
  var state = { token: token, done: false, domLinks: [], tocLinks: [], totalChapterCount: 0 };
  window.__qlAsyncNav = state;

  function normHost(h) {
    var s = String(h || '').toLowerCase().replace(/\.$/, '').replace(/^(www|m)\./, '');
    var parts = s.split('.');
    if (parts.length >= 3 && /^(\d{1,2}|[a-z])$/.test(parts[0])) s = parts.slice(1).join('.');
    return s;
  }
  function sameHost(h1, h2) {
    var a = normHost(h1), b = normHost(h2);
    if (!a || !b) return false;
    return a === b || a.endsWith('.' + b) || b.endsWith('.' + a);
  }
  function normUrl(raw, base, allowCur) {
    if (!raw) return '';
    var s = String(raw).trim();
    if (!s || s === '#' || /^(javascript|mailto|tel|sms|tg|intent|market|whatsapp|discord|vk):/i.test(s)) return '';
    try {
      var u = new URL(s, base || location.href);
      if (u.protocol !== 'http:' && u.protocol !== 'https:') return '';
      if (!sameHost(u.hostname, location.hostname)) return '';
      if (!allowCur && u.href === location.href) return '';
      return u.href;
    } catch (e) {
      return '';
    }
  }
  function fetchTextWithTimeout(url, timeoutMs) {
    if (typeof fetch !== 'function') return Promise.resolve('');
    var ctrl = (typeof AbortController === 'function') ? new AbortController() : null;
    var timer = null;
    if (ctrl) {
      timer = setTimeout(function() { try { ctrl.abort(); } catch (e) {} }, timeoutMs || 2000);
    }
    var opts = { credentials: 'include', headers: { 'Accept': 'application/json, text/html, */*' } };
    if (ctrl) opts.signal = ctrl.signal;
    return fetch(url, opts).then(function(resp) {
      if (timer) clearTimeout(timer);
      if (!resp || !resp.ok) return '';
      return resp.text();
    }).catch(function() {
      if (timer) clearTimeout(timer);
      return '';
    });
  }
  function getCsrf() {
    try {
      var m = /(?:^|;\s*)_csrfToken=([^;]+)/.exec(String(document.cookie || ''));
      return m ? decodeURIComponent(m[1]) : '';
    } catch (e) {
      return '';
    }
  }
  function formatWnTitle(idx, rawName) {
    var name = String(rawName || '').replace(/\s+/g, ' ').trim();
    var idxStr = (idx != null && String(idx).trim() !== '') ? String(idx).trim() : '';
    if (idxStr && name && !/^(?:chapter|ch\.?|глава)\s*\d/i.test(name)) {
      return 'Chapter ' + idxStr + ': ' + name;
    }
    return name || (idxStr ? ('Chapter ' + idxStr) : 'Chapter');
  }
  function pushWindowedToc(allItems, curCid, curUrlNorm) {
    if (!allItems || allItems.length < 2) return;
    if (allItems.length > state.totalChapterCount) state.totalChapterCount = allItems.length;
    var curIdx = -1;
    for (var i = 0; i < allItems.length; i++) {
      var it = allItems[i];
      var uNorm = String(it.url || '').split('#')[0].replace(/\/+$/, '').toLowerCase();
      if ((curCid && it.chapterId && String(it.chapterId) === String(curCid)) || (curUrlNorm && uNorm === curUrlNorm)) {
        it.isCurrent = true;
        if (curIdx < 0) curIdx = i;
      }
    }
    var start = allItems.length > 240 ? Math.max(0, (curIdx >= 0 ? curIdx : 0) - 120) : 0;
    var end = allItems.length > 240 ? Math.min(allItems.length, start + 240) : allItems.length;
    var seen = {};
    for (var j = start; j < end; j++) {
      var item = allItems[j];
      var key = item.chapterId ? ('cid:' + item.chapterId) : ('u:' + String(item.url || '').toLowerCase());
      if (seen[key]) continue;
      seen[key] = true;
      state.tocLinks.push({
        url: item.url,
        title: String(item.title || '').slice(0, 100),
        isCurrent: !!item.isCurrent,
        chapterId: String(item.chapterId || ''),
        selectValue: '',
        selectSelector: '',
        clickSelector: ''
      });
    }
  }
  function pushDomNav(url, rel, label, cid) {
    if (!url || url === location.href) return;
    for (var i = 0; i < state.domLinks.length; i++) {
      if (state.domLinks[i].url === url) return;
    }
    state.domLinks.push({
      url: url,
      text: label,
      rel: rel,
      ariaLabel: '',
      title: '',
      cssMeta: 'ql-async-nav',
      clickSelector: '',
      chapterId: String(cid || '')
    });
  }
  function parseWebNovelModalDom(locPrefix, bookId, curCid) {
    var nodes = document.querySelectorAll('#modalCatalog a[data-cid], .j_catalog_modal a[data-cid], .j_catalog_modal_body [data-cid]');
    if (!nodes || nodes.length < 2) return false;
    var items = [];
    var seen = {};
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var cid = String(el.getAttribute('data-cid') || '').trim();
      if (!/^\d{5,}$/.test(cid) || seen[cid]) continue;
      seen[cid] = true;
      var idx = el.getAttribute('data-index');
      var name = String(el.getAttribute('title') || el.textContent || '').replace(/\s+/g, ' ').trim();
      var title = formatWnTitle(idx !== null && idx !== '' && /^\d+$/.test(idx) ? (Number(idx) + 1) : null, name);
      var url = normUrl(location.protocol + '//' + location.host + locPrefix + '/book/' + bookId + '/' + cid, location.href, true);
      if (!url) continue;
      items.push({ url: url, title: title, chapterId: cid, isCurrent: !!(curCid && cid === curCid) });
    }
    if (items.length >= 2) {
      pushWindowedToc(items, curCid, String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase());
      return true;
    }
    return false;
  }
  function parseWebNovelChapterJson(rawText, locPrefix, bookId, curCid) {
    var obj = null;
    try { obj = JSON.parse(rawText); } catch (e) { return false; }
    if (!obj || typeof obj !== 'object') return false;
    var data = (obj.data && typeof obj.data === 'object') ? obj.data : obj;
    var items = [];
    var seen = {};
    function addCh(ch) {
      if (!ch || typeof ch !== 'object') return;
      var cid = String(ch.id != null ? ch.id : (ch.chapterId != null ? ch.chapterId : (ch.cid != null ? ch.cid : ''))).trim();
      if (!/^\d{5,}$/.test(cid) || seen[cid]) return;
      seen[cid] = true;
      var idx = ch.index != null ? ch.index : ch.chapterIndex;
      var name = ch.name != null ? ch.name : (ch.chapterName != null ? ch.chapterName : ch.title);
      var url = normUrl(location.protocol + '//' + location.host + locPrefix + '/book/' + bookId + '/' + cid, location.href, true);
      if (!url) return;
      items.push({ url: url, title: formatWnTitle(idx, name), chapterId: cid, isCurrent: !!(curCid && cid === curCid) });
    }
    if (Array.isArray(data.volumeItems)) {
      for (var vi = 0; vi < data.volumeItems.length; vi++) {
        var vol = data.volumeItems[vi];
        if (vol && Array.isArray(vol.chapterItems)) {
          for (var ci = 0; ci < vol.chapterItems.length; ci++) addCh(vol.chapterItems[ci]);
        }
      }
    }
    if (Array.isArray(data.chapterItems)) {
      for (var k = 0; k < data.chapterItems.length; k++) addCh(data.chapterItems[k]);
    }
    if (Array.isArray(data.chapters)) {
      for (var m = 0; m < data.chapters.length; m++) addCh(data.chapters[m]);
    }
    var info = data.chapterInfo;
    if (info && typeof info === 'object') {
      var nId = String(info.nextChapterId != null ? info.nextChapterId : '').trim();
      var pId = String(info.preChapterId != null ? info.preChapterId : (info.prevChapterId != null ? info.prevChapterId : '')).trim();
      if (/^\d{5,}$/.test(nId) && nId !== curCid) {
        pushDomNav(normUrl(location.protocol + '//' + location.host + locPrefix + '/book/' + bookId + '/' + nId, location.href, false), 'next', 'Next Chapter', nId);
      }
      if (/^\d{5,}$/.test(pId) && pId !== curCid) {
        pushDomNav(normUrl(location.protocol + '//' + location.host + locPrefix + '/book/' + bookId + '/' + pId, location.href, false), 'prev', 'Previous Chapter', pId);
      }
    }
    if (items.length >= 2) {
      pushWindowedToc(items, curCid, String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase());
      return true;
    }
    return state.domLinks.length > 0;
  }
  function parseWebNovelCatalogHtml(html, baseUrl, bookId, curCid) {
    if (!html || typeof DOMParser !== 'function') return false;
    var doc = null;
    try { doc = new DOMParser().parseFromString(html, 'text/html'); } catch (e) { return false; }
    if (!doc) return false;
    var chapRe = new RegExp('^\\/(?:[a-z]{2}(?:-[a-z]{2})?\\/)?book\\/(?:[^\\/]+_)?' + bookId + '\\/(?:[^\\/]+_)?(\\d{6,})(?:\\/|$)', 'i');
    var anchors = doc.querySelectorAll('a[href]');
    var items = [];
    var seen = {};
    for (var i = 0; i < anchors.length; i++) {
      var nu = normUrl(anchors[i].getAttribute('href') || '', baseUrl, true);
      if (!nu) continue;
      var pth = '';
      try { pth = new URL(nu).pathname; } catch (e) { continue; }
      var m = chapRe.exec(pth);
      if (!m || !m[1] || seen[m[1]]) continue;
      seen[m[1]] = true;
      var ttl = (anchors[i].textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100);
      items.push({ url: nu, title: ttl || ('Chapter ' + (items.length + 1)), chapterId: m[1], isCurrent: !!(curCid && m[1] === curCid) });
    }
    if (items.length >= 2) {
      pushWindowedToc(items, curCid, String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase());
      return true;
    }
    return false;
  }
  function runWebNovel(locPrefix, bookPathSeg, bookId, curCid) {
    if (parseWebNovelModalDom(locPrefix, bookId, curCid)) return Promise.resolve(true);
    var csrf = getCsrf();
    var csrfQ = csrf ? ('_csrfToken=' + encodeURIComponent(csrf) + '&') : '';
    var u1 = location.origin + '/go/pcm/chapter/get-chapter-list?' + csrfQ + 'bookId=' + encodeURIComponent(bookId) + '&pageIndex=0';
    var u2 = location.origin + '/apiajax/chapter/GetChapterList?' + csrfQ + 'bookId=' + encodeURIComponent(bookId);
    var u3 = curCid ? (location.origin + '/go/pcm/chapter/getContent?' + csrfQ + '_fsae=0&bookId=' + encodeURIComponent(bookId) + '&chapterId=' + encodeURIComponent(curCid) + '&encryptType=3') : '';
    var u4 = location.origin + locPrefix + '/book/' + bookPathSeg + '/catalog';
    var u4Fallback = locPrefix ? (location.origin + '/book/' + bookPathSeg + '/catalog') : '';

    return fetchTextWithTimeout(u1, 2000).then(function(t1) {
      if (t1 && parseWebNovelChapterJson(t1, locPrefix, bookId, curCid)) return true;
      return fetchTextWithTimeout(u2, 2000).then(function(t2) {
        if (t2 && parseWebNovelChapterJson(t2, locPrefix, bookId, curCid)) return true;
        var p3 = u3 ? fetchTextWithTimeout(u3, 2000).then(function(t3) {
          return !!(t3 && parseWebNovelChapterJson(t3, locPrefix, bookId, curCid));
        }) : Promise.resolve(false);
        return p3.then(function(ok3) {
          if (ok3) return true;
          return fetchTextWithTimeout(u4, 2000).then(function(t4) {
            if (t4 && parseWebNovelCatalogHtml(t4, u4, bookId, curCid)) return true;
            if (!u4Fallback) return false;
            return fetchTextWithTimeout(u4Fallback, 2000).then(function(t4b) {
              return !!(t4b && parseWebNovelCatalogHtml(t4b, u4Fallback, bookId, curCid));
            });
          });
        });
      });
    });
  }
  function findGenericTocCandidates() {
    var cands = [];
    var seen = {};
    function add(raw) {
      var u = normUrl(raw, location.href, false);
      if (!u || seen[u] || cands.length >= 2) return;
      seen[u] = true;
      cands.push(u);
    }
    var tocWordRe = /(оглавлен|список\s+глав|содержан|table\s+of\s+contents|contents|catalog|all\s+chapters|toc|目次|목차|目录)/i;
    var tocPathRe = /\/(catalog|chapters|toc|contents|index)\/?$/i;
    var anchors = document.querySelectorAll('a[href]');
    for (var i = 0; i < anchors.length && cands.length < 2; i++) {
      var a = anchors[i];
      var href = a.getAttribute('href') || '';
      var meta = (a.textContent || '') + ' ' + (a.getAttribute('aria-label') || '') + ' ' + (a.getAttribute('title') || '') + ' ' + String(a.className || '');
      if (tocWordRe.test(meta) || tocPathRe.test(href.split('?')[0].split('#')[0])) {
        add(href);
      }
    }
    var segs = String(location.pathname || '').split('/').filter(Boolean);
    if (segs.length >= 2) {
      var parentPath = '/' + segs.slice(0, -1).join('/');
      for (var j = 0; j < anchors.length && cands.length < 2; j++) {
        var u = normUrl(anchors[j].getAttribute('href') || '', location.href, false);
        if (!u) continue;
        try {
          if (new URL(u).pathname.replace(/\/+$/, '') === parentPath) add(u);
        } catch (e) {}
      }
      if (segs.length >= 3) add(location.origin + parentPath);
    }
    return cands;
  }
  function parseGenericCatalogHtml(html, baseUrl) {
    if (!html || typeof DOMParser !== 'function') return false;
    var doc = null;
    try { doc = new DOMParser().parseFromString(html, 'text/html'); } catch (e) { return false; }
    if (!doc) return false;
    var curNorm = String(location.href || '').split('#')[0].replace(/\/+$/, '').toLowerCase();
    var segs = String(location.pathname || '').split('/').filter(Boolean);
    var hasLoc = segs.length >= 2 && /^[a-z]{2}(?:-[a-z]{2})?$/i.test(segs[0]);
    var prefix = segs.length >= (hasLoc ? 3 : 2) ? ('/' + segs.slice(0, -1).join('/') + '/') : '/';
    var tocSel = '.chapter-list a[href], .chapters-list a[href], .toc a[href], #chapter-list a[href], .episode-list a[href], [data-chapter-list] a[href], .wp-manga-chapter a[href], .catalog a[href], .volume-list a[href], a.chapter-link[href]';
    var nodes = doc.querySelectorAll(tocSel);
    var chapHintRe = /(chapter|chap|ch[-_/]?\d|glava|episode|ep[-_/]?\d|\d+)/i;
    var badRe = /(\/api\/|comment|review|login|signin|register|search|tag|author|user|profile|share|report|page=)/i;
    if (!nodes || nodes.length < 2) nodes = doc.querySelectorAll('a[href]');
    var items = [];
    var seen = {};
    for (var i = 0; i < nodes.length; i++) {
      var nu = normUrl(nodes[i].getAttribute('href') || '', baseUrl, true);
      if (!nu) continue;
      var uObj = null;
      try { uObj = new URL(nu); } catch (e) { continue; }
      if (badRe.test(uObj.pathname + uObj.search)) continue;
      var matchesPrefix = prefix !== '/' && uObj.pathname.indexOf(prefix) === 0;
      if (!matchesPrefix && !chapHintRe.test(uObj.pathname)) continue;
      if (uObj.pathname.replace(/\/+$/, '') === '') continue;
      var key = nu.split('#')[0].replace(/\/+$/, '').toLowerCase();
      if (seen[key]) continue;
      seen[key] = true;
      var ttl = (nodes[i].textContent || '').replace(/\s+/g, ' ').trim().slice(0, 100);
      items.push({ url: nu, title: ttl || uObj.pathname, chapterId: '', isCurrent: key === curNorm });
    }
    if (items.length >= 2) {
      pushWindowedToc(items, '', curNorm);
      return true;
    }
    return false;
  }
  function runGeneric() {
    var cands = findGenericTocCandidates();
    if (!cands.length) return Promise.resolve(false);
    function tryIdx(idx) {
      if (idx >= cands.length) return Promise.resolve(false);
      return fetchTextWithTimeout(cands[idx], 2000).then(function(html) {
        if (html && parseGenericCatalogHtml(html, cands[idx])) return true;
        return tryIdx(idx + 1);
      });
    }
    return tryIdx(0);
  }

  var host = String(location.hostname || '').toLowerCase();
  var wnMatch = /^(\/[a-z]{2}(?:-[a-z]{2})?)?\/book\/([^\/]+)(?:\/(?:[^\/]+_)?(\d{6,}))?/i.exec(location.pathname || '');
  var wnIdMatch = /^(\/[a-z]{2}(?:-[a-z]{2})?)?\/book\/(?:[^\/]+_)?(\d{6,})/i.exec(location.pathname || '');
  var job;
  if (/(^|\.)webnovel\.com/.test(host) && wnMatch && wnIdMatch) {
    job = runWebNovel(wnMatch[1] || '', wnMatch[2], wnIdMatch[2], wnMatch[3] || '');
  } else {
    job = runGeneric();
  }
  Promise.resolve(job).catch(function() {}).then(function() {
    state.done = true;
  });
})
"""

    fun buildStartAsyncNavJs(token: String): String =
        ASYNC_NAV_CORE_JS.trim() + "(${JSONObject.quote(token)});"

    fun buildPollAsyncNavJs(token: String): String {
        val tok = JSONObject.quote(token)
        return "(function(){var s=window.__qlAsyncNav;if(!s||s.token!==$tok)return null;return JSON.stringify(s);})();"
    }

    fun parseAsyncNavMerge(baseSnapshot: PageNavSnapshot, asyncJson: JSONObject): PageNavSnapshot {
        val domLinks = baseSnapshot.domLinks.toMutableList()
        val seenDom = HashSet<String>()
        for (l in domLinks) {
            if (l.url.isNotBlank()) seenDom.add(l.url.lowercase())
            else if (l.clickSelector.isNotBlank()) seenDom.add("js:${l.clickSelector}")
        }
        val domArr = asyncJson.optJSONArray("domLinks")
        if (domArr != null) {
            for (i in 0 until domArr.length()) {
                val it = domArr.optJSONObject(i) ?: continue
                val u = it.optString("url", "")
                if (u.isBlank() || !seenDom.add(u.lowercase())) continue
                domLinks.add(
                    DomLinkCandidate(
                        url = u,
                        text = it.optString("text", ""),
                        rel = it.optString("rel", ""),
                        ariaLabel = it.optString("ariaLabel", ""),
                        title = it.optString("title", ""),
                        cssMeta = it.optString("cssMeta", ""),
                        clickSelector = it.optString("clickSelector", ""),
                        chapterId = it.optString("chapterId", "")
                    )
                )
            }
        }

        val tocLinks = baseSnapshot.tocLinks.toMutableList()
        val seenToc = HashSet<String>()
        for (t in tocLinks) {
            if (!t.chapterId.isNullOrBlank()) seenToc.add("cid:${t.chapterId}")
            if (t.url.isNotBlank()) seenToc.add("u:${t.url.lowercase()}")
        }
        val tocArr = asyncJson.optJSONArray("tocLinks")
        if (tocArr != null) {
            for (i in 0 until tocArr.length()) {
                val it = tocArr.optJSONObject(i) ?: continue
                val u = it.optString("url", "")
                val cid = it.optString("chapterId", "").ifBlank { null }
                if (u.isBlank()) continue
                val keyCid = cid?.let { "cid:$it" }
                val keyU = "u:${u.lowercase()}"
                if ((keyCid != null && seenToc.contains(keyCid)) || seenToc.contains(keyU)) continue
                if (keyCid != null) seenToc.add(keyCid)
                seenToc.add(keyU)
                tocLinks.add(
                    ChapterListItem(
                        url = u,
                        title = it.optString("title", ""),
                        isCurrent = it.optBoolean("isCurrent", false),
                        chapterId = cid
                    )
                )
            }
        }

        val asyncTotal = asyncJson.optInt("totalChapterCount", 0)
        return baseSnapshot.copy(
            domLinks = domLinks,
            tocLinks = tocLinks,
            domVersion = baseSnapshot.domVersion + 1000L,
            totalChapterCount = maxOf(baseSnapshot.totalChapterCount, asyncTotal, tocLinks.size)
        )
    }

    fun parseNavSnapshotJson(obj: JSONObject, fallbackUrl: String, domVersion: Long = 0L): PageNavSnapshot {
        val snapObj = obj.optJSONObject("navSnapshot")
        val url = snapObj?.optString("url", "")?.takeIf { it.isNotBlank() }
            ?: obj.optString("url", fallbackUrl).ifBlank { fallbackUrl }
        val title = snapObj?.optString("title", "")?.takeIf { it.isNotBlank() }
            ?: obj.optString("title", "")

        val domLinks = mutableListOf<DomLinkCandidate>()
        val domArr = snapObj?.optJSONArray("domLinks")
        if (domArr != null) {
            for (i in 0 until domArr.length()) {
                val it = domArr.optJSONObject(i) ?: continue
                val u = it.optString("url", "")
                val clickSel = it.optString("clickSelector", "")
                if (u.isBlank() && clickSel.isBlank()) continue
                domLinks.add(
                    DomLinkCandidate(
                        url = u,
                        text = it.optString("text", ""),
                        rel = it.optString("rel", ""),
                        ariaLabel = it.optString("ariaLabel", ""),
                        title = it.optString("title", ""),
                        cssMeta = it.optString("cssMeta", ""),
                        clickSelector = clickSel,
                        chapterId = it.optString("chapterId", "")
                    )
                )
            }
        }

        val selectOptions = mutableListOf<ChapterListItem>()
        val selArr = snapObj?.optJSONArray("selectOptions")
        if (selArr != null) {
            for (i in 0 until selArr.length()) {
                val it = selArr.optJSONObject(i) ?: continue
                val u = it.optString("url", "")
                val selVal = it.optString("selectValue", "")
                val selSel = it.optString("selectSelector", "")
                if (u.isBlank() && (selVal.isBlank() || selSel.isBlank())) continue
                selectOptions.add(
                    ChapterListItem(
                        url = u,
                        title = it.optString("title", ""),
                        isCurrent = it.optBoolean("isCurrent", false),
                        chapterId = it.optString("chapterId", "").ifBlank { null },
                        selectValue = selVal.ifBlank { null },
                        selectSelector = selSel.ifBlank { null },
                        clickSelector = it.optString("clickSelector", "").ifBlank { null }
                    )
                )
            }
        }

        val tocLinks = mutableListOf<ChapterListItem>()
        val tocArr = snapObj?.optJSONArray("tocLinks")
        if (tocArr != null) {
            for (i in 0 until tocArr.length()) {
                val it = tocArr.optJSONObject(i) ?: continue
                val u = it.optString("url", "")
                val clickSel = it.optString("clickSelector", "")
                if (u.isBlank() && clickSel.isBlank()) continue
                tocLinks.add(
                    ChapterListItem(
                        url = u,
                        title = it.optString("title", ""),
                        isCurrent = it.optBoolean("isCurrent", false),
                        chapterId = it.optString("chapterId", "").ifBlank { null },
                        selectValue = it.optString("selectValue", "").ifBlank { null },
                        selectSelector = it.optString("selectSelector", "").ifBlank { null },
                        clickSelector = clickSel.ifBlank { null }
                    )
                )
            }
        }

        val totalCount = snapObj?.optInt("totalChapterCount", 0) ?: 0
        return PageNavSnapshot(
            url = url,
            title = title,
            domLinks = domLinks,
            selectOptions = selectOptions,
            tocLinks = tocLinks,
            domVersion = domVersion,
            totalChapterCount = totalCount
        )
    }
}
