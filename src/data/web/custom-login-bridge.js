(function () {
  if (window.__gsl5LoginBridgeLoaded) return;
  window.__gsl5LoginBridgeLoaded = true;

  var IN_IFRAME = window.parent && window.parent !== window;
  var BASE_ORIGIN = (function () {
    try { return new URL(window.location.href).origin; } catch (e) { return window.location.origin; }
  })();
  var DIRECT_DIRECT_ALLOWED = !IN_IFRAME && window.location.pathname.indexOf('/builtin-login/') === 0;

  function safeUser(user) {
    var u = user || {};
    return { username: String(u.username || ''), role: String(u.role || 'operator') };
  }

  function postSuccess(user) {
    var u = safeUser(user);
    try {
      if (IN_IFRAME) {
        window.parent.postMessage({ type: 'gsl5-login-success', user: u }, '*');
      }
    } catch (e) {}
    try {
      window.dispatchEvent(new CustomEvent('gsl5-login-success', { detail: u }));
    } catch (e) {}
    if (!IN_IFRAME) {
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

  function resolveUrl(u) {
    try { return new URL(u, window.location.href); } catch (e) { return null; }
  }

  function isLoginEndpoint(url) {
    var p = resolveUrl(url);
    if (!p) return false;
    if (p.origin !== BASE_ORIGIN) return false;
    var path = p.pathname.toLowerCase();
    if (path.indexOf('/api/auth/') === 0) return false;
    return /(^|\/)login(\/|$)/.test(path);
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

  function requestParentLogin(creds) {
    if (!IN_IFRAME) {
      return Promise.resolve({ ok: false, message: '请通过系统登录入口访问' });
    }
    return new Promise(function (resolve) {
      var id = 'r' + Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
      var done = false;
      var timer = setTimeout(function () {
        if (done) return;
        done = true;
        window.removeEventListener('message', onMsg);
        resolve({ ok: false, message: '登录请求超时' });
      }, 15000);
      function onMsg(ev) {
        if (ev.source !== window.parent) return;
        var d = ev.data;
        if (!d || d.type !== 'gsl5-login-result' || d.requestId !== id) return;
        if (done) return;
        done = true;
        clearTimeout(timer);
        window.removeEventListener('message', onMsg);
        resolve({ ok: !!d.ok, message: d.message || '' });
      }
      window.addEventListener('message', onMsg);
      window.parent.postMessage(
        { type: 'gsl5-login-submit', requestId: id, username: creds.username, password: creds.password },
        '*'
      );
    });
  }

  function directLogin(creds) {
    return fetch('/api/auth/login', {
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

  function doLogin(creds) {
    if (!creds || !String(creds.username || '').trim() || !String(creds.password || '')) {
      return Promise.resolve({ ok: false, message: '请输入用户名和密码' });
    }
    if (IN_IFRAME) {
      return requestParentLogin({
        username: String(creds.username).trim(),
        password: String(creds.password)
      });
    }
    if (!DIRECT_DIRECT_ALLOWED) {
      return Promise.resolve({ ok: false, message: '请通过系统登录入口访问' });
    }
    return directLogin({ username: String(creds.username).trim(), password: String(creds.password) })
      .then(function (res) {
        if (res.ok) {
          var u = (res.json && res.json.data) || {};
          postSuccess({ username: u.username || creds.username, role: u.role || 'operator' });
          return { ok: true, message: '' };
        }
        var msg = (res.json && (res.json.error || res.json.message)) || '用户名或密码错误';
        return { ok: false, message: msg };
      })
      .catch(function () {
        return { ok: false, message: '登录请求失败' };
      });
  }

  function handleCreds(creds) {
    return doLogin(creds).then(function (res) {
      if (!res.ok) showError(res.message || '登录失败');
      return res;
    });
  }

  window.GSL5 = window.GSL5 || {};
  window.GSL5.login = function (username, password) {
    return handleCreds({ username: String(username || ''), password: String(password || '') }).then(function (res) {
      if (res.ok) {
        return {
          ok: true,
          data: {
            username: String(username || '').trim(),
            role: 'operator'
          }
        };
      }
      return { ok: false, message: res.message || '登录失败' };
    });
  };
  window.GSL5.me = function () {
    return fetch('/api/auth/me', { credentials: 'include' }).then(function (r) { return r.json(); });
  };

  // Auto-intercept login form submits (capture phase) on same-origin / local forms only.
  document.addEventListener('submit', function (ev) {
    var form = ev.target;
    if (!form || form.tagName !== 'FORM') return;
    if (form.hasAttribute('data-gsl5-ignore')) return;
    var action = form.getAttribute('action');
    if (action && action !== '#' && !/^javascript:/i.test(action)) {
      var au = resolveUrl(action);
      if (!au || au.origin !== BASE_ORIGIN) return;
    }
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

  // Hook fetch: only same-origin login endpoints (e.g. /login, /prod-api/login).
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function (input, init) {
      try {
        var url = typeof input === 'string' ? input : (input && input.url) || '';
        var method = ((init && init.method) || (input && input.method) || 'GET').toUpperCase();
        if (method === 'POST' && isLoginEndpoint(url)) {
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

  // Hook XMLHttpRequest for legacy (axios) same-origin login requests.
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
      if (self.__gsl5Method === 'POST' && isLoginEndpoint(self.__gsl5Url)) {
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
