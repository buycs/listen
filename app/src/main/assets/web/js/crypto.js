// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (c) 2026 buycs (拾级伴听 / 拾级远控) — https://github.com/buycs/listen
/**
 * 跨端 AES-256-GCM 端到端加密模块（与 Android AesGcmCrypto.kt 字节级完全互通）
 * - 算法：AES-GCM，256-bit Key，12B 随机 IV，128-bit Auth Tag
 * - 信封 JSON：{"v":1,"iv":"<Base64 12B>","ct":"<Base64 ciphertext+16B tag>"}
 * - 兼容浏览器（window.crypto.subtle）与 Node.js（globalThis.crypto.subtle）
 */
(function (root) {
  const encoder = new TextEncoder();
  const decoder = new TextDecoder();

  function getSubtle() {
    const c = (typeof globalThis !== 'undefined' && globalThis.crypto) ||
      (typeof window !== 'undefined' && window.crypto);
    return c && c.subtle ? c.subtle : null;
  }

  function getRandomBytes(len) {
    const c = (typeof globalThis !== 'undefined' && globalThis.crypto) ||
      (typeof window !== 'undefined' && window.crypto);
    if (!c || !c.getRandomValues) {
      throw new Error('当前环境缺少安全随机数生成器');
    }
    const buf = new Uint8Array(len);
    c.getRandomValues(buf);
    return buf;
  }

  function bytesToBase64(bytes) {
    if (typeof Buffer !== 'undefined') {
      return Buffer.from(bytes).toString('base64');
    }
    let binary = '';
    const chunk = 0x8000;
    for (let i = 0; i < bytes.length; i += chunk) {
      binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return btoa(binary);
  }

  function base64ToBytes(b64) {
    const clean = String(b64 || '').trim();
    if (typeof Buffer !== 'undefined') {
      return new Uint8Array(Buffer.from(clean, 'base64'));
    }
    const binary = atob(clean);
    const out = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
    return out;
  }

  function encodeBase64UrlUtf8(str) {
    const b64 = bytesToBase64(encoder.encode(String(str || '')));
    return b64.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
  }

  function decodeBase64UrlUtf8(b64url) {
    const normalized = String(b64url || '').trim().replace(/-/g, '+').replace(/_/g, '/');
    const pad = normalized.length % 4 === 0 ? '' : '='.repeat(4 - (normalized.length % 4));
    return decoder.decode(base64ToBytes(normalized + pad));
  }

  function isSupported() {
    return !!getSubtle();
  }

  function isValidKeyBase64(keyBase64) {
    if (!keyBase64 || typeof keyBase64 !== 'string') return false;
    try {
      return base64ToBytes(keyBase64).length === 32;
    } catch (_) {
      return false;
    }
  }

  const _keyCache = new Map();

  async function importAesKey(keyBase64, usages) {
    const subtle = getSubtle();
    if (!subtle) {
      throw new Error('当前非 HTTPS 安全上下文，浏览器禁用 WebCrypto 加密');
    }
    const clean = String(keyBase64 || '');
    const cacheKey = clean + '|' + (Array.isArray(usages) ? usages.join(',') : '');
    const cached = _keyCache.get(cacheKey);
    if (cached) return cached;
    const raw = base64ToBytes(clean);
    if (raw.length !== 32) {
      throw new Error('AES-256 密钥长度必须为 32 字节');
    }
    const cryptoKey = await subtle.importKey('raw', raw, { name: 'AES-GCM' }, false, usages);
    if (_keyCache.size >= 8) {
      const oldest = _keyCache.keys().next().value;
      if (oldest !== undefined) _keyCache.delete(oldest);
    }
    _keyCache.set(cacheKey, cryptoKey);
    return cryptoKey;
  }

  async function encryptEnvelope(plaintextUtf8, keyBase64, fixedIvBytes) {
    const subtle = getSubtle();
    const key = await importAesKey(keyBase64, ['encrypt']);
    const iv = fixedIvBytes ? new Uint8Array(fixedIvBytes) : getRandomBytes(12);
    if (iv.length !== 12) {
      throw new Error('GCM IV 长度必须为 12 字节');
    }
    const cipherBuf = await subtle.encrypt(
      { name: 'AES-GCM', iv, tagLength: 128 },
      key,
      encoder.encode(plaintextUtf8)
    );
    return JSON.stringify({
      v: 1,
      iv: bytesToBase64(iv),
      ct: bytesToBase64(new Uint8Array(cipherBuf))
    });
  }

  async function decryptEnvelope(envelopeJson, keyBase64) {
    const subtle = getSubtle();
    const key = await importAesKey(keyBase64, ['decrypt']);
    let env;
    try {
      env = JSON.parse(String(envelopeJson || '').trim());
    } catch (_) {
      throw new Error('密文信封 JSON 格式无效');
    }
    if (!env || env.v !== 1 || !env.iv || !env.ct) {
      throw new Error('密文信封缺少必要字段或版本不匹配');
    }
    const iv = base64ToBytes(env.iv);
    const ct = base64ToBytes(env.ct);
    if (iv.length !== 12 || ct.length < 16) {
      throw new Error('密文信封 IV 或密文长度非法');
    }
    const plainBuf = await subtle.decrypt(
      { name: 'AES-GCM', iv, tagLength: 128 },
      key,
      ct
    );
    return decoder.decode(plainBuf);
  }

  const api = {
    isSupported,
    isValidKeyBase64,
    bytesToBase64,
    base64ToBytes,
    encodeBase64UrlUtf8,
    decodeBase64UrlUtf8,
    encryptEnvelope,
    decryptEnvelope
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  }
  if (root) {
    root.XuntingCrypto = api;
  }
})(typeof window !== 'undefined' ? window : globalThis);
