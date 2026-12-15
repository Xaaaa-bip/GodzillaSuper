<template>
  <div class="topsec-login" @keydown.enter.prevent="loginSubmit">
    <div id="indexBox" style="width: 100%; height: 100%">
      <div id="main" class="fd-login-main">
        <div id="header" class="fd-login-header">
          <div id="logo">
            <a href="http://www.topsec.com.cn/" target="_blank" rel="noopener">
              <img src="/Public/images/image/logo_new.png" alt="天融信" class="header-logo" />
            </a>
          </div>
        </div>

        <div id="content" class="fd-login-content">
          <div class="fd-login-box-fl">
            <h3 class="h3title">天融信下一代 VPN</h3>
            <div class="fd-login-title-img-box">
              <img src="/Public/images/image/vpn.png" alt="" />
            </div>
          </div>

          <div class="fd-login-box-fr">
            <div class="login-form">
              <div class="login-box">
                <div class="login-box-h1">
                  <h1>欢迎登录</h1>
                </div>
                <div class="mc" style="margin-top: -35px">
                  <div class="form">
                    <form id="formlogin" method="post" @submit.prevent="loginSubmit">
                      <div class="item item-fore1" :class="{ 'item-focus': focusUser }" style="margin-top: 40px">
                        <label for="loginname" class="login-label name-label"></label>
                        <input
                          id="loginname"
                          ref="userInput"
                          v-model="username"
                          type="text"
                          name="loginname"
                          class="itxt"
                          tabindex="1"
                          autocomplete="off"
                          placeholder="用户名"
                          maxlength="63"
                          @focus="focusUser = true"
                          @blur="focusUser = false"
                        />
                        <span
                          v-if="username"
                          class="clear-btn"
                          style="display: block"
                          @click="clearField('username')"
                        ></span>
                      </div>

                      <div id="entry" class="item item-fore2" :class="{ 'item-focus': focusPwd }">
                        <label for="nloginpwd" class="login-label pwd-label"></label>
                        <input
                          id="nloginpwd"
                          ref="pwdInput"
                          v-model="password"
                          type="password"
                          name="nloginpwd"
                          class="itxt itxt-error"
                          tabindex="2"
                          autocomplete="off"
                          placeholder="密码"
                          maxlength="127"
                          @focus="focusPwd = true"
                          @blur="focusPwd = false"
                          @keypress="detectCapsLock"
                        />
                        <span
                          v-if="password"
                          class="clear-btn"
                          style="display: block"
                          @click="clearField('password')"
                        ></span>
                        <span v-if="capsLockOn" class="capslock" style="display: block"><b></b>大小写锁定已打开</span>
                      </div>

                      <div id="entry_code" class="item item-fore3" style="display: none">
                        <label for="code" class="login-label code-label"></label>
                        <input
                          id="code"
                          type="text"
                          name="code"
                          class="itxt itxt-error"
                          tabindex="2"
                          autocomplete="off"
                          placeholder="验证码"
                        />
                        <span class="clear-btn"></span>
                      </div>

                      <div class="msg-wrap">
                        <div v-if="error" class="msg-error"><b></b>{{ error }}</div>
                      </div>

                      <div class="codeimg" id="codeimg" style="display: none">
                        <img :src="'image.php'" id="aimg" style="width: 140px; height: 45px" alt="" />
                      </div>

                      <div class="item item-fore5">
                        <div class="login-btn">
                          <a
                            id="loginsubmit"
                            class="btn-img btn-entry"
                            tabindex="3"
                            href="javascript:;"
                            @click.prevent="loginSubmit"
                            v-html="loading ? '正在登录...' : '登&nbsp;&nbsp;&nbsp;&nbsp;录'"
                          ></a>
                        </div>
                      </div>
                    </form>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div class="login-banner" :style="{ backgroundColor: bannerColor }">
            <div class="w"></div>
          </div>
        </div>

        <div
          id="mask"
          style="
            display: none;
            position: absolute;
            width: 100%;
            height: 100%;
            left: 0;
            top: 0;
            background-color: rgba(0, 0, 0, 0.2);
            z-index: 99;
          "
        ></div>
      </div>

      <div id="footer" class="fd-login-footer">
        <p style="text-align: center; margin-top: 14px">
          <span class="company-name">天融信科技集团官网: </span>
          <span class="company-foot-web">www.topsec.com.cn</span>
          <span class="company-phone">&nbsp;客服热线: 400-777-0777</span>
          <span class="company-browse"></span>
          <span class="company-imgs"></span>
        </p>
        <span class="company-copyright" id="copyright">Copyright 1995-{{ year }} 天融信. 版权所有</span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue';
import { ApiError, apiRequest } from '../../api/client';
import type { UserInfo } from '../../types';

const SAVED_USER_KEY = 'portal_saved_username';
const year = new Date().getFullYear();
const BANNER_COLORS = ['#7ddcd8', '#ecfeff', '#81deff', '#f24f6f'];

const emit = defineEmits<{
  (e: 'logged-in', user: UserInfo): void;
}>();

function loadRememberedUser(): string {
  try {
    return localStorage.getItem(SAVED_USER_KEY) || '';
  } catch {
    return '';
  }
}

const username = ref(loadRememberedUser());
const password = ref('');
const error = ref('');
const loading = ref(false);
const capsLockOn = ref(false);
const focusUser = ref(false);
const focusPwd = ref(false);
const bannerColor = ref(BANNER_COLORS[Math.floor(Math.random() * BANNER_COLORS.length)]);
const userInput = ref<HTMLInputElement | null>(null);
const pwdInput = ref<HTMLInputElement | null>(null);

function detectCapsLock(ev: KeyboardEvent) {
  const keyCode = ev.keyCode || ev.which;
  const isShift = ev.shiftKey || keyCode === 16;
  capsLockOn.value =
    ((keyCode >= 65 && keyCode <= 90) && !isShift) ||
    ((keyCode >= 97 && keyCode <= 122) && isShift);
}

function clearField(which: 'username' | 'password') {
  if (which === 'username') {
    username.value = '';
    userInput.value?.focus();
  } else {
    password.value = '';
    pwdInput.value?.focus();
  }
}

async function loginSubmit() {
  if (loading.value) return;
  const name = username.value.trim();

  if (!name) {
    error.value = '请输入用户名';
    userInput.value?.focus();
    return;
  }
  if (!password.value) {
    error.value = '输入密码';
    pwdInput.value?.focus();
    return;
  }
  if (password.value.startsWith(' ') || password.value.endsWith(' ')) {
    error.value = '用户名或密码错误';
    pwdInput.value?.focus();
    return;
  }

  error.value = '';
  loading.value = true;
  try {
    const res = await apiRequest<UserInfo>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username: name, password: password.value })
    });
    try {
      localStorage.setItem(SAVED_USER_KEY, name);
    } catch {
      // ignore storage errors
    }
    emit('logged-in', res);
  } catch (e) {
    const err = e as ApiError;
    error.value = err.message || '用户名或密码错误';
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  document.title = '天融信';
  userInput.value?.focus();
});

onUnmounted(() => {
  document.title = '综合业务管理系统';
});
</script>

<style>
/* Faithful port of the target login page stylesheet (TopSec NG-VPN), scoped under .topsec-login. */
.topsec-login {
  position: fixed;
  inset: 0;
  overflow: auto;
  color-scheme: light;
  color: #666;
  background-color: #fff;
  background-image: url(/Public/images/image/login_bg.png);
  background-size: 100% 100%;
  background-repeat: no-repeat;
  font: 12px/150% Arial, Verdana, '微软雅黑';
  text-align: left;
}

.topsec-login *,
.topsec-login *::before,
.topsec-login *::after {
  box-sizing: content-box;
}

.topsec-login div,
.topsec-login span,
.topsec-login h1,
.topsec-login h3,
.topsec-login p,
.topsec-login form,
.topsec-login label,
.topsec-login img,
.topsec-login a {
  margin: 0;
  padding: 0;
}

.topsec-login a {
  color: #666;
  text-decoration: none;
}

.topsec-login a img {
  border: 0 none;
}

.topsec-login .btn-img {
  border: none;
  cursor: pointer;
  display: inline-block;
  margin: 0;
  padding: 0;
  text-align: center;
}

.topsec-login h1 {
  font: 20px 'microsoft yahei', '宋体';
}

.topsec-login img {
  vertical-align: middle;
}

.topsec-login #logo {
  height: 72px;
  position: relative;
  width: 300px;
  padding-top: 60px;
  padding-left: 116px;
}

.topsec-login .w {
  margin: 0 auto;
  width: 990px;
}

.topsec-login #content {
  min-width: 1000px;
}

.topsec-login .fd-login-main {
  line-height: 1.42857143;
  color: #666;
  font-family: 'pingfang SC', 'Microsoft YaHei';
  margin: 0;
  padding: 0;
  font-size: 100%;
  box-sizing: border-box;
  position: relative;
  z-index: 0;
  height: 100%;
  min-height: 817px;
  background-repeat: no-repeat;
  background-size: cover;
}

.topsec-login .fd-login-content {
  position: absolute;
  top: 50%;
  left: 50%;
  box-sizing: border-box;
  width: 1240px;
  padding: 0 15px;
  margin-top: -225px;
  margin-left: -645px;
  height: 504px;
}

.topsec-login .fd-login-box-fl {
  float: left;
  width: 640px;
}

.topsec-login .fd-login-title-img-box {
  margin-left: 120px;
}

.topsec-login .fd-login-box-fr {
  position: relative;
  box-sizing: border-box;
  float: right;
  width: 473px;
  -moz-box-shadow: 0 0 13px #c3c3c3;
  -webkit-box-shadow: 0 0 13px #c3c3c3;
  box-shadow: 0 0 13px #c3c3c3;
  border-radius: 6px;
}

.topsec-login .login-box-h1 h1 {
  padding-bottom: 50px;
  font-size: 30px;
  font-weight: bold;
  color: #dd1414;
}

.topsec-login .h3title {
  font-family: inherit;
  margin: 0;
  padding: 0;
  outline: 0;
  box-sizing: border-box;
  margin-bottom: 48px;
  font-size: 52px;
  font-weight: bold;
  line-height: 52px;
  color: #dd1414;
  text-align: center;
  background-image: -webkit-linear-gradient(bottom, #dd1414, #f65955);
  -webkit-background-clip: text;
  -webkit-text-fill-color: transparent;
}

.topsec-login .login-form {
  background: #fff;
  overflow: visible;
  padding: 52px 44px 70px 40px;
  position: relative;
  width: 389px;
  z-index: 4;
}

.topsec-login .m,
.topsec-login .mt,
.topsec-login .mc,
.topsec-login .mb,
.topsec-login .sm,
.topsec-login .smt,
.topsec-login .smc,
.topsec-login .smb {
  overflow: hidden;
}

.topsec-login .login-form .login-box .mc {
  overflow: visible;
}

.topsec-login .login-form .login-box .login-btn {
  top: 20px;
  height: 33px;
  margin: 0 auto;
  position: relative;
}

.topsec-login .login-form .login-box .login-btn .btn-img {
  background: #e4393c;
  border: 1px solid #e85356;
  border-radius: 6px;
  color: #ffffff;
  display: block;
  font-family: '微软雅黑';
  font-size: 25px;
  height: 60px;
  line-height: 60px;
  width: 389px;
}

.topsec-login .login-form .msg-wrap {
  margin: 2px 0 5px;
  min-height: 31px;
  height: auto !important;
}

.topsec-login .login-form .msg-error {
  color: #e4393c;
  font-size: 18px;
}

.topsec-login .login-form .msg-warn {
  position: relative;
  border: #ffe57d 1px solid;
  padding: 3px 10px 3px 40px;
  line-height: 18px;
  height: 18px;
  background: #fff6d2;
  color: #666;
}

.topsec-login .form label {
  float: none;
}

.topsec-login .form label,
.topsec-login .form input,
.topsec-login .form select,
.topsec-login .form textarea,
.topsec-login .form button,
.topsec-login .form .label {
  float: left;
  font-size: 12px;
}

.topsec-login .form .item {
  margin-bottom: 30px;
  position: relative;
  z-index: 1;
}

.topsec-login .codeimg {
  position: absolute;
  left: 289px;
  bottom: 205px;
  z-index: 1;
}

.topsec-login .form .item .login-label {
  background: url(/Public/images/icon/icons.png) no-repeat scroll 0 0;
  position: absolute;
  left: 0;
  top: 0;
  height: 38px;
  width: 38px;
  z-index: 3;
}

.topsec-login .form .item .name-label {
  background-position: -450px 0;
}

.topsec-login .form .item .pwd-label {
  background-position: -408px -38px;
}

.topsec-login .form .item .code-label {
  background-position: -408px 0;
}

.topsec-login .form .item-fore1,
.topsec-login .form .item-fore2,
.topsec-login .form .item-fore3 {
  border-bottom: 2px solid #bdbdbd;
  height: 40px;
  width: 389px;
}

.topsec-login .form .item-fore1 .clear-btn,
.topsec-login .form .item-fore2 .clear-btn {
  background: url(/Public/images/icon/icons.png) no-repeat scroll -320px -40px;
  cursor: pointer;
  display: none;
  height: 40px;
  position: absolute;
  right: 6px;
  top: 4px;
  width: 30px;
  z-index: 20;
}

.topsec-login .form .item-fore1 .capslock,
.topsec-login .form .item-fore2 .capslock {
  background: url(/Public/images/image/capslock.png) no-repeat scroll 0 0;
  display: none;
  height: 26px;
  left: 50px;
  line-height: 28px;
  overflow: hidden;
  padding-left: 26px;
  position: absolute;
  top: 28px;
  width: 106px;
  z-index: 4;
}

.topsec-login .form .item-focus {
  border-bottom: 2px solid #bdbdbd;
}

.topsec-login .form .item-focus .name-label {
  border: none;
}

.topsec-login .form .item-focus .pwd-label {
  border-color: #bdbdbd;
  border: none;
}

.topsec-login .form .itxt {
  border: none;
  outline: none;
  float: none;
  font-family: 'Tahoma,Helvetica,Arial';
  font-size: 20px;
  height: 20px;
  line-height: 20px;
  overflow: hidden;
  padding: 9px 0 10px 50px;
  width: 339px;
  border-radius: 0;
  background: #fff;
  color: #000;
}

.topsec-login .form .itxt:focus {
  outline: none;
  border: none;
  box-shadow: none;
}

.topsec-login .form input[type='password'] {
  font-family: 'Tahoma,Helvetica,Arial';
}

.topsec-login .fd-login-footer {
  line-height: 1.42857143;
  color: #666;
  font-family: 'pingfang SC', 'Microsoft YaHei';
  margin: 0;
  padding: 0;
  outline: 0;
  font-size: 100%;
  box-sizing: border-box;
  position: relative;
  z-index: 1000;
  width: 100%;
  min-width: 884px;
  height: 75px;
  margin-top: -75px;
  overflow: hidden;
  background: #3b3b3b;
}

.topsec-login .company-name {
  font-family: 'pingfang SC', 'Microsoft YaHei';
  line-height: 15px;
  text-align: center;
  font-size: 14px;
  color: #ccc;
}

.topsec-login .company-foot-web,
.topsec-login .company-phone,
.topsec-login .company-browse,
.topsec-login .company-imgs {
  font-family: 'pingfang SC', 'Microsoft YaHei';
  line-height: 15px;
  text-align: center;
  font-size: 100%;
  color: #ccc;
}

.topsec-login .company-copyright {
  line-height: 1.42857143;
  font-family: 'pingfang SC', 'Microsoft YaHei';
  color: #ccc;
  display: block;
  text-align: center;
  font-size: 16px;
}

.topsec-login .header-logo {
  font-family: 'pingfang SC', 'Microsoft YaHei';
  cursor: pointer;
  color: #666;
  margin: 0;
  padding: 0;
  border: 0;
  vertical-align: middle;
}

@media (max-width: 1600px) {
  .topsec-login .fd-login-main {
    min-height: 637px;
  }
  .topsec-login .fd-login-box-fr {
    width: 370px;
  }
  .topsec-login .h3title {
    font-size: 34px;
  }
  .topsec-login .fd-login-title-img-box img {
    width: 300px;
    margin-left: 50px;
  }
  .topsec-login .login-form {
    width: 300px;
    padding: 35px;
  }
  .topsec-login .login-box-h1 h1 {
    font-size: 24px;
  }
  .topsec-login .codeimg {
    left: 195px;
    bottom: 172px;
  }
  .topsec-login .form .item-fore1,
  .topsec-login .form .item-fore2,
  .topsec-login .form .item-fore3 {
    width: 300px;
  }
  .topsec-login .form .itxt {
    width: 250px;
  }
  .topsec-login .login-form .login-box .login-btn .btn-img {
    height: 50px;
    line-height: 50px;
    width: 300px;
  }
  .topsec-login .fd-login-content {
    width: 1240px;
    padding: 0 15px;
    margin-top: -225px;
    margin-left: -570px;
    height: 504px;
  }
  .topsec-login .fd-login-box-fl {
    width: 570px;
  }
  .topsec-login .fd-login-title-img-box {
    margin-left: 120px;
  }
}

@media (min-width: 1921px) {
  .topsec-login .fd-login-main {
    min-height: 1440px;
  }
}

@media (min-width: 2561px) {
  .topsec-login .fd-login-main {
    min-height: 1885px;
  }
}
</style>
