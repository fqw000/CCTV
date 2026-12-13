# 接口与参数速查

> 供改代码时对参数用。所有接口都是 HTTP/1.1 明文可达（TLS 也支持），UA 统一 `qqlive`。

---

## 1. `bkliveinfo`（主线路取票）

```
POST https://bkliveinfo.ysp.cctv.cn/?<query>
```

| 参数 | 值 | 说明 |
|---|---|---|
| `cKey` | 自签（见第 5 节） | 必填 |
| `guid` | 随机 16 hex | 必填 |
| `livepid` | 如 `600001859` | 频道 ID |
| `cnlid` | 如 `2024078201` | 频道内容 ID，**必须与 livepid 严格配对** |
| `defn` | `fhd` / `hd` / `sd` | 清晰度，`fhd` 由服务端决定出 1080P |
| `platform` | `4330403` | |
| `flowId` | uuid + `_4330403` | |

**响应关键字段**：`iretcode`（0 成功）、`playurl`、`backurl_list`、`defn`、`encrypt`、`vkey`、`formats`。

**错配任一项 → `iretcode=400`。** 实测 5 组交叉错配全部 400，无法用 `livepid` 反推 `cnlid`。

---

## 2. `liveinfo`（官方 iOS 端，用来换 cnlid）

```
GET https://liveinfo.ysp.cctv.cn?guid=&device=iPhone&livepid=&platform=4330403&cKey=
```

**只传 `livepid`，服务端在响应里回填 `cnlid`** —— 这是新增卫视的唯一途径：
用官方 App 播一次 → 抓 HAR → 取响应里的 `(livepid, cnlid)` → 填进 `BkChannel.ch()`。

> ⚠ 这个 URL 没有路径（`https://host?k=v`）。`Http.java` 曾因此把请求行写成 `GET ?k=v` 被判 400，
> 已修为缺省补 `/`。

---

## 3. VDN 官网线路（备用，仅央视）

```
GET https://vdnx.live.cntv.cn/api/v3/vdn/live?channel=cctv2&vn=1&pdrm=1&uid=&hbss=<ms>
Header: auth-key: <ts>-<rand>-md5(channel+ts+rand+SALT)
Referer: https://tv.cctv.com/
```

| 常量 | 值 |
|---|---|
| `SALT` | `a4220a71b31746908fa3e7fdd7a6852a` |

**特性**：720P、**H5E 加密（视频加密 / 音频不加密）**、**没有卫视频道**（`ack!=yes: 该视频不存在`）。
→ 这就是「有声音没画面」和「卫视全黑」的成因。

> **H5E 解密的当前进度（未解决）**：加密结构已全部拆开（TEA-16 / 4 字节 G 变换 / 起点 RBSP 32 / 无 type25 门控），
> cell 间距 `stride` 没有闭式公式，但**可以离线盲试**（判据见 `H5E-STATUS.md` 5.2），
> 且是**分片级**参数、IDR 求出后整片复用。APK 内仍用旧的决策树拟合（type1 55% / type5 27%），故线上仍花屏。
> 工程完成度约 85%：stride 可离线盲求，且**整片复用**（P slice 不需要单独求），
> 6 频道 11 分片里 9 片画面完全清晰；剩体育类高码率流有局部块状错位，
> 详见 [`H5E-STATUS.md`](H5E-STATUS.md)。**注意：APK 内跑的还是旧的拟合树，所以真机仍会花屏。**

---

## 4. 其它（与本项目基本无关，避免走错方向）

| 接口 | 用途 | 备注 |
|---|---|---|
| `playvinfo.ysp.cctv.cn/playvinfo?vid=` | **点播** | 单 MP4 + Range 伪流式，480P，与直播无关 |
| `api.cntv.cn/epg/getEpgInfoByChannelNew` | EPG 节目单 | 按天返回，只支持当天 |
| `jacc.ysp.cctv.cn` | App 地方台列表 | JCE 二进制 RPC，`jcegodid: 24797`，无 URL 路径 |

---

## 5. cKey 签名结构（`BkChannel.ckey()`）

```
body = MAGIC + u32(platform) + u32(0) + u32(ts)
       + lp("dcgh") + lp("_zj1A5Gh6QYcxWjIUGos2w==") + lp(APPVER) + lp(cnlid) + lp(guid)
       + u32(1) + u32(1)
       + lp(uid) + lp("nil") + lp(uuid) + lp("nil") + lp("v0.1.000")
       + lp("com.cctv.yangshipin.app.iphone") + lp(platform) + lp("ex_json_bus") + lp("ex_json_vs")
       + lp(guard)
pkt  = u16(len(body)) + body
pkt[18:22] = u32(checksum(pkt))
enc  = TEA(pkt) + u32(checksum(pkt))
for i: enc[i] ^= XOR_MASK[i & 15]
cKey = "--01" + base64(enc).replace("+","_").replace("/","-").strip("=")
```

| 常量 | 值 |
|---|---|
| `CK_PLATFORM` | `4330403` |
| `CK_APPVER` | `V8.22.1035.3031` |
| TEA 密钥 | `59b2f7cf725ef43c34fdd7c123411ed3` |
| XOR 掩码 | `110DBEC10C23E7D2E56A1CAD6914EF1B` |

**注**：曾尝试解密官方 HAR 里的 cKey（TEA / GTEA / GXOR 全试过），未还原成功；
但**不需要解密** —— 自签就能调通 `bkliveinfo`。

---

## 6. 请求头

```
User-Agent: qqlive
Referer: https://live.cctv.cn/
Accept: application/vnd.apple.mpegurl,application/json,*/*
```

实测：UA 换成浏览器 / 空 / stagefright 在机房出口也能 200，`Referer` 与 query 必须保留。

---

## 7. vkey 语义

| 性质 | 结论 |
|---|---|
| 绑定范围 | **只签文件名**，不绑设备、不绑 UA |
| 跨集群 | **路径级，跨 CDN 集群通用**（三个域名都能用同一张票） |
| 有效期 | `vkey_renew_interval=14400`（4 小时），App 内缓存 25 分钟 |
| 去掉 vkey | 403 |
| 改文件名 | 403 |

---

## 8. CDN 集群识别（看响应头 `Via`）

| Via 片段 | 集群 | 回源 |
|---|---|---|
| `live3.l2na63-2` / `live15.l2nm89-1` | 直播 L2 | ✅ 正常 |
| `ens-cache*.cn7444` | 边缘安全 | ❌ 常返回 `403(403666)` |
| `ens-vcache*.cn5275` | 边缘安全 | ❌ 常返回 `403(403666)` |
| `cache*.cn7783` | 边缘安全 | ❌ 常返回 `403(403666)` |

`403666` = **回源 403 透传码**。看到它先想「节点 / 出口IP / 协议族」，不要想「票过期」。

---

## 9. 频道表（52 路）

### 央视与国际频道

| key | cnlid | livepid |
|---|---|---|
| `cctv1` | `2024078201` | `600001859` |
| `cctv10` | `2024078701` | `600001805` |
| `cctv11` | `2027248701` | `600001806` |
| `cctv12` | `2027248801` | `600001807` |
| `cctv13` | `2029797201` | `600001811` |
| `cctv15` | `2027249001` | `600001815` |
| `cctv16` | `2027249101` | `600098637` |
| `cctv17` | `2027249401` | `600001810` |
| `cctv2` | `2024075401` | `600001800` |
| `cctv3` | `2024068501` | `600001801` |
| `cctv4` | `2029797101` | `600001814` |
| `cctv4k` | `2029810301` | `600002264` |
| `cctv5` | `2024078401` | `600001818` |
| `cctv5plus` | `2024078001` | `600001817` |
| `cctv6` | `2013693901` | `600108442` |
| `cctv7` | `2024072001` | `600004092` |
| `cctv8` | `2029793001` | `600001803` |
| `cctv8k` | `2026774101` | `600156816` |
| `cctvchild` | `2027248901` | `600001809` |
| `cctvjilu` | `2024078601` | `600004078` |
| `cgtn` | `2024181701` | `600014550` |
| `cgtnar` | `2024182001` | `600084782` |
| `cgtndoc` | `2024182301` | `600084781` |
| `cgtnes` | `2024182101` | `600084744` |
| `cgtnfr` | `2024181801` | `600084704` |
| `cgtnru` | `2024181901` | `600084758` |

### 卫视（26 路）

| key | cnlid | livepid |
|---|---|---|
| `ahws` | `2024171401` | `600002532` |
| `bjws` | `2024052701` | `600002309` |
| `btws` | `2025990501` | `600193252` |
| `cqws` | `2024061101` | `600002531` |
| `dfws` | `2024054501` | `600002483` |
| `dnws` | `2024061501` | `600002484` |
| `gdws` | `2024060901` | `600002485` |
| `gxws` | `2024060701` | `600002509` |
| `gzws` | `2024061601` | `600002490` |
| `hainanws` | `2024055601` | `600002506` |
| `hbws` | `2024171501` | `600002493` |
| `henanws` | `2029797301` | `600002525` |
| `hubeiws` | `2024171201` | `600002508` |
| `hunanws` | `2024054801` | `600002475` |
| `jlws` | `2029360401` | `600213139` |
| `jsws` | `2024171101` | `600002521` |
| `jxws` | `2024061701` | `600002503` |
| `lnws` | `2024171301` | `600002505` |
| `scws` | `2024061401` | `600002516` |
| `sdws` | `2029787901` | `600002513` |
| `sxws` | `2029797001` | `600002498` |
| `szws` | `2024061301` | `600002481` |
| `tjws` | `2019927001` | `600152137` |
| `xjws` | `2050898601` | `600152138` |
| `ynws` | `2051121301` | `600190402` |
| `zjws` | `2024054701` | `600002520` |

> 全部实测 1920×1080 / H.264 / 明文，无 `EXT-X-KEY`。
> 卫视中 25 台双线路，兵团卫视（`btws`）单线路。
