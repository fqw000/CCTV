package com.cctv.live;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 央视官方 JSON EPG：api.cntv.cn/epg/getEpgInfoByChannelNew。 */
final class CntvEpgSource implements EpgSource {

    private static final String API = "https://api.cntv.cn/epg/getEpgInfoByChannelNew";

    public List<EpgRepo.Program> fetch(String ch, String d, String tag) {
        try {
            String url = API + "?c=" + ch + "&serviceId=tvcctv&d=" + d + "&t=json";
            Map<String, String> h = new HashMap<String, String>();
            h.put("User-Agent", Sources.globalUa());
            h.put("Referer", "https://tv.cctv.com/");
            String body = Cctv.httpGet(url, h, 15000);
            if (body == null || body.length() == 0)
                throw new EpgRepo.FetchError("HTTP 空响应 " + ch);
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONObject node = data.optJSONObject(ch);
            if (node == null) return null;
            JSONArray arr = node.optJSONArray("list");
            if (arr == null) return null;

            List<EpgRepo.Program> out = new ArrayList<EpgRepo.Program>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                long s = o.optLong("startTime", 0);
                long e = o.optLong("endTime", 0);
                String t = o.optString("title", "").trim();
                if (s <= 0 || e <= s) continue;
                out.add(new EpgRepo.Program(s, e, t.length() == 0 ? "节目" : t));
            }
            if (out.isEmpty()) return null;
            EpgRepo.save(ch, d, tag, out);
            return out;
        } catch (EpgRepo.FetchError e) {
            throw e;   // 网络/空响应：交由 EpgRepo 计入失败冷却
        } catch (Throwable t) {
            // JSON 解析等源故障同样视为网络类失败，不覆盖播放链路错误提示
            Diag.log("EPG " + ch + " 拉取失败: " + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage()));
            throw new EpgRepo.FetchError(t.getClass().getSimpleName());
        }
    }

    public boolean available(String d, String tag) {
        try {
            List<EpgRepo.Program> got = fetch("cctv1", d, tag);
            return got != null && !got.isEmpty();
        } catch (EpgRepo.FetchError e) { return false; }
    }
}
