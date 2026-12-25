/*! 镜屏 3.0 · WebSocket 中继客户端（替代 mqtt.min.js）
 * 复用原来的 mqtt.connect() 调用姿势，底层说 relay.py 的 JSON 文本帧协议。
 * 默认中继地址走云电脑 srv.us 固定隧道；可用 ?relay=wss://... 或 localStorage.jp_relay_ws 覆盖。
 */
(function () {
  var DEFAULT_WS = 'wss://krj4jnazvj2q4hgslfte4ydiqi.srv.us/ws';
  function pickUrl() {
    try {
      var q = new URLSearchParams(location.search).get('relay');
      if (q && /^wss?:\/\//.test(q)) return q;
      var l = localStorage.getItem('jp_relay_ws');
      if (l && /^wss?:\/\//.test(l)) return l;
    } catch (e) {}
    return DEFAULT_WS;
  }
  window.JP_RELAY_WS = pickUrl();

  var seq = 1;

  function JPClient(url, opts) {
    opts = opts || {};
    if (!url || /broker\.emqx\.io/.test(url)) url = window.JP_RELAY_WS;
    this.url = url;
    this.connected = false;
    this.handlers = {};
    this.subs = [];
    this.closedByUser = false;
    this.reconnectPeriod = opts.reconnectPeriod == null ? 0 : opts.reconnectPeriod;
    this.connectTimeout = opts.connectTimeout || 8000;
    this.ws = null;
    this._open();
  }

  JPClient.prototype.on = function (ev, fn) {
    (this.handlers[ev] = this.handlers[ev] || []).push(fn);
    return this;
  };
  JPClient.prototype._emit = function (ev, a, b) {
    var hs = this.handlers[ev] || [];
    for (var i = 0; i < hs.length; i++) {
      try { hs[i](a, b); } catch (e) { console.error('[jp-relay] handler', ev, e); }
    }
  };
  JPClient.prototype._send = function (obj) {
    var ws = this.ws;
    if (!ws || ws.readyState !== 1) return false;
    try { ws.send(JSON.stringify(obj)); return true; } catch (e) { return false; }
  };

  JPClient.prototype._open = function () {
    var self = this;
    var ws;
    try { ws = new WebSocket(this.url); } catch (e) {
      var err = e;
      setTimeout(function () { self._emit('error', err); self._afterClose(); }, 0);
      return;
    }
    this.ws = ws;
    var opened = false;
    var timer = setTimeout(function () {
      if (!opened) { try { ws.close(); } catch (e) {} }
    }, this.connectTimeout);

    ws.onopen = function () {
      opened = true; clearTimeout(timer);
      self.connected = true;
      self._emit('connect');
      // 重连后补订阅
      if (self.subs.length) self._send({ t: 'sub', id: seq++, topics: self.subs.slice() });
    };
    ws.onmessage = function (ev) {
      var o;
      try { o = JSON.parse(ev.data); } catch (e) { return; }
      if (o.t === 'msg') self._emit('message', o.topic, String(o.d == null ? '' : o.d));
    };
    ws.onerror = function () {
      self._emit('error', new Error('中继连接错误'));
    };
    ws.onclose = function () {
      clearTimeout(timer);
      var was = self.connected;
      self.connected = false;
      if (was) self._emit('close');
      self._afterClose();
    };
  };

  JPClient.prototype._afterClose = function () {
    var self = this;
    if (this.closedByUser || !(this.reconnectPeriod > 0)) return;
    if (this._rt) clearTimeout(this._rt);
    this._rt = setTimeout(function () {
      if (!self.closedByUser) self._open();
    }, this.reconnectPeriod);
  };

  JPClient.prototype.subscribe = function (topics, opts, cb) {
    if (typeof topics === 'string') topics = [topics];
    for (var i = 0; i < topics.length; i++) {
      if (this.subs.indexOf(topics[i]) < 0) this.subs.push(topics[i]);
    }
    this._send({ t: 'sub', id: seq++, topics: topics });
    if (typeof opts === 'function') cb = opts;
    if (cb) setTimeout(cb, 0);
    return this;
  };

  JPClient.prototype.publish = function (topic, payload, opts, cb) {
    if (typeof opts === 'function') { cb = opts; opts = {}; }
    opts = opts || {};
    if (typeof payload !== 'string') {
      try { payload = JSON.stringify(payload); } catch (e) { payload = String(payload); }
    }
    var ok = this._send({ t: 'pub', topic: topic, d: payload, retain: !!opts.retain });
    if (cb) setTimeout(function () { cb(ok ? null : new Error('中继未连接')); }, 0);
    return ok;
  };

  JPClient.prototype.end = function (force) {
    this.closedByUser = true;
    this.connected = false;
    if (this._rt) { clearTimeout(this._rt); this._rt = null; }
    try { if (this.ws) this.ws.close(); } catch (e) {}
    this.ws = null;
  };

  window.JPClient = JPClient;
  window.mqtt = { connect: function (url, opts) { return new JPClient(url, opts); } };
})();