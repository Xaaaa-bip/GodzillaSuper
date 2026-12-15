(function () {
  if (window.__gsl5LoginBridgeLoaded) return;
  window.__gsl5LoginBridgeLoaded = true;

  var LOGIN_API = '/api/auth/login';
  var ME_API = '/api/auth/me';
  var inIframe = window.parent && window.parent !== window;

  function postSuccess(user) {
    try {
      if (inIframe) {
        window.parent.postMessage({ type: 'gsl5-login-success', user: user }, window.location.origin);
      }
    } catch (e) {}
    try {
      window.dispatchEvent(new CustomEvent('gsl5-login-success', { detail: user }));
    } catch (e) {}
    if (!inIframe) {
      setTimeout(function () { window.location.href = '/'; }, 150);
    }
  }

  function showError(msg) {
    try {
      var el = document.querySelector('[data-gsl5-error]');
      if (el) {
        el.textContent = msg;
        el.style.display = 'block';
        return;
      }
    } catch (e) {}
    try {
      var d = document.createElement('div');
      d.textContent = msg;
      d.style.cssText = 'position:fixed;left:50%;top:24px;transform:translateX(-50%);background:#fef0f0;color:#f56c6c;border:1px solid #fbc4c4;padding:8px 16px;border-radius:4px;font:13px/1.4 sans-serif;z-index:2147483647;box-shadow:0 2px 8px rgba(0,0,0,.12);';
      document.body.appendChild(d);
      setTimeout(function () {
        if (d.parentNode) d.parentNode.removeChild(d);
      }, 3500);
    } catch (e) {}
  }

  function pickValue(obj, keys) {
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      try {
        if (typeof obj.get === 'function') {
          var v = obj.get(k);
          if (v != null && v !== '') return String(v);
        } else if (obj[k] != null && obj[k] !== '') {
          return String(obj[k]);
        }
      } catch (e) {}
    }
    return '';
  }

  function parseCreds(obj) {
    if (!obj || typeof obj !== 'object') return null;
    var username = pickValue(obj, ['username', 'userName', 'loginName', 'loginname', 'account', 'user', 'loginId', 'name']);
    var password = pickValue(obj, ['password', 'pwd', 'passwd', 'nloginpwd', 'passWord', 'pass']);
    if (!username || !password) return null;
    return { username: username, password: password };
  }

  function extractCreds(body) {
    if (body == null) return null;
    if (typeof body === 'string') {
      var s = body.trim();
      if (!s) return null;
      if (s.charAt(0) === '{') {
        try { return parseCreds(JSON.parse(s)); } catch (e) {}
      }
      try { return parseCreds(new URLSearchParams(s)); } catch (e) {}
      return null;
    }
    if (typeof FormData !== 'undefined' && body instanceof FormData) {
      return parseCreds(body);
    }
    if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) {
      return parseCreds(body);
    }
    return parseCreds(body);
  }

  function realLogin(creds) {
    return fetch(LOGIN_API, {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: creds.username, password: creds.password })
    }).then(function (r) {
      return r.text().then(function (t) {
        var j = {};
        try { j = JSON.parse(t || '{}'); } catch (e) {}
        return { status: r.status, ok: r.ok && j.ok !== false, json: j };
      });
    });
  }

  function handleCreds(creds) {
    return realLogin(creds).then(function (res) {
      if (res.ok) {
        var user = (res.json && res.json.data) || { username: creds.username, role: 'admin' };
        postSuccess(user);
        return { ok: true, data: user };
      }
      var msg = (res.json && (res.json.error || res.json.message)) || '用户名或密码错误';
      showError(msg);
      return { ok: false, message: msg };
    }).catch(function () {
      showError('登录请求失败');
      return { ok: false, message: '登录请求失败' };
    });
  }

  window.GSL5 = window.GSL5 || {};
  window.GSL5.login = function (username, password) {
    return handleCreds({ username: String(username || ''), password: String(password || '') });
  };
  window.GSL5.me = function () {
    return fetch(ME_API, { credentials: 'include' }).then(function (r) { return r.json(); });
  };

  // Auto-intercept login form submits (capture phase, so page-side handlers don't block us).
  document.addEventListener('submit', function (ev) {
    var form = ev.target;
    if (!form || form.tagName !== 'FORM') return;
    if (form.hasAttribute('data-gsl5-ignore')) return;
    var pwd = form.querySelector('input[type=password]');
    if (!pwd || !pwd.value) return;
    var userInput = null;
    var inputs = form.querySelectorAll('input');
    for (var i = 0; i < inputs.length; i++) {
      var inp = inputs[i];
      if (inp === pwd || inp.type === 'password' || inp.type === 'hidden' || inp.type === 'checkbox' || inp.type === 'radio' || inp.type === 'submit' || inp.type === 'button') continue;
      var hint = ((inp.name || '') + ' ' + (inp.id || '') + ' ' + (inp.placeholder || '') + ' ' + (inp.getAttribute('autocomplete') || '')).toLowerCase();
      if (/user|name|account|login|账号|用户/.test(hint)) { userInput = inp; break; }
      if (!userInput) userInput = inp;
    }
    if (!userInput || !userInput.value) return;
    ev.preventDefault();
    ev.stopImmediatePropagation();
    handleCreds({ username: userInput.value, password: pwd.value });
  }, true);

  // Hook fetch: intercept SPA login requests (e.g. /prod-api/login, /login, /sys/login) and proxy to GSL5 auth.
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function (input, init) {
      try {
        var url = typeof input === 'string' ? input : (input && input.url) || '';
        var method = ((init && init.method) || (input && input.method) || 'GET').toUpperCase();
        if (method === 'POST' && /login/i.test(url) && url.indexOf('/api/auth/') === -1) {
          var body = init && init.body;
          var creds = extractCreds(body);
          if (creds) {
            return handleCreds(creds).then(function (res) {
              var payload = res.ok
                ? { code: 200, success: true, msg: '操作成功', message: '操作成功', data: { token: 'gsl5-session', username: creds.username }, result: { token: 'gsl5-session' } }
                : { code: 500, success: false, msg: res.message, message: res.message };
              return new Response(JSON.stringify(payload), { status: 200, headers: { 'Content-Type': 'application/json' } });
            });
          }
        }
      } catch (e) {}
      return origFetch.apply(this, arguments);
    };
  }

  // Hook XMLHttpRequest for legacy (axios) login requests.
  var origOpen = XMLHttpRequest.prototype.open;
  var origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (method, url) {
    this.__gsl5Method = String(method || 'GET').toUpperCase();
    this.__gsl5Url = String(url || '');
    return origOpen.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function (body) {
    var self = this;
    try {
      if (self.__gsl5Method === 'POST' && /login/i.test(self.__gsl5Url) && self.__gsl5Url.indexOf('/api/auth/') === -1) {
        var creds = extractCreds(body);
        if (creds) {
          handleCreds(creds).then(function (res) {
            var payload = res.ok
              ? { code: 200, success: true, msg: '操作成功', message: '操作成功', data: { token: 'gsl5-session' }, result: { token: 'gsl5-session' } }
              : { code: 500, success: false, msg: res.message, message: res.message };
            try {
              Object.defineProperty(self, 'readyState', { value: 4, configurable: true });
              Object.defineProperty(self, 'status', { value: 200, configurable: true });
              Object.defineProperty(self, 'responseText', { value: JSON.stringify(payload), configurable: true });
              Object.defineProperty(self, 'response', { value: JSON.stringify(payload), configurable: true });
              if (typeof self.onreadystatechange === 'function') self.onreadystatechange();
              if (typeof self.onload === 'function') self.onload();
              self.dispatchEvent(new Event('readystatechange'));
              self.dispatchEvent(new Event('load'));
            } catch (e) {}
          });
          return;
        }
      }
    } catch (e) {}
    return origSend.apply(this, arguments);
  };
})();
