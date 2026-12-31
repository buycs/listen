// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (c) 2026 buycs (拾级伴听 / 拾级远控) — https://github.com/buycs/listen
/**
 * 离线二维码图片多轮解码器（专为「拍照 / 相册扫码」高密度拍屏二维码优化）：
 * - 安全读图：优先 createImageBitmap（自动处理 EXIF 旋转，结束 close()），降级 objectURL + Image（结束 revokeObjectURL）
 * - 第一优先：浏览器原生 BarcodeDetector({ formats: ['qr_code'] })
 * - 降级重试（离屏 Canvas + jsQR，统一 { inversionAttempts: 'attemptBoth' }，任一轮命中即止）：
 *   1. 全图等比缩放到长边 1200px
 *   2. 全图等比缩放到长边 1600px（应对含 URL + AES 密钥 + EMQX 参数的高密度码）
 *   3. 截取原图正中心 65% x 65% 区域并缩放到长边 1200px（应对拍摄偏远）
 *   4. 对第 3 步中心裁剪图做灰度化 + 百分位对比度拉伸后再次解码（应对拍屏灰白/反光）
 */
(function (root) {
  const JSQR_OPTS = { inversionAttempts: 'attemptBoth' };

  function getJsQr() {
    if (root && typeof root.jsQR === 'function') return root.jsQR;
    if (typeof require === 'function') {
      try { return require('./vendor/jsQR.js'); } catch (_) {}
    }
    return null;
  }

  /**
   * 计算保持宽高比的目标尺寸；默认仅缩小不放大，allowUpscaleMax > 1 时允许有限度放大
   */
  function calcScaledSize(srcW, srcH, targetLongEdge, allowUpscaleMax) {
    const w = Math.max(1, Math.round(Number(srcW) || 1));
    const h = Math.max(1, Math.round(Number(srcH) || 1));
    const maxDim = Math.max(w, h);
    const maxScale = allowUpscaleMax && allowUpscaleMax > 1 ? allowUpscaleMax : 1;
    const scale = Math.min(maxScale, targetLongEdge / maxDim);
    return {
      width: Math.max(1, Math.round(w * scale)),
      height: Math.max(1, Math.round(h * scale))
    };
  }

  /**
   * 原地灰度化 + 2%~98% 百分位对比度拉伸，有效削弱拍屏灰白雾感与局部高光点干扰
   */
  function applyGrayscaleContrastStretch(rgbaData) {
    const len = rgbaData.length;
    const pixelCount = len >>> 2;
    if (pixelCount === 0) return rgbaData;

    const hist = new Uint32Array(256);
    const gray = new Uint8Array(pixelCount);

    for (let i = 0, p = 0; i < len; i += 4, p++) {
      // ITU-R BT.601 亮度权重
      const lum = (rgbaData[i] * 77 + rgbaData[i + 1] * 150 + rgbaData[i + 2] * 29) >> 8;
      gray[p] = lum;
      hist[lum]++;
    }

    const lowTarget = Math.floor(pixelCount * 0.02);
    const highTarget = Math.ceil(pixelCount * 0.98);
    let acc = 0;
    let lo = 0;
    let hi = 255;

    for (let v = 0; v < 256; v++) {
      acc += hist[v];
      if (acc >= lowTarget) {
        lo = v;
        break;
      }
    }
    acc = 0;
    for (let v = 255; v >= 0; v--) {
      acc += hist[v];
      if (acc >= pixelCount - highTarget) {
        hi = v;
        break;
      }
    }

    const span = hi - lo;
    const invSpan = span > 8 ? 255 / span : 0;

    for (let i = 0, p = 0; i < len; i += 4, p++) {
      let val = gray[p];
      if (invSpan > 0) {
        if (val <= lo) val = 0;
        else if (val >= hi) val = 255;
        else val = Math.round((val - lo) * invSpan);
      }
      rgbaData[i] = val;
      rgbaData[i + 1] = val;
      rgbaData[i + 2] = val;
      rgbaData[i + 3] = 255;
    }
    return rgbaData;
  }

  /**
   * 安全加载图片文件为可绘制图像源：优先 createImageBitmap（自动纠正手机拍照 EXIF 旋转）
   */
  async function loadImageSource(file) {
    if (typeof createImageBitmap === 'function') {
      try {
        const bitmap = await createImageBitmap(file);
        return {
          source: bitmap,
          width: bitmap.width,
          height: bitmap.height,
          cleanup() {
            try { bitmap.close(); } catch (_) {}
          }
        };
      } catch (_) {
        // 某些旧内核对特定图片格式 createImageBitmap 失败时降级到 ObjectURL + Image
      }
    }

    return new Promise((resolve, reject) => {
      if (typeof URL === 'undefined' || typeof URL.createObjectURL !== 'function' || typeof Image === 'undefined') {
        reject(new Error('当前环境不支持读取图片'));
        return;
      }
      const objectUrl = URL.createObjectURL(file);
      const img = new Image();
      img.onload = () => {
        resolve({
          source: img,
          width: img.naturalWidth || img.width,
          height: img.naturalHeight || img.height,
          cleanup() {
            try { URL.revokeObjectURL(objectUrl); } catch (_) {}
          }
        });
      };
      img.onerror = () => {
        try { URL.revokeObjectURL(objectUrl); } catch (_) {}
        reject(new Error('无法读取所选图片，请重新拍照或选择清晰图片'));
      };
      img.src = objectUrl;
    });
  }

  async function tryNativeBarcodeDetector(source) {
    if (!root || typeof root.BarcodeDetector !== 'function') return null;
    try {
      const detector = new root.BarcodeDetector({ formats: ['qr_code'] });
      const results = await detector.detect(source);
      if (Array.isArray(results)) {
        for (const item of results) {
          const val = item && typeof item.rawValue === 'string' ? item.rawValue.trim() : '';
          if (val) return val;
        }
      }
    } catch (_) {
      // 部分浏览器虽暴露 BarcodeDetector 但不支持当前源或 qr_code 格式，静默降级至 jsQR
    }
    return null;
  }

  function renderRegionToImageData(source, sx, sy, sw, sh, dstW, dstH) {
    const canvas = document.createElement('canvas');
    canvas.width = dstW;
    canvas.height = dstH;
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    if (!ctx) {
      canvas.width = 0;
      canvas.height = 0;
      return null;
    }
    // 先铺白底避免透明 PNG 区域变黑影响二维码定位框检测
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, dstW, dstH);
    ctx.imageSmoothingEnabled = true;
    try { ctx.imageSmoothingQuality = 'high'; } catch (_) {}
    ctx.drawImage(source, sx, sy, sw, sh, 0, 0, dstW, dstH);
    const imgData = ctx.getImageData(0, 0, dstW, dstH);
    // 立即释放移动端离屏画布显存
    canvas.width = 0;
    canvas.height = 0;
    return imgData;
  }

  function runJsQrOnImageData(jsQR, imgData) {
    if (!jsQR || !imgData) return null;
    try {
      const result = jsQR(imgData.data, imgData.width, imgData.height, JSQR_OPTS);
      const val = result && typeof result.data === 'string' ? result.data.trim() : '';
      return val || null;
    } catch (_) {
      return null;
    }
  }

  /**
   * 多轮离线二维码解码主入口
   * @param {File|Blob} file 用户拍照或从相册选择的图片文件
   * @returns {Promise<string|null>} 解码出的二维码文本，未识别到返回 null
   */
  async function decodeQrFromImageFile(file) {
    if (!file) return null;
    const loaded = await loadImageSource(file);
    try {
      // 第一优先：浏览器原生 BarcodeDetector
      const nativeHit = await tryNativeBarcodeDetector(loaded.source);
      if (nativeHit) return nativeHit;

      const jsQR = getJsQr();
      if (!jsQR) throw new Error('离线二维码解码库未加载');

      const srcW = loaded.width;
      const srcH = loaded.height;
      if (!srcW || !srcH) return null;

      // 第 1 轮：全图等比缩放到长边 1200px（消噪最快）
      const s1 = calcScaledSize(srcW, srcH, 1200, 1);
      const d1 = renderRegionToImageData(loaded.source, 0, 0, srcW, srcH, s1.width, s1.height);
      const hit1 = runJsQrOnImageData(jsQR, d1);
      if (hit1) return hit1;

      // 第 2 轮：全图等比缩放到长边 1600px（应对高密度配对二维码）
      const s2 = calcScaledSize(srcW, srcH, 1600, 1);
      if (s2.width !== s1.width || s2.height !== s1.height) {
        const d2 = renderRegionToImageData(loaded.source, 0, 0, srcW, srcH, s2.width, s2.height);
        const hit2 = runJsQrOnImageData(jsQR, d2);
        if (hit2) return hit2;
      }

      // 第 3 轮：截取原图正中心 65% x 65% 区域并缩放到长边 1200px（应对拍远了二维码偏小）
      const cropW = Math.max(1, Math.round(srcW * 0.65));
      const cropH = Math.max(1, Math.round(srcH * 0.65));
      const cropX = Math.max(0, Math.round((srcW - cropW) / 2));
      const cropY = Math.max(0, Math.round((srcH - cropH) / 2));
      const s3 = calcScaledSize(cropW, cropH, 1200, 2);
      const d3 = renderRegionToImageData(loaded.source, cropX, cropY, cropW, cropH, s3.width, s3.height);
      const hit3 = runJsQrOnImageData(jsQR, d3);
      if (hit3) return hit3;

      // 第 4 轮：对第 3 步中心裁剪图做灰度化 + 对比度拉伸后再解码（应对拍屏灰白或轻微反光）
      if (d3) {
        applyGrayscaleContrastStretch(d3.data);
        const hit4 = runJsQrOnImageData(jsQR, d3);
        if (hit4) return hit4;
      }

      return null;
    } finally {
      loaded.cleanup();
    }
  }

  const api = {
    decodeQrFromImageFile,
    calcScaledSize,
    applyGrayscaleContrastStretch
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  }
  if (root) {
    root.XuntingQrDecoder = api;
    root.decodeQrFromImageFile = decodeQrFromImageFile;
  }
})(typeof window !== 'undefined' ? window : globalThis);
