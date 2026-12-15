package com.cctv.live;

import org.junit.Test;
import java.lang.reflect.Method;
import java.util.Map;
import static org.junit.Assert.*;

/** V10.45 单元测试：Media3 播放列表 Header 解析（反射调用私有静态方法）。 */
public class HeaderParseTest {
    @Test public void parseHeadersInjection() throws Exception {
        Method m = Media3Player.class.getDeclaredMethod("parseHeaders", String.class);
        m.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> h = (Map<String, String>) m.invoke(null,
                "User-Agent: vlc|Referer: https://example.com/|X-Key: abc");
        assertEquals("vlc", h.get("User-Agent"));
        assertEquals("https://example.com/", h.get("Referer"));
        assertEquals("abc", h.get("X-Key"));
    }

    @Test public void parseHeadersEmptyUsesDefaultUa() throws Exception {
        Method m = Media3Player.class.getDeclaredMethod("parseHeaders", String.class);
        m.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, String> h = (Map<String, String>) m.invoke(null, new Object[]{null});
        assertNotNull(h.get("User-Agent"));
    }
}
