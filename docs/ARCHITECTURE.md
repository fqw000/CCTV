# 技术架构与算法细节

本文说明本项目解密内核的技术架构、H5E 算法细节以及直播 profile 与点播内核的差异。适合想深入理解或继续开发的读者。

## 1. 整体架构

```
                      ┌─────────────────────────────────────────┐
                      │            央视直播源 (TS/HLS)            │
                      └────────────────────┬────────────────────┘
                                           │
        ┌──────────────────────────────────┼──────────────────────────────────┐
        │ 取流链路                          │                                  │
        │ cctv_live.py                     │                                  │
        │  · 频道列表 (静态 HTML)            │                                  │
        │  · VDN 调度 API + auth-key 签名    │                                  │
        │  · master / backup / timeshift    │                                  │
        │  · 分片 URL (TS)                  │                                  │
        └──────────────────────────────────┼──────────────────────────────────┘
                                           │
        ┌──────────────────────────────────▼──────────────────────────────────┐
        │ 解密链路 (纯 C++)                                                    │
        │  cts_h5e_decrypt_live.hpp                                            │
        │  · TS demux → PAT/PMT → 视频 PID                                     │
        │  · PES 重建 → NAL 切分 (含 EPB 处理)                                 │
        │  · LiveSession: 无 type25 门控                                        │
        │      · type5: TEA-16, key@5, start=32, stride=live_type5_stride()     │
        │      · type1: G 变换, flip mask, start=32, stride=live_type1_stride() │
        │  · 回填 PES/adaptation field → 输出明文 TS                           │
        └──────────────────────────────────┼──────────────────────────────────┘
                                           │
                      ┌────────────────────▼────────────────────┐
                      │  明文 TS → ffmpeg / 浏览器播放验证         │
                      └─────────────────────────────────────────┘
```

## 2. H5E 加密原理

### 2.1 不是 HLS 标准加密

直播 m3u8 中没有 `#EXT-X-KEY` 标签，分片是标准 TS 容器。但直接播放会花屏，因为**视频 NAL 载荷被改写**。这是 ES 层加密（H5E），与容器无关。

### 2.2 NAL 就地改写

官方 wasm 导出的 `CNTV_jsdecLive8(addr2, addr, len, hostLen)` 对传入 NAL 缓冲区**就地改写**，返回值等于长度。对真实 NAL 逐字节比较：

| NAL 类型 | 长度 | 首个差异 | 差异字节数 | 特征 |
|---|---:|---:|---:|---|
| type 5 / IDR | 31805 | 32 | 1208 | 8 字节 TEA cell |
| type 1 / P slice | 26228 | 32 | 483 | 4 字节 G 变换 cell |
| type 1 / P slice | 5051 | 32 | 115 | 同上 |

关键观察：**前 32 字节保持不变**，从第 32 字节起按固定 cell 结构改写。

### 2.3 type5：TEA-16

type5（IDR）使用 classic TEA，16 轮，8 字节为一个加解密块：

- **密钥**：`key = nal[5:21]`（16 字节，4 个 32 位小端整数）。
- **起点**：RBSP 偏移 32（注意：点播 new-mode 是 64，直播是 32）。
- **步长**：由 `live_type5_stride()` 给出（8 字节 cell 的间距）。
- **验证**：用上述 key 对 `nal[32:40]` 做 TEA 解密，能精确复现 wasm 明文输出——这确认了算法与 key 位置。

TEA 解密核心（小端）：

```cpp
const uint32_t delta = 0x9E3779B9;
uint32_t sum = delta * 16;
for (int i = 0; i < 16; ++i) {
    v1 -= (((v0 << 4) + k2) ^ (v0 + sum) ^ ((v0 >> 5) + k3));
    v0 -= (((v1 << 4) + k0) ^ (v1 + sum) ^ ((v1 >> 5) + k1));
    sum -= delta;
}
```

### 2.4 type1：4 字节 G 变换

type1（P slice）使用 4 字节 cell 的 G 变换：

- **起点**：RBSP 偏移 32。
- **flip mask**：由 NAL 首部字节推导，与 `type1_flip_mask_from_header()` 一致（58 个样本中 55 个逐位吻合）。
- **步长**：由 `live_type1_stride()` 给出，动态变化（观测到 136/140/168/171/198/200/207/224 等）。
- **验证**：用 C++ `type1_G_flips` 逐块匹配 oracle 明文成功。

### 2.5 EPB 处理

H.264 为防竞争，在 `00 00 01` 前插入 0x03（Emulation Prevention Byte）。解密时必须按 **RBSP 索引**而非 ES 原始索引定位 cell，因此内核维护 EPB 映射表：加密的cell位置按 RBSP 计算，写回时映射回 ES 位置。`cctv_h5e_decrypt_live.hpp` 沿用了 CCTVVideoDownloader 的 EPB 处理逻辑。

## 3. 直播 profile vs 点播内核

`CCTVVideoDownloader` 的原始内核（`cctv_h5e_decrypt.hpp`）要点：

```cpp
if (ntype == 25) {
    shouldDecrypt = len >= 2 && nal[1] == 1;   // type25 使能门控
}
if ((ntype != 1 && ntype != 5) || !shouldDecrypt) return;
```

且 new-mode 的 stride 用闭合式 `BASE[le%6] | key[idx]`，BASE = `{160,192,224,256,288,320}`；classic 分支用 `start=32, stride=80, key@16`。

直播 wasm 实测与之的差异：

| 项 | 点播内核 | 直播实测 | 处理方式 |
|---|---|---|---|
| type25 门控 | 必须有 | **没有** | LiveSession 去掉门控 |
| 起点 | new-mode 64 / classic 32 | 32 | 统一 32 |
| type5 key | RBSP[5..10] | `nal[5:21]` | 沿用 key@5 |
| type5 stride | 160~320 基表 | 116~256 动态 | 拟合 `live_type5_stride()` |
| type1 stride | F1 公式 | 136~224 动态 | 拟合 `live_type1_stride()` |
| 视频 PID | 常写 0x100 | 样本为 0x100/0x101 | 自动从 PMT 探测 |

因此本项目**新增独立 live profile**（`LiveSession`），保留原 VOD `Session` 行为不变，避免破坏点播能力。

## 4. stride 拟合方法

点播 F5/F1 公式、多种 key 偏移与 BASE 表的组合都无法直接吻合直播 stride，因此采用数据驱动：

1. **精确推导 stride**：
   - type1：用已知 G 变换扫描匹配 offset，取相邻命中间距的众数；
   - type5：用已知 TEA + key@5 扫描匹配 offset，取间距众数。
2. **训练分类器**：用 NAL 首部字节作特征，训练决策树，导出为纯 C++ 函数：
   - `live_type1_stride(const uint8_t* nal)`
   - `live_type5_stride(const uint8_t* nal)`
3. **内联进内核**：生成 `live_stride_generated.inc`，被头文件内联，编译无外部依赖。

训练分布（部分）：

- type1 stride：224(25), 140(7), 168/198/171(各4), 200(2) …
- type5 stride：256(6), 219(3), 224(2), 以及 199/159/165/116/160/242/195/170/206/244/212 …

> 决策树是经验模型，在参与拟合样本上精确复现；跨时段/跨频道泛化有限。相关脚本见 `tools/fit/`。

## 5. 内核接口

`cctv_h5e_decrypt_live.hpp` 主要接口：

```cpp
namespace cctv_h5e {

// stride 分类器（由 live_stride_generated.inc 内联）
inline uint32_t live_type1_stride(const uint8_t* nal);
inline uint32_t live_type5_stride(const uint8_t* nal);

// 直播 type5 解密：key@5, start=32, EPB-aware
void decrypt_type5_live(const uint8_t* nal, size_t len, uint8_t* out);

// 直播会话：无 type25 门控，直接处理 type1/type5
class LiveSession { /* ... */ };

// 便捷入口
std::vector<uint8_t> decrypt_ts_live(const std::vector<uint8_t>& ts, int video_pid);
void decrypt_ts_live_inplace(std::vector<uint8_t>& ts, int video_pid);

// 原 VOD Session 保持不变
class Session { /* ... */ };

}  // namespace cctv_h5e
```

CLI 用法：

```bash
./live_decrypt_cli <input.ts> <output.ts> [--pid 0x100]
```

## 6. 证据与可复核性

本项目保留完整证据链：

- `tools/oracle/wasm_calls*.json`：wasm 调用参数日志（150 次调用）；
- `tools/oracle/oracle_pairs*.json`：密文→明文对（type1 58 / type5 22 有效样本）；
- `evidence/cctv_live_h5e_evidence.json`：关键抓取数据摘要；
- `evidence/playback_verification.json`：播放验证结构化数据；
- `docs/01-深挖报告.md`、`docs/02-纯C++解密进展.md`：结论与过程。

所有结论均可基于这些数据复核。
