// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (c) 2026 buycs (拾级伴听 / 拾级远控) — https://github.com/buycs/listen
/**
 * 家庭熏听机离线防白屏 Service Worker（Network-First 网络优先、失败回退缓存）
 * - 仅在 https: 或 localhost 环境注册，局域网 HTTP 环境不注册
 * - 显式绕过 /cdn-cgi/trace 与 /api/ 请求，确保同网检测与接口永远走真实网络
 */
const CACHE_NAME = 'xunting-shell-v244';
const SHELL_ASSETS = [
  './',
  './index.html',
  './manifest.json',
  './icon.svg',
  './css/style.css?v=244',
  './js/crypto.js?v=244',
  './js/transport.js?v=244',
  './js/qr-decoder.js?v=244',
  './js/qr-encoder.js?v=244',
  './js/app.js?v=244',
  './js/vendor/mqtt.min.js',
  './js/vendor/jsQR.js',
  './js/vendor/alpine.min.js'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME)
      .then((cache) => Promise.allSettled(SHELL_ASSETS.map((url) => cache.add(url))))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys
          .filter((key) => key.startsWith('xunting-shell-') && key !== CACHE_NAME)
          .map((key) => caches.delete(key))
      ))
      .then(() => self.clients.claim())
  );
});

function shouldBypassCache(url) {
  if (url.pathname.startsWith('/cdn-cgi/')) return true;
  if (url.pathname.startsWith('/api/')) return true;
  return false;
}

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;

  let url;
  try {
    url = new URL(req.url);
  } catch (_) {
    return;
  }

  // 仅拦截同源静态资源与页面导航；外域与 trace/api 直接走网络
  if (url.origin !== self.location.origin || shouldBypassCache(url)) {
    return;
  }

  event.respondWith(
    fetch(req)
      .then((networkRes) => {
        if (networkRes && networkRes.ok && networkRes.type === 'basic') {
          const clone = networkRes.clone();
          caches.open(CACHE_NAME).then((cache) => cache.put(req, clone)).catch(() => {});
        }
        return networkRes;
      })
      .catch(async () => {
        const cache = await caches.open(CACHE_NAME);
        const exact = await cache.match(req);
        if (exact) return exact;
        if (req.mode === 'navigate') {
          const fallbackIndex = await cache.match('./index.html') || await cache.match('./');
          if (fallbackIndex) return fallbackIndex;
        }
        // 忽略 query 参数尝试兜底匹配静态壳
        const stripped = await cache.match(url.pathname);
        if (stripped) return stripped;
        return new Response('当前无外网连接，请检查网络后重试。', {
          status: 503,
          headers: { 'Content-Type': 'text/plain; charset=utf-8' }
        });
      })
  );
});
