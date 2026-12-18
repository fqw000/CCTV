# CCTV `app-tv/` 内核切换完整逻辑梳理

**基于**：commit `2003b43` 的真实代码逐行追踪（未依赖记忆/推测）  
**覆盖**：内置官方频道内核、第三方频道内核、全局/切换入口、三内核实现、线路与内核的解耦、所有已知矛盾点  
**标注**：`【代码事实】`（可直接从代码验证）、`【矛盾/风险】`（代码内部不一致或潜在问题）、`【真机证据】`（adb 实测）

---

## 一、核心概念：三内核 × 两套设置

### 1.1 三套播放器实现（互斥，同一时刻只有一个可见/在播）

| 常量            | 值 | 实现类                                             | 输出方式                                      | 初始化位置                     | 不可用条件                                    |
| ------------- | - | ----------------------------------------------- | ----------------------------------------- | ------------------------- | ---------------------------------------- |
| `CORE_SYSTEM` | 0 | 系统 `VideoView`（MiTV4A 底层 LibVLC）                | SurfaceView 硬件 overlay（**screencap 抓不到**） | `MainActivity` 内置 `video` | 恒可用                                      |
| `CORE_IJK`    | 1 | `SoftPlayer`（IJK FFmpeg，软解容错）                   | SurfaceView                               | `:283` `new SoftPlayer`   | so 加载失败 → `soft=null`，强制系统内核（`:290-292`） |
| `CORE_MEDIA3` | 2 | `Media3Player`（ExoPlayer + FFmpeg 扩展 + NextLib） | TextureView（**可截屏**）                      | `:298` `new Media3Player` | 初始化异常 → `media3=null`，降级系统内核             |

代码（`Prefs.java:68`）：

```java
static final int CORE_SYSTEM = 0, CORE_IJK = 1, CORE_MEDIA3 = 2;
```

启动时三套都 `new` 出来并 `setVisibility(GONE)`（`:288,324`），日志"IJK 软解内核已就绪""Media3 内核已就绪"只表示**对象初始化成功**，不代表当前生效——这点在真机排查中容易误判（【真机证据】本轮冷启动日志三套都打印就绪，但设置页显示生效的是系统内核）。

### 1.2 两套独立的内核设置（按频道类型分流）

`Prefs.java:64-91`【代码事实】：

```java
// 内置官方频道内核
static int playerCore() {                       // 键 "player_core"
    int v = sp.getInt("player_core", -1);
    if (v >= CORE_SYSTEM && v <= CORE_MEDIA3) return v;
    return softDecode() ? CORE_IJK : CORE_SYSTEM;   // 旧 softdec 键迁移兜底
}
static void playerCore(int v) {
    sp.edit().putInt("player_core", v).apply();
    softDecode(v == CORE_IJK);                  // 同步写旧键，兼容
}
// 第三方频道内核
static int thirdCore() {                        // 键 "third_core"
    int v = sp.getInt("third_core", CORE_SYSTEM);
    return (v >= CORE_SYSTEM && v <= CORE_MEDIA3) ? v : CORE_SYSTEM;
}
static void thirdCore(int v) { sp.edit().putInt("third_core", v).apply(); }
```

**默认值差异**（【代码事实】）：

- 内置 `playerCore()`：无 `player_core` 键时回退 `softDecode()`，其默认 `true`（`:80`）→ **默认 CORE_IJK**。
- 第三方 `thirdCore()`：默认 `CORE_SYSTEM`（`:88`）→ **默认系统 LibVLC**。
- 注释（`:84`）说明第三方默认系统的理由：LibVLC 全格式+音频，而本机 IJK 缺 AC3/EAC3 且音频无声。

### 1.3 分流判定：哪个频道用哪套内核

`MainActivity.activeCore()`（`:960-966`）【代码事实】——**所有"当前实际内核"展示/判断的唯一权威**：

```java
int activeCore(String key) {
    if (key == null) return Prefs.playerCore();
    int c = PlaylistRepo.custom(key) ? Prefs.thirdCore() : Prefs.playerCore();
    if (c == CORE_MEDIA3 && media3 == null) return CORE_SYSTEM;  // 不可用降级
    if (c == CORE_IJK && soft == null) return CORE_SYSTEM;
    return c;
}
```

- **关键分界**：`PlaylistRepo.custom(key)` —— 频道是否来自用户导入的播放列表。
  - `false`（内置官方频道）→ 用 `playerCore()`
  - `true`（第三方/自定义列表频道）→ 用 `thirdCore()`
- 内核不可用时自动降级 `CORE_SYSTEM`（防御性）。

调用点共 5 处（grep 确认）：`:732`（第三方直连标签）、`:882`（playWatchdog）、`:915`（bufPoll）、`:953`（媒体信息）、`:1448`（暂停）。

---

## 二、内核切换的三个入口（全部最终走 `switchCore`）

`switchCore(core, third)` 是**唯一的切换执行通道**（`:989-1011`），三个入口只是参数来源不同：

### 2.1 入口 A：播放页 ControlHud 的两个按钮

`ControlHud.java:20-26` 定义 9 个按钮，**其中内核按钮只有两个**：

```java
static final int A_CHANNEL=0, A_LINE=1, A_QUALITY=2, A_INFO=3,
        A_EXTERNAL=4, A_HW=5, A_SW=6, A_FRAME=7, A_PROGRESS=8;
// 标签：... "外部播放器", "系统内核", "IJK内核", "自适应帧率", "直播进度"
```

|                                            |                                                                                  |
| ------------------------------------------ | -------------------------------------------------------------------------------- |
| 【代码事实】**没有 Media3 按钮**——grep \`CORE_MEDIA3 | Media3\` 在 ControlHud.java 无任何匹配。ControlHud 只能切 SYSTEM(0) / IJK(1)，无法直接选 Media3。 |

按钮值显示（`ControlHud.java:84-91`）——按当前频道类型显示真实归属：

```java
private String coreLabel(int which, boolean unused) {
    boolean third = PlaylistRepo.custom(a.currentKey());
    int cur = third ? Prefs.thirdCore() : Prefs.playerCore();
    String who = third ? "第三方" : "官方";
    return who + (cur == which ? "·使用中" : "·点击切换");
}
```

即同一个"系统内核"按钮，在官方频道下显示"官方·使用中/点击切换"，在第三方频道下显示"第三方·…"——**按钮改的是哪套内核，取决于当前频道类型**。

点击处理（`MainActivity.java:1367-1374`）：

```java
case ControlHud.A_HW:
case ControlHud.A_SW: {
    int target = index == A_HW ? CORE_SYSTEM : CORE_IJK;
    boolean third = PlaylistRepo.custom(currentKey());
    switchCore(target, third);   // ← 按当前频道类型决定改哪套
    break;
}
```

### 2.2 入口 B：设置页"播放器内核"（仅内置官方）

`SettingsScreen.java:260`：

```java
row("播放器内核", "系统 VideoView / IJK FFmpeg / Media3+FFmpeg · 仅内置官方", VALUE, A_SOFT)
```

点击处理（`:2110-2115`）：

```java
case A_SOFT:
    if (!builtinOnlyGuard()) break;          // 仅当前生效列表为内置官方时可用
    int nextCore = (Prefs.playerCore() + 1) % 3;   // 三内核轮转 0→1→2→0
    act.switchPlayerCore(nextCore);           // third=false
```

【代码事实】**这是唯一能选到 Media3 的入口**，但受 `builtinOnlyGuard()` 限制——当前生效播放列表不是内置官方时（如 IPTVFlow/CAVvod），点击会被拒绝并提示"仅对内置官方频道生效"。

### 2.3 入口 C：设置页"第三方内核"（仅第三方频道）

`SettingsScreen.java:264-265`：

```java
row("第三方内核", "系统 VideoView / IJK / Media3+FFmpeg · 仅第三方频道", VALUE, A_THIRD_CORE)
```

点击处理（`:2116-2120`）：

```java
case A_THIRD_CORE:
    int nextThird = (Prefs.thirdCore() + 1) % 3;  // 三内核轮转
    act.switchThirdCore(nextThird);              // third=true
```

【代码事实】此入口**无 `builtinOnlyGuard`**，随时可改第三方内核（即使当前在官方频道），因为它是独立记忆值。

### 2.4 三个入口对照表

| 入口                   | 可选内核                       | 改哪套 Prefs                               | 限制                           |
| -------------------- | -------------------------- | --------------------------------------- | ---------------------------- |
| ControlHud 系统/IJK 按钮 | SYSTEM / IJK（**无 Media3**） | 按当前频道类型：官方→`playerCore`，第三方→`thirdCore` | 仅在播放器 HUD 打开时                |
| 设置页"播放器内核"           | SYSTEM/IJK/Media3 三选一轮转    | `playerCore`                            | `builtinOnlyGuard()`：仅内置官方列表 |
| 设置页"第三方内核"           | SYSTEM/IJK/Media3 三选一轮转    | `thirdCore`                             | 无限制                          |

---

## 三、切换执行：`switchCore()` 内部逻辑（串行化状态机）

`MainActivity.java:989-1011`【代码事实】，逐步拆解：

```java
private void switchCore(final int core, final boolean third) {
    // ① 参数与可用性校验
    if (core != CORE_SYSTEM && core != CORE_IJK && core != CORE_MEDIA3) return;
    if (core == CORE_IJK && soft == null) { toast("IJK 内核不可用，保持系统内核"); return; }
    if (core == CORE_MEDIA3 && media3 == null) { toast("Media3 内核不可用，保持系统内核"); return; }
    // ② 静默期互斥（【矛盾/风险】见 5.2）
    if (switchingCore) return;
    switchingCore = true;
    // ③ 作废在途回调 + 错误抑制
    playerGen++;                                       // 在途 restartPlayer 回调全部过期
    suppressPlayerErrorsUntil = now + 1200L;           // 吞掉 native reset 的伪错误
    // ④ 停掉全部三套播放器（避免旧内核带已销毁 Surface 继续解码 → native 崩溃）
    video.stopPlayback(); soft.stop(); media3.stop();
    overlay.invalidate();
    // ⑤ 落盘（按 third 分流）
    if (third) Prefs.thirdCore(core);
    else { Prefs.playerCore(core); softMode = (core==CORE_IJK) && soft!=null; }
    fallbackDirectKey = null;                          // 切内核后重新尝试最优线路
    toast("已切换" + (third?"第三方":"官方") + "内核 → " + coreName(core));
    // ⑥ 400ms 后重新起播
    ui.postDelayed(() -> { switchingCore = false; if (!isFinishing()) playCurrent(); }, 400L);
}
```

**状态机时序**：`点击 → 校验 → switchingCore=true → 停三套 → 写 Prefs → 400ms 静默 → switchingCore=false → playCurrent()`。

**设计意图**（注释 `:973-982`）：切内核涉及多套 native 播放器 + SurfaceView 可见性翻转，是最易 native 崩溃的路径；旧实现直接改 Prefs + reconnect，在途回调并发 reset/setDataSource 导致崩溃。现在用"代次 `playerGen` + 静默期 `switchingCore` + 错误抑制 `suppressPlayerErrorsUntil`"三件套串行化。

**与 `reconnect()` 的区别**（`:1013-1026`）：reconnect 是"重连"（不切内核），也递增 `playerGen`、停三套、抑制错误 700ms，但**从 Prefs 重新同步 `softMode`**&#x540E;直接 `playCurrent()`，无 400ms 静默期。

---

## 四、内核如何最终落到播放器（`playCurrent` → `restartPlayer`）

### 4.1 播放分流（`playCurrent`，`:705-749`）

```
playCurrent()
 ├─ devSrc != null（调试入口 --es src）→ restartPlayer(devSrc, ...) 直连，不走代理
 ├─ 第三方频道且直连成功（!fallback && custom && url有效）
 │    → thirdDirect=true
 │    → 标签 coreName = activeCore(key) 映射的 Media3/IJK/LibVLC
 │    → restartPlayer(directUrl, key, hdr, direct=true)
 └─ 其余（官方频道 / 第三方直连失败回退）
      → thirdDirect=false
      → restartPlayer(proxy.streamUrl(...), key)   // 本地代理 TS
```

【代码事实】第三方直连失败会记入 `fallbackDirectKey`（`:829`），下次不再直连而走代理兜底。

### 4.2 真正选择内核（`restartPlayer`，`:767-827`）

在 150ms 延迟回调中【代码事实】：

```java
boolean third = PlaylistRepo.custom(key);
int core = third ? Prefs.thirdCore() : Prefs.playerCore();     // 按频道类型取内核
boolean useM3  = core == CORE_MEDIA3 && media3 != null;
boolean useIjk = core == CORE_IJK && soft != null && !third;   // ← 关键 !third
try {
    if (useM3) {         // Media3：隐藏 video/soft，显示 media3，setDataSource(uri, headerSpec, direct)
    } else if (useIjk) { // IJK：隐藏 video/media3，显示 soft
    } else {             // 系统 VideoView：隐藏 soft/media3，setVideoURI
    }
}
```

**关键**：内核选择在每次 `restartPlayer` 时**重新从 Prefs 读取**（`:792`），所以：

- 内核设置是**持久的**（存 SharedPreferences），任何时刻重建播放器都遵循用户最后一次设置。
- 换台、重连、切内核后的 `playCurrent()` 都会重新应用当前内核值。

### 4.3 内核与线路的解耦（重要）

【代码事实 + 真机证据】内核（解码器）与线路（BK/H5E/第三方直连）是**两个独立维度**：

- 内核由 `Prefs.playerCore/thirdCore` 决定，在 `restartPlayer` 应用。
- 线路由 `Prefs.lineMode`（0=BK优先H5E兜底 / 1=仅官网H5E）和 `PlaylistRepo` 的第三方线路选择决定，在推片线程/LiveProxy 处理。
- H5E 降级 / BK 回切只在 `LiveProxy` 推片线程换 `subUrl`，不重启播放器、不切内核。

真机验证（第六轮）：HUD 同屏显示"线路=仅官网 H5E / 系统内核=使用中"；在 H5E 线路下点 IJK，日志立即出现 `IJK onPrepared` 且线路仍是 H5E（"代理模式"）；持续播放 45 秒无任何内核自动切换——**不存在"降级后自动切回设置内核"的逻辑**。

---

## 五、矛盾与风险点（基于代码，非推测）

### 5.1 【矛盾/风险】第三方内核设 IJK 时"显示 IJK、实际 VideoView"

这是本节最重要的发现，两条代码路径对同一状态给出不同结论：

- **展示/判断路径** `activeCore()`（`:962-965`）：第三方返回 `Prefs.thirdCore()`，若设为 `CORE_IJK` 且 `soft != null` → 返回 `CORE_IJK`。
- **实际选择路径** `restartPlayer()`（`:794`）：`useIjk = core==CORE_IJK && soft!=null && !third` —— 第三方时 `!third=false`，**useIjk 恒为 false** → 落回 else 分支用系统 VideoView。

后果链：

1. 用户在设置页把"第三方内核"切到 IJK（入口 C 允许，三内核轮转）。
2. `activeCore()` 报告 `CORE_IJK`，于是媒体信息显示"IJK FFmpeg 软解"、bufPoll/watchdog 按 `soft.isPlaying()` 判断缓冲。
3. 但 `restartPlayer` 实际启动的是 `video`（VideoView）——`soft` 从未 start，`soft.isPlaying()` 恒 false。

【真机证据】第五轮实测：第三方内核设 IJK 时日志出现 `第三方直连 IJK`，但 `onPrepared` 是 VideoView 格式（无 "IJK onPrepared" 前缀）；缓冲事件是 VideoView 的 701/702。当时未误报"信号中断"，因为 bufPoll 最终用到 `video.isPlaying()`——说明 `activeCore()` 在该场景返回的实际是 SYSTEM（可能因为 thirdCore 未持久化到 IJK，或轮转状态未生效）。**代码层面 `!third` 与 `activeCore()` 的不一致是确定的**，但真机最终表现受状态时序影响，标注为矛盾而非确定崩溃。

代码注释本身也承认限制（`MainActivity.java:724-725`）："本机 IJK 缺 AC3/EAC3 解码器且音频输出无声，不能当第三方内核"——但设置页入口 C 仍允许选择 IJK，**配置项与能力不匹配**。

### 5.2 【矛盾/风险】静默期内重复按键被静默丢弃

`switchCore:993` 的 `if (switchingCore) return;` 在 400ms 静默期内直接丢弃后续切换请求，**无排队、无反馈**。

【真机证据】多轮验证中多次出现"UI 显示值与实际内核脱节"——快速连按两次内核切换，第二次被静默丢弃，但用户以为已切换。第六轮也因连按误触自适应帧率。这是交互层面的确定缺陷（严重问题 S2）。

### 5.3 【风险】ControlHud 无法直达 Media3

ControlHud 只有 SYSTEM/IJK 两个内核按钮（无 Media3），且设置页"播放器内核"受 `builtinOnlyGuard()` 限制。这意味着：

- 在第三方频道 → 想切 Media3：可从设置页入口 C 改 `thirdCore`（无 guard），可行。
- 在内置官方频道但当前生效列表是自定义（如 IPTVFlow）→ 想给官方频道切 Media3：设置页入口 B 被 guard 拒绝，ControlHud 无 Media3 按钮，**无法切到 Media3**。
- 【矛盾】设置项标注"仅内置官方生效"，但 guard 判断的是"当前生效播放列表是否为内置"，而非"当前频道是否为官方"——当自定义列表生效时，即使当前正在看内置官方频道也无法切内核。


### 5.4 【风险】`softMode` 字段语义过期

`softMode`（`:47`）在引入 Media3 后语义模糊，代码中仅 7 处使用（`:157,159,161,292,1002,1020` + 注释），且注释 `:775-776` 明确指出旧实现"只在 softMode 时停 IJK"是 native 崩溃触发点。当前已改成"三套播放器无条件全停"，`softMode` 仅剩启动日志和 Prefs 同步用途，属于可清理的遗留状态（静态 3.5）。

### 5.5 【风险】Media3 onError 未纳入静默期保护

|  |  |  |
| --- | --- | --- |
`Media3Player.onError`（`:309-319`）无条件 `reconnect()`，而系统/IJK 的 onError（`:213,260`）都有 `if (switchingCore || now < suppressPlayerErrorsUntil) return` 保护。切内核静默期内 Media3 上报的伪错误会触发额外 reconnect，与 `switchCore` 的 400ms 静默形成竞态（静态 3.1，严重问题 S1）。

---

## 六、完整状态流转图（文字版）

```
[用户点击切换入口]
   │
   ├─ ControlHud 系统/IJK 按钮 ─┐
   ├─ 设置页 播放器内核(A_SOFT) ─┤  → switchCore(target, third)
   └─ 设置页 第三方内核(A_THIRD)─┘         │
                                          ▼
                    校验 core 合法 + 内核对象可用
                                          │
                            if (switchingCore) return 【静默丢弃】
                                          ▼
              switchingCore=true; playerGen++; suppressErrors+=1200ms
                                          ▼
                    停 video + soft + media3（全部）
                                          ▼
        third ? Prefs.thirdCore(core) : Prefs.playerCore(core)  ← 落盘分流
                                          ▼
                         400ms 静默 → switchingCore=false → playCurrent()
                                          ▼
        playCurrent(): 判断 custom / 直连成功 → 选 URI（代理 or 直连）
                                          ▼
        restartPlayer(): 150ms 后按 PlaylistRepo.custom(key)
                          → 读 Prefs.playerCore / thirdCore
                          → useM3 / useIjk(!third) / else VideoView
                                          ▼
                          [内核生效，bufPoll/watchdog 按 activeCore 监控]
```

---

## 七、真机证据汇总（本轮 + 前几轮）

| 验证项 | 结果 | 证据 |
|---|---|---|
| 三内核对象初始化日志都打印 | 是（但生效内核由设置决定） | 冷启动 `:IJK 软解内核已就绪/:Media3 内核已就绪` |
| HUD 显示内核按频道类型区分 | 是：官方/第三方前缀 + 使用中/点击切换 | 截图 136 |
| H5E 线路下切 IJK 立即生效 | 是：`IJK onPrepared 960x540` + "代理模式" | 截图 137/138，日志 h5e-core-verify-logcat.txt |
| 切回系统内核恢复 | 是：`onPrepared 960x540 / 0ms`（无 IJK 前缀） | 截图 139 |
| 静默期连按丢按键 | 是：UI 值与实际内核多次脱节 | 第五轮 + 第六轮 |
| H5E 持续播放不自动切内核 | 是：45 秒无切换事件 | 第六轮 |
| 第三方内核 IJK 的表现 | 日志"第三方直连 IJK"但 onPrepared 是 VideoView 格式 | 第五轮截图 19 |

---

## 八、结论

1. **内核切换逻辑本身是清晰且串行化的**：三入口 → `switchCore` 单一通道 → 停三套 + 代次作废 + 静默期 → 落 Prefs → 重新起播。设计上已针对 native 竞态做了防护。
2. **两套内核设置（内置/第三方）按 `PlaylistRepo.custom(key)` 分流**，独立记忆、互不干扰——这是正确的设计。
3. **内核与线路完全解耦**，H5E 降级/回切不触发内核变化（真机证实）。
4. **三类确定问题**：① 第三方 IJK 的"显示/实际"不一致（`!third`）；② 静默期丢按键；③ ControlHud 无 Media3 入口 + 设置页 guard 判断维度错位。均已在总汇总登记（S2/S6 相关、静态 3.2）。
5. **配置建议**：若产品意图是"第三方不支持 IJK"，应从设置页入口 C 移除 IJK 选项或明确提示；若支持，则需修复 `restartPlayer` 的 `!third` 限制使其真正启用 IJK。

（本报告为内核切换逻辑的专项梳理，问题严重程度与修复优先级见 `CCTV-app-tv-最终审核报告.md`。）
