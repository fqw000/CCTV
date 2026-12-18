# CCTV `app-tv/` 资源更新与缓存机制专项审核报告

- **审核范围**：播放列表缓存、EPG 缓存、台标缓存、BK 取流票缓存、DNS 缓存、更新时间戳、自动更新调度、缓存清理
- **方法**：静态代码逐行追踪 + 前四轮真机证据交叉验证
- **标注体系**：确定 bug / 疑似问题 / 优化建议；严重等级 致命/严重/中等/轻微

---

## 零、缓存体系全景（真实代码梳理）

| 资源           | 缓存层                                                 | 键                               | 有效期/失效                          | 代码位置                                   |
| ------------ | --------------------------------------------------- | ------------------------------- | ------------------------------- | -------------------------------------- |
| 播放列表         | 内存 `MEM_CACHE` + SharedPreferences `cctv_playlists` | `pl_cache_` + url.hashCode 十六进制 | **无 TTL**，靠手动更新/autoUpdate 覆盖   | `PlaylistRepo.java:52-53,785-848`      |
| EPG 节目单      | 内存 `CACHE` + SharedPreferences `cctv_epg`           | `e_<tag>_<ch>_<yyyyMMdd>`       | 缓存到最后节目结束前 5 分钟；跨天自动清           | `EpgRepo.java:51,81-92,95-130,395-420` |
| 台标           | 内存 `MEM`(HashMap) + 磁盘 `cacheDir/logos/*.png`       | `XmlTv.norm(url)`               | LRU(`MEM_MAX`)+磁盘常驻；TRIED 防重复下载 | `LogoRepo.java:26-28,101-155`          |
| BK playurl 票 | 内存 `URL_CACHE`/`URL_CACHE_TS`                       | 频道 key                          | TTL 25 分钟；连续失败 `invalidate`     | `BkChannel.java:102-125,153-158`       |
| DNS 结果       | `Http` 静态缓存 + `IP_STAT` 冷却                          | host                            | TTL（HTTPDNS）+ 45s~5min 冷却       | `Http.java:222,332,495-507`            |
| 更新时间戳        | SharedPreferences `KEY_LU`（JSON）                    | `<kind>_<url.hash>`             | 手动清除                            | `Sources.java:70-105`                  |
| 测速结果         | `StreamCheck`（本次未深入）                                | key                             | —                               | 前轮已覆盖                                  |

**正面设计**（基于真实代码）：

- 播放列表"校验后覆盖、失败保留"（`PlaylistRepo.java:179-181,216`）——避免负更新
- EPG 缓存带归属校验（`CACHE_VER=2` + `ownerOf(ch)`，`EpgRepo.java:368,404-410`）——杜绝脏缓存串台
- EPG 有效期按"最后节目结束时间"计算（非固定 TTL，`:81-92`）
- 分级缓存：播放列表内存层优先、SP 兜底回填（`:795-800`）

---

## 一、问题清单

### C1【疑似问题 · 中等】EPG 缓存 `CACHE`/`LOADING` 无同步，主线程与线程池并发读写

**证据**：

```java
// EpgRepo.java:48,51-52
private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
private static final Map<String, List<Program>> CACHE = new HashMap<String, List<Program>>();
private static final Set<String> LOADING = new HashSet<String>();
```

- `CACHE.get/put`（`:97,102,120,276,297`）与 `CACHE.clear()`（`:71,427`）分别在**主线程**与 **POOL 工作线程回调（经 UI.post 回主线程）**&#x6267;行；
- `LOADING.add/remove`（`:106,119`）跨线程；
- `get()` 由 UI 线程（prefetch/绘制）调用，`refreshOne` 在 POOL 线程批量 `CACHE.put`（`:276,297`）。

**触发场景**：进入频道页/指南页（主线程 `prefetchAll` → `EpgRepo.get`）的同时，后台 `autoRefreshAll`/`refreshAll` 的 3 线程池正在 `CACHE.put` 或跨天 `CACHE.clear`。

**实际影响**：`HashMap` 并发 put 在扩容时可能造成数据错乱、丢失，极端情况 `HashMap` 死链（Java 8 前经典问题，Java 8 后概率降低但不保证安全）；`HashSet` 并发 add/remove 可能漏去重导致重复拉取。**真机未复现崩溃**（压力测试中并发更新+测速稳定），但属确定性竞态风险。

**修复建议**：改用 `ConcurrentHashMap`/`ConcurrentHashMap.newKeySet()`，或对 CACHE/LOADING 访问统一加锁/统一切回主线程。

---

### C2【确定 bug · 中等】EPG `gc()` 仅在设置页手动触发，启动/定时路径从不调用 → SharedPreferences 无限增长

**证据**：

```
grep EpgRepo.gc() 调用点：
  SettingsScreen.java:1967   （设置页清理缓存按钮）
  SettingsScreen.java:2123   （A_REFRESH 动作）
```

`bootstrapResources()`（`:1696-1726`）、`scheduleHourlySilent()`/`batchedSilentRefresh()`（`:1743-1791`）均**未调用 gc()**。

`gc()` 设计意图（`:432`）："清理 3 天前的缓存，避免 SharedPreferences 无限增长"，按键 `e_<tag>_<ch>_<yyyyMMdd>`，每天每个频道一条。

**触发场景**：用户每天使用，EPG 自动更新（`<REDACTED_CREDENTIAL>` 默认开启）每天为每个频道写入一条新 key；旧 key 永不被自动清理。

**实际影响**：`cctv_epg` SharedPreferences 随使用天数线性膨胀。单条 EPG JSON 约数 KB，9578 路列表下按天累积可达数十 MB，SharedPreferences 全量加载进内存（首次 `getString`/`getAll` 触发磁盘 IO），进一步放大第五轮 M 类"列表页进入慢"的问题。真机间接证据：第五轮进入页面无任何网络日志（纯本地读），且无冷热差异——符合"从不断膨胀的 SP 读取"特征。

**修复建议**：在 `bootstrapResources()` 或 `batchedSilentRefresh()` 启动时调用一次 `EpgRepo.gc()`（异步线程执行，避免阻塞起播）。

---

### C3【优化建议 · 轻微】播放列表缓存无 TTL，完全依赖主动更新

**证据**：

```java
// PlaylistRepo.java:795
// V10.59：优先内存层；未命中再读本地文件层并回填内存。播放列表无 TTL。
```

`fromCache()`（`:792-823`）不检查 `Sources.lastUpdate()`；只要缓存存在且非空就一直使用。

**触发场景**：用户关闭了某列表的 `autoUpdate`（真机确认 IPTVFlow/CAVvod 的自动更新默认关闭），且该源内容发生变化（频道增减/URL 失效）。

**实际影响**：缓存永久停留在首次拉取的状态，除非用户手动"重新拉取/更新所有"。设计上可接受（播放列表更新成本高、避免流量），但应在设置页明确提示"缓存无自动过期"。非 bug。

---

### C4【疑似问题 · 轻微】缓存 key 用 `Math.abs(hashCode())`，存在哈希碰撞与边界溢出

**证据**：

```java
// PlaylistRepo.java:787-790
int h = url == null ? 0 : url.hashCode();
return PREFIX + Integer.toHexString(Math.abs(h));
// Sources.java:70-72 同样模式
return kind + "_" + Integer.toHexString(url == null ? 0 : Math.abs(url.hashCode()));
```

`Math.abs(Integer.MIN_VALUE)` 仍为负数（`Integer.MIN_VALUE` 的绝对值溢出），会产生异常 key（含 `-`）；不同 URL 哈希碰撞会互相覆盖缓存。

**触发场景**：用户导入大量 URL（尤其构造特殊 hash 的 URL），概率极低但确定存在。

**实际影响**：极端情况下播放列表/更新时间戳串用。建议直接用完整 `Integer.toHexString(h)`（含符号）或加长度/摘要。标注疑似（真机未构造出碰撞样本）。

---

### C5【优化建议 · 中等】缓存清理粒度：`clearAll()` 用 `sp.edit().clear()` 清空整个 cctv_epg

**证据**：

```java
// EpgRepo.java:426-430
static void clearAll() {
    CACHE.clear();
    XmlTv.set("", "", null);
    if (sp != null) sp.edit().clear().apply();   // 清空整个 cctv_epg
}
```

调用点：`MainActivity.java:1921`（clearCache）、`1940`（clearEpgCache）。

**分析**：`cctv_epg` 这个 SharedPreferences 文件只存 EPG 缓存（`e_...` key），不混存其他数据，因此 `clear()` 语义正确。但 `XmlTv.set("","",null)` 同时清空了全局 XMLTV 解析缓存，而 `Sources.KEY_LU` 的 ep 时间戳在 `MainActivity` 调用方另行清理（`:1941`）。**逻辑正确但耦合隐晦**：`clearAll()` 单独调用（不经 MainActivity）时不会清 `KEY_LU` 的 ep 时间戳，详情页会显示"刚清空但仍有上次更新时间"的不一致。

**实际影响**：当前调用链已补齐（`:1941`），无实际 bug；但封装不内聚，未来新增调用点易遗漏。建议把时间戳清理纳入 `EpgRepo.clearAll()` 内部。

---

### C6【优化建议 · 轻微】台标磁盘缓存无过期与容量上限（LRU 仅内存层）

**证据**：

```java
// LogoRepo.java:144-150
private static void put(String key, Bitmap b) {
    MEM.put(key, b);
    while (MEM.size() > MEM_MAX) { ... MEM.remove(oldest); }  // LRU 只作用于内存
}
```

磁盘 `cacheDir/logos/*.png`（`:34`）只写不删（`clearCache` 除外），台标 URL 变更/频道大量导入后旧 png 永久残留。

**实际影响**：`cacheDir` 缓慢增长；换台标 URL 时因 `XmlTv.norm(url)` 变化会下载新图，旧图不清理。规模通常不大（KB 级/张），标注轻微。

---

### C7【疑似问题 · 中等】后台静默更新与用户操作并发，可能重建频道表打断当前播放状态

**证据**：

```java
// MainActivity.java:1780-1783
if (error == null && idx == Sources.plSel()) {
    // 当前生效列表：重建频道表，不重连避免打断播放
    reloadChannelsFromCache();
}
```

`batchedSilentRefresh()`（满 1 小时触发，`:1746`）每隔 8 秒更新一个列表；若更新的正是当前生效列表，会 `reloadChannelsFromCache()` 重建 `Channels.ALL`。

**触发场景**：应用持续打开满 1 小时 +  자동更新开启 + 用户正在浏览频道页/指南。

**实际影响**：注释称"不重连避免打断播放"，但 `reloadChannelsFromCache()` 重建全局频道表时，若 `playing` 索引对应的频道在新表中位置变化，可能导致 `currentKey()` 与 `streamKey` 不一致（第五轮/静态已记录 `Channels.indexOf` 回退 0 的问题会放大此处）。真机未复现（1 小时窗口未在测试内触发）。标注疑似。

---

## 二、真机交叉验证（前几轮证据复用）

| 审核项          | 真机证据                                           | 结论                          |
| ------------ | ---------------------------------------------- | --------------------------- |
| 播放列表缓存命中跳过网络 | 冷启动首片 699ms、无"正在加载播放列表"                        | 缓存命中路径工作正常                  |
| EPG 缓存读本地    | 第五轮进入页面无任何网络日志、无冷热差异                           | 支持 C2（SP 增长拖慢读取）            |
| EPG 失败无冷却    | 第五轮 `live.fanmingming.com` DNS 超时日志每 0.1~2s 刷屏 | 失败结果不进缓存 → 反复重试（与 C1/C2 同源） |
| 缓存清除         | 第五轮 clearCache 流程验证过                           | clearAll 路径正确               |
| 台标下载         | 首页/指南台标正常显示                                    | LogoRepo 缓存工作正常             |

---

## 三、汇总与优先级

| 编号 | 问题                                | 标注         | 等级 |
| -- | --------------------------------- | ---------- | -- |
| C1 | EPG CACHE/LOADING 无同步，主线程+线程池并发   | 疑似问题       | 中等 |
| C2 | EPG gc() 仅手动触发，启动/定时不调用 → SP 无限增长 | **确定 bug** | 中等 |
| C3 | 播放列表缓存无 TTL                       | 优化建议       | 轻微 |
| C4 | 缓存 key `Math.abs(hashCode)` 碰撞/溢出 | 疑似问题       | 轻微 |
| C5 | clearAll 清空整个 sp + 时间戳清理耦合在外      | 优化建议       | 轻微 |
| C6 | 台标磁盘缓存无过期/容量上限                    | 优化建议       | 轻微 |
| C7 | 定时更新重建频道表可能与用户操作竞争                | 疑似问题       | 中等 |

**修复优先级**：P1 = C2（启动补 gc）；P2 = C1（并发安全）、C7（重建表同步）；P3 = C3/C4/C5/C6。

**总体评价**：缓存架构设计总体合理（分级缓存、校验后覆盖、归属校验、有效期计算均为正向设计）。主要短板集中在 EPG 缓存的**生命周期管理**（gc 不自动、并发无保护、失败不冷却三者叠加），这与第五轮"列表页进入慢""EPG 日志刷屏"两个真机现象共同指向同一根因簇。
