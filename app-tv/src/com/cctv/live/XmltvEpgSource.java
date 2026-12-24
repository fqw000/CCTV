package com.cctv.live;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** XMLTV 源（e.xml / t.xml.gz）：整份只拉一次/天，按 tvg-id → 台名两级匹配。 */
final class XmltvEpgSource implements EpgSource {

    public List<EpgRepo.Program> fetch(String ch, String d, String tag) {
        Sources.EpgSource src = Sources.currentEpg();
        String url = Sources.applyRawProxy(src.url);
        XmlTv.Data data = XmlTv.get(url, d);
        if (data == null) {
            if (!XmlTv.beginLoad()) return null;
            try {
                // V10.44：下载与解析抽取为 download()，刷新时复用（失败不覆盖旧数据）
                data = download(src);
                XmlTv.set(url, d, data);
            } catch (Throwable t) {
                XmlTv.abortLoad();
                Diag.log("EPG XMLTV 解析失败: " + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : " " + t.getMessage()));
                throw new EpgRepo.FetchError(t.getClass().getSimpleName());
            }
        }
        Channels.Ch c = Channels.byKey(ch);
        String epgId = c == null ? ch : (c.epgId.length() > 0 ? c.epgId : ch);
        // V10.36：两级匹配（tvg-id 精确 → 台名去括号/去清晰度/小写后包含）
        List<EpgRepo.Program> out = XmlTv.programsFor(data, epgId,
                c == null ? "" : c.name, c == null ? "" : c.tag);
        if (out == null || out.isEmpty()) return null;
        EpgRepo.save(ch, d, tag, out);
        return out;
    }

    /** V10.44：完整下载并解析一份 XMLTV（支持 gzip），不做任何缓存写入。 */
    static XmlTv.Data download(Sources.EpgSource src) throws Exception {
        // V10.60/B4：EPG 资源路径必须是 xml 文件（含 .gz），避免把任意链接当节目单拉。
        if (!Sources.allowedEpgUrl(src.url)) throw new Exception("EPG 地址不是 xml 文件");
        String url = Sources.applyRawProxy(src.url);
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Sources.globalUa());
        // V10.33：按字节流读取，gzip 魔数(1f 8b)判断，流式解压解析，低内存。
        byte[] raw = Cctv.httpGetBytes(url, h, 25000);
        if (raw == null || raw.length < 100) throw new Exception("XMLTV 为空");
        boolean gz = raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B;
        XmlTv.Data data = XmlTv.parse(new ByteArrayInputStream(raw), gz);
        if (data == null || data.programs.isEmpty()) throw new Exception("XMLTV 未解析到节目");
        Diag.log("XMLTV " + (gz ? "gzip " : "") + raw.length + "B → " + data.programs.size() + " 频道");
        return data;
    }

    public boolean available(String d, String tag) {
        try {
            List<EpgRepo.Program> got = fetch("cctv1", d, tag);
            return got != null && !got.isEmpty();
        } catch (EpgRepo.FetchError e) { return false; }
    }
}
