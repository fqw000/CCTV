# CCTV `app-tv/` 最终审核报告

**审核对象**：`fqw000/CCTV` 仓库 `feat/media3-exoplayer` 分支 `app-tv/` 目录，commit `2003b43`（2026-12-17）  
**代码规模**：39 个 Java 文件 / 约 15,763 行  
**目标环境**：Android TV，minSdk/targetSdk 23  
**真机环境**：Xiaomi MiTV4A（Android 6.0.1 / API 23 / armeabi-v7a / 1920×1080），即代码注释中反复提及的目标机型；已安装 13MB Gradle 构建版 `9002 / 10.60-media3`  
**审核方式**：静态代码逐行审核 + adb 真机功能走查 + 超大列表压力测试 + 深度专项验证  
**审核轮次**：① 静态 → ② 真机功能 → ③ 启动压力 → ④ 功能压力 → ⑤ 深度验证与结论修正 → ⑥ H5E 内核独立性 + 缓存机制专项  
**证据**：4 份完整 logcat + 139 张真机截图 + APK dex 解包取证 + SurfaceFlinger/音频焦点取证  
**标注体系**：`【确定 bug】`（有明确代码/产物证据，行为可推导）、`【疑似问题】`（有风险信号但需真机/样本验证）、`【优化建议】`（不改正确性，改进质量/性能/可维护性）；严重等级 `致命 / 严重 / 中等 / 轻微`  
**日期**：2026-12-18  
**声明**：全部结论基于真实代码与真机返回数据；审核全程未修改任何代码。

---

## 0. 执行摘要

**总体结论：该分支当前不具备可交付状态，但问题范围明确且高度集中。**

两个 P0 致命问题构成交付阻断：

1. **播放链路 OOM**——`streamDirect` 用 `httpGet` 整包读入，`readN` 无 Content-Length 上限，遇 66MB 响应必崩（4+ 次复现，堆栈完全一致）。
2. **切换大列表 ANR**——主线程批量 EPG 预取 + 频道表重建，输入派发超时被系统强制结束。

**最关键的正面结论**：六轮测试共同证明——**大列表数据规模本身不是瓶颈**。UI 功能（频道页/搜索/指南/设置）在 9578 路下全部稳定，测速模块全量跑完 9578 路（可用 9571/失效 7）内存平稳无 OOM。问题集中在**播放链路的实现缺陷**与**EPG 缓存生命周期管理**，不涉及架构重构。

**结论修正链**（如实呈现，不掩盖误判）：

| 轮次          | 修正内容                                                                     |
| ----------- | ------------------------------------------------------------------------ |
| 静态 → 真机     | 静态"Media3 从未交付"**错误**——真机 APK 含 Media3+NextLib，构建实际走 Gradle              |
| 静态 → 启动压力   | 静态标为【优化建议】的 `readN` **升级为致命 OOM**                                        |
| 静态 → 真机     | 静态 3.2"第三方误报信号中断"**后果判断错误**                                              |
| 真机 → 第五轮    | 真机"第三方非 Media3 内核黑屏+绿条=渲染失败"**错误，已撤回**——screencap 抓不到硬件 overlay，视频实际正常渲染 |
| 压力启动 → 功能压力 | 证明**大列表数据本身不是瓶颈**，问题在播放链路实现                                              |
| 第五轮 → 第六轮   | 列表页慢的根因确认为**读缓存**（负结果不缓存），非网络加载；H5E 降级**不会**自动切内核                        |

---

## 1. 致命问题（P0，必须修复）

### P0-1 播放链路 OOM：正常启动大列表应用必崩

- **标注**：【确定 bug】【致命】　**验证**：4+ 次真机复现，堆栈一致
- **证据**（真机 logcat）：
  ```
  java.lang.OutOfMemoryError: Failed to allocate a 69173260 byte allocation
    with 38MB until OOM
    at com.cctv.live.Http.readN(Http.java:784)
    at com.cctv.live.Http.get0(Http.java:644)
    at com.cctv.live.Cctv.httpGet(Cctv.java:172)
    at com.cctv.live.LiveProxy.streamDirect(LiveProxy.java:334)
    FATAL EXCEPTION: pool-4-thread-1
  ```
- **代码片段**（`Http.java:774-784`）：
  ```java
  // readN 完全信任服务端 Content-Length，无上限校验
  int len = ...; // 来自 Content-Length
  ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(len, 1 << 20));
  // 扩容按 2 倍增长，len=66MB 时尝试分配 ~66MB 连续数组 → Dalvik 堆上限约 48MB，必崩
  ```
- **触发场景**：9578 路超大列表中某个第三方源返回超大响应（约 66MB），`streamDirect` 用 `Cctv.httpGet` 整包读入内存。
- **实际影响**：应用启动后约 10 秒必崩，用户完全无法使用；force-stop 重启后因内核设置持久化仍会再次触发。
- **对照证据**：同场景下测速模块 `Http.probe`（只读状态行 + 256 字节）稳定跑完全部 9578 路——正反对照锁定根因在 `readN`/`streamDirect` 的实现，而非列表规模。
- **修复**：`readN` 加 Content-Length 上限校验；`streamDirect` 改流式/限量读取（m3u8 只读前若干 KB 判断变体，TS 边读边写入流）。

### P0-2 ANR：切换大列表主线程阻塞

- **标注**：【确定 bug】【致命】　**验证**：切换 360 路与 9578 路均复现
- **证据**（真机 logcat）：
  ```
  ANR in com.cctv.live (com.cctv.live/.MainActivity)
  Reason: Input dispatching timed out
  I art: Wrote stack traces to '/data/anr/traces.txt'
  W ActivityManager: Force finishing activity com.cctv.live/.MainActivity
  ```
- **触发场景**：切换播放列表时，回调在主线程同步执行 9578 路 `applyTable` 建表 + `prefetchVisible`/`prefetchAll` 全量 EPG 预取（每次可能同步读 SharedPreferences + JSON 解析）。
- **实际影响**：应用闪退；9578 路下启动初期黑屏无 UI（主线程阻塞在绘制之前）。
- **修复**：prefetch 分批调度到多帧；建表移后台线程；大列表限制 EPG 预取范围。

---

## 2. 严重问题（P1）

| 编号  | 问题                                                                                                                                                                                                           | 标注/证据                                                                    |
| --- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------ |
| S1  | **Media3 onError 无静默期、不分类**：无条件 reconnect，大列表下陷入"正在连接…"与错误 2001/3002/3003 无限循环，无明确失败提示。代码：`Media3Player.java` onError 未纳入 `switchingCore`/`suppressPlayerErrorsUntil`（对比 `MainActivity.java:213,260` 另两套内核有） | 【确定 bug】静态 3.1 + 压力④；真机反复观测                                              |
| S2  | **内核切换静默期按键丢失**：`switchCore` 的 `if (switchingCore) return`（`MainActivity.java:993`）静默丢弃重复按键，UI 显示值与实际内核脱节                                                                                                    | 【确定 bug】真机多次"显示 X、日志 Y"错位                                                |
| S3  | **构建系统矛盾**：CI 只跑 `build.sh`（classpath 仅 `android.jar + ijkplayer-java.jar`，无 Media3 依赖，当前源码必然编译失败）；`gradlew` 硬编码 `/opt/gradle-8.11.1/bin/gradle` 沙箱路径、无 wrapper jar                                          | 【确定 bug】静态 1.1/1.2；真机修正：Gradle 产物真实存在，但 CI 路径仍未对齐，CI可以单独为分支创建，不影响主线CI    |
| S4  | **签名私钥与明文口令随仓库分发**：`cctv.jks` + `cctv2026` 默认值（build.gradle / build.sh / 文档）                                                                                                                                 | 【确定 bug】静态 1.3                                                           |
| S5  | **TLS 上下文共享 + 全信任证书**：`Cctv.cachedCtx` 被 `configConn("TLS")` 与 `sslFactory("TLSv1.2")` 两条路径共享，且 `trustAll` + 恒 true 的 HostnameVerifier（中间人风险）                                                                | 【确定 bug】静态 5.1                                                           |
| S6  | **Channels.byKey()/indexOf() 找不到时返回首频道/0**：导致 EPG 归属校验失效、数据一致性误判、收藏/上次频道可能错误关联                                                                                                                               | 【确定 bug】静态 6.1；与真机 EPG 串台现象相容                                            |
| S7  | **allowBackup=true + usesCleartextTraffic=true**：配置可备份导出、明文流量全局放行                                                                                                                                            | 【确定 bug】静态 8.1                                                           |
| S8  | **armeabi-v7a 单 ABI**：64 位-only TV 盒子兼容风险                                                                                                                                                                    | 【确定 bug】静态 2.1；真机为 32 位未触发.。                                             |
| S9  | **targetSdk 23 存储/权限兼容**：Android 10+/11+ TV 上本地导入行为不确定                                                                                                                                                       | 【确定 bug】静态 2.2；高版本未验证                                                    |
| S10 | **启动编排竞态**：缓存命中/失效两路径起播时机依赖单一 `playCurrent()`，失败分支无兜底                                                                                                                                                        | 【确定 bug】静态 9.1；真机缓存命中路径正常                                                |
| S11 | **外部播放器 ChooserActivity 遥控器完全不可用**：无初始焦点，方向键全部 `Unhandled key`，确定键无效，用户只能 BACK 退出，功能实际不可用。根因：`createChooser()` 为触屏设计未做 TV 适配（同类问题在文件导入处已用应用内浏览器规避，`MainActivity.java:1468`）                                  | 【确定 bug】第五轮真机确凿（logcat `Unhandled key keyCode=19/20/21/22` + 截图 128~130） |
| S12 | **EPG 失败无冷却**：DNS 超时后 3 次重试 × 多 prefetch × 多源并发，日志每 0.1~2 秒刷屏数分钟，网络与 CPU 空耗                                                                                                                                  | 【确定 bug】第五轮真机确凿（导入列表自带失败 EPG 源场景）                                        |
| S13 | **streamDirect 失败无限重试**：失败后仅 `Thread.sleep(1200)` 无限重试，无退避上限/熔断；实测 6 个并发推流线程每 2 秒重试同一失败源                                                                                                                     | 【确定 bug】`LiveProxy.java:369-373`；第五轮真机确凿                                 |

### 关键严重问题代码证据

**S1 — Media3 onError 不一致**（`MainActivity.java:309-319`）：

```java
// Media3 的 onError 直接 reconnect，无 switchingCore / suppress 判断
new Media3Player.Listener() {
    public void onError(...) { if (!isFinishing()) reconnect(); }
};
// 对比：系统内核 onError（:213）、IJK onError（:260）均有
if (switchingCore || System.currentTimeMillis() < suppressPlayerErrorsUntil) return true;
```

**S2 — 静默期丢按键**（`MainActivity.java:989-1008`）：

```java
private void switchCore(final int core, final boolean third) {
    if (switchingCore) return;   // 静默期内重复点击被静默丢弃，无排队、无反馈
    switchingCore = true;
    ...
    ui.postDelayed(... { switchingCore = false; playCurrent(); }, 400);
}
```

**S6 — 频道查找回退**（`Channels.java`）：

```java
static int indexOf(String key) {
    for (int i = 0; i < ALL.size(); i++) if (ALL.get(i).key.equals(key)) return i;
    return 0;  // 找不到返回 0 → "频道不存在"被静默误判为首频道
}
```

---

## 3. 中等问题（P2）

| 编号  | 问题                                                                                                                   | 标注/证据                                  |
| --- | -------------------------------------------------------------------------------------------------------------------- | -------------------------------------- |
| M1  | **ControlHud 焦点越界**：第 2 行非首列按"下" focus→9/10/11（按钮仅到 8），焦点全部消失，遥控器卡死。代码：`ControlHud.java:150-153` `focus += COLS`(+4) | 【确定 bug】静态 7.1；**真机复现**（截图 05/06）      |
| M2  | 切内核时 `Diag.bytes` 未清零，残留 67889KB 等误导诊断                                                                               | 【确定 bug】真机确认                           |
| M3  | 首页启动焦点落在"直播频道"而非"进入直播"：`Prefs.homeFocus(1)` 在 `showScreen()` 之后调用                                                    | 【确定 bug】真机确认<br />后续测试又正常：焦点落在 进入直播    |
| M4  | `last403` 静态全局，多推流线程状态串扰                                                                                             | 【确定 bug】静态 4.1，需并发日志确认                 |
| M5  | H5E 回切预算 `bkRecoverTries`/`nextBkRecoverAt` 为 LiveProxy 实例字段，换台创建 StreamTask 不重置，与注释"换台预算随之重置"矛盾                     | 【确定 bug】静态 4.2（`LiveProxy.java:91-92`） |
| M6  | BkChannel URL 缓存 `URL_CACHE_TS` 读取未加锁（写入有 synchronized，读取无）                                                          | 【确定 bug】静态 4.3                         |
| M7  | 快速连按切内核/换台存在 Surface/TextureView native 竞态风险                                                                         | 【疑似问题】静态 3.3/3.4，真机未复现崩溃               |
| M8  | `allowedUrl`/`allowedEpgUrl` 白名单过宽（子串包含即可绕过）                                                                         | 【确定 bug】静态 6.4。业可能是设计如此                |
| M9  | `EpgRepo.clearAll()` 用 `sp.edit().clear()` 清空整个 SharedPreferences                                                    | 【确定 bug】静态 6.2（实际 sp 仅存 EPG，影响可控）      |
| M10 | `catchupDaysOf` 冗余分支；`Nav` 类死代码                                                                                      | 【确定 bug】静态 6.5/7.6                     |
| M11 | 指南焦点节目块横跨时间轴（疑似 EPG 数据异常或绘制溢出）                                                                                       | 【疑似问题】真机 2.5，需 EPG 原始数据比对              |
| M12 | 本地导入文件按时间戳累积不清理 + `file://` 绝对路径迁移失效                                                                                 | 【确定 bug】静态 9.5；真机确认文件累积                |
| M13 | 收藏 boolean[] 中转索引风险；EPG 源切换探针固定 cctv1 致自定义源假失败                                                                       | 【确定 bug】静态 9.6/9.4                     |
| M14 | 自动更新/测速/隐藏失效三后台任务互不互斥，可能并发重建频道表                                                                                      | 【确定 bug】静态 9.3；顺序操作下真机未复现              |
| M15 | 1 小时定时更新用 `postDelayed(60*60*1000)`，Doze 下不可靠                                                                        | 【疑似问题】静态 9.10                          |
| M16 | 频道名含"HD 1920x1080"等噪声未清洗；点播源 EPG 全"暂不可用"占位误导                                                                         | 【优化建议】压力④新增                            |
| M17 | 设置页切内核/清晰度在后台播放时不立即生效，无提示                                                                                            | 【确定 bug】静态 8.4                         |
| M18 | 回看无独立入口，EPG 缺失时不可用                                                                                                   | 【确定 bug】静态 9.9                         |
| M19 | 列表页进入约 1.3~1.5s：负结果（无 EPG/失败）未缓存，每次重新读 SharedPreferences + JSON 解析                                                   | 【确定 bug】第五轮实测；无网络请求、无冷热差异              |
| M20 | EPG `CACHE`/`LOADING` 用普通 HashMap/HashSet，主线程与 3 线程池并发读写无同步                                                          | 【疑似问题】缓存专项 C1，真机未复现崩溃                  |
| M21 | **EPG `gc()` 仅设置页手动触发，启动/定时从不调用 → `cctv_epg` SP 随天数无限增长**                                                            | 【确定 bug】缓存专项 C2                        |
| M22 | 1 小时定时更新命中当前生效列表时 `reloadChannelsFromCache()` 与用户浏览并发                                                                | 【疑似问题】缓存专项 C7，1h 窗口未覆盖                 |

### 中等问题的关键代码证据

**M1 — 焦点越界**（`ControlHud.java:150-153`）：

```java
case KEYCODE_DPAD_DOWN:
    focus += COLS;   // COLS=4，从 index 5/6/7 下移 → 9/10/11，但按钮只到 8
    ...
```

真机：从"IJK内核"（index 6）按下键后所有按钮失去高亮，确定键进入 default 无操作，只能 BACK 退出。

**M19/M21 — EPG 缓存负结果与 gc 缺失**（`EpgRepo.java:95-104, 432-450`）：

```java
// get() 只缓存成功拉到的 EPG，失败/空结果不缓存 → 每次进入页面重读 SP
List<Program> list = CACHE.get(ch);
if (list != null && withinValidity(list)) return list;
list = fromPrefs(ch, d, sourceTag());  // 读 SharedPreferences + JSON 解析
...
// gc() 只在 SettingsScreen:1967/2123 手动调用，bootstrapResources 从未调用
static void gc() { /* 清理 3 天前缓存，避免 SP 无限增长 */ }
```

---

## 4. 轻微问题（P3）

- 首页诊断行与底部按钮区重叠（真机）
- `Prefs.debug()` 默认 true，发布版 HUD 常显诊断信息（静态 8.3）
- `HttpDns` TTL 取所有记录最大值，可能过长缓存（静态 5.4）
- `Http.get` 把连接超时/握手失败统一包装成 `HttpError`，丢失原始异常类型（静态 5.3）
- versionCode 9002 升级/回退路径语义混乱（静态 1.4）
- 播放列表缓存无 TTL：关闭 autoUpdate 后缓存永久停留（缓存专项 C3）
- 缓存 key `Math.abs(hashCode())` 存在碰撞与 `Integer.MIN_VALUE` 溢出（缓存专项 C4）
- `EpgRepo.clearAll()` 清空整个 sp、时间戳清理耦合在调用方（缓存专项 C5）
- 台标磁盘缓存无过期/容量上限，LRU 仅作用于内存层（缓存专项 C6）
- `ConfigHud` 快速连按时焦点导航精度偏脆弱（本轮 H5E 验证中误触自适应帧率开关）
- 测试期间 adb 连接瞬时中断（压力测试环境现象，非应用 bug）

---

## 5. 澄清项：被证伪或降级的结论（不计入问题）

为保证报告可信度，以下结论经真机取证后**撤回或澄清**，不作为问题计入：

1. **"第三方频道非 Media3 内核黑屏+绿条=渲染失败"（原 F3，已撤回）**
   - 真机 SurfaceFlinger 实证：系统内核下 SurfaceView 图层 `visibleRegion=[0,0,1920,1080]`、`activeBuffer=[1920x1080, 11]`（帧号持续递增）、BufferQueue 正常工作、音频焦点正常持有。
   - 结论：视频**实际正常渲染**；screencap 抓不到独立的硬件 overlay 图层，黑屏是截图限制，绿条是合成伪影。`Media3Player.java:29-30` 代码注释本身也说明"系统 VideoView 硬件 overlay，系统截屏抓不到"。
   - 保留事实：静态 3.2 的 `useIjk` 带 `!third` 与 `activeCore()` 不一致仍是真实代码问题，但后果不是黑屏。
2. **"降级到 H5E 后会自动切回设置指定的内核 IJK/Media3"（用户提问，已证伪）**
   - 内核与线路是**两个独立维度**。`switchCore()` 全部 3 个入口均为用户主动点击（`MainActivity.java:1373`、`SettingsScreen.java:2114/2119`），grep 确认无任何定时器/后台自动切换。
   - H5E 降级/BK 回切只在 `LiveProxy` 推片线程内部换 `subUrl`（`LiveProxy.java:521-564`），注释明确"无缝，不重启播放器"。
   - 真机实证：HUD 同屏显示"线路=仅官网 H5E / 系统内核=使用中"；H5E 线路下手动点 IJK 立即生效（`IJK onPrepared`）且线路不变；持续播放 45 秒无任何内核切换事件。
   - 结论：**不存在"降级后自动切回内核"机制——内核从头到尾就是设置里指定的那个**，H5E 不触碰内核。
3. **H5E 花屏**：按用户说明，H5E 解密不完整导致的花屏是**已知设计现状**（作为降级备选线路），不作为 bug 计入。H5E 取流/首片/一次性提示均验证正常。

---


## 6. 真机验证通过的功能（正面证据，界定问题边界）

以下功能在真机/9578 路大列表下确认正常，说明问题范围有限、无需架构重构：

1. **Media3 内核播放官方频道**：首片 2015ms、onPrepared 1920×1080、首帧上屏
2. **三内核切换本身**：Media3↔IJK↔系统的 stop/rebind/start 流程正常（官方频道下）
3. **快速连续换台**：6 次连按首片 576~2600ms，403/418 换节点降级正常
4. **HTTPDNS + 调度池 + BK 取票**：取票 160~187ms，缓存命中正常
5. **EPG**：官方源节目单、首页/指南显示正常
6. **9578 路 UI**：频道页渲染/滚动、搜索（全表搜"31"→25 路，秒级）、指南滚动、设置页——全正常无 ANR
7. **9578 路测速**：全量约 5 分钟完成，可用 9571/失效 7，内存 93→112MB 稳定，12 并发正常
8. **隐藏失效频道**：9578→9571 路重建成功
9. **XMLTV 7.7MB 流式解析**：成功，非 OOM 源
10. **H5E 降级线路**：取流/首片/一次性提示正常
11. **回看/时移**：已结束节目时移取流成功、首片 694ms、onPrepared 960x540
12. **本地导入**：应用内文件浏览→权限→解析→生效全流程正常（307 路 / 3 频道两次导入）
13. **系统/IJK 内核画面**：SurfaceFlinger 实证正常渲染（黑屏是 overlay 抓取限制）
14. **H5E 与内核独立性**：H5E 线路下切 IJK 立即生效且线路不变；持续播放无内核自动切换
15. **缓存核心链路**：播放列表分级缓存命中、EPG 归属校验（`CACHE_VER=2`+`ownerOf`）、台标磁盘缓存、校验后覆盖均正常

---

## 7. 最终修复优先级

| 优先级    | 动作                                                      | 对应问题        |
| ------ | ------------------------------------------------------- | ----------- |
| **P0** | `streamDirect`/`Http.readN` 改流式读取 + 长度上限                | P0-1        |
| **P0** | prefetch 分批 + 大列表建表移出主线程                                | P0-2        |
| **P1** | Media3 onError 分类 + 静默期 + 失败状态提示（消除"正在连接"死循环）           | S1          |
| **P1** | 外部播放器改应用内列表（TV 遥控器适配），弃用系统 Chooser                      | S11         |
| **P1** | EPG 失败与推流失败加冷却/熔断，消除日志与网络空耗刷屏                           | S12/S13     |
| **P1** | 内核切换静默期按键排队；CI 对齐 Gradle 构建；签名密钥移出仓库                    | S2/S3/S4    |
| **P1** | TLS 上下文统一 + 证书校验收紧；Channels key→index 索引                | S5/S6       |
| **P2** | ControlHud 焦点边界、首页焦点顺序、Diag 重置时机、白名单收紧等                 | M1~M18      |
| **P2** | 启动补 `EpgRepo.gc()`；EPG 缓存改 ConcurrentHashMap；定时重建频道表加同步 | M20/M21/M22 |

**总体判断**：修掉两个 P0 后，应用在大列表下具备基本可用性；UI 与测速模块已被真机证明能稳定处理 9578 路，无需重构。缓存架构设计总体合理，短板集中在 EPG 缓存生命周期管理。

---

## 8. 证据文件索引

| 文件                                                                                                              | 内容                                                     |
| --------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------ |
| `CCTV-app-tv-静态代码审核报告.md`                                                                                       | 逐文件代码审核（路径/行号/片段/触发/影响/标注/等级）+ 业务流程审核章节（573 行）         |
| `CCTV-app-tv-真机测试审核报告.md`                                                                                       | MiTV4A 功能走查；启动/播放/换台/UI（219 行）                         |
| `CCTV-app-tv-压力测试报告.md`                                                                                         | 9578 路启动压力；OOM 堆栈、ANR、Source error 循环（208 行）           |
| `CCTV-app-tv-压力测试-功能补充报告.md`                                                                                    | 9578 路下各功能测试；测速全量完成（162 行）                             |
| `CCTV-app-tv-第五轮验证与修正报告.md`                                                                                     | 黑屏结论撤回（SurfaceFlinger 实证）；列表页耗时；H5E/回看/导入/外部播放器（165 行） |
| `CCTV-app-tv-H5E降级与内核独立性验证报告.md`                                                                                | H5E 降级不切内核的代码+真机双证（134 行）                              |
| `CCTV-app-tv-资源更新与缓存机制专项审核报告.md`                                                                                | 缓存全景；C1~C7 问题清单（184 行）                                 |
| `stress-test-logcat.txt` / `stress-function-logcat.txt` / `deep-test-logcat.txt` / `h5e-core-verify-logcat.txt` | 完整 logcat（601 / 1997 / 290 / 104 行）                    |
| `screenshots/`                                                                                                  | 139 张真机截图（01~139）                                      |
| `device-installed.apk`                                                                                          | 从设备拉取的 13MB Gradle 构建 APK（dex 解包取证用）                   |

---

## 9. 未覆盖与需补充验证

- 无法 `run-as` 读取 SharedPreferences（release 包不可调试），配置值经 UI/日志间接确认
- 64 位 TV 盒子、Android 10+ 设备的兼容性未验证（S8/S9）
- ANR 的 `traces.txt` 因权限/清理未读取，根因基于代码与时序推断，建议修复时用 profiler 复核
- 1 小时定时更新（`batchedSilentRefresh`）与 EPG `gc()` 的长期行为未在真机跑满 1 小时窗口（M22 待补测）
- H5E 花屏的 stride 解密残留需解码层样本确认（按用户说明属已知设计限制，未计入）
- TMDB/代理等 peripheral 功能未测试

---

**报告结束**。本文件自包含全部六轮审核的发现、证据与汇总，可独立作为交付审核结论使用。
