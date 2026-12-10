# 逆向分析与拟合工具

本目录收录从“确认加密性质”到“拟合 stride 内核”全过程中使用的分析脚本与中间数据，便于复核与继续开发。

## 目录

```
tools/
├── hooks/       浏览器 hook 脚本（页面/wasm/worker 抓取）
├── oracle/      wasm 密文→明文采集脚本与数据集
├── fit/         stride 拟合与内核生成脚本
├── playtest/    浏览器播放测试脚本
└── trim_lead_blocks.py  解密后自动裁剪开头花屏段（交付工具）
```

## hooks/

浏览器 playwright / puppeteer 注入脚本，用于 hook 官方播放器的 `CNTVModule`、wasm 导出、Worker 消息等：

- `hook_wasm.js` / `hook_wasm2.js`：hook wasm 实例与导出函数。
- `hook_call.js` / `hook_addr.js`：抓取调用参数与内存地址。
- `hook_decrypt.js` / `hook_diff.js` / `hook_pattern.js`：解密前后字节对比、模式分析。
- `hook_nalseq.js` / `hook_ts.js`：NAL 序列与 TS 包抓取。
- `capture.js` / `capture_mse.js`：抓包与 MSE 追加数据捕获。
- `probe_page.js` / `diag.js`：页面探测与诊断。

**关键发现**：hook 全局 `CNTVModule` 才拿到真实导出函数（标准 Worker `postMessage` hook 不到）；每个 NAL 解密前需两次 `_CNTV_UpdatePlayer`。

## oracle/

以官方 wasm 为 oracle 采集“密文→明文”对：

- `oracle_full.js`：批量对 NAL 调 `CNTV_jsdecLive8`，输出 before/after 字节。
- `oracle_inputs*.json`：输入 NAL 集（从直播 TS 的 PMT/PES 提取）。
- `oracle_pairs*.json`：密文→明文对（`oracle_pairs2_v2.json` 为修正时序后的有效集）。
- `wasm_calls*.json`：wasm 调用参数日志（150 次调用）。
- `wasm_decrypt*.js`：早期的 wasm 对拍实验脚本。

有效样本：type1 58 个、type5 22 个（有明确明文差异）。

## fit/

stride 拟合与内核生成：

- `analyze_ts.py`：TS/PMT/PES/NAL 解析（视频 PID、NAL 类型分布）。
- `fit_stride.py`：用已知 G/TEA 变换精确匹配 offset，推导 cell stride。
- `fit_live_profile.py`：训练决策树并导出 C++ 分类器 `live_stride_generated.inc`。
- `patch_live_header.py`：把直播 profile 写入内核头文件。

依赖：`numpy`、`scikit-learn`（仅拟合阶段需要；运行解密内核不需要）。

## playtest/

- `play_test2.js`：用 puppeteer-core + Chrome 加载 MP4，记录播放状态并截图。

依赖：`puppeteer-core`、本地 Chrome/Chromium、一个静态文件服务器。

## 说明

这些脚本是**研究过程记录**，部分依赖特定环境（浏览器版本、页面结构、wasm 导出名），可能需要适配才能在新环境运行。核心可运行成果（取流脚本、解密内核、CLI）在 `src/` 目录。

## trim_lead_blocks.py（交付工具）

解密后处理：自动检测并裁掉 TS 开头因缺参考帧导致的花屏段。纯标准库 + ffmpeg/ffprobe。

```bash
python3 trim_lead_blocks.py input.ts output.ts [--threshold 0.5] [--step 0.2]
```

原理：逐 0.2 秒抽帧，统计中性灰底像素占比（花屏段约 94%，清晰画面约 10%），找到首个低于阈值（默认 0.5）的清晰帧时间点并裁剪其前的花屏段。验证：对 `fresh_cctv1.ts` 自动检测到花屏段约 1.80s，裁剪后全程灰底稳定在 10.5%，播放画面全程清晰。详见 `docs/05-花屏根因确定与解决.md`。
