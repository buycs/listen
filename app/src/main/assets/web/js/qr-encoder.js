// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (c) 2026 buycs (拾级伴听 / 拾级远控) — https://github.com/buycs/listen
/**
 * 零依赖纯原生 QR Code 编码与 SVG 渲染模块（ISO/IEC 18004）
 * - 支持 Byte 模式（UTF-8）、纠错等级 L/M、Version 1~20
 * - 完整实现多块 Reed-Solomon 纠错交错、Format Info（BCH 15,5）、
 *   Version Info（Golay 18,6，Version >= 7）与 8 种掩码惩罚评估
 * - 同时兼容浏览器全局 window.XuntingQrEncoder 与 Node CommonJS module.exports
 */
(function (root) {
  'use strict';

  // GF(256) 指数表与对数表（本原多项式 x^8 + x^4 + x^3 + x^2 + 1 = 0x11D）
  const GF_EXP = new Uint8Array(512);
  const GF_LOG = new Uint8Array(256);
  (function initGfTables() {
    let x = 1;
    for (let i = 0; i < 255; i++) {
      GF_EXP[i] = x;
      GF_LOG[x] = i;
      x <<= 1;
      if (x & 0x100) x ^= 0x11d;
    }
    for (let i = 255; i < 512; i++) {
      GF_EXP[i] = GF_EXP[i - 255];
    }
  })();

  function gfMul(a, b) {
    if (a === 0 || b === 0) return 0;
    return GF_EXP[GF_LOG[a] + GF_LOG[b]];
  }

  function rsGeneratorPoly(ecCount) {
    let poly = new Uint8Array([1]);
    for (let i = 0; i < ecCount; i++) {
      const next = new Uint8Array(poly.length + 1);
      const rootVal = GF_EXP[i];
      for (let j = 0; j < poly.length; j++) {
        next[j] ^= poly[j];
        next[j + 1] ^= gfMul(poly[j], rootVal);
      }
      poly = next;
    }
    return poly;
  }

  function rsComputeEc(data, ecCount) {
    const gen = rsGeneratorPoly(ecCount);
    const rem = new Uint8Array(ecCount);
    for (let i = 0; i < data.length; i++) {
      const factor = data[i] ^ rem[0];
      rem.copyWithin(0, 1);
      rem[ecCount - 1] = 0;
      if (factor !== 0) {
        for (let j = 0; j < ecCount; j++) {
          rem[j] ^= gfMul(gen[j + 1], factor);
        }
      }
    }
    return rem;
  }

  // ISO/IEC 18004 Table 9：Version 1~20 的 L / M 纠错分块参数
  // 每项格式：[ecPerBlock, g1Blocks, g1DataCw, g2Blocks, g2DataCw]
  const RS_BLOCKS = {
    L: [
      null,
      [7, 1, 19, 0, 0],     // V1
      [10, 1, 34, 0, 0],    // V2
      [15, 1, 55, 0, 0],    // V3
      [20, 1, 80, 0, 0],    // V4
      [26, 1, 108, 0, 0],   // V5
      [18, 2, 68, 0, 0],    // V6
      [20, 2, 78, 0, 0],    // V7
      [24, 2, 97, 0, 0],    // V8
      [30, 2, 116, 0, 0],   // V9
      [18, 2, 68, 2, 69],   // V10
      [20, 4, 81, 0, 0],    // V11
      [24, 2, 92, 2, 93],   // V12
      [26, 4, 107, 0, 0],   // V13
      [30, 3, 115, 1, 116], // V14
      [22, 5, 87, 1, 88],   // V15
      [24, 5, 98, 1, 99],   // V16
      [28, 1, 107, 5, 108], // V17
      [30, 5, 120, 1, 121], // V18
      [28, 3, 113, 4, 114], // V19
      [28, 3, 107, 5, 108]  // V20
    ],
    M: [
      null,
      [10, 1, 16, 0, 0],    // V1
      [16, 1, 28, 0, 0],    // V2
      [26, 1, 44, 0, 0],    // V3
      [18, 2, 32, 0, 0],    // V4
      [24, 2, 43, 0, 0],    // V5
      [16, 4, 27, 0, 0],    // V6
      [18, 4, 31, 0, 0],    // V7
      [22, 2, 38, 2, 39],   // V8
      [22, 3, 36, 2, 37],   // V9
      [26, 4, 43, 1, 44],   // V10
      [30, 1, 50, 4, 51],   // V11
      [22, 6, 36, 2, 37],   // V12
      [22, 8, 37, 1, 38],   // V13
      [24, 4, 40, 5, 41],   // V14
      [24, 5, 41, 5, 42],   // V15
      [28, 7, 45, 3, 46],   // V16
      [28, 10, 46, 1, 47],  // V17
      [26, 9, 43, 4, 44],   // V18
      [26, 3, 44, 11, 45],  // V19
      [26, 3, 41, 13, 42]   // V20
    ]
  };

  // ISO/IEC 18004 Annex E：Version 1~20 校正图形中心坐标
  const ALIGNMENT_CENTERS = [
    null,
    [],
    [6, 18],
    [6, 22],
    [6, 26],
    [6, 30],
    [6, 34],
    [6, 22, 38],
    [6, 24, 42],
    [6, 26, 46],
    [6, 28, 50],
    [6, 30, 54],
    [6, 32, 58],
    [6, 34, 62],
    [6, 26, 46, 66],
    [6, 26, 48, 70],
    [6, 26, 50, 74],
    [6, 30, 54, 78],
    [6, 30, 56, 82],
    [6, 30, 58, 86],
    [6, 34, 62, 90]
  ];

  // Format Info 纠错等级比特（ISO 规定 L=01, M=00）
  const EC_FORMAT_BITS = { L: 1, M: 0 };

  function encodeUtf8Bytes(text) {
    const str = String(text == null ? '' : text);
    if (typeof TextEncoder !== 'undefined') {
      return new TextEncoder().encode(str);
    }
    if (typeof Buffer !== 'undefined') {
      return new Uint8Array(Buffer.from(str, 'utf8'));
    }
    const out = [];
    for (let i = 0; i < str.length; i++) {
      let c = str.charCodeAt(i);
      if (c < 0x80) out.push(c);
      else if (c < 0x800) {
        out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      } else {
        out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
      }
    }
    return new Uint8Array(out);
  }

  function getTotalDataCodewords(version, ecLevel) {
    const spec = RS_BLOCKS[ecLevel][version];
    return spec[1] * spec[2] + spec[3] * spec[4];
  }

  function getCharCountBits(version) {
    return version <= 9 ? 8 : 16;
  }

  function selectVersion(byteLen, ecLevel) {
    for (let v = 1; v <= 20; v++) {
      const dataBits = getTotalDataCodewords(v, ecLevel) * 8;
      const neededBits = 4 + getCharCountBits(v) + byteLen * 8;
      if (neededBits <= dataBits) return v;
    }
    throw new Error('二维码内容过长，超出可编码上限');
  }

  function buildDataCodewords(bytes, version, ecLevel) {
    const totalDataCw = getTotalDataCodewords(version, ecLevel);
    const totalBits = totalDataCw * 8;
    const bits = [];

    const pushBits = (val, len) => {
      for (let i = len - 1; i >= 0; i--) {
        bits.push((val >>> i) & 1);
      }
    };

    // Byte 模式指示符：0100
    pushBits(0b0100, 4);
    pushBits(bytes.length, getCharCountBits(version));
    for (let i = 0; i < bytes.length; i++) {
      pushBits(bytes[i], 8);
    }

    // Terminator（最多 4 位 0，截断至剩余容量）
    const remaining = totalBits - bits.length;
    const termLen = Math.min(4, Math.max(0, remaining));
    for (let i = 0; i < termLen; i++) bits.push(0);

    // 补 0 至字节边界
    while (bits.length % 8 !== 0) bits.push(0);

    const codewords = new Uint8Array(totalDataCw);
    let cwIdx = 0;
    for (let i = 0; i < bits.length; i += 8) {
      let b = 0;
      for (let j = 0; j < 8; j++) b = (b << 1) | bits[i + j];
      codewords[cwIdx++] = b;
    }

    // 交替填充 0xEC、0x11
    let padToggle = 0;
    while (cwIdx < totalDataCw) {
      codewords[cwIdx++] = padToggle === 0 ? 0xec : 0x11;
      padToggle ^= 1;
    }
    return codewords;
  }

  function interleaveWithEc(dataCodewords, version, ecLevel) {
    const [ecPerBlock, g1Blocks, g1DataCw, g2Blocks, g2DataCw] = RS_BLOCKS[ecLevel][version];
    const blocksData = [];
    const blocksEc = [];
    let offset = 0;

    for (let i = 0; i < g1Blocks; i++) {
      const slice = dataCodewords.slice(offset, offset + g1DataCw);
      offset += g1DataCw;
      blocksData.push(slice);
      blocksEc.push(rsComputeEc(slice, ecPerBlock));
    }
    for (let i = 0; i < g2Blocks; i++) {
      const slice = dataCodewords.slice(offset, offset + g2DataCw);
      offset += g2DataCw;
      blocksData.push(slice);
      blocksEc.push(rsComputeEc(slice, ecPerBlock));
    }

    const totalBlocks = blocksData.length;
    const maxDataCw = Math.max(g1DataCw, g2DataCw);
    const out = new Uint8Array(dataCodewords.length + totalBlocks * ecPerBlock);
    let idx = 0;

    // 交错数据码字
    for (let col = 0; col < maxDataCw; col++) {
      for (let b = 0; b < totalBlocks; b++) {
        if (col < blocksData[b].length) {
          out[idx++] = blocksData[b][col];
        }
      }
    }
    // 交错纠错码字
    for (let col = 0; col < ecPerBlock; col++) {
      for (let b = 0; b < totalBlocks; b++) {
        out[idx++] = blocksEc[b][col];
      }
    }
    return out;
  }

  function computeFormatBits(ecLevel, maskPattern) {
    const data = ((EC_FORMAT_BITS[ecLevel] & 0x3) << 3) | (maskPattern & 0x7);
    let rem = data << 10;
    for (let i = 14; i >= 10; i--) {
      if ((rem >>> i) & 1) {
        rem ^= 0x537 << (i - 10);
      }
    }
    return ((data << 10) | rem) ^ 0x5412;
  }

  function computeVersionBits(version) {
    let rem = version << 12;
    for (let i = 17; i >= 12; i--) {
      if ((rem >>> i) & 1) {
        rem ^= 0x1f25 << (i - 12);
      }
    }
    return (version << 12) | rem;
  }

  function maskBit(maskPattern, r, c) {
    switch (maskPattern) {
      case 0: return (r + c) % 2 === 0;
      case 1: return r % 2 === 0;
      case 2: return c % 3 === 0;
      case 3: return (r + c) % 3 === 0;
      case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
      case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
      case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
      case 7: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
      default: return false;
    }
  }

  function buildBaseMatrix(version) {
    const size = version * 4 + 17;
    const modules = new Uint8Array(size * size);
    const isFunc = new Uint8Array(size * size);

    const setFunc = (r, c, val) => {
      if (r < 0 || r >= size || c < 0 || c >= size) return;
      const i = r * size + c;
      modules[i] = val ? 1 : 0;
      isFunc[i] = 1;
    };

    // 绘制定位图形与 1 模块白边分隔符
    const drawFinder = (top, left) => {
      for (let dr = -1; dr <= 7; dr++) {
        for (let dc = -1; dc <= 7; dc++) {
          const r = top + dr;
          const c = left + dc;
          if (r < 0 || r >= size || c < 0 || c >= size) continue;
          const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
          let dark = false;
          if (inOuter) {
            const onBorder = dr === 0 || dr === 6 || dc === 0 || dc === 6;
            const inCore = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
            dark = onBorder || inCore;
          }
          setFunc(r, c, dark);
        }
      }
    };

    drawFinder(0, 0);
    drawFinder(0, size - 7);
    drawFinder(size - 7, 0);

    // Timing Patterns
    for (let i = 8; i < size - 8; i++) {
      const dark = i % 2 === 0;
      setFunc(6, i, dark);
      setFunc(i, 6, dark);
    }

    // Alignment Patterns
    const centers = ALIGNMENT_CENTERS[version];
    for (let i = 0; i < centers.length; i++) {
      for (let j = 0; j < centers.length; j++) {
        const cr = centers[i];
        const cc = centers[j];
        // 避开三个定位图形所在角落
        if ((i === 0 && j === 0) ||
            (i === 0 && j === centers.length - 1) ||
            (i === centers.length - 1 && j === 0)) {
          continue;
        }
        for (let dr = -2; dr <= 2; dr++) {
          for (let dc = -2; dc <= 2; dc++) {
            const dist = Math.max(Math.abs(dr), Math.abs(dc));
            setFunc(cr + dr, cc + dc, dist !== 1);
          }
        }
      }
    }

    // 暗模块（Dark Module）
    setFunc(4 * version + 9, 8, true);

    // 预留 Format Info 区域
    for (let i = 0; i <= 8; i++) {
      if (i !== 6) {
        setFunc(8, i, false);
        setFunc(i, 8, false);
      }
    }
    for (let i = 0; i < 8; i++) {
      setFunc(8, size - 1 - i, false);
    }
    for (let i = 0; i < 7; i++) {
      setFunc(size - 1 - i, 8, false);
    }

    // 预留并写入 Version Info（Version >= 7 必填）
    if (version >= 7) {
      const vBits = computeVersionBits(version);
      for (let i = 0; i < 18; i++) {
        const dark = ((vBits >>> i) & 1) === 1;
        const a = size - 11 + (i % 3);
        const b = Math.floor(i / 3);
        setFunc(b, a, dark); // 右上 6×3
        setFunc(a, b, dark); // 左下 3×6
      }
    }

    return { size, modules, isFunc };
  }

  function writeFormatInfo(modules, size, ecLevel, maskPattern) {
    const bits = computeFormatBits(ecLevel, maskPattern);
    const bitAt = (i) => ((bits >>> i) & 1);

    // 左上区域（ISO/IEC 18004：bit 14 在 (8,0)，bit 0 在 (0,8)）
    for (let i = 0; i <= 5; i++) modules[8 * size + i] = bitAt(14 - i);
    modules[8 * size + 7] = bitAt(8);
    modules[8 * size + 8] = bitAt(7);
    modules[7 * size + 8] = bitAt(6);
    for (let i = 0; i <= 5; i++) modules[(5 - i) * size + 8] = bitAt(5 - i);

    // 左下（bit 14..8）与右上（bit 7..0）
    for (let i = 0; i < 7; i++) modules[(size - 1 - i) * size + 8] = bitAt(14 - i);
    for (let i = 0; i < 8; i++) modules[8 * size + (size - 8 + i)] = bitAt(7 - i);
  }

  function placeDataCodewords(modules, isFunc, size, codewords) {
    let bitIdx = 0;
    const totalBits = codewords.length * 8;
    let upward = true;

    for (let rightCol = size - 1; rightCol >= 1; rightCol -= 2) {
      if (rightCol === 6) rightCol = 5; // 跳过竖向 Timing Pattern 列
      for (let step = 0; step < size; step++) {
        const r = upward ? (size - 1 - step) : step;
        for (let offset = 0; offset < 2; offset++) {
          const c = rightCol - offset;
          const idx = r * size + c;
          if (!isFunc[idx]) {
            let dark = 0;
            if (bitIdx < totalBits) {
              dark = (codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1;
              bitIdx++;
            }
            modules[idx] = dark;
          }
        }
      }
      upward = !upward;
    }
  }

  // ISO/IEC 18004 四条掩码惩罚规则
  function computePenalty(modules, size) {
    let penalty = 0;

    // 规则 1：同色连续 >= 5
    for (let r = 0; r < size; r++) {
      let runColor = modules[r * size];
      let runLen = 1;
      for (let c = 1; c < size; c++) {
        const val = modules[r * size + c];
        if (val === runColor) {
          runLen++;
        } else {
          if (runLen >= 5) penalty += 3 + (runLen - 5);
          runColor = val;
          runLen = 1;
        }
      }
      if (runLen >= 5) penalty += 3 + (runLen - 5);
    }
    for (let c = 0; c < size; c++) {
      let runColor = modules[c];
      let runLen = 1;
      for (let r = 1; r < size; r++) {
        const val = modules[r * size + c];
        if (val === runColor) {
          runLen++;
        } else {
          if (runLen >= 5) penalty += 3 + (runLen - 5);
          runColor = val;
          runLen = 1;
        }
      }
      if (runLen >= 5) penalty += 3 + (runLen - 5);
    }

    // 规则 2：2×2 同色块
    for (let r = 0; r < size - 1; r++) {
      for (let c = 0; c < size - 1; c++) {
        const v = modules[r * size + c];
        if (v === modules[r * size + c + 1] &&
            v === modules[(r + 1) * size + c] &&
            v === modules[(r + 1) * size + c + 1]) {
          penalty += 3;
        }
      }
    }

    // 规则 3：类似定位图形的 1:1:3:1:1 模式
    const matchFinderLike = (arr, start) => {
      // 10111010000 或 00001011101
      const p1 = [1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0];
      const p2 = [0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1];
      let m1 = true;
      let m2 = true;
      for (let k = 0; k < 11; k++) {
        const v = arr[start + k];
        if (v !== p1[k]) m1 = false;
        if (v !== p2[k]) m2 = false;
        if (!m1 && !m2) return false;
      }
      return true;
    };
    const lineBuf = new Uint8Array(size);
    for (let r = 0; r < size; r++) {
      for (let c = 0; c < size; c++) lineBuf[c] = modules[r * size + c];
      for (let c = 0; c <= size - 11; c++) {
        if (matchFinderLike(lineBuf, c)) penalty += 40;
      }
    }
    for (let c = 0; c < size; c++) {
      for (let r = 0; r < size; r++) lineBuf[r] = modules[r * size + c];
      for (let r = 0; r <= size - 11; r++) {
        if (matchFinderLike(lineBuf, r)) penalty += 40;
      }
    }

    // 规则 4：黑色模块占比偏离 50%
    let darkCount = 0;
    const total = size * size;
    for (let i = 0; i < total; i++) darkCount += modules[i];
    const pct = (darkCount * 100) / total;
    const prev5 = Math.abs(Math.floor(pct / 5) * 5 - 50) / 5;
    const next5 = Math.abs(Math.ceil(pct / 5) * 5 - 50) / 5;
    penalty += Math.min(prev5, next5) * 10;

    return penalty;
  }

  /**
   * 编码文本为 QR 矩阵
   * @param {string} text 待编码字符串
   * @param {{ ecLevel?: 'L'|'M' }} [options]
   * @returns {{ version: number, ecLevel: 'L'|'M', size: number, modules: Uint8Array, mask: number }}
   */
  function encodeQrMatrix(text, options) {
    const opts = options || {};
    const bytes = encodeUtf8Bytes(text);
    // 默认优先 M 级；超过 220 字节时自动降至 L 级降低像素密度，利于拍屏识别
    let ecLevel = opts.ecLevel === 'L' || opts.ecLevel === 'M'
      ? opts.ecLevel
      : (bytes.length > 220 ? 'L' : 'M');

    let version;
    try {
      version = selectVersion(bytes.length, ecLevel);
    } catch (err) {
      if (ecLevel === 'M') {
        ecLevel = 'L';
        version = selectVersion(bytes.length, ecLevel);
      } else {
        throw err;
      }
    }

    const dataCw = buildDataCodewords(bytes, version, ecLevel);
    const allCw = interleaveWithEc(dataCw, version, ecLevel);
    const { size, modules: baseModules, isFunc } = buildBaseMatrix(version);
    placeDataCodewords(baseModules, isFunc, size, allCw);

    let bestMask = 0;
    let bestPenalty = Infinity;
    let bestModules = null;

    for (let mask = 0; mask < 8; mask++) {
      const candidate = new Uint8Array(baseModules);
      for (let r = 0; r < size; r++) {
        for (let c = 0; c < size; c++) {
          const idx = r * size + c;
          if (!isFunc[idx] && maskBit(mask, r, c)) {
            candidate[idx] ^= 1;
          }
        }
      }
      writeFormatInfo(candidate, size, ecLevel, mask);
      const score = computePenalty(candidate, size);
      if (score < bestPenalty) {
        bestPenalty = score;
        bestMask = mask;
        bestModules = candidate;
      }
    }

    return {
      version,
      ecLevel,
      size,
      mask: bestMask,
      modules: bestModules
    };
  }

  const SAFE_HEX_COLOR_RE = /^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/;

  function sanitizeHexColor(raw, fallback) {
    if (typeof raw !== 'string') return fallback;
    const trimmed = raw.trim();
    return SAFE_HEX_COLOR_RE.test(trimmed) ? trimmed : fallback;
  }

  /**
   * 渲染为带纯白静区的矢量 SVG 字符串（单条合并 path，极轻量且无锯齿）
   * @param {string} text 待编码字符串
   * @param {{ ecLevel?: 'L'|'M', quietZone?: number, darkColor?: string, lightColor?: string }} [options]
   * @returns {string}
   */
  function renderQrSvg(text, options) {
    const opts = options || {};
    const quietZone = Number.isFinite(Number(opts.quietZone)) ? Math.max(0, Math.round(Number(opts.quietZone))) : 4;
    const darkColor = sanitizeHexColor(opts.darkColor, '#111111');
    const lightColor = sanitizeHexColor(opts.lightColor, '#FFFFFF');
    const qr = encodeQrMatrix(text, opts);
    const total = qr.size + quietZone * 2;
    const pathParts = [];

    for (let r = 0; r < qr.size; r++) {
      const y = r + quietZone;
      let runStart = -1;
      for (let c = 0; c < qr.size; c++) {
        const dark = qr.modules[r * qr.size + c] === 1;
        if (dark && runStart < 0) {
          runStart = c;
        } else if (!dark && runStart >= 0) {
          pathParts.push(`M${runStart + quietZone},${y}h${c - runStart}v1h-${c - runStart}z`);
          runStart = -1;
        }
      }
      if (runStart >= 0) {
        const w = qr.size - runStart;
        pathParts.push(`M${runStart + quietZone},${y}h${w}v1h-${w}z`);
      }
    }

    return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${total}" shape-rendering="crispEdges" role="img" aria-label="连接二维码"><rect width="${total}" height="${total}" fill="${lightColor}"/><path d="${pathParts.join('')}" fill="${darkColor}"/></svg>`;
  }

  const api = {
    encodeQrMatrix,
    renderQrSvg
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  }
  if (root) {
    root.XuntingQrEncoder = api;
  }
})(typeof window !== 'undefined' ? window : globalThis);
