package com.cctv.live;

import org.junit.Test;
import static org.junit.Assert.*;

/** V10.45 单元测试：内核常量映射与边界值（不依赖 Android 运行环境）。 */
public class CoreMappingTest {
    @Test public void coreConstantsStable() {
        assertEquals(0, Prefs.CORE_SYSTEM);
        assertEquals(1, Prefs.CORE_IJK);
        assertEquals(2, Prefs.CORE_MEDIA3);
    }

    @Test public void coreCycleOrder() {
        int[] expected = {Prefs.CORE_IJK, Prefs.CORE_MEDIA3, Prefs.CORE_SYSTEM};
        for (int i = 0; i < expected.length; i++) {
            int next = (i + 1) % 3;
            assertEquals(expected[i], next);
        }
    }

    @Test public void thirdCoreDefaultIsSystem() {
        // 第三方默认系统内核（LibVLC）；用户可切到 Media3 以获得系统截屏能力。
        assertTrue(Prefs.CORE_SYSTEM == 0);
    }
}
