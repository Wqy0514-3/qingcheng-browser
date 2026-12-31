/*
 * 青橙浏览器 · 网页翻译脚本（v1.4.0）
 *
 * 运行在网页主框架里，只负责「找文字、换文字、还原文字、点段落」这些 DOM 活；
 * 真正的翻译请求由 App（Native）发给用户自己配置的 AI 接口。
 * 两者通过受来源校验的 WebMessage 通道 QCTranslate 通信：
 *   页面 → App：{type:'req', id, texts:[...]} / {type:'state', phase, ...}
 *   App → 页面：window.__qcTranslate.apply(id, [译文...]) / .fail(id, 原因)
 *              .setConfig({...}) / .start() / .stop(restore) / .setTapMode(bool)
 *
 * 安全：脚本不含任何密钥；拿不到 QCTranslate 通道（非主框架 / 内核不支持）时直接退出。
 */
(function () {
  'use strict';
  try {
    if (window.top !== window.self) {
      return;   // 只在顶层页面运行，iframe 里不翻
    }
    if (window.__qcTranslate) {
      return;
    }
    if (!window.QCTranslate || typeof window.QCTranslate.postMessage !== 'function') {
      return;
    }

    var API = {};
    window.__qcTranslate = API;

    var cfg = { source: 'auto', target: 'zh-CN', tapMode: false };
    var started = false;
    var inflight = false;
    var translating = false;
    var sawNotice = false;
    var seq = 1;
    var pending = {};               // reqId -> { items, block, realtime }
    var queue = [];                 // 等待整页翻译的记录
    var records = [];               // 所有改过的文字节点（还原用）
    var tracked = new WeakMap();    // textNode -> record
    var blockRecords = new WeakMap(); // 段落元素 -> [record]
    var blockInfo = new WeakMap();  // 段落元素 -> { show:'tr'|'orig', recs:[...] }
    var observer = null;
    var dirtyRoots = [];
    var scanTimer = 0;
    var pumpTimer = 0;
    var translatedCount = 0;
    var initialScanDone = false;

    var BATCH_ITEMS = 12;
    var BATCH_CHARS = 1000;
    var MAX_TEXT_LEN = 4000;

    var SKIP_TAGS = {
      SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1, INPUT: 1, SELECT: 1, OPTION: 1,
      SVG: 1, CANVAS: 1, IFRAME: 1, OBJECT: 1, EMBED: 1, VIDEO: 1, AUDIO: 1,
      CODE: 1, PRE: 1, KBD: 1, SAMP: 1, VAR: 1, MATH: 1, TEMPLATE: 1, HEAD: 1,
      TITLE: 1, META: 1, LINK: 1, SCRIPT_FAKE: 0
    };
    var INTERACTIVE_SEL = 'a,button,input,textarea,select,option,label,summary,' +
        '[role="button"],[contenteditable="true"]';
    var LEAF_BLOCK_RE = /^(P|H1|H2|H3|H4|H5|H6|LI|TD|TH|DT|DD|BLOCKQUOTE|FIGCAPTION|CAPTION|SUMMARY)$/;
    var WRAP_BLOCK_RE = /^(DIV|SECTION|ARTICLE|HEADER|FOOTER|ASIDE|MAIN|NAV|FORM|FIELDSET)$/;
    var CHILD_BLOCK_RE = /^(P|DIV|UL|OL|LI|TABLE|TR|TD|TH|SECTION|ARTICLE|H[1-6]|BLOCKQUOTE|PRE|FIGURE|HEADER|FOOTER|NAV|ASIDE|MAIN|FORM|DL|DT|DD|FIELDSET)$/;

    // ---------- 小工具 ----------
    function post(o) {
      try {
        window.QCTranslate.postMessage(JSON.stringify(o));
      } catch (e) {
      }
    }

    function report(phase, extra) {
      var o = { type: 'state', phase: phase, count: translatedCount };
      if (extra) {
        for (var k in extra) {
          if (Object.prototype.hasOwnProperty.call(extra, k)) {
            o[k] = extra[k];
          }
        }
      }
      post(o);
    }

    function connected(n) {
      if (!n) {
        return false;
      }
      if (typeof n.isConnected === 'boolean') {
        return n.isConnected;
      }
      return !!(document.documentElement && document.documentElement.contains(n));
    }

    function injectStyle() {
      try {
        if (document.getElementById('qc-tr-style')) {
          return;
        }
        var st = document.createElement('style');
        st.id = 'qc-tr-style';
        st.textContent = '[data-qc-tr-block="1"]{background-color:rgba(14,154,167,0.08)!important;' +
            'box-shadow:inset 0 0 0 1px rgba(14,154,167,0.35);border-radius:4px;}' +
            '[data-qc-tr-pending="1"]{background-color:rgba(255,107,74,0.08)!important;}';
        (document.head || document.documentElement).appendChild(st);
      } catch (e) {
      }
    }

    // ---------- 判断哪些文字不用翻 ----------
    function isSkipped(el) {
      var cur = el;
      var depth = 0;
      while (cur && cur.nodeType === 1 && cur !== document.documentElement && depth++ < 40) {
        var tag = cur.tagName ? cur.tagName.toUpperCase() : '';
        if (SKIP_TAGS[tag]) {
          return true;
        }
        try {
          if (cur.getAttribute && cur.getAttribute('data-qc-tr-ui') === '1') {
            return true;
          }
          if (cur.isContentEditable) {
            return true;
          }
          var tr = cur.getAttribute && cur.getAttribute('translate');
          if (tr && tr.toLowerCase() === 'no') {
            return true;
          }
          if (cur.classList && cur.classList.contains('notranslate')) {
            return true;
          }
        } catch (e) {
        }
        cur = cur.parentElement;
      }
      return false;
    }

    function countMatches(s, re) {
      var m = s.match(re);
      return m ? m.length : 0;
    }

    /** 一段文字是不是已经是目标语言（按文字种类粗略判断，避免把中文页再翻成中文） */
    function alreadyTarget(text, target) {
      if (!target) {
        return false;
      }
      var latin = countMatches(text, /[A-Za-z\u00C0-\u024F]/g);
      var han = countMatches(text, /[\u3400-\u9FFF\uF900-\uFAFF]/g);
      var kana = countMatches(text, /[\u3040-\u30FF]/g);
      var hangul = countMatches(text, /[\uAC00-\uD7AF\u1100-\u11FF\u3130-\u318F]/g);
      var cyr = countMatches(text, /[\u0400-\u04FF]/g);
      var arab = countMatches(text, /[\u0600-\u06FF]/g);
      var thai = countMatches(text, /[\u0E00-\u0E7F]/g);
      var dev = countMatches(text, /[\u0900-\u097F]/g);
      var total = latin + han + kana + hangul + cyr + arab + thai + dev;
      if (total < 1) {
        return true;   // 没有文字的（纯数字/符号）不用翻
      }
      if (target.indexOf('zh') === 0) {
        return kana === 0 && hangul === 0 && (han / total) >= 0.5;
      }
      if (target === 'ja') {
        return kana > 0 && ((kana + han) / total) >= 0.5;
      }
      if (target === 'ko') {
        return hangul > 0 && (hangul / total) >= 0.5;
      }
      if (target === 'ru') {
        return cyr > 0 && (cyr / total) >= 0.5;
      }
      if (target === 'ar') {
        return arab > 0 && (arab / total) >= 0.5;
      }
      if (target === 'th') {
        return thai > 0 && (thai / total) >= 0.5;
      }
      if (target === 'hi') {
        return dev > 0 && (dev / total) >= 0.5;
      }
      // 拉丁字母类目标语言（英/法/德/西…）光看字母分不出来，不跳过，交给 AI
      return false;
    }

    function hasLetter(core) {
      return /[A-Za-z\u00AA-\u02AF\u0370-\u052F\u0590-\u06FF\u0900-\u097F\u0E00-\u0E7F\u3040-\u30FF\u3400-\u9FFF\uAC00-\uD7AF\uF900-\uFAFF]/.test(core);
    }

    // ---------- 收集文字节点 ----------
    function considerText(node, out) {
      if (!node || node.nodeType !== 3) {
        return;
      }
      if (tracked.has(node)) {
        return;
      }
      var raw = node.nodeValue;
      if (!raw || raw.length > MAX_TEXT_LEN) {
        return;
      }
      var core = raw.replace(/^\s+|\s+$/g, '');
      if (core.length < 2) {
        return;
      }
      if (!hasLetter(core)) {
        return;
      }
      if (cfg.source !== 'auto' && cfg.source === cfg.target) {
        return;
      }
      if (alreadyTarget(core, cfg.target)) {
        return;
      }
      var idx = raw.indexOf(core);
      var rec = {
        node: node,
        orig: raw,
        core: core,
        leading: idx > 0 ? raw.slice(0, idx) : '',
        trailing: raw.slice(idx + core.length),
        state: 'pending',
        translated: null,
        block: null
      };
      tracked.set(node, rec);
      records.push(rec);
      out.push(rec);
    }

    function collectFrom(root, out) {
      if (!root) {
        return;
      }
      if (root.nodeType === 3) {
        considerText(root, out);
        return;
      }
      if (root.nodeType !== 1 && root.nodeType !== 9 && root.nodeType !== 11) {
        return;
      }
      if (root.nodeType === 1 && isSkipped(root)) {
        return;
      }
      var walker = null;
      try {
        walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
      } catch (e) {
        return;
      }
      var n;
      while ((n = walker.nextNode())) {
        var p = n.parentElement;
        if (!p || isSkipped(p)) {
          continue;
        }
        considerText(n, out);
      }
    }

    function pruneRecords() {
      if (records.length < 400) {
        return;
      }
      var kept = [];
      for (var i = 0; i < records.length; i++) {
        if (records[i].state !== 'done' || connected(records[i].node)) {
          kept.push(records[i]);
        }
      }
      records = kept;
    }

    // ---------- 整页实时翻译：队列与发送 ----------
    function enqueue(recs) {
      for (var i = 0; i < recs.length; i++) {
        recs[i].state = 'pending';
        queue.push(recs[i]);
      }
      schedulePump();
    }

    function schedulePump() {
      if (pumpTimer) {
        return;
      }
      pumpTimer = setTimeout(function () {
        pumpTimer = 0;
        pump();
      }, 30);
    }

    function pump() {
      if (!started || inflight) {
        return;
      }
      while (queue.length && (!connected(queue[0].node) || queue[0].state !== 'pending')) {
        queue.shift();
      }
      if (!queue.length) {
        if (translating) {
          translating = false;
          pruneRecords();
          report('done');
        }
        return;
      }
      var batch = [];
      var chars = 0;
      while (queue.length && batch.length < BATCH_ITEMS) {
        var rec = queue.shift();
        if (!connected(rec.node) || rec.state !== 'pending') {
          continue;
        }
        if (batch.length && chars + rec.core.length > BATCH_CHARS) {
          queue.unshift(rec);
          break;
        }
        batch.push(rec);
        chars += rec.core.length;
      }
      if (!batch.length) {
        return;
      }
      var id = seq++;
      pending[id] = { items: batch, block: null, realtime: true };
      var texts = [];
      for (var i = 0; i < batch.length; i++) {
        texts.push(batch[i].core);
      }
      inflight = true;
      translating = true;
      if (!sawNotice) {
        sawNotice = true;
        report('start');
      }
      post({ type: 'req', id: id, texts: texts });
    }

    function scanAll() {
      if (!started) {
        return;
      }
      var out = [];
      collectFrom(document.body || document.documentElement, out);
      if (out.length) {
        enqueue(out);
      } else {
        // 等一小会儿：有些页面文字是脚本稍后才填进来的
        setTimeout(function () {
          if (!started) {
            return;
          }
          var more = [];
          collectFrom(document.body || document.documentElement, more);
          if (more.length) {
            enqueue(more);
          } else if (!translating && !inflight) {
            report('none');
          }
        }, 1200);
      }
    }

    function scheduleScan() {
      if (scanTimer) {
        return;
      }
      scanTimer = setTimeout(function () {
        scanTimer = 0;
        if (!started) {
          return;
        }
        var roots = dirtyRoots;
        dirtyRoots = [];
        var out = [];
        for (var i = 0; i < roots.length; i++) {
          var r = roots[i];
          if (!connected(r)) {
            continue;
          }
          if (r.nodeType === 3) {
            considerText(r, out);
          } else {
            collectFrom(r, out);
          }
        }
        if (out.length) {
          enqueue(out);
        }
      }, 700);
    }

    function startObserver() {
      if (observer) {
        return;
      }
      try {
        observer = new MutationObserver(function (muts) {
          if (!started) {
            return;
          }
          for (var i = 0; i < muts.length; i++) {
            var m = muts[i];
            if (m.type === 'childList') {
              for (var j = 0; j < m.addedNodes.length; j++) {
                var n = m.addedNodes[j];
                if (n.nodeType === 1 || n.nodeType === 3 || n.nodeType === 11) {
                  dirtyRoots.push(n);
                }
              }
            } else if (m.type === 'characterData') {
              if (!tracked.has(m.target)) {
                dirtyRoots.push(m.target);
              }
            }
            if (dirtyRoots.length > 400) {
              dirtyRoots = [document.body || document.documentElement];
              break;
            }
          }
          if (dirtyRoots.length) {
            scheduleScan();
          }
        });
        observer.observe(document.documentElement || document, {
          childList: true,
          subtree: true,
          characterData: true
        });
      } catch (e) {
        observer = null;
      }
    }

    // ---------- 段落点译（选择性翻译） ----------
    function hasBlockChild(el) {
      var kids = el.children;
      if (!kids) {
        return false;
      }
      for (var i = 0; i < kids.length; i++) {
        var t = kids[i].tagName ? kids[i].tagName.toUpperCase() : '';
        if (CHILD_BLOCK_RE.test(t)) {
          return true;
        }
      }
      return false;
    }

    function findBlock(el) {
      var cur = el;
      var depth = 0;
      while (cur && cur.nodeType === 1 && cur !== document.body &&
             cur !== document.documentElement && depth++ < 24) {
        if (isSkipped(cur)) {
          return null;
        }
        var tag = cur.tagName ? cur.tagName.toUpperCase() : '';
        if (LEAF_BLOCK_RE.test(tag)) {
          return cur;
        }
        if (WRAP_BLOCK_RE.test(tag) && !hasBlockChild(cur)) {
          return cur;
        }
        cur = cur.parentElement;
      }
      return null;
    }

    function trackedDoneIn(block) {
      var arr = [];
      try {
        var w = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, null, false);
        var n;
        while ((n = w.nextNode())) {
          var r = tracked.get(n);
          if (r && r.state === 'done' && r.translated) {
            arr.push(r);
          }
        }
      } catch (e) {
      }
      return arr;
    }

    function markBlock(block, recs) {
      try {
        block.setAttribute('data-qc-tr-block', '1');
        block.setAttribute('data-qc-tr-show', 'tr');
        blockInfo.set(block, { show: 'tr', recs: recs });
      } catch (e) {
      }
    }

    function toggleBlock(block) {
      var info = blockInfo.get(block);
      if (!info) {
        return;
      }
      var toOrig = info.show !== 'orig';
      for (var i = 0; i < info.recs.length; i++) {
        var r = info.recs[i];
        try {
          if (r.state === 'done' && r.translated) {
            r.node.nodeValue = toOrig ? r.orig : r.translated;
          }
        } catch (e) {
        }
      }
      info.show = toOrig ? 'orig' : 'tr';
      try {
        block.setAttribute('data-qc-tr-show', info.show);
      } catch (e) {
      }
    }

    function finishBlock(block) {
      if (!block) {
        return;
      }
      try {
        block.removeAttribute('data-qc-tr-pending');
      } catch (e) {
      }
      var recs = blockRecords.get(block);
      if (!recs) {
        return;
      }
      var any = false;
      for (var i = 0; i < recs.length; i++) {
        if (recs[i].state === 'done') {
          any = true;
          break;
        }
      }
      if (any) {
        markBlock(block, recs);
      }
    }

    function requestBlock(block, out) {
      var id = seq++;
      for (var i = 0; i < out.length; i++) {
        out[i].block = block;
      }
      blockRecords.set(block, out);
      try {
        block.setAttribute('data-qc-tr-pending', '1');
      } catch (e) {
      }
      pending[id] = { items: out, block: block, realtime: false };
      var texts = [];
      for (var j = 0; j < out.length; j++) {
        texts.push(out[j].core);
      }
      post({ type: 'req', id: id, texts: texts });
    }

    function onTap(e) {
      if (!cfg.tapMode) {
        return;
      }
      var t = e.target;
      if (!t) {
        return;
      }
      if (t.nodeType === 3) {
        t = t.parentElement;
      }
      if (!t || t.nodeType !== 1) {
        return;
      }
      try {
        if (t.closest && t.closest('[data-qc-tr-ui="1"]')) {
          return;   // 自己的「译」悬浮按钮
        }
        if (t.closest && t.closest(INTERACTIVE_SEL)) {
          return;   // 链接、按钮、输入框照常点
        }
      } catch (err) {
        var p = t;
        while (p && p !== document.body) {
          var tg = p.tagName ? p.tagName.toUpperCase() : '';
          if (/^(A|BUTTON|INPUT|TEXTAREA|SELECT|OPTION|LABEL|SUMMARY)$/.test(tg)) {
            return;
          }
          p = p.parentElement;
        }
      }
      var block = findBlock(t);
      if (!block) {
        return;
      }
      if (block.getAttribute && block.getAttribute('data-qc-tr-pending') === '1') {
        e.preventDefault();
        e.stopPropagation();
        return;   // 这一段正在翻译中，等结果就好
      }
      if (blockInfo.has(block)) {
        e.preventDefault();
        e.stopPropagation();
        toggleBlock(block);
        return;
      }
      var out = [];
      collectFrom(block, out);
      if (!out.length) {
        var done = trackedDoneIn(block);
        if (done.length) {
          // 这个段落之前被实时翻译过：点一下先切回原文
          e.preventDefault();
          e.stopPropagation();
          markBlock(block, done);
          toggleBlock(block);
        } else {
          e.preventDefault();
          e.stopPropagation();
          report('info', { msg: '这里没有需要翻译的文字（可能已经是目标语言）' });
        }
        return;
      }
      e.preventDefault();
      e.stopPropagation();
      requestBlock(block, out);
    }

    // ---------- 划词翻译：选中文字后出现小「译」按钮 ----------
    var selTimer = 0;
    var selBtn = null;

    function getSelectionText() {
      try {
        var sel = window.getSelection ? window.getSelection() : null;
        var s = sel ? String(sel.toString()) : '';
        return s.replace(/^\s+|\s+$/g, '');
      } catch (e) {
        return '';
      }
    }

    function ensureSelBtn() {
      if (selBtn && connected(selBtn)) {
        return selBtn;
      }
      try {
        var btn = document.createElement('div');
        btn.setAttribute('data-qc-tr-ui', '1');
        btn.textContent = '译';
        btn.style.cssText = 'position:fixed;display:none;z-index:2147483647;' +
            'padding:5px 12px;border-radius:16px;background:#0E9AA7;color:#fff;' +
            'font:bold 13px/1.4 sans-serif;box-shadow:0 2px 8px rgba(0,0,0,0.28);' +
            'cursor:pointer;user-select:none;-webkit-user-select:none;white-space:nowrap;';
        btn.addEventListener('mousedown', function (ev) {
          ev.preventDefault();
          ev.stopPropagation();
        }, true);
        btn.addEventListener('touchstart', function (ev) {
          ev.preventDefault();
          ev.stopPropagation();
        }, { capture: true, passive: false });
        btn.addEventListener('click', function (ev) {
          ev.preventDefault();
          ev.stopPropagation();
          var text = getSelectionText();
          hideSelBtn();
          if (text) {
            post({ type: 'sel', text: text });
          }
        }, true);
        (document.body || document.documentElement).appendChild(btn);
        selBtn = btn;
        return btn;
      } catch (e) {
        return null;
      }
    }

    function hideSelBtn() {
      if (selBtn) {
        try {
          selBtn.style.display = 'none';
        } catch (e) {
        }
      }
    }

    function updateSelBtn() {
      var text = getSelectionText();
      if (!text || text.length > 3000) {
        hideSelBtn();
        return;
      }
      var sel = window.getSelection ? window.getSelection() : null;
      var rect = null;
      try {
        if (sel && sel.rangeCount > 0) {
          rect = sel.getRangeAt(0).getBoundingClientRect();
        }
      } catch (e) {
      }
      if (!rect || (rect.width === 0 && rect.height === 0)) {
        hideSelBtn();
        return;
      }
      var btn = ensureSelBtn();
      if (!btn) {
        return;
      }
      btn.style.display = 'block';
      var bw = btn.offsetWidth || 36;
      var bh = btn.offsetHeight || 28;
      var vw = window.innerWidth || document.documentElement.clientWidth || 360;
      var vh = window.innerHeight || document.documentElement.clientHeight || 640;
      var left = rect.left + rect.width / 2 - bw / 2;
      left = Math.max(6, Math.min(left, vw - bw - 6));
      var top = rect.bottom + 8;
      if (top + bh > vh - 8) {
        top = Math.max(6, rect.top - bh - 8);
      }
      btn.style.left = left + 'px';
      btn.style.top = top + 'px';
    }

    function scheduleSelCheck() {
      if (selTimer) {
        clearTimeout(selTimer);
      }
      selTimer = setTimeout(function () {
        selTimer = 0;
        try {
          updateSelBtn();
        } catch (e) {
        }
      }, 200);
    }

    // ---------- 暴露给 App 的接口 ----------

    /** App 把译文送回来：arr 与请求时的 texts 一一对应 */
    API.apply = function (id, arr) {
      var req = pending[id];
      if (!req) {
        return;
      }
      delete pending[id];
      var items = req.items || [];
      if (!arr || !arr.length) {
        for (var f = 0; f < items.length; f++) {
          items[f].state = 'failed';
        }
        if (req.block) {
          finishBlock(req.block);
        }
        if (req.realtime) {
          inflight = false;
          pump();
        }
        return;
      }
      for (var i = 0; i < items.length; i++) {
        var rec = items[i];
        if (rec.state !== 'pending') {
          continue;
        }
        var tr = i < arr.length ? arr[i] : null;
        if (typeof tr !== 'string' || !tr) {
          rec.state = 'failed';
          continue;
        }
        tr = tr.replace(/\r\n/g, '\n').replace(/^\s+|\s+$/g, '');
        if (!tr) {
          rec.state = 'failed';
          continue;
        }
        rec.translated = rec.leading + tr + rec.trailing;
        rec.state = 'done';
        try {
          rec.node.nodeValue = rec.translated;
        } catch (e) {
        }
        translatedCount++;
      }
      if (req.block) {
        finishBlock(req.block);
      }
      if (req.realtime) {
        inflight = false;
        pump();
      } else {
        report('tapdone');
      }
    };

    /** App 报告某次请求失败 */
    API.fail = function (id, msg) {
      var req = pending[id];
      if (!req) {
        return;
      }
      delete pending[id];
      var items = req.items || [];
      for (var i = 0; i < items.length; i++) {
        if (items[i].state === 'pending') {
          items[i].state = 'failed';
        }
      }
      if (req.block) {
        try {
          req.block.removeAttribute('data-qc-tr-pending');
        } catch (e) {
        }
      }
      if (req.realtime) {
        // 整页翻译出错就停下这一轮，避免同一错误连着刷屏；用户刷新页面或重新开启会再试
        stopInternal(false);
      }
      report('error', { msg: msg || '翻译失败' });
    };

    /** App 下发配置（语言 / 段落点译开关） */
    API.setConfig = function (c) {
      if (!c) {
        return;
      }
      if (typeof c.target === 'string' && c.target) {
        cfg.target = c.target;
      }
      if (typeof c.source === 'string' && c.source) {
        cfg.source = c.source;
      }
      if (typeof c.tapMode === 'boolean') {
        cfg.tapMode = c.tapMode;
      }
    };

    /** 开始整页实时翻译 */
    API.start = function () {
      if (started) {
        return;
      }
      injectStyle();
      started = true;
      translating = false;
      inflight = false;
      sawNotice = false;
      translatedCount = 0;
      queue = [];
      dirtyRoots = [];
      pending = {};
      scanAll();
      startObserver();
    };

    function stopInternal(restore) {
      started = false;
      translating = false;
      inflight = false;
      if (scanTimer) {
        clearTimeout(scanTimer);
        scanTimer = 0;
      }
      if (pumpTimer) {
        clearTimeout(pumpTimer);
        pumpTimer = 0;
      }
      if (observer) {
        try {
          observer.disconnect();
        } catch (e) {
        }
        observer = null;
      }
      queue = [];
      dirtyRoots = [];
      pending = {};
      if (restore) {
        restoreAll();
      }
    }

    function restoreAll() {
      for (var i = 0; i < records.length; i++) {
        var r = records[i];
        try {
          if (r.node && r.state === 'done') {
            r.node.nodeValue = r.orig;
          }
          if (r.node) {
            tracked.delete(r.node);
          }
        } catch (e) {
        }
      }
      records = [];
      blockRecords = new WeakMap();
      blockInfo = new WeakMap();
      translatedCount = 0;
      try {
        var els = document.querySelectorAll('[data-qc-tr-block],[data-qc-tr-pending]');
        for (var j = 0; j < els.length; j++) {
          els[j].removeAttribute('data-qc-tr-block');
          els[j].removeAttribute('data-qc-tr-show');
          els[j].removeAttribute('data-qc-tr-pending');
        }
      } catch (e) {
      }
    }

    /** 停止整页翻译；restore=true 时把已翻译的文字还原成原文 */
    API.stop = function (restore) {
      stopInternal(!!restore);
      report('stopped');
    };

    /** 开关「段落点译」模式 */
    API.setTapMode = function (on) {
      cfg.tapMode = !!on;
    };

    API.isStarted = function () {
      return started;
    };

    /** 取当前选中的文字（App 用 evaluateJavascript 读取返回值） */
    API.selection = function () {
      return getSelectionText();
    };

    /** App 通知：已经弹过结果，收起「译」小按钮（可选） */
    API.hideSelectionButton = function () {
      hideSelBtn();
    };

    try {
      document.addEventListener('click', onTap, true);
      document.addEventListener('selectionchange', scheduleSelCheck, true);
      document.addEventListener('touchend', scheduleSelCheck, true);
      document.addEventListener('mouseup', scheduleSelCheck, true);
      window.addEventListener('scroll', hideSelBtn, true);
    } catch (e) {
    }
  } catch (e) {
  }
})();
