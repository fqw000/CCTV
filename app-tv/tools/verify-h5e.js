#!/usr/bin/env node
"use strict";

/**
 * ============================================================================
 *  CCTV 直播取流 + H5E 解密 本地验证脚本（纯 Node.js，零第三方依赖）
 * ============================================================================
 *
 *  完整复刻 APK 内三块核心逻辑，供你在本地（PC/树莓派/任意装了 Node 的机器）
 *  验证「BK 明文线路」与「H5E 加密线路」的取流、解密是否正常：
 *
 *     BkChannel.java   ->  BK 明文通道（TEA 构造 cKey -> bkliveinfo 换 1080p 明文 HLS）
 *     Cctv.java        ->  VDN 调度 API（auth-key 签名 -> 拿 H5E 加密主 m3u8）
 *     H5e.java         ->  H5E 解密内核（TEA16 + type1 G 变换 + TS PES 重组 + 时间戳平移）
 *                          IDR stride：m=3 闭式(key[3]或256) + 非 m=3 自动盲试(方向性判据+ffmpeg)
 *     LiveProxy.java   ->  本地 HTTP 代理（把加密 TS 解密成连续明文 TS 流）
 *
 *  - 所有网络请求：完整回显 URL、请求头、curl 等价命令、响应状态/头/体、解析到的 IP
 *  - 原始 stream URL 与 解密后 stream URL 都完整打印，可直接粘到 VLC / 浏览器 / ffplay
 *
 * 用法：
 *     node verify-h5e.js list                 列出所有频道
 *     node verify-h5e.js bk <频道>            只取 BK 明文线路，打印原始 m3u8 URL
 *     node verify-h5e.js h5e <频道> [br]      只取 H5E 加密线路，打印加密 m3u8 URL
 *     node verify-h5e.js proxy <频道> [br] [端口]  起本地解密代理（持续解密）
 *     node verify-h5e.js full <频道> [br] [端口]   全流程：BK + H5E + 代理，汇总所有 URL
 *     node verify-h5e.js selftest             自检 TEA / 解密核心（与参考向量比对）
 *
 * 全局开关（可放在任意位置）：
 *     -v, --verbose       打印完整响应体（文本/JSON 全量，二进制打印十六进制）
 *     -q, --quiet         只打印最终 URL 汇总，不打印逐条请求
 *     --family <4|6|0>    指定 DNS 解析协议族（4=仅IPv4，6=仅IPv6，0=自动，默认0）
 *                         —— 用于复现「IPv4 落坏集群 403、IPv6 落好集群 200」的现象
 *     --no-retimestamp    关闭时间戳平移（APK 默认开启，供 MiPlayer 老硬解器）
 *     --no-color          关闭彩色输出
 *
 * 典型示例：
 *     node verify-h5e.js full cctv5
 *     node verify-h5e.js bk cctv13 --verbose
 *     node verify-h5e.js proxy cctv6 hd 8899
 *
 * 仅供学习与本地播放研究使用。
 * ============================================================================
 */

const http = require("http");
const https = require("https");
const dns = require("dns");
const crypto = require("crypto");
const fs = require("fs");
const path = require("path");
const os = require("os");
const { spawn } = require("child_process");
const { URL } = require("url");

/* ==========================================================================
 * 常量（与 APK 源码逐字节一致）
 * ========================================================================== */

// ---- BK 通道常量（BkChannel.java）----
const CK_PLATFORM = 4330403;
const CK_APPVER = "V8.22.1035.3031";
const CK_TEA = Buffer.from("59b2f7cf725ef43c34fdd7c123411ed3", "hex");
const CK_GTEA = Buffer.from("110DBEC10C23E7D2E56A1CAD6914EF1B", "hex");
const CK_XOR = Buffer.from([132, 46, 237, 8, 240, 102, 230, 234, 72, 180, 202, 169, 145, 237, 111, 243]);
const CK_GXOR = Buffer.from([179, 201, 83, 160, 105, 19, 173, 77]);
const BK_H264 = Buffer.from("H(30:1080,60:1080|30:1080,60:1080)", "ascii").toString("base64");
const BK_API = "https://bkliveinfo.ysp.cctv.cn/?";

// ---- VDN 调度常量（Cctv.java）----
const VDN_SALT = "a4220a71b31746908fa3e7fdd7a6852a";
const VDN_API = "https://vdnx.live.cntv.cn/api/v3/vdn/live";
const UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
const UA_PC = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

// ---- 已知能回源的 CDN 节点（Http.java KNOWN_GOOD，2026-12-13 实测）----
const KNOWN_GOOD = [
  "180.97.214.183", "180.97.214.184", "180.97.214.187", "180.97.214.188",
  "180.97.214.189", "180.97.214.190", "180.97.214.191", "180.97.214.192",
  "221.231.47.26", "221.231.47.27", "221.231.47.28", "221.231.47.29", "221.231.47.31",
  "61.147.211.52", "61.147.210.30", "61.147.211.37", "114.232.222.130",
];

// ---- BK 可轮转的 CDN 域名（LiveProxy.java CDN_HOSTS）----
const CDN_HOSTS = [
  "bkhlsliveali-cdn.ysp.cctv.cn",
  "hlsliveali-cdn.ysp.cctv.cn",
  "live-dtocnc-cdn.ysp.cctv.cn",
];

// ---- BK 频道表：key -> {cnlid, livepid, defn}（BkChannel.java 全量）----
const BK_CHANNELS = {
  cctv1:    ["2024078201", "600001859", "fhd"],
  cctv2:    ["2024075401", "600001800", "fhd"],
  cctv3:    ["2024068501", "600001801", "fhd"],
  cctv4:    ["2029797101", "600001814", "fhd"],
  cctv5:    ["2024078401", "600001818", "fhd"],
  cctv5plus:["2024078001", "600001817", "fhd"],
  cctv6:    ["2013693901", "600108442", "fhd"],
  cctv7:    ["2024072001", "600004092", "fhd"],
  cctv8:    ["2029793001", "600001803", "fhd"],
  cctvjilu: ["2024078601", "600004078", "fhd"],
  cctv10:   ["2024078701", "600001805", "fhd"],
  cctv11:   ["2027248701", "600001806", "fhd"],
  cctv12:   ["2027248801", "600001807", "fhd"],
  cctv13:   ["2029797201", "600001811", "fhd"],
  cctvchild:["2027248901", "600001809", "fhd"],
  cctv15:   ["2027249001", "600001815", "fhd"],
  cctv16:   ["2027249101", "600098637", "fhd"],
  cctv17:   ["2027249401", "600001810", "fhd"],
  cctv4k:   ["2029810301", "600002264", "fhd"],
  cctv8k:   ["2026774101", "600156816", "fhd"],
  cgtn:     ["2024181701", "600014550", "fhd"],
  cgtnfr:   ["2024181801", "600084704", "fhd"],
  cgtnru:   ["2024181901", "600084758", "fhd"],
  cgtnar:   ["2024182001", "600084782", "fhd"],
  cgtnes:   ["2024182101", "600084744", "fhd"],
  cgtndoc:  ["2024182301", "600084781", "fhd"],
  // 卫视（cnlid/livepid 严格匹配，逐台登记）
  ahws:     ["2024171401", "600002532", "fhd"],
  bjws:     ["2024052701", "600002309", "fhd"],
  btws:     ["2025990501", "600193252", "fhd"],
  cqws:     ["2024061101", "600002531", "fhd"],
  dfws:     ["2024054501", "600002483", "fhd"],
  dnws:     ["2024061501", "600002484", "fhd"],
  gdws:     ["2024060901", "600002485", "fhd"],
  gxws:     ["2024060701", "600002509", "fhd"],
  gzws:     ["2024061601", "600002490", "fhd"],
  hainanws: ["2024055601", "600002506", "fhd"],
  hbws:     ["2024171501", "600002493", "fhd"],
  henanws:  ["2029797301", "600002525", "fhd"],
  hubeiws:  ["2024171201", "600002508", "fhd"],
  hunanws:  ["2024054801", "600002475", "fhd"],
  jlws:     ["2029360401", "600213139", "fhd"],
  jsws:     ["2024171101", "600002521", "fhd"],
  jxws:     ["2024061701", "600002503", "fhd"],
  lnws:     ["2024171301", "600002505", "fhd"],
  sdws:     ["2029787901", "600002513", "fhd"],
  sxws:     ["2029797001", "600002498", "fhd"],
  szws:     ["2024061301", "600002481", "fhd"],
  scws:     ["2024061401", "600002516", "fhd"],
  tjws:     ["2019927001", "600152137", "fhd"],
  xjws:     ["2050898601", "600152138", "fhd"],
  ynws:     ["2051121301", "600190402", "fhd"],
  zjws:     ["2024054701", "600002520", "fhd"],
};

// ---- VDN（H5E）频道表：key -> 显示名（Cctv.java CHANNELS）----
const VDN_CHANNELS = {
  cctv1: "CCTV-1 综合", cctv2: "CCTV-2 财经", cctv3: "CCTV-3 综艺",
  cctv4: "CCTV-4 中文国际", cctv5: "CCTV-5 体育", cctv5plus: "CCTV-5+ 体育赛事",
  cctv6: "CCTV-6 电影", cctv7: "CCTV-7 国防军事", cctv8: "CCTV-8 电视剧",
  cctvjilu: "CCTV-9 纪录", cctv10: "CCTV-10 科教", cctv11: "CCTV-11 戏曲",
  cctv12: "CCTV-12 社会与法", cctv13: "CCTV-13 新闻", cctvchild: "CCTV-14 少儿",
  cctv15: "CCTV-15 音乐", cctv16: "CCTV-16 奥林匹克", cctv17: "CCTV-17 农业农村",
  cctveurope: "CCTV-4 欧洲", cctvamerica: "CCTV-4 美洲",
};

/* ==========================================================================
 * 全局配置（命令行解析后填充）
 * ========================================================================== */
let CFG = {
  verbose: false,
  quiet: false,
  color: true,
  family: 0,       // 0=auto 4=ipv4 6=ipv6
  retimestamp: true,
  saveSegs: null,  // 调试：保存原始加密分片的目录
  debugStride: false, // 调试：打印每个 IDR 的 stride 决策
};

/* ==========================================================================
 * 日志系统
 * ========================================================================== */
const COLORS = {
  reset: "\x1b[0m", dim: "\x1b[2m", bold: "\x1b[1m",
  red: "\x1b[31m", green: "\x1b[32m", yellow: "\x1b[33m",
  blue: "\x1b[34m", magenta: "\x1b[35m", cyan: "\x1b[36m",
  gray: "\x1b[90m",
};
function c(code, s) { return CFG.color ? code + s + COLORS.reset : s; }
function ts() { return new Date().toISOString().slice(11, 23); }

const Logger = {
  reqSeq: 0,
  info(msg)  { if (!CFG.quiet) console.log(c(COLORS.dim, `[${ts()}]`) + " " + msg); },
  ok(msg)    { if (!CFG.quiet) console.log(c(COLORS.green, `[${ts()}] ✓ `) + msg); },
  warn(msg)  { if (!CFG.quiet) console.log(c(COLORS.yellow, `[${ts()}] ⚠ `) + msg); },
  error(msg) { console.log(c(COLORS.red, `[${ts()}] ✗ `) + msg); },
  step(msg)  { console.log("\n" + c(COLORS.cyan + COLORS.bold, "▶ " + msg)); },
  key(k, v)  { console.log(c(COLORS.bold, `  ${k}: `) + v); },
  raw(msg)   { console.log(msg); },

  /** 请求回显：URL + 请求头 + curl 等价命令 */
  req(id, url, headers) {
    if (CFG.quiet) return;
    console.log("\n" + c(COLORS.magenta + COLORS.bold, `── REQ #${id} ─────────────────────────────────────────`));
    console.log(c(COLORS.bold, "  Method: ") + "GET");
    console.log(c(COLORS.bold, "  URL:    ") + url);
    if (headers && Object.keys(headers).length) {
      console.log(c(COLORS.bold, "  Headers:"));
      for (const [k, v] of Object.entries(headers)) {
        console.log(c(COLORS.gray, `    ${k}: `) + v);
      }
    }
    console.log(c(COLORS.bold, "  curl:"));
    console.log(c(COLORS.cyan, "    curl -sS -i '" + url + "' \\"));
    if (headers) {
      const ks = Object.keys(headers);
      ks.forEach((k, i) => {
        const last = i === ks.length - 1 ? "" : " \\";
        console.log(c(COLORS.cyan, `      -H '${k}: ${headers[k]}'`) + last);
      });
    }
  },

  /** DNS 回显 */
  dns(host, addrs) {
    if (CFG.quiet) return;
    const list = (addrs || []).map(a => `${a.address}(${a.family === 4 ? "v4" : "v6"})`).join(", ");
    console.log(c(COLORS.gray, `  DNS: ${host} -> ${list || "(解析失败)"}`));
  },

  /** 响应回显：状态 + 头 + 体 */
  res(id, status, headers, body, tookMs) {
    if (CFG.quiet) return;
    const st = status >= 200 && status < 300 ? COLORS.green
             : status >= 300 && status < 400 ? COLORS.yellow : COLORS.red;
    console.log(c(st, `  ← ${status}`) + c(COLORS.dim, `  (${tookMs} ms, ${body ? body.length : 0} B)`));
    if (headers) {
      // 先打关键的，再在 verbose 下打全部
      const keys = CFG.verbose
        ? Object.keys(headers)
        : ["server", "via", "x-cache", "x-switch", "content-type", "content-length", "location", "transfer-encoding"];
      for (const k of keys) {
        if (headers[k] !== undefined) console.log(c(COLORS.gray, `    ${k}: `) + String(headers[k]).slice(0, 120));
      }
    }
    if (body && body.length) {
      const ct = (headers && headers["content-type"]) || "";
      const isText = /json|text|mpegurl|xml|javascript|html/i.test(ct) || looksTextual(body);
      console.log(c(COLORS.bold, "  Body:"));
      if (isText) {
        const txt = body.toString("utf8");
        const show = CFG.verbose ? txt : (txt.length > 1200 ? txt.slice(0, 1200) + "\n…(截断)" : txt);
        show.split("\n").forEach(l => console.log(c(COLORS.gray, "    | ") + l));
      } else {
        console.log(c(COLORS.gray, `    [二进制 ${body.length} B] 前 32 字节: `) + body.slice(0, 32).toString("hex"));
      }
    }
  },
};

function looksTextual(buf) {
  // 采样判断是否纯文本（m3u8 可能 content-type 不标准）
  const n = Math.min(buf.length, 256);
  let bad = 0;
  for (let i = 0; i < n; i++) {
    const b = buf[i];
    if (b === 0) return false;
    if (b < 9 || (b > 13 && b < 32)) bad++;
  }
  return bad / n < 0.05;
}

/* ==========================================================================
 * 工具函数
 * ========================================================================== */
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

function randomHex(n) { return crypto.randomBytes(n).toString("hex"); }
function randomByte() { return crypto.randomBytes(1)[0]; }

function u16be(v) { const b = Buffer.alloc(2); b.writeUInt16BE(v & 0xFFFF, 0); return b; }
function u32be(v) { const b = Buffer.alloc(4); b.writeUInt32BE(v >>> 0, 0); return b; }
function u32(v) { return v >>> 0; }

function base64url(buf) {
  return buf.toString("base64").replace(/\+/g, "_").replace(/\//g, "-").replace(/=+$/, "");
}

function md5(s) { return crypto.createHash("md5").update(s, "utf8").digest("hex"); }

function uuid() { return crypto.randomUUID ? crypto.randomUUID() : randomHex(16); }

function xorBytes(a, b) {
  const out = Buffer.alloc(a.length);
  for (let i = 0; i < a.length; i++) out[i] = a[i] ^ b[i];
  return out;
}

/** 长度前缀字符串（2 字节大端长度 + UTF-8 字节），对应 Java lp(String) */
function lp(s) {
  const d = Buffer.from(String(s), "utf8");
  const out = Buffer.alloc(2 + d.length);
  out.writeUInt16BE(d.length, 0);
  d.copy(out, 2);
  return out;
}
/** 长度前缀字节数组，对应 Java lp(byte[]) */
function lpBytes(d) {
  const out = Buffer.alloc(2 + d.length);
  out.writeUInt16BE(d.length, 0);
  d.copy(out, 2);
  return out;
}

/** 大端 32 位读 */
function readU32BE(b, o) { return b.readUInt32BE(o); }

/* ==========================================================================
 * TEA（两套：BK 用大端加密；H5E 用小端解密）
 * ========================================================================== */

/** BK：TEA 加密单块（大端，16 轮）—— 对应 Java teaBlk */
function teaEncryptBlock(blk8, key16) {
  let y = blk8.readUInt32BE(0), z = blk8.readUInt32BE(4);
  const k0 = key16.readUInt32BE(0), k1 = key16.readUInt32BE(4);
  const k2 = key16.readUInt32BE(8), k3 = key16.readUInt32BE(12);
  let s = 0;
  for (let i = 0; i < 16; i++) {
    s = u32(s + 0x9E3779B9);
    const a = u32(Math.imul(z, 16) + k0);
    const b = u32(z + s);
    const cc = u32((z >>> 5) + k1);
    y = u32(y + (a ^ b ^ cc));
    const d = u32(Math.imul(y, 16) + k2);
    const e = u32(y + s);
    const f = u32((y >>> 5) + k3);
    z = u32(z + (d ^ e ^ f));
  }
  const out = Buffer.alloc(8);
  out.writeUInt32BE(y, 0);
  out.writeUInt32BE(z, 4);
  return out;
}

/** H5E：TEA 解密单块（小端，16 轮）—— 对应 Java teaDecryptBlock */
function teaDecryptBlock(out, outOff, inp, inOff, key) {
  let v0 = inp.readUInt32LE(inOff), v1 = inp.readUInt32LE(inOff + 4);
  const k0 = key.readUInt32LE(0), k1 = key.readUInt32LE(4);
  const k2 = key.readUInt32LE(8), k3 = key.readUInt32LE(12);
  const delta = 0x9E3779B9;
  let sum = u32(delta * 16);
  for (let i = 0; i < 16; i++) {
    v1 = u32(v1 - u32((Math.imul(v0, 16) + k2) ^ (v0 + sum) ^ ((v0 >>> 5) + k3)));
    v0 = u32(v0 - u32((Math.imul(v1, 16) + k0) ^ (v1 + sum) ^ ((v1 >>> 5) + k1)));
    sum = u32(sum - delta);
  }
  out.writeUInt32LE(v0, outOff);
  out.writeUInt32LE(v1, outOff + 4);
}

/* ==========================================================================
 * BK cKey 构造（BkChannel.java）
 * ========================================================================== */

/** 循环校验和（BkChannel.cksum） */
function cksum(buf) {
  let v = 0;
  for (let i = 0; i < buf.length; i++) v = (131 * v + buf[i]) & 0x7FFFFFFF;
  return v >>> 0;
}

/** CBC 模式 TEA 加密包（BkChannel.teaPkt） */
function teaPkt(data, key) {
  const pad = (8 - (data.length + 10) % 8) % 8;
  const first = Buffer.from([(randomByte() & 0xF8) | pad]);
  const randPad = crypto.randomBytes(pad);
  const rand2 = crypto.randomBytes(2);
  const plain = Buffer.concat([first, randPad, rand2, data, Buffer.alloc(7)]);
  const out = [];
  let pp = Buffer.alloc(8), pc = Buffer.alloc(8);
  for (let off = 0; off < plain.length; off += 8) {
    const block = plain.slice(off, off + 8);
    const mixed = xorBytes(block, pc);
    const enc = teaEncryptBlock(mixed, key);
    const cipher = xorBytes(enc, pp);
    out.push(cipher);
    pp = mixed; pc = cipher;
  }
  return Buffer.concat(out);
}

function tail(v) { const s = String(v); return s.length >= 5 ? s.slice(-5) : s; }

function ckGuard(ts, guid) {
  const body = Buffer.concat([
    u32be(ts),
    lp(tail(guid)),
    lp(tail("null")),
    lp(tail("null")),
    lp("-1"),
  ]);
  const pArr = lpBytes(body);
  const enc = teaPkt(pArr, CK_GTEA);
  const ck = u32be(cksum(pArr));
  let all = Buffer.concat([enc, ck]);
  for (let i = 0; i < all.length; i++) all[i] ^= CK_GXOR[i & 7];
  return all.toString("hex").toUpperCase();
}

function ckey(channelId) {
  const ts = Math.floor(Date.now() / 1000);
  const guid = randomHex(16);
  const guard = ckGuard(ts, guid);
  const uid = randomHex(4).toUpperCase();
  const body = Buffer.concat([
    Buffer.from("0000004200000004000004d2", "hex"),
    u32be(CK_PLATFORM),
    u32be(0),
    u32be(ts),
    lp("dcgh"),
    lp("_zj1A5Gh6QYcxWjIUGos2w=="),
    lp(CK_APPVER),
    lp(String(channelId)),
    lp(guid),
    u32be(1),
    u32be(1),
    lp(uid),
    lp("nil"),
    lp("57eab0c4-2c58-44c6-8ae9-dd2757525dc5"),
    lp("nil"),
    lp("v0.1.000"),
    lp("com.cctv.yangshipin.app.iphone"),
    lp(String(CK_PLATFORM)),
    lp("ex_json_bus"),
    lp("ex_json_vs"),
    lp(guard),
  ]);
  const pkt = Buffer.concat([u16be(body.length), body]);
  const ckBody = cksum(pkt);
  pkt[18] = (ckBody >> 24) & 0xFF;
  pkt[19] = (ckBody >> 16) & 0xFF;
  pkt[20] = (ckBody >> 8) & 0xFF;
  pkt[21] = ckBody & 0xFF;
  const enc = teaPkt(pkt, CK_TEA);
  const ckTail = u32be(cksum(pkt));
  let all = Buffer.concat([enc, ckTail]);
  for (let i = 0; i < all.length; i++) all[i] ^= CK_XOR[i & 15];
  const b64 = base64url(all);
  return {
    cKey: "--01" + b64,
    guid,
    ts: String(ts),
    flowId: uuid().toUpperCase() + "_" + CK_PLATFORM,
  };
}

/* ==========================================================================
 * HTTP 客户端（完整回显 + 协议族控制 + 跳转）
 * ========================================================================== */

function httpRequest(url, headers, opts = {}) {
  const timeout = opts.timeout || 15000;
  const family = opts.family !== undefined ? opts.family : CFG.family;
  const maxRedirect = opts.maxRedirect || 4;
  let currentUrl = url;

  return (async () => {
    for (let hop = 0; hop <= maxRedirect; hop++) {
      const u = new URL(currentUrl);
      const isTls = u.protocol === "https:";
      const lib = isTls ? https : http;
      const id = ++Logger.reqSeq;

      Logger.req(id, currentUrl, headers);

      const body = await new Promise((resolve, reject) => {
        const reqOpts = {
          hostname: u.hostname,
          port: u.port || (isTls ? 443 : 80),
          path: u.pathname + u.search,
          method: "GET",
          headers: { ...(headers || {}) },
          lookup(hostname, lkOpts, cb) {
            const fam = (family && family !== 0) ? family : (lkOpts && lkOpts.family) || 0;
            dns.lookup(hostname, { family: fam, all: true }, (err, addrs) => {
              if (err) { Logger.dns(hostname, null); return cb(err); }
              Logger.dns(hostname, addrs);
              let filtered = addrs;
              if (family === 6) filtered = addrs.filter(a => a.family === 6);
              else if (family === 4) filtered = addrs.filter(a => a.family === 4);
              if (!filtered || !filtered.length) {
                return cb(new Error(`no ${family === 6 ? "IPv6" : family === 4 ? "IPv4" : ""} address for ${hostname}`));
              }
              // Node 的 http.request 会以 all:true 调用 lookup，此时回调须返回地址数组；
              // 否则返回单个 (address, family)。
              if (lkOpts && lkOpts.all) cb(null, filtered);
              else cb(null, filtered[0].address, filtered[0].family);
            });
          },
        };

        const started = Date.now();
        const req = lib.request(reqOpts, (res) => {
          const chunks = [];
          res.on("data", c2 => chunks.push(c2));
          res.on("end", () => {
            const buf = Buffer.concat(chunks);
            const took = Date.now() - started;
            Logger.res(id, res.statusCode, res.headers, buf, took);
            if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
              resolve({ redirect: new URL(res.headers.location, currentUrl).toString() });
            } else {
              resolve({ status: res.statusCode, headers: res.headers, body: buf });
            }
          });
          res.on("error", reject);
        });
        req.on("error", reject);
        req.setTimeout(timeout, () => req.destroy(new Error(`timeout ${timeout}ms`)));
        req.end();
      });

      if (body.redirect) { currentUrl = body.redirect; continue; }
      return body;
    }
    throw new Error("重定向过多");
  })();
}

async function fetchText(url, headers, opts = {}) {
  const r = await httpRequest(url, headers, opts);
  if (r.status < 200 || r.status >= 300) {
    const err = new Error(`HTTP ${r.status} @ ${url}`);
    err.code = r.status;
    err.body = r.body;
    throw err;
  }
  return r.body.toString("utf8");
}

async function fetchBinary(url, headers, opts = {}) {
  const r = await httpRequest(url, headers, opts);
  if (r.status < 200 || r.status >= 300) {
    const err = new Error(`HTTP ${r.status} @ ${url}`);
    err.code = r.status;
    err.body = r.body;
    throw err;
  }
  return r.body;
}

/* ==========================================================================
 * BK 明文通道（BkChannel.java）
 * ========================================================================== */

async function bkPlayurls(channel, opts = {}) {
  const p = BK_CHANNELS[channel];
  if (!p) throw new Error(`频道 ${channel} 不支持 BK 通道`);
  const [cnlid, livepid, defn] = p;
  const t = ckey(cnlid);

  const params = new URLSearchParams({
    atime: "120", livepid, cnlid, appVer: CK_APPVER,
    app_version: "300090", caplv: "1", cmd: "2", defn,
    device: "iPhone", encryptVer: "4.2", getpreviewinfo: "0", hevclv: "0",
    lang: "zh-Hans_CN", livequeue: "0", logintype: "1", nettype: "1",
    newnettype: "1", newplatform: String(CK_PLATFORM), platform: String(CK_PLATFORM),
    sdtfrom: "v3021", spacode: "23", spaudio: "1", spdemuxer: "6",
    spdrm: "2", spdynamicrange: "1", spflv: "1", spflvaudio: "1",
    sphdrfps: "60", sphttps: "1", spvcode: BK_H264, spvideo: "4",
    stream: "1", system: "1", sysver: "ios18.2.1", uhd_flag: "0",
    cKey: t.cKey, guid: t.guid, fntick: t.ts, flowid: t.flowId, playbacktime: "0",
  });

  const url = BK_API + params.toString();
  const headers = { "User-Agent": "qqlive", "Accept": "application/json" };
  const body = await fetchText(url, headers, opts);
  let j;
  try { j = JSON.parse(body); }
  catch (e) { throw new Error(`bkliveinfo 返回非 JSON: ${body.slice(0, 200)}`); }

  if (parseInt(j.iretcode, 10) !== 0) {
    throw new Error(`iretcode=${j.iretcode} ${j.errinfo || ""} ${j.tip_msg || ""}`);
  }

  const urls = [];
  if (j.playurl) urls.push(j.playurl);
  const bu = j.backurl_list || j.backurlList || j.backurl;
  if (Array.isArray(bu)) {
    for (const it of bu) {
      if (typeof it === "string") urls.push(it);
      else if (it && typeof it === "object") urls.push(it.url || it.playurl || "");
    }
  } else if (typeof bu === "string") {
    for (const s of bu.split(/[;,]/)) if (s.trim()) urls.push(s.trim());
  }

  const seen = new Set();
  const out = [];
  for (const u2 of urls) {
    if (!u2 || u2.indexOf(".cctv.") < 0) continue;
    if (seen.has(u2)) continue;
    seen.add(u2); out.push(u2);
  }
  out.sort((a, b) => {
    const ra = a.indexOf("bklive-") >= 0 ? 0 : 1;
    const rb = b.indexOf("bklive-") >= 0 ? 0 : 1;
    return ra !== rb ? ra - rb : (a < b ? -1 : a > b ? 1 : 0);
  });
  if (!out.length) throw new Error("bkliveinfo 未返回 playurl");
  return out;
}

const bkHeaders = () => ({
  "User-Agent": "qqlive",
  "Referer": "https://live.cctv.cn/",
  "Accept": "application/vnd.apple.mpegurl,application/json,*/*",
  "Cache-Control": "no-cache, no-store",
  "Pragma": "no-cache",
});

/** 解析 m3u8 分片，继承 playlist 的 query（LiveProxy.parseSegments） */
function parseSegments(subUrl, body) {
  const q = subUrl.indexOf("?");
  const baseQuery = q > 0 ? subUrl.substring(q + 1) : "";
  const segs = [];
  for (let ln of body.split(/\r?\n/)) {
    ln = ln.trim();
    if (!ln || ln.startsWith("#")) continue;
    let abs = new URL(ln, subUrl).toString();
    if (baseQuery && abs.indexOf("?") < 0) abs = abs + "?" + baseQuery;
    segs.push(abs);
  }
  return segs;
}

/** 分片序号（LiveProxy.segSequence，从文件名末尾连续数字取，兼容 xxx_1_td-449222836.ts） */
function segSequence(segUrl) {
  const slash = segUrl.lastIndexOf("/");
  let dot = segUrl.lastIndexOf(".ts");
  if (dot < 0 || dot <= slash) dot = segUrl.indexOf("?");
  if (dot < 0 || dot <= slash) dot = segUrl.length;
  const name = segUrl.substring(slash + 1, dot);
  let end = name.length;
  while (end > 0 && !/\d/.test(name[end - 1])) end--;   // 跳过末尾非数字
  let start = end;
  while (start > 0 && /\d/.test(name[start - 1])) start--; // 数字段起点
  if (start === end) return -1;
  return parseInt(name.substring(start, end), 10);
}

/** 展开成多 CDN + http/https 候选（LiveProxy.expand） */
function expandBk(urls) {
  const out = [];
  for (const u of urls) {
    if (!u) continue;
    const forms = [u];
    const sl = u.indexOf("://");
    if (sl > 0) {
      const he = u.indexOf("/", sl + 3);
      if (he > 0) {
        const host = u.substring(sl + 3, he);
        const rest = u.substring(he);
        for (const h of CDN_HOSTS) {
          if (h !== host) forms.push("https://" + h + rest);
        }
      }
    }
    for (const f of forms) {
      if (!out.includes(f)) out.push(f);
      if (f.startsWith("https://")) {
        const h = "http://" + f.substring(8);
        if (!out.includes(h)) out.push(h);
      }
    }
  }
  return out;
}

/* ==========================================================================
 * VDN 调度（H5E 线路，Cctv.java）
 * ========================================================================== */

function authKey(channel, ts, rand) {
  return `${ts}-${rand}-${md5(channel + ts + String(rand) + VDN_SALT)}`;
}

async function getMasterM3u8(channel, opts = {}) {
  let last = null;
  for (let attempt = 0; attempt < 3; attempt++) {
    const ts = String(Date.now());
    const rand = 100 + Math.floor(Math.random() * 1000);
    const key = authKey(channel, ts, rand);
    const url = `${VDN_API}?channel=${channel}&vn=1&pdrm=1&uid=&hbss=${ts}`;
    const headers = {
      "User-Agent": UA,
      "Referer": "https://tv.cctv.com/",
      "Origin": "https://tv.cctv.com",
      "auth-key": key,
      "Accept": "*/*",
    };
    try {
      const body = await fetchText(url, headers, opts);
      const obj = JSON.parse(body);
      if (obj.ack === "yes" && obj.manifest && obj.manifest.hls_cdrm) {
        return obj.manifest.hls_cdrm;
      }
      last = new Error("ack!=yes: " + (obj.tip_msg || ""));
    } catch (e) {
      last = e;
    }
  }
  throw (last instanceof Error ? last : new Error("VDN 调度失败"));
}

function selectVariant(masterUrl, body, pref) {
  const lines = body.split(/\r?\n/);
  let first = null;
  for (let i = 0; i < lines.length; i++) {
    const ln = lines[i].trim();
    if (ln.startsWith("#EXT-X-STREAM-INF")) {
      for (let j = i + 1; j < lines.length; j++) {
        const u = lines[j].trim();
        if (u && !u.startsWith("#")) {
          if (first === null) first = u;
          // 两种变体命名都兼容：index.m3u8?BR=td  与  xxx_td.m3u8 / xxx_td-...
          if (u.indexOf("BR=" + pref) >= 0) return new URL(u, masterUrl).toString();
          if (u.indexOf("_" + pref + ".") >= 0 || u.indexOf("_" + pref + "-") >= 0) return new URL(u, masterUrl).toString();
          break;
        }
      }
    }
  }
  return first ? new URL(first, masterUrl).toString() : null;
}

/* ==========================================================================
 * H5E 解密内核（H5e.java，逐行移植）
 * ========================================================================== */

const kGridTailGuard = 17;
const kType1MinLen = 129;

function buildRbspMap(nal, len) {
  const tmp = new Int32Array(len);
  let n = 0;
  for (let i = 0; i < len;) {
    if (i + 2 < len && nal[i] === 0 && nal[i + 1] === 0 && nal[i + 2] === 3) {
      tmp[n++] = i; tmp[n++] = i + 1; i += 3;
    } else {
      tmp[n++] = i; i++;
    }
  }
  return tmp.slice(0, n);
}

function collectEpb(nal, len) {
  const tmp = [];
  for (let i = 0; i + 2 < len; i++) {
    if (nal[i] === 0 && nal[i + 1] === 0 && nal[i + 2] === 3) tmp.push(i);
  }
  return tmp;
}

function dropEpb03(nal, len, epbs) {
  let nlen = len;
  for (let i = epbs.length - 1; i >= 0; i--) {
    const e = epbs[i];
    if (e + 2 >= nlen) continue;
    nal.copyWithin(e + 2, e + 3, nlen);
    nlen--;
  }
  return nlen;
}

function liveType1Stride() { return 224; }

/* type5(IDR) stride 盲试缓存：key16hex -> stride。
 * m=3 走闭式（key[3] or 256，100% 命中）；非 m=3 用方向性判据盲试后缓存。 */
const idrStrideCache = new Map();

function idrKeyHex(nal, len) {
  try {
    const r2e = buildRbspMap(nal, len);
    if (r2e.length < 21) return null;
    const key = Buffer.alloc(16);
    for (let b = 0; b < 16; b++) key[b] = nal[r2e[5 + b]];
    return key.toString("hex");
  } catch (e) { return null; }
}

function liveType5Stride(nal, len) {
  const k0 = nal[5], k3 = nal[8];
  const m = k0 & 3;
  if (m === 3) {
    const s = k3 >= 128 ? k3 : 256;
    if (CFG.debugStride) Logger.info(`[IDR] m=3 闭式 stride=${s} (key[0]=0x${k0.toString(16)}, key[3]=0x${k3.toString(16)})`);
    return s;
  }
  // 非 m=3：优先查盲试缓存
  const keyHex = idrKeyHex(nal, len);
  if (keyHex && idrStrideCache.has(keyHex)) {
    const s = idrStrideCache.get(keyHex);
    if (CFG.debugStride) Logger.info(`[IDR] m=${m} 缓存命中 stride=${s} (key16=${keyHex})`);
    return s;
  }
  const fallback = m === 0 ? 160 : (m === 1 ? 192 : 224);
  if (CFG.debugStride) Logger.warn(`[IDR] m=${m} 未缓存，用 BASE=${fallback} (key16=${keyHex})`);
  return fallback;
}

function type1Fbit(W) {
  const w0 = W & 1, w8 = (W >> 8) & 1, w15 = (W >> 15) & 1;
  const w19 = (W >> 19) & 1, w25 = (W >> 25) & 1, w30 = (W >>> 30) & 1, w31 = (W >>> 31) & 1;
  const t = w0 | w8;
  return (w31 ^ w15 ^ t
    ^ (w8 & w19)
    ^ (w25 & (w0 ^ w19))
    ^ (w0 & (1 ^ w8) & w30)
    ^ ((1 ^ w0) & w19 & w30)
    ^ (w25 & w30 & (w8 ^ w19))) & 1;
}

function type1IsBStep(s) { return s === 2 || s === 8 || s === 9 || s === 10; }

function type1FlipMask(hdr) {
  const b0 = hdr[0] & 0xFF, b1 = hdr[1] & 0xFF, b2 = hdr[2] & 0xFF;
  let m = 0;
  if (b0 === 0x01 && b1 === 0xA8) {
    if ((b2 >> 7) & 1) m |= 1 << 0;
    if ((b2 >> 6) & 1) m |= 1 << 1;
    if (1 ^ ((b2 >> 5) & 1)) m |= 1 << 2;
    if ((b2 >> 4) & 1) m |= 1 << 3;
    if ((b2 >> 3) & 1) m |= 1 << 4;
    if ((b2 >> 1) & 1) m |= 1 << 6;
    if (b2 & 1) m |= 1 << 7;
    m |= 1 << 9; m |= 1 << 12;
    return m & 0xFFFF;
  }
  if (b0 === 0x61) {
    if ((b2 >> 1) & 1) m |= 1 << 0;
    if (b2 & 1) m |= 1 << 1;
    if (1 ^ ((b2 >> 5) & 1)) m |= 1 << 2;
    if ((b2 >> 3) & 1) m |= 1 << 4;
    if ((b2 >> 2) & 1) m |= 1 << 5;
    if ((b2 >> 1) & 1) m |= 1 << 6;
    if (b2 & 1) m |= 1 << 7;
    if ((b2 >> 3) & 1) m |= 1 << 14;
    if ((b2 >> 2) & 1) m |= 1 << 15;
    return m & 0xFFFF;
  }
  if ((b0 & 0x1F) === 1 && (b1 & 0xF0) === 0x90) {
    const t = (b1 >> 2) & 1;
    if ((b2 >> 7) & 1) m |= 1 << 0;
    if ((b2 >> 6) & 1) m |= 1 << 1;
    let s2 = (b0 & 1) ^ ((b2 >> 5) & 1);
    if (t === 0) s2 = 1 ^ ((b2 >> 5) & 1);
    if (s2) m |= 1 << 2;
    if ((b2 >> 4) & 1) m |= 1 << 3;
    if ((b2 >> 3) & 1) m |= 1 << 4;
    if ((b2 >> 2) & 1) m |= 1 << 5;
    if ((b2 >> 1) & 1) m |= 1 << 6;
    if (b2 & 1) m |= 1 << 7;
    if (t) {
      if (b0 & 1) { m |= 1 << 9; m |= 1 << 10; m |= 1 << 11; m |= 1 << 12; m |= 1 << 14; }
      m |= 1 << 13;
    } else {
      m |= 1 << 9; m |= 1 << 10; m |= 1 << 11; m |= 1 << 12; m |= 1 << 14;
    }
    if (b1 & 1) m |= 1 << 15;
    return m & 0xFFFF;
  }
  if (b0 === 0x41 && b1 === 0x88) {
    if ((b2 >> 7) & 1) m |= 1 << 0;
    if ((b2 >> 6) & 1) m |= 1 << 1;
    if (1 ^ ((b2 >> 5) & 1)) m |= 1 << 2;
    if ((b2 >> 4) & 1) m |= 1 << 3;
    if ((b2 >> 3) & 1) m |= 1 << 4;
    if ((b2 >> 2) & 1) m |= 1 << 5;
    if ((b2 >> 1) & 1) m |= 1 << 6;
    if (b2 & 1) m |= 1 << 7;
    m |= 1 << 9; m |= 1 << 10; m |= 1 << 12;
    if (b1 & 1) m |= 1 << 15;
    return m & 0xFFFF;
  }
  return 0;
}

function type1GFlips(X, Y, flipMask) {
  let W = ((X & 0xFFFF) | ((Y & 0xFFFF) << 16)) >>> 0;
  let P1 = 0;
  for (let s = 0; s < 16; s++) {
    const fv = type1Fbit(W) ^ ((flipMask >> s) & 1);
    const b = fv ^ (type1IsBStep(s) ? 1 : 0);
    P1 |= b << (15 - s);
    W = ((W << 1) | b) >>> 0;
  }
  return P1 & 0xFFFF;
}

function type1DecryptBlockNal(blk, flipMask) {
  const X = blk[0] | (blk[1] << 8);
  const Y = blk[2] | (blk[3] << 8);
  const P1 = type1GFlips(X, Y, flipMask);
  blk[0] = P1 & 0xFF;
  blk[1] = (P1 >> 8) & 0xFF;
  blk[2] = X & 0xFF;
  blk[3] = (X >> 8) & 0xFF;
}

function decryptType5Live(nal, len, stride) {
  if (len < 21 || stride < 8) return len;
  const epbs = collectEpb(nal, len);
  const r2e = buildRbspMap(nal, len);
  const rbspLen = r2e.length;
  if (rbspLen < 21) return len;
  const key = Buffer.alloc(16);
  for (let b = 0; b < 16; b++) key[b] = nal[r2e[5 + b]];
  const tmp = Buffer.alloc(8);
  let anyCell = false;
  for (let k = 0; ; k++) {
    const o = 32 + k * stride;
    if (o + kGridTailGuard > rbspLen || o + 8 > rbspLen) break;
    for (let b = 0; b < 8; b++) tmp[b] = nal[r2e[o + b]];
    teaDecryptBlock(tmp, 0, tmp, 0, key);
    for (let b = 0; b < 8; b++) nal[r2e[o + b]] = tmp[b];
    anyCell = true;
  }
  if (epbs.length === 0 || !anyCell) return len;
  return dropEpb03(nal, len, epbs);
}

function decryptType1New(nal, len, stride) {
  if (stride < 4 || len < kType1MinLen) return len;
  const hdr = [nal[0], nal[1], nal[2]];
  const flipMask = type1FlipMask(hdr);
  const epbs = collectEpb(nal, len);
  const r2e = buildRbspMap(nal, len);
  const rbspLen = r2e.length;
  for (let k = 0; ; k++) {
    const o = 32 + k * stride;
    if (o + kGridTailGuard > rbspLen || o + 4 > rbspLen) break;
    const blk = [nal[r2e[o]], nal[r2e[o + 1]], nal[r2e[o + 2]], nal[r2e[o + 3]]];
    type1DecryptBlockNal(blk, flipMask);
    nal[r2e[o]] = blk[0]; nal[r2e[o + 1]] = blk[1];
    nal[r2e[o + 2]] = blk[2]; nal[r2e[o + 3]] = blk[3];
  }
  if (epbs.length === 0) return len;
  return dropEpb03(nal, len, epbs);
}

function onNal(nal, len) {
  if (!nal || len < 1) return len;
  const ntype = nal[0] & 0x1F;
  if (ntype === 5) {
    const S = liveType5Stride(nal, len);
    return S >= 8 ? decryptType5Live(nal, len, S) : len;
  }
  if (ntype === 1) {
    if (len < kType1MinLen) return len;
    const S = liveType1Stride(nal);
    return S >= 4 ? decryptType1New(nal, len, S) : len;
  }
  return len;
}

/* ---- TS 层 PES 重组 ---- */

function expandAfSteal(data, len, pktOff, need) {
  if (need === 0 || pktOff + 188 > len) return 0;
  const afc = (data[pktOff + 3] & 0x30) >> 4;
  if (afc === 1) {
    if (need < 1) return 0;
    let afLen = need - 1;
    if (afLen > 182) afLen = 182;
    const steal = 1 + afLen;
    const old = Buffer.from(data.slice(pktOff + 4, pktOff + 188));
    data[pktOff + 3] = (data[pktOff + 3] & 0xCF) | 0x30;
    data[pktOff + 4] = afLen;
    if (afLen > 0) {
      data[pktOff + 5] = 0x00;
      for (let i = 1; i < afLen; i++) data[pktOff + 5 + i] = 0xFF;
    }
    const newPl = 184 - steal;
    for (let i = 0; i < newPl; i++) data[pktOff + 5 + afLen + i] = old[i];
    return steal;
  }
  if (afc === 2 || afc === 3) {
    const afLen = data[pktOff + 4];
    const pi = 5 + afLen;
    if (pi >= 188) return 0;
    const oldPayloadLen = 188 - pi;
    let add = need < oldPayloadLen ? need : oldPayloadLen;
    if (add === 0) return 0;
    if (afLen + add > 182) {
      add = 182 - afLen;
      if (add === 0) return 0;
    }
    const newAfLen = afLen + add;
    const old = Buffer.from(data.slice(pktOff + pi, pktOff + 188));
    for (let i = 0; i < add; i++) data[pktOff + 5 + afLen + i] = 0xFF;
    data[pktOff + 4] = newAfLen;
    const newPl = oldPayloadLen - add;
    for (let i = 0; i < newPl; i++) data[pktOff + 5 + newAfLen + i] = old[i];
    if (newPl === 0) data[pktOff + 3] = (data[pktOff + 3] & 0xCF) | 0x20;
    else data[pktOff + 3] = (data[pktOff + 3] & 0xCF) | 0x30;
    return add;
  }
  return 0;
}

function decryptTsInplace(data, vpid) {
  if (!data || data.length < 188) return 0;
  let pes = [];
  let spans = [];
  let nalCount = 0;

  const flush = () => {
    if (pes.length === 0) return;
    const pesArr = Buffer.from(pes);
    let baseSkip = 0;
    if (pesArr.length >= 9 && pesArr[0] === 0 && pesArr[1] === 0 && pesArr[2] === 1) {
      baseSkip = 9 + pesArr[8];
    }
    if (baseSkip > pesArr.length) { pes = []; spans = []; return; }
    const pesHdr = Buffer.from(pesArr.slice(0, baseSkip));
    const es = Buffer.from(pesArr.slice(baseSkip));

    const starts = [];
    let i = 0;
    while (i + 3 < es.length) {
      if (i + 4 <= es.length && es[i] === 0 && es[i + 1] === 0 && es[i + 2] === 0 && es[i + 3] === 1) {
        starts.push([i, 4]); i += 4;
      } else if (es[i] === 0 && es[i + 1] === 0 && es[i + 2] === 1) {
        starts.push([i, 3]); i += 3;
      } else i++;
    }

    const newEs = [];
    let cursor = 0;
    for (let idx = 0; idx < starts.length; idx++) {
      const pos = starts[idx][0], sc = starts[idx][1];
      const end = (idx + 1 < starts.length) ? starts[idx + 1][0] : es.length;
      for (let j = cursor; j < pos; j++) newEs.push(es[j]);
      for (let j = pos; j < pos + sc; j++) newEs.push(es[j]);
      if (pos + sc >= end) { cursor = end; continue; }
      const nalLen = end - (pos + sc);
      const nal = Buffer.from(es.slice(pos + sc, end));
      const nlen = onNal(nal, nalLen);
      nalCount++;
      for (let j = 0; j < nlen; j++) newEs.push(nal[j]);
      cursor = end;
    }
    for (let j = cursor; j < es.length; j++) newEs.push(es[j]);

    const newEsArr = Buffer.from(newEs);
    const newPes = Buffer.concat([pesHdr, newEsArr]);
    if (pesHdr.length >= 6 && pesHdr[0] === 0 && pesHdr[1] === 0 && pesHdr[2] === 1) {
      const oldLen = (pesHdr[4] << 8) | pesHdr[5];
      if (oldLen > 0) {
        const newLen = newPes.length - 6;
        if (newLen > 0 && newLen <= 0xFFFF) {
          newPes[4] = (newLen >> 8) & 0xFF;
          newPes[5] = newLen & 0xFF;
        }
      }
    }

    let capacity = 0;
    for (const sp of spans) capacity += sp.pl;
    if (capacity > newPes.length) {
      let remaining = capacity - newPes.length;
      for (let k = spans.length - 1; k >= 0 && remaining > 0; k--) {
        const got = expandAfSteal(data, data.length, spans[k].pktOff, remaining);
        remaining -= got;
      }
      const ns = [];
      for (const sp of spans) {
        const afc = (data[sp.pktOff + 3] & 0x30) >> 4;
        if (afc === 0 || afc === 2) continue;
        const pi = afc === 1 ? 4 : (5 + data[sp.pktOff + 4]);
        if (pi >= 188) continue;
        ns.push({ pktOff: sp.pktOff, pi, pl: 188 - pi });
      }
      spans = ns;
    }

    let off = 0;
    for (const sp of spans) {
      const { pktOff, pi, pl } = sp;
      let chunk = off < newPes.length ? newPes.length - off : 0;
      if (chunk > pl) chunk = pl;
      if (chunk > 0) {
        for (let j = 0; j < chunk; j++) data[pktOff + pi + j] = newPes[off + j];
      }
      if (chunk < pl) for (let j = pktOff + pi + chunk; j < pktOff + pi + pl; j++) data[j] = 0xFF;
      off += pl;
    }
    pes = []; spans = [];
  };

  const len = data.length;
  for (let off = 0; off + 188 <= len; off += 188) {
    if (data[off] !== 0x47) continue;
    const pid = ((data[off + 1] & 0x1F) << 8) | data[off + 2];
    if (pid !== vpid) continue;
    const pusi = (data[off + 1] & 0x40) !== 0;
    const afc = (data[off + 3] & 0x30) >> 4;
    if (afc === 0 || afc === 2) continue;
    const pi = afc === 1 ? 4 : (5 + data[off + 4]);
    if (pi >= 188) continue;
    const payloadLen = 188 - pi;
    if (pusi) flush();
    for (let j = 0; j < payloadLen; j++) pes.push(data[off + pi + j]);
    spans.push({ pktOff: off, pi, pl: payloadLen });
  }
  flush();
  return nalCount;
}

/* ==========================================================================
 * IDR stride 盲试（非 m=3 时用「方向性+能量」判据，ffmpeg 解码反馈）
 * ==========================================================================
 * round4/5 结论：type5(IDR) stride 约 75% 可由 key[0]&3==3 闭式算出；
 * 其余 25%（m=0/1/2）无闭式，BASE 默认(160/192/224)命中率低（如 m=2 真值 135）。
 * 判据（round6 修正）：hf（拉普拉斯高频均值）不可靠——条纹花屏的高频能量
 *   反而远高于清晰画面（花屏 hf≈60 而清晰 hf≈16），会把最花的噪声当选。
 *   改用「方向性」：正确 stride 解出自然画面，水平/垂直梯度均衡（gx≈gy，
 *   ratio≈1）且能量大；条纹花屏强烈各向异性（ratio>>1，竖直条纹 gx>>gy）；
 *   黑屏则能量≈0。score = energy / (1 + |ratio-1|*3)，区分度极干净。
 * 用 ffmpeg 子进程解码 + scale 到 128x72 灰度，128~256 共 129 候选、并发 16。
 * ========================================================================== */

function annexb(n) {
  return Buffer.concat([Buffer.from([0, 0, 0, 1]), n]);
}

function ffmpegDecodeGray(h264Buf) {
  return new Promise((resolve) => {
    let p;
    try {
      p = spawn("ffmpeg", ["-v", "error", "-f", "h264", "-i", "pipe:0",
        "-frames:v", "1", "-vf", "scale=128:72", "-f", "rawvideo", "-pix_fmt", "gray", "pipe:1"]);
    } catch (e) { return resolve({ gray: null, err: "no-ffmpeg" }); }
    const chunks = [];
    let err = "";
    p.stdout.on("data", (c) => chunks.push(c));
    p.stderr.on("data", (c) => { err += c.toString(); });
    const kill = setTimeout(() => { try { p.kill("SIGKILL"); } catch (e) {} }, 8000);
    p.on("close", () => { clearTimeout(kill); resolve({ gray: Buffer.concat(chunks), err }); });
    p.on("error", () => { clearTimeout(kill); resolve({ gray: null, err: "spawn-fail" }); });
    try { p.stdin.write(h264Buf); p.stdin.end(); } catch (e) { resolve({ gray: null, err: "stdin-fail" }); }
  });
}

function gxgyScore(gray, w, h) {
  if (!gray || gray.length < w * h) return -1;
  let gx = 0, gy = 0, n = 0;
  for (let y = 0; y < h; y++) {
    const row = y * w;
    for (let x = 0; x < w - 1; x++) { gx += Math.abs(gray[row + x + 1] - gray[row + x]); n++; }
  }
  for (let y = 0; y < h - 1; y++) {
    const r = y * w, r2 = (y + 1) * w;
    for (let x = 0; x < w; x++) gy += Math.abs(gray[r2 + x] - gray[r + x]);
  }
  gx /= n; gy /= n;
  const ratio = Math.max(gx, gy) / Math.min(gx, gy);
  const energy = gx + gy;
  // 正确 stride：自然画面各向同性(ratio≈1)且能量大；条纹花屏 ratio>>1；黑屏 energy≈0
  return energy / (1 + Math.abs(ratio - 1) * 3);
}

async function blindIdrStride(sps, pps, idr) {
  const W = 128, H = 72;
  const cands = [];
  for (let S = 128; S <= 256; S++) cands.push(S);
  let best = { S: 224, score: -1 };
  const CONC = 16;
  for (let i = 0; i < cands.length; i += CONC) {
    const batch = cands.slice(i, i + CONC);
    const results = await Promise.all(batch.map((S) => {
      const c = Buffer.from(idr);
      const nl = decryptType5Live(c, c.length, S);
      const h264 = Buffer.concat([annexb(sps), annexb(pps), annexb(c.slice(0, nl))]);
      return ffmpegDecodeGray(h264).then(({ gray, err }) => {
        const score = (err && err.indexOf("error") >= 0) ? -1 : gxgyScore(gray, W, H);
        return { S, score };
      });
    }));
    for (const r of results) if (r.score > best.score) best = r;
  }
  return best.score > 0 ? best.S : 224;
}

/* 从 TS 提取视频 NAL（只读，不解密），返回 sps/pps/idr 数组 */
function extractNals(data, vpid) {
  const nals = [];
  let pes = [];
  const flush = () => {
    if (pes.length === 0) return;
    const pesArr = Buffer.from(pes);
    let baseSkip = 0;
    if (pesArr.length >= 9 && pesArr[0] === 0 && pesArr[1] === 0 && pesArr[2] === 1) baseSkip = 9 + pesArr[8];
    if (baseSkip > pesArr.length) { pes = []; return; }
    const es = pesArr.slice(baseSkip);
    let i = 0;
    while (i + 3 < es.length) {
      let sc = 0;
      if (i + 4 <= es.length && es[i] === 0 && es[i + 1] === 0 && es[i + 2] === 0 && es[i + 3] === 1) sc = 4;
      else if (es[i] === 0 && es[i + 1] === 0 && es[i + 2] === 1) sc = 3;
      if (sc === 0) { i++; continue; }
      let j = i + sc, next = -1;
      while (j + 2 < es.length) {
        if (es[j] === 0 && es[j + 1] === 0 && es[j + 2] === 1) { next = j; break; }
        if (j + 3 < es.length && es[j] === 0 && es[j + 1] === 0 && es[j + 2] === 0 && es[j + 3] === 1) { next = j; break; }
        j++;
      }
      const end = next >= 0 ? next : es.length;
      nals.push(Buffer.from(es.slice(i + sc, end)));
      i = end;
    }
    pes = [];
  };
  const len = data.length;
  for (let off = 0; off + 188 <= len; off += 188) {
    if (data[off] !== 0x47) continue;
    const pid = ((data[off + 1] & 0x1F) << 8) | data[off + 2];
    if (pid !== vpid) continue;
    const pusi = (data[off + 1] & 0x40) !== 0;
    const afc = (data[off + 3] & 0x30) >> 4;
    if (afc === 0 || afc === 2) continue;
    const pi = afc === 1 ? 4 : (5 + data[off + 4]);
    if (pi >= 188) continue;
    const payloadLen = 188 - pi;
    if (pusi) flush();
    for (let j = 0; j < payloadLen; j++) pes.push(data[off + pi + j]);
  }
  flush();
  const sps = [], pps = [], idrs = [];
  for (const n of nals) {
    const t = n[0] & 0x1F;
    if (t === 7) sps.push(n);
    else if (t === 8) pps.push(n);
    else if (t === 5) idrs.push(n);
  }
  return { sps, pps, idrs };
}

/* 预扫描分片：对非 m=3 的 IDR 盲试 stride 并写入缓存。返回盲试解决的 IDR 数。 */
async function prescanIdrStrides(data, vpid) {
  if (typeof vpid !== "number" || vpid <= 0) return 0;
  const { sps, pps, idrs } = extractNals(data, vpid);
  if (sps.length === 0 || pps.length === 0 || idrs.length === 0) return 0;
  let solved = 0;
  for (const idr of idrs) {
    if (idr.length < 9) continue;
    const m = idr[5] & 3;
    if (m === 3) continue; // 闭式，无需盲试
    const keyHex = idrKeyHex(idr, idr.length);
    if (!keyHex || idrStrideCache.has(keyHex)) continue;
    const S = await blindIdrStride(sps[0], pps[0], idr);
    if (S >= 8) { idrStrideCache.set(keyHex, S); solved++; }
  }
  return solved;
}

function detectVideoPid(d) {
  try {
    let patOff = -1;
    for (let off = 0; off + 188 <= d.length; off += 188) {
      if (d[off] === 0x47) {
        const pid = ((d[off + 1] & 0x1F) << 8) | d[off + 2];
        if (pid === 0) { patOff = off; break; }
      }
    }
    if (patOff < 0) return 0x100;
    let off = 4;
    let afc = (d[patOff + 3] & 0x30) >> 4;
    if (afc === 2 || afc === 3) off += 1 + d[patOff + 4];
    let t = patOff + off;
    t += 1 + d[t];
    const pmtPid = ((d[t + 10] & 0x1F) << 8) | d[t + 11];
    let pmtOff = -1;
    for (let o = 0; o + 188 <= d.length; o += 188) {
      if (d[o] === 0x47) {
        const pid = ((d[o + 1] & 0x1F) << 8) | d[o + 2];
        if (pid === pmtPid) { pmtOff = o; break; }
      }
    }
    if (pmtOff < 0) return 0x100;
    off = 4;
    afc = (d[pmtOff + 3] & 0x30) >> 4;
    if (afc === 2 || afc === 3) off += 1 + d[pmtOff + 4];
    t = pmtOff + off;
    t += 1 + d[t];
    const secLen = ((d[t + 1] & 0x0F) << 8) | d[t + 2];
    const piLen = ((d[t + 10] & 0x0F) << 8) | d[t + 11];
    let k = 12 + piLen;
    while (k < secLen + 3 && k + 5 < 188) {
      const stype = d[t + k];
      const ep = ((d[t + k + 1] & 0x1F) << 8) | d[t + k + 2];
      const esLen = ((d[t + k + 3] & 0x0F) << 8) | d[t + k + 4];
      if (stype === 0x1B) return ep;
      k += 5 + esLen;
    }
  } catch (e) { return 0x100; }
  return 0x100;
}

/* ---- TS 时间戳平移（H5e.retimestampTs）---- */

const TS_PTS_MASK = 0x1FFFFFFFF;

function tsRead33(b, o) {
  return (((b[o] >> 1) & 0x07) << 30)
    | ((b[o + 1] & 0xFF) << 22)
    | (((b[o + 2] >> 1) & 0x7F) << 15)
    | ((b[o + 3] & 0xFF) << 7)
    | ((b[o + 4] >> 1) & 0x7F);
}
function tsWrite33(b, o, v, prefix) {
  v &= TS_PTS_MASK;
  b[o] = (prefix << 4) | (((v >> 30) & 0x07) << 1) | 1;
  b[o + 1] = v >> 22;
  b[o + 2] = (((v >> 15) & 0x7F) << 1) | 1;
  b[o + 3] = v >> 7;
  b[o + 4] = ((v & 0x7F) << 1) | 1;
}
function tsReadPcr(b, o) {
  return ((b[o] & 0xFF) << 25)
    | ((b[o + 1] & 0xFF) << 17)
    | ((b[o + 2] & 0xFF) << 9)
    | ((b[o + 3] & 0xFF) << 1)
    | ((b[o + 4] >> 7) & 1);
}
function tsWritePcr(b, o, v) {
  v &= TS_PTS_MASK;
  const extMsb = b[o + 4] & 1;
  b[o] = v >> 25;
  b[o + 1] = v >> 17;
  b[o + 2] = v >> 9;
  b[o + 3] = v >> 1;
  b[o + 4] = ((v & 1) << 7) | 0x7E | extMsb;
}

function retimestampTs(ts, baseHolder) {
  if (!ts || ts.length < 188) return;
  if (baseHolder[0] < 0) {
    let min = Number.MAX_SAFE_INTEGER;
    for (let o = 0; o + 188 <= ts.length; o += 188) {
      if (ts[o] !== 0x47) continue;
      const afc = (ts[o + 3] & 0x30) >> 4;
      if ((afc & 1) === 0) continue;
      let p = o + 4;
      if (afc & 2) {
        if (p >= o + 188) continue;
        p += 1 + ts[p];
      }
      if (p + 14 > o + 188) continue;
      if (ts[p] !== 0 || ts[p + 1] !== 0 || ts[p + 2] !== 1) continue;
      const f = ts[p + 7] >> 6;
      if (f === 2 || f === 3) {
        const v = tsRead33(ts, p + 9);
        if (v < min) min = v;
      }
    }
    if (min === Number.MAX_SAFE_INTEGER || min > (1 << 33)) return;
    let base = min - 2 * 90000;
    if (base < 0) base = 0;
    baseHolder[0] = base;
  }

  const base = baseHolder[0];
  for (let o = 0; o + 188 <= ts.length; o += 188) {
    if (ts[o] !== 0x47) continue;
    const afc = (ts[o + 3] & 0x30) >> 4;
    let p = o + 4;
    if (afc & 2) {
      if (p >= o + 188) continue;
      const afLen = ts[p];
      if (p + 1 + afLen > o + 188) continue;
      if (afLen >= 7 && (ts[p + 1] & 0x10) !== 0) {
        const pcr = tsReadPcr(ts, p + 2);
        tsWritePcr(ts, p + 2, (pcr - base) & TS_PTS_MASK);
      }
      p += 1 + afLen;
    }
    if ((afc & 1) === 0) continue;
    if (p + 9 > o + 188) continue;
    if (ts[p] !== 0 || ts[p + 1] !== 0 || ts[p + 2] !== 1) continue;
    const f = ts[p + 7] >> 6;
    if (f === 2 && p + 14 <= o + 188) {
      const pts = tsRead33(ts, p + 9);
      tsWrite33(ts, p + 9, (pts - base) & TS_PTS_MASK, 0x2);
    } else if (f === 3 && p + 19 <= o + 188) {
      const pts = tsRead33(ts, p + 9);
      const dts = tsRead33(ts, p + 14);
      tsWrite33(ts, p + 9, (pts - base) & TS_PTS_MASK, 0x3);
      tsWrite33(ts, p + 14, (dts - base) & TS_PTS_MASK, 0x1);
    }
  }
}

/* ==========================================================================
 * 分片取法矩阵（LiveProxy.POLICIES，用于 403 换皮重试）
 * ========================================================================== */
const POLICIES = [
  ["默认", ""],
  ["Referer=v.qq.com", "https://v.qq.com/"],
  ["PC-UA", ""],
  ["noq", ""],
  ["Referer=tv.cctv", "https://tv.cctv.com/"],
  ["Referer=live.cctv.cn", "https://live.cctv.cn/"],
  ["noq+Referer=空", "-"],
  ["http", "https://v.qq.com/"],
  ["nosvrtime", ""],
  ["from=web", ""],
  ["noq+PC-UA", ""],
];

function stripQuery(u) { const q = u.indexOf("?"); return q > 0 ? u.substring(0, q) : u; }
function dropParam(u, key) {
  const q = u.indexOf("?");
  if (q < 0) return u;
  const base = u.substring(0, q), qs = u.substring(q + 1);
  let first = true, sb = base;
  for (const kv of qs.split("&")) {
    if (!kv) continue;
    const eq = kv.indexOf("=");
    const k = eq > 0 ? kv.substring(0, eq) : kv;
    if (k.toLowerCase() === key.toLowerCase()) continue;
    sb += (first ? "?" : "&") + kv;
    first = false;
  }
  return sb;
}
function setFrom(u, val) { return u.replace("from=player", "from=" + val); }

async function fetchSegment(segUrl, baseHdr, opts = {}) {
  let trace = [];
  for (let k = 0; k < POLICIES.length; k++) {
    const [name, ref] = POLICIES[k];
    let u = segUrl;
    if (name.includes("noq")) u = stripQuery(u);
    if (name.startsWith("nosvrtime")) u = dropParam(u, "svrtime");
    if (name.startsWith("from=web")) u = setFrom(u, "web");
    if (name.startsWith("http")) u = u.startsWith("https://") ? "http://" + u.substring(8) : u;

    const h = { ...baseHdr };
    if (name.includes("PC-UA")) h["User-Agent"] = UA_PC;
    if (ref.length) {
      if (ref === "-") delete h["Referer"];
      else h["Referer"] = ref;
      h["Accept"] = "*/*";
    }
    try {
      const b = await fetchBinary(u, h, opts);
      if (b && b.length >= 188) {
        if (k > 0) Logger.info(`分片取法 → ${name}（前序失败: ${trace.join(", ") || "无"}）`);
        return b;
      }
    } catch (e) {
      trace.push(`${name}:${e.code || e.constructor.name}`);
    }
  }
  Logger.warn(`分片全败(${POLICIES.length} 法) → ${trace.join(", ")}`);
  return null;
}

/* ==========================================================================
 * 自检（selftest）
 * ========================================================================== */
function selftest() {
  Logger.step("自检：TEA / cksum / 解密核心");
  let pass = 0, fail = 0;
  function expect(name, got, want) {
    const ok = got === want;
    if (ok) { pass++; Logger.ok(`${name} = ${want}`); }
    else { fail++; Logger.error(`${name} 期望 ${want}，实际 ${got}`); }
  }

  // cksum
  expect("cksum([])", cksum(Buffer.alloc(0)), 0);
  expect("cksum([1])", cksum(Buffer.from([1])), 1);
  expect("cksum([1,2])", cksum(Buffer.from([1, 2])), 133);

  // TEA 大端加密已知向量（与 bk.py 参考实现一致）
  {
    const key = Buffer.from("0123456789abcdef0123456789abcdef", "hex");
    const blk = Buffer.from("0000000000000000", "hex");
    const enc = teaEncryptBlock(blk, key);
    expect("teaEncrypt(0000000000000000)", enc.toString("hex"), "bcd1e83b3a45def9");
  }
  // TEA 小端解密已知向量（与 h5e.py 参考实现一致）
  {
    const key = Buffer.from("000102030405060708090a0b0c0d0e0f", "hex");
    const blk = Buffer.from("0123456789abcdef", "hex");
    const out = Buffer.alloc(8);
    teaDecryptBlock(out, 0, blk, 0, key);
    expect("teaDecrypt(0123456789abcdef)", out.toString("hex"), "15eb6c5e06f5aa7e");
  }

  // type1FlipMask 已知分支（b2=0x80：bit7→1<<0，1^(bit5)→1<<2，另 1<<9、1<<12）
  expect("type1FlipMask([01,a8,80])", type1FlipMask([0x01, 0xa8, 0x80]), 0x1205);

  Logger.raw("");
  if (fail === 0) Logger.ok(`自检通过（${pass} 项）`);
  else Logger.error(`自检未通过（${pass} 通过 / ${fail} 失败）`);
  return fail === 0;
}

/* ==========================================================================
 * 命令实现
 * ========================================================================== */

function printBkResult(channel, urls) {
  Logger.step(`BK 明文线路取流成功（${channel}）`);
  Logger.key("原始 stream URL（明文 m3u8，可直接 VLC 打开）", urls[0]);
  if (urls.length > 1) {
    Logger.key("备用线路", "");
    urls.slice(1).forEach(u => Logger.raw(`    ${u}`));
  }
  Logger.key("展开后的候选（换 CDN/http 用）", "");
  expandBk(urls).forEach(u => Logger.raw(`    ${u}`));
}

async function cmdBk(channel, opts) {
  const urls = await bkPlayurls(channel, opts);
  printBkResult(channel, urls);
  // 拉一次 playlist，验证可分片
  try {
    const body = await fetchText(urls[0], bkHeaders(), opts);
    const segs = parseSegments(urls[0], body);
    Logger.ok(`明文 playlist ${body.length} B，含 ${segs.length} 个分片`);
    if (segs.length) Logger.key("首个分片 URL", segs[0]);
  } catch (e) {
    Logger.warn(`拉 playlist 失败（URL 本身仍可能有效）: ${e.message}`);
  }
  return urls;
}

async function cmdH5e(channel, br, opts) {
  Logger.step(`H5E 线路取流（${channel}, BR=${br}）`);
  const master = await getMasterM3u8(channel, opts);
  Logger.key("原始 stream URL（加密主 m3u8）", master);
  const masterBody = await fetchText(master, { "User-Agent": UA, "Referer": "https://tv.cctv.com/" }, opts);
  const variant = selectVariant(master, masterBody, br);
  if (!variant) throw new Error("未找到可用码率变体");
  Logger.key("加密子播放列表 URL（分片加密，需 H5E 解密）", variant);
  const subBody = await fetchText(variant, { "User-Agent": UA, "Referer": "https://tv.cctv.com/" }, opts);
  const segs = parseSegments(variant, subBody);
  Logger.ok(`子播放列表 ${subBody.length} B，含 ${segs.length} 个分片`);
  if (segs.length) Logger.key("首个加密分片 URL", segs[0]);
  return { master, variant, segs };
}

function startProxy(port) {
  const server = http.createServer(async (req, res) => {
    const u = new URL(req.url, "http://127.0.0.1");
    const path = u.pathname;
    const opts = { timeout: 20000 };

    if (path === "/health") {
      res.writeHead(200, { "Content-Type": "text/plain" });
      res.end("ok"); return;
    }
    if (path === "/bk.ts") {
      const ch = u.searchParams.get("ch");
      if (!ch) { res.writeHead(400); res.end("missing ch"); return; }
      await streamBk(res, ch, opts);
      return;
    }
    if (path === "/live.ts") {
      const ch = u.searchParams.get("ch");
      const br = u.searchParams.get("br") || "td";
      if (!ch) { res.writeHead(400); res.end("missing ch"); return; }
      await streamH5e(res, ch, br, opts);
      return;
    }
    res.writeHead(404, { "Content-Type": "text/plain" });
    res.end("not found");
  });

  return new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(port, "127.0.0.1", () => resolve(server));
  });
}

async function streamBk(res, ch, opts) {
  res.writeHead(200, {
    "Content-Type": "video/mp2t",
    "Cache-Control": "no-store, no-cache",
    "Access-Control-Allow-Origin": "*",
  });
  let subUrl = null;
  try {
    const urls = await bkPlayurls(ch, opts);
    subUrl = expandBk(urls)[0];
    Logger.ok(`[代理] BK 线路 ${ch}: ${subUrl}`);
  } catch (e) {
    Logger.error(`[代理] BK 取流失败: ${e.message}`);
    res.end(); return;
  }

  let lastSeq = -1;
  const tsBase = [-1];
  let stopped = false;
  res.on("close", () => { stopped = true; });
  let segsPushed = 0;

  while (!stopped) {
    try {
      const body = await fetchText(subUrl, bkHeaders(), opts);
      const segs = parseSegments(subUrl, body);
      let sent = false;
      for (const segUrl of segs) {
        if (stopped) break;
        const seq = segSequence(segUrl);
        if (seq < 0) continue;
        if (lastSeq >= 0 && seq <= lastSeq) continue;
        const enc = await fetchSegment(segUrl, bkHeaders(), opts);
        if (!enc || enc.length < 188) continue;
        if (CFG.retimestamp) retimestampTs(enc, tsBase);
        res.write(enc);
        lastSeq = seq;
        sent = true;
        if (++segsPushed === 1) Logger.ok(`[代理] 首片已推送 ${enc.length} B`);
        else if (segsPushed % 20 === 0) Logger.info(`[代理] 已推 ${segsPushed} 片`);
      }
      if (!sent) await sleep(1500);
    } catch (e) {
      if (stopped) break;
      Logger.warn(`[代理] ${e.message}`);
      await sleep(1500);
    }
  }
  res.end();
}

async function streamH5e(res, ch, br, opts) {
  res.writeHead(200, {
    "Content-Type": "video/mp2t",
    "Cache-Control": "no-store, no-cache",
    "Access-Control-Allow-Origin": "*",
  });
  let variant = null;
  try {
    const master = await getMasterM3u8(ch, opts);
    const masterBody = await fetchText(master, { "User-Agent": UA, "Referer": "https://tv.cctv.com/" }, opts);
    variant = selectVariant(master, masterBody, br);
    if (!variant) throw new Error("未找到码率变体");
    Logger.ok(`[代理] H5E 线路 ${ch} (${br}): ${variant}`);
  } catch (e) {
    Logger.error(`[代理] H5E 取流失败: ${e.message}`);
    res.end(); return;
  }

  let lastSeq = -1;
  const tsBase = [-1];
  let pidHint = null;
  let stopped = false;
  res.on("close", () => { stopped = true; });
  let segsPushed = 0, nals = 0;

  while (!stopped) {
    try {
      const body = await fetchText(variant, { "User-Agent": UA, "Referer": "https://tv.cctv.com/" }, opts);
      const segs = parseSegments(variant, body);
      let sent = false;
      for (const segUrl of segs) {
        if (stopped) break;
        const seq = segSequence(segUrl);
        if (seq < 0) continue;
        if (lastSeq >= 0 && seq <= lastSeq) continue;
        const enc = await fetchBinary(segUrl, { "User-Agent": UA, "Referer": "https://tv.cctv.com/" }, opts);
        if (!enc || enc.length < 188) continue;
        if (CFG.saveSegs) {
          try {
            if (!fs.existsSync(CFG.saveSegs)) fs.mkdirSync(CFG.saveSegs, { recursive: true });
            fs.writeFileSync(path.join(CFG.saveSegs, `${seq}.ts`), enc);
          } catch (e) {}
        }
        let pid;
        if (pidHint === null) {
          pid = detectVideoPid(enc);
          pid = pid > 0 ? pid : 0x100;
          pidHint = pid;
          Logger.info(`[代理] 视频 PID = 0x${pid.toString(16)}`);
        } else pid = pidHint;
        const solved = await prescanIdrStrides(enc, pid);
        if (solved > 0) Logger.info(`[代理] 盲试解决 ${solved} 个 IDR stride（非 m=3）`);
        nals += decryptTsInplace(enc, pid);
        if (CFG.retimestamp) retimestampTs(enc, tsBase);
        res.write(enc);
        lastSeq = seq;
        sent = true;
        if (++segsPushed === 1) Logger.ok(`[代理] 首片已解密推送 ${enc.length} B，NAL=${nals}`);
        else if (segsPushed % 20 === 0) Logger.info(`[代理] 已推 ${segsPushed} 片 / ${nals} NAL`);
      }
      if (!sent) await sleep(1500);
    } catch (e) {
      if (stopped) break;
      Logger.warn(`[代理] ${e.message}`);
      await sleep(1500);
    }
  }
  res.end();
}

/* ==========================================================================
 * 主入口 / 参数解析
 * ========================================================================== */

function usage() {
  console.log(`用法：node verify-h5e.js <命令> [参数] [开关]

命令：
  list                 列出全部频道（BK / VDN 各自支持范围）
  bk <频道>            取 BK 明文线路，打印原始 m3u8 URL（可直接 VLC 播）
  h5e <频道> [br]      取 H5E 加密线路，打印加密 m3u8 URL（td/ud/hd/md，默认 td=720p）
  proxy <频道> [br] [端口]  起本地解密代理，持续输出解密后 TS 流
  full <频道> [br] [端口]   全流程：BK + H5E + 代理，汇总所有 URL 并挂起
  decrypt <输入.ts> [输出.ts]  解密本地 TS 文件（逐字节比对用，不做时间戳平移）
  selftest             自检 TEA/解密核心（与参考向量比对）

开关（可放任意位置）：
  -v, --verbose        打印完整响应体
  -q, --quiet          只打印 URL 汇总
  --family <4|6|0>     DNS 协议族（复现 IPv4/IPv6 集群差异，默认 0=自动）
  --no-retimestamp     关闭时间戳平移
  --no-color           关闭彩色输出

示例：
  node verify-h5e.js full cctv5
  node verify-h5e.js bk cctv13 -v
  node verify-h5e.js proxy cctv6 hd 8899
  node verify-h5e.js h5e cctv5 --family 4`);
}

function parseArgs(argv) {
  const args = [];
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "-v" || a === "--verbose") CFG.verbose = true;
    else if (a === "-q" || a === "--quiet") CFG.quiet = true;
    else if (a === "--no-color") CFG.color = false;
    else if (a === "--no-retimestamp") CFG.retimestamp = false;
    else if (a === "--save-segs") { CFG.saveSegs = argv[++i]; }
    else if (a === "--debug-stride") CFG.debugStride = true;
    else if (a === "--family") { CFG.family = parseInt(argv[++i], 10) || 0; }
    else args.push(a);
  }
  return args;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  const cmd = args[0] || "full";

  if (cmd === "list") {
    console.log(c(COLORS.bold, "BK 明文通道频道（1080p）："));
    console.log("  " + Object.keys(BK_CHANNELS).join("  "));
    console.log(c(COLORS.bold, "\nVDN / H5E 加密通道频道："));
    console.log("  " + Object.keys(VDN_CHANNELS).join("  "));
    return;
  }
  if (cmd === "selftest") { selftest(); return; }
  if (cmd === "-h" || cmd === "--help" || cmd === "help") { usage(); return; }

  // 解密本地 TS 文件（用于与其它实现逐字节比对，不做时间戳平移）
  if (cmd === "decrypt") {
    const inp = args[1];
    if (!inp || !fs.existsSync(inp)) { Logger.error("用法: node verify-h5e.js decrypt <输入.ts> [输出.ts]"); return; }
    const outp = args[2] || inp.replace(/\.ts$/i, "") + ".dec.ts";
    const buf = fs.readFileSync(inp);
    const pid = detectVideoPid(buf);
    const p = pid > 0 ? pid : 0x100;
    const solved = await prescanIdrStrides(buf, p);
    if (solved > 0) Logger.info(`盲试解决 ${solved} 个 IDR stride（非 m=3）`);
    const n = decryptTsInplace(buf, p);
    fs.writeFileSync(outp, buf);
    Logger.ok(`解密完成: ${inp} -> ${outp}`);
    Logger.key("视频 PID", "0x" + p.toString(16));
    Logger.key("处理 NAL 数", String(n));
    Logger.key("输出大小", buf.length + " B");
    Logger.info("注意：本命令为纯解密（不做时间戳平移），便于与参考实现逐字节比对；");
    Logger.info("      代理 /live.ts 输出则默认含时间戳平移（与 APK 一致）。");
    return;
  }

  const channel = args[1] || "cctv5";
  const br = (cmd === "bk" || cmd === "list") ? null : (args[2] || "td");

  if (cmd === "bk") {
    if (!BK_CHANNELS[channel]) { Logger.error(`频道 ${channel} 不在 BK 表里`); return; }
    await cmdBk(channel, { timeout: 8000, family: CFG.family });
    return;
  }

  if (cmd === "h5e") {
    if (!VDN_CHANNELS[channel]) { Logger.error(`频道 ${channel} 不在 VDN 表里`); return; }
    await cmdH5e(channel, br, { timeout: 15000, family: CFG.family });
    return;
  }

  if (cmd === "proxy" || cmd === "full") {
    if (cmd === "proxy" && !VDN_CHANNELS[channel]) {
      Logger.error(`频道 ${channel} 不在 VDN 表里（proxy 走 H5E 线路）`);
      return;
    }
    const portArg = cmd === "full" ? args[3] : args[3];
    let port = parseInt(portArg, 10) || 8899;

    // full：先取 BK + H5E 原始 URL
    if (cmd === "full") {
      if (BK_CHANNELS[channel]) {
        try { await cmdBk(channel, { timeout: 8000, family: CFG.family }); }
        catch (e) { Logger.error(`BK 取流失败: ${e.message}`); }
      } else {
        Logger.warn(`${channel} 不在 BK 表，跳过 BK 线路`);
      }
      if (VDN_CHANNELS[channel]) {
        try { await cmdH5e(channel, br, { timeout: 15000, family: CFG.family }); }
        catch (e) { Logger.error(`H5E 取流失败: ${e.message}`); }
      } else {
        Logger.warn(`${channel} 不在 VDN 表，跳过 H5E 线路`);
      }
    }

    // 起代理
    let server;
    for (let attempt = 0; attempt < 10; attempt++) {
      try {
        server = await startProxy(port);
        break;
      } catch (e) {
        if (e.code === "EADDRINUSE") { port++; continue; }
        throw e;
      }
    }
    if (!server) { Logger.error("无法绑定端口"); return; }

    Logger.step("本地解密代理已启动");
    Logger.key("解密后 stream URL（H5E 加密线路，VLC/浏览器直接打开）",
      `http://127.0.0.1:${port}/live.ts?ch=${channel}&br=${br}`);
    if (BK_CHANNELS[channel]) {
      Logger.key("BK 明文 stream URL（无需解密）",
        `http://127.0.0.1:${port}/bk.ts?ch=${channel}`);
    }
    Logger.key("健康检查", `http://127.0.0.1:${port}/health`);
    Logger.raw("");
    Logger.info("测试命令（另开终端）：");
    Logger.raw(c(COLORS.cyan, `    vlc "http://127.0.0.1:${port}/live.ts?ch=${channel}&br=${br}"`));
    Logger.raw(c(COLORS.cyan, `    ffplay "http://127.0.0.1:${port}/live.ts?ch=${channel}&br=${br}"`));
    Logger.raw(c(COLORS.cyan, `    浏览器打开: http://127.0.0.1:${port}/live.ts?ch=${channel}&br=${br}`));
    Logger.info("按 Ctrl+C 停止代理");
    return; // 保持事件循环运行（server 存活）
  }

  usage();
}

main().catch(e => {
  Logger.error(e && e.stack ? e.stack : String(e));
  process.exit(1);
});
