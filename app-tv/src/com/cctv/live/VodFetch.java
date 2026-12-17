package com.cctv.live;

import android.content.Context;

import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * VOD-P3a / P3b：JS fetch 的同步 HTTP 桥接。
 *
 * 供 VodJs 的 __vodFetch binding 调用。JS 执行已在后台线程，这里用 Http.request 同步阻塞
 * 是安全的。返回序列化后的 JSON 字符串：{ok,status,text,headersJson,error}。
 *
 * P3b：jpyy / trybox provider 需要 POST（Upstash / Supabase / trybox serverFn），
 * 且用 res.status 区分 404（无结果）与其他失败，因此透传 Http.HttpError.code，
 * 不能再把"抛异常"一概记成 status=0。
 */
final class VodFetch {

    private static final int TIMEOUT = 15000;

    static String fetch(Context ctx, String url, String method, String headersJson, String body) {
        int status = 0;
        String text = "";
        String err = null;
        String m = method == null ? "GET" : method.toUpperCase(Locale.US);
        byte[] bodyBytes = null;
        if (body != null && ("POST".equals(m) || "PUT".equals(m) || "PATCH".equals(m))) {
            try { bodyBytes = body.getBytes("UTF-8"); }
            catch (UnsupportedEncodingException ignore) {}
        }
        try {
            Map<String, String> hdr = new HashMap<String, String>();
            try {
                JSONObject jo = new JSONObject(headersJson == null ? "{}" : headersJson);
                Iterator<String> it = jo.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if ("Content-Length".equalsIgnoreCase(k)) continue;   // 由 request() 按实际字节写
                    hdr.put(k, String.valueOf(jo.opt(k)));
                }
            } catch (Throwable ignore) {}
            byte[] data = Http.request(m, url, hdr, bodyBytes, TIMEOUT);
            if (data != null) {
                text = new String(data, "UTF-8");
                status = 200;
            }
        } catch (Http.HttpError e) {
            status = e.code;
            err = e.getClass().getSimpleName() + ": " + e.getMessage();
        } catch (Throwable t) {
            err = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        }
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"ok\":").append(status >= 200 && status < 300);
        sb.append(",\"status\":").append(status);
        sb.append(",\"text\":").append(jsonStr(text));
        sb.append(",\"headersJson\":\"{}\"");
        if (err != null) sb.append(",\"error\":").append(jsonStr(err));
        return sb.append('}').toString();
    }

    private static String jsonStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length() && i < 2_000_000; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
