# VOD 阶段 1 · 数据贯通

分支 `vod-preview`，版本仍 V10.60（未改 versionCode，测试分支功能未上线）。

## 改动文件
- 新增 `src/com/cctv/live/Vod.java`：数据模型（Item/Video/Stream/Progress/Catalog/Source）
- 新增 `src/com/cctv/live/VodApi.java`：Stremio 协议 URL 拼装 + 纯 JSON 解析
- 新增 `src/com/cctv/live/VodService.java`：缓存→网络→解析门面 + 后台自检
- 新增 `src/com/cctv/live/VodRepo.java`：源配置/进度 SharedPreferences + 分级缓存（内存 LRU + 磁盘）
- 修改 `src/com/cctv/live/MainActivity.java`：onCreate 加 `VodRepo.init(this)`；
  intent `--es vodselftest 1` 触发 `VodService.selfTest()`
- 新增 `docs/VOD-DESIGN.md`：完整设计与后续规划

## 构建
`build.sh` 编译通过（javac/d8/zipalign/apksigner 全绿，签名 Verifies）。
本机 android.jar 为 API37（CI 用 API23）；新代码仅用 org.json / SharedPreferences / Thread / File，
均 API23 之前可用，真机 API23 兼容性待装机确认。

## 解析验证（本机 JVM + 真实 Cinemeta 响应，2026-12-17）
用项目内置 JDK11 + 真实 org.json 编译运行 VodApi，喂真实 HTTP 抓包：

```
catalog items=50 first=You Can See Everything id=tt45368240 poster=https://images.metahub.space/...
movie name=The Shawshank Redemption backdrop=... runtime=142 min rating=9.3
series name=Game of Thrones videos=128
S1E1=Winter Is Coming released=2011-04-18T05:00:00.000Z specials(season0)=55
streams(html)=0 (expect 0)
```

结论：
- catalog / movie meta / series meta 三条解析路径字段正确。
- `number`→episode、`firstAired`→released 兼容生效；season=0 特辑可识别。
- Cinemeta stream 返回 HTML 错误页 → 容错为 0 条，不抛异常（已修正 parseStreams）。

## 待验证（设备恢复后）
TV `t.v:5555` 当时 adbd 卡在 offline（ping 通、`adb reconnect offline` 未恢复）。
设备恢复后执行：
```
adb -s t.v:5555 install -r cctv-live.apk
adb -s t.v:5555 logcat -c
adb -s t.v:5555 shell am start -n com.cctv.live/.MainActivity --es vodselftest 1
adb -s t.v:5555 logcat -d -s CCTV:I | grep VOD-SELFTEST
```
预期日志：`manifest catalogs=N` / `catalog items=50` / `meta movie=... videos=0` /
`meta series=Game of Thrones videos=128` / `streams(movie)=0` / `完成 ✓`。

## 说明
- 阶段 1 不改 UI、不接播放器，直播功能零影响（仅多一次 VodRepo.init）。
- 未提交推送：这是 vod-preview 测试分支的阶段性成果，按项目约定待确认后再留痕。
