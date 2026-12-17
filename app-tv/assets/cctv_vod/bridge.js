/*
 * cctv-apk VOD provider bridge —— 极简 JS 宿主层（阶段 3a）
 * 参考 Hikari boot.js 思想，只保留本机 provider 实际用到的 API：
 *   console / fetch / atob / btoa / TextDecoder / setTimeout / URL / __vodOnDone 回调
 * QuickJS 原生支持 Map / Promise / JSON。
 * 桥接函数 __vodFetch / __vodLog / __vodOnDone 由 Java 侧 defineBinding 注入。
 */
(function () {
  'use strict';
  var g = typeof globalThis !== 'undefined' ? globalThis : this;
  g.global = g; g.window = g; g.self = g;

  // ---- console ----
  if (!g.console) g.console = {};
  ['log', 'info', 'warn', 'error', 'debug'].forEach(function (lvl) {
    g.console[lvl] = function () {
      var parts = [];
      for (var i = 0; i < arguments.length; i++) {
        var a = arguments[i];
        try { parts.push(typeof a === 'object' ? JSON.stringify(a) : String(a)); }
        catch (e) { parts.push(String(a)); }
      }
      if (typeof __vodLog === 'function') __vodLog(parts.join(' '));
    };
  });

  // ---- atob / btoa（QuickJS 无，纯 JS 实现，cctv.js 有 fallback 但这里补齐）----
  var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
  g.atob = function (input) {
    var s = String(input || '').replace(/[^A-Za-z0-9+/=]/g, '');
    var out = '', i = 0;
    while (i < s.length) {
      var a = B64.indexOf(s.charAt(i++)), b = B64.indexOf(s.charAt(i++));
      var c = B64.indexOf(s.charAt(i++)), d = B64.indexOf(s.charAt(i++));
      if (a < 0 || b < 0) break;
      out += String.fromCharCode((a << 2) | (b >> 4));
      if (c !== 64 && c >= 0) out += String.fromCharCode(((b & 15) << 4) | (c >> 2));
      if (d !== 64 && d >= 0) out += String.fromCharCode(((c & 3) << 6) | d);
    }
    return out;
  };
  g.btoa = function (input) {
    var s = String(input || ''), out = '', i = 0;
    while (i < s.length) {
      var a = s.charCodeAt(i++), b = s.charCodeAt(i++), c = s.charCodeAt(i++);
      out += B64.charAt(a >> 2) + B64.charAt(((a & 3) << 4) | ((b || 0) >> 4));
      out += (isNaN(b) ? '=' : B64.charAt(((b & 15) << 2) | ((c || 0) >> 6)));
      out += (isNaN(c) ? '=' : B64.charAt(c & 63));
    }
    return out;
  };

  // ---- TextDecoder（trybox/jpyy 可能用）----
  if (!g.TextDecoder) {
    g.TextDecoder = function () {};
    g.TextDecoder.prototype.decode = function (buf) {
      if (!buf) return '';
      var bytes = (buf instanceof Uint8Array) ? buf : new Uint8Array(buf);
      var s = '';
      for (var i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
      try { return decodeURIComponent(escape(s)); } catch (e) { return s; }
    };
  }

  // ---- setTimeout / clearTimeout（同步 fetch 环境下不触发）----
  // provider 脚本用 setTimeout + Promise.race 做"请求超时熔断"。本桥接的 __vodFetch
  // 是同步 HTTP（Java 侧已有 socket 超时），Promise 链在 evaluate 内即可跑完；若这里
  // 立刻回调 fn()，超时分支会在 fetch 的微任务之前 reject，所有线路都会被误判失败。
  // 因此只登记 id、不执行回调；真正的硬超时由 QuickJS evaluationTimeoutMillis 负责。
  if (!g.setTimeout) {
    var timerSeq = 0;
    g.setTimeout = function (fn, ms) { return ++timerSeq; };
    g.clearTimeout = function (id) {};
  }

  // ---- URL（cctv/trybox 用 URL 解析）----
  if (!g.URL) {
    g.URL = function (u) {
      this.href = String(u || '');
      var m = /^([a-zA-Z][a-zA-Z0-9+.-]*):\/\/([^\/]*)(\/[^?#]*)?(\?[^#]*)?(#.*)?$/.exec(this.href);
      if (m) { this.protocol = m[1] + ':'; this.host = m[2]; this.pathname = m[3] || '/'; this.search = m[4] || ''; this.hash = m[5] || ''; }
      else { this.protocol = ''; this.host = ''; this.pathname = this.href; this.search = ''; this.hash = ''; }
    };
    g.URL.prototype.toString = function () { return this.href; };
  }

  // ---- fetch（同步 __vodFetch 包装成 Promise）----
  g.fetch = function (url, options) {
    options = options || {};
    var method = options.method || 'GET';
    var headersJson = options.headers ? JSON.stringify(options.headers) : '{}';
    var body = options.body != null ? String(options.body) : null;
    var raw = __vodFetch(String(url), String(method), headersJson, body);
    var resp;
    try { resp = JSON.parse(raw); } catch (e) { resp = { ok: false, status: 0, text: '' }; }
    var textValue = resp.text || '';
    return Promise.resolve({
      ok: !!resp.ok,
      status: resp.status || 0,
      headers: { get: function (k) { return null; } },
      text: function () { return Promise.resolve(textValue); },
      json: function () { return Promise.resolve(JSON.parse(textValue)); },
      arrayBuffer: function () {
        var out = new Uint8Array(textValue.length);
        for (var i = 0; i < textValue.length; i++) out[i] = textValue.charCodeAt(i) & 255;
        return Promise.resolve(out.buffer);
      }
    });
  };
})();
