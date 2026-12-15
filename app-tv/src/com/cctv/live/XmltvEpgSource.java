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
                Map<String, String> h = new HashMap<String, String>();
                h.put("User-Agent", Sources.globalUa());
                // V10.33：按字节流读取，gzip 魔数(1f 8b)判断，流式解压解析，低内存。
                byte[] raw = Cctv.httpGetBytes(url, h, 25000);
                if (raw == null || raw.length < 100) throw new Exception("XMLTV 为空");
                boolean gz = raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B;
                data = XmlTv.parse(new ByteArrayInputStream(raw), gz);
                XmlTv.set(url, d, data);
                Diag.log("XMLTV " + (gz ? "gzip " : "") + raw.length + "B → "
                        + data.programs.size() + " 频道");
            } catch (Throwable t) {
                XmlTv.abortLoad();
                Diag.log("EPG XMLTV 解析失败: " + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : " " + t.getMessage()));
                return null;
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

    public boolean available(String d, String tag) {
        List<EpgRepo.Program> got = fetch("cctv1", d, tag);
        return got != null && !got.isEmpty();
    }
}
