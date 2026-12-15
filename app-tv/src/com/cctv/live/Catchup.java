package com.cctv.live;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * V10.42：第三方 catchup-source 模板展开。
 *
 * M3U 里 catchup-source 常见写法：
 *   .../timeshift.php?start={start}&end={end}
 *   .../archive?utc={utc}&lutc={lutc}&duration={duration}
 *   .../{Y}-{m}-{d}/{H}/{M}/{S}.ts        （flussonic/archive）
 *   ...?starttime={Y}{m}{d}{H}{M}{S}
 */
final class Catchup {
    private Catchup() {}

    /** 模板是否可用（至少含一个占位符）。 */
    static boolean usable(String tpl) {
        return tpl != null && tpl.indexOf('{') >= 0;
    }

    static String build(String tpl, long startSec, long endSec) {
        if (!usable(tpl) || startSec <= 0) return "";
        long now = System.currentTimeMillis() / 1000L;
        String s = tpl;
        s = s.replace("{start}", String.valueOf(startSec));
        s = s.replace("{end}", String.valueOf(endSec > startSec ? endSec : startSec + 1));
        s = s.replace("{utc}", String.valueOf(startSec));
        s = s.replace("{lutc}", String.valueOf(now));
        s = s.replace("{duration}", String.valueOf(Math.max(1, endSec - startSec)));
        s = s.replace("{Y}", f(startSec, "yyyy"));
        s = s.replace("{m}", f(startSec, "MM"));
        s = s.replace("{d}", f(startSec, "dd"));
        s = s.replace("{H}", f(startSec, "HH"));
        s = s.replace("{M}", f(startSec, "mm"));
        s = s.replace("{S}", f(startSec, "ss"));
        s = s.replace("{yyyy}", f(startSec, "yyyy"));
        s = s.replace("{MM}", f(startSec, "MM"));
        s = s.replace("{dd}", f(startSec, "dd"));
        s = s.replace("{HH}", f(startSec, "HH"));
        s = s.replace("{mm}", f(startSec, "mm"));
        s = s.replace("{ss}", f(startSec, "ss"));
        return s.indexOf('{') >= 0 ? "" : s;
    }

    private static String f(long sec, String pat) {
        SimpleDateFormat d = new SimpleDateFormat(pat, Locale.US);
        d.setTimeZone(TimeZone.getTimeZone("UTC"));
        return d.format(new Date(sec * 1000L));
    }
}
