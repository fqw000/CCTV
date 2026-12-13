# 09 · TV 端 APK 开发笔记

> 本文是「PC 端解密研究」与「TV 端播放器」之间的衔接说明。
> TV 端自身的完整文档在 [`app-tv/docs/`](../app-tv/docs/)，不在此重复。

---

## 一、两个项目的分工

| 项目 | 解决的问题 | 产物 |
|---|---|---|
| `src/decrypt/`（C++ 内核） | 把**加密分片**变成**明文 TS** | `live_decrypt_cli`、`cctv_h5e_decrypt_live.hpp` |
| `src/fetch/`（Python） | 拿到 playurl / EPG / 回放地址 | `cctv_live.py`、`bk.py`、`cctv_epg.py` |
| **`app-tv/`（Java + Android）** | 在**电视上连续播放** 52 路直播 | `cctv-live.apk`（93 KB） |

关键在于：**能解密 ≠ 能播放**。TV 端踩的是另一套坑：

- 分片之间 PTS 不连续 → 播放器报 `dts gap` 并丢流，必须重写时间戳
- `setVideoURI` 每次都会重建播放器 → 首片等待超过 14 秒就 `what=100`
- CDN 对**家庭宽带**的来源有额外限制 → 机房能通、真机 403
- Android 6.0.1（API 23）的 IPv6 处理与桌面端不同 → 同一张票两端结果相反

这些在 TV 端文档里有完整记录。

---

## 二、为什么 TV 端主要走 BK 明文通道

`src/fetch/bk.py` 发现的 BK 通道（`bkliveinfo` + cKey 签名）**直接返回 1080P 明文 HLS**，
不需要解密。所以 TV 端的线路优先级是：

```
BK 明文（1080P，明文）  →  VDN 官网（720P，H5E 加密）  →  H5E 解密内核（第三重兜底）
```

H5E 解密内核（`app-tv/src/com/cctv/live/H5e.java`，665 行）是把 C++ 版本移植成纯 Java，
作为「BK 和 VDN 都不行」时的最后一道保险。

> **H5E 的已知短板**：`stride` 决策树是按旧样本拟合的，遇到新流会偶发花屏。
> 精确逆向（拿到官方 wasm 逐字节 diff）已降级为「BK 全线失效」时才启动的备选方案。

---

## 三、当前卡点（与 PC 端研究的关系）

V10.9 在真机上**一条流都拿不到**，但和 H5E 无关 —— 是**取票之后、分片之前**就被 CDN 拒了：

```
bkliveinfo 200（票正常）→ playlist 200（列表正常）→ 分片 403(403666)（回源被拒）
```

而同一网络下的 PC 用 `app-tv/tools/ysp_probe.py`（同样的签名、同样的票）是 **40/52 通过**。

差异只剩协议族：PC 走 IPv6，电视被 `Http.java` 限死在 IPv4。

**这意味着**：即使 C++ 解密内核已经完美，TV 端在拿到分片之前就断了，解密无从谈起。
所以当前优先级是**先把取流链路打通**（`app-tv/docs/HANDOVER.md` 第 9 节），而不是继续优化解密。

---

## 四、验证工具链（PC 端可直接用）

`app-tv/tools/ysp_probe.py` 是纯 Python（无依赖），把 TV 端的整条链路完整复刻了一遍：

```bash
python3 app-tv/tools/ysp_probe.py cctv1        # 单路：签名 → 取流 → playlist → 首片 → 解 SPS
python3 app-tv/tools/ysp_probe.py --all        # 52 路汇总
python3 app-tv/tools/ysp_probe.py --dns        # 三个 CDN × IPv4/IPv6 对照
python3 app-tv/tools/ysp_probe.py cctv1 --v4   # 强制 IPv4
python3 app-tv/tools/ysp_probe.py cctv1 --v6   # 强制 IPv6
```

它和 `src/fetch/bk.py` 的关系：签名算法同源，但 `ysp_probe.py` 走完了 playlist 和 TS 分片，
并会解 SPS 报出分辨率 —— 更接近 TV 端的真实路径。

---

## 五、文档索引

| 文件 | 内容 |
|---|---|
| [`app-tv/00-从这里开始.md`](../app-tv/00-从这里开始.md) | 三分钟上手 |
| [`app-tv/README.md`](../app-tv/README.md) | 架构、UI、播放链路、版本演进、52 路频道表、403 六轮排查 |
| [`app-tv/docs/HANDOVER.md`](../app-tv/docs/HANDOVER.md) | **交接手册**：环境、adb 连电视、构建、代码地图、调试工作流、18 条坑点、V10.10 方案 |
| [`app-tv/docs/COMBAT-LOG.md`](../app-tv/docs/COMBAT-LOG.md) | 403 排错全过程 + 决策树 |
| [`app-tv/docs/API.md`](../app-tv/docs/API.md) | 接口、cKey 签名结构、vkey 语义、CDN 集群识别、频道表 |
| [`app-tv/docs/logs/logcat-V10.9-1213.txt`](../app-tv/docs/logs/logcat-V10.9-1213.txt) | V10.9 真机全量日志（4528 行） |
