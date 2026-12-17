package com.cctv.live;

import android.content.Context;

import com.dokar.quickjs.QuickJs;
import com.dokar.quickjs.QuickJsKt;
import com.dokar.quickjs.binding.FunctionBinding;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineDispatcher;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.Dispatchers;

/**
 * VOD-P3a：QuickJS 引擎的 Java 适配层。
 *
 * 设计要点（全部经 JVM 实测 + d8 验证）：
 *  1. QuickJs.evaluate() 是 Kotlin suspend 函数，Java 侧用 runBlocking + Continuation 透传转同步；
 *  2. 引擎在后台线程惰性初始化，evaluate 用 synchronized 串行化（QuickJS 非线程安全）；
 *  3. 桥接用同步 FunctionBinding（defineBinding），fetch 内部走 {@link Http}，因 JS 执行已在后台线程；
 *  4. 不引入 kotlinc、不引入 AndroidX，纯 Java，API23 兼容。
 *
 * 与直播体系完全隔离：本类只被点播 provider 解析使用，不触碰 Channels/播放器状态机。
 */
public final class VodJs {

    public interface JsCb {
        void onResult(String json, String err);
    }

    private static final Object LOCK = new Object();
    private static VodJs INSTANCE;
    private static String INIT_ERR;

    private final Context ctx;
    private QuickJs engine;
    private final CoroutineDispatcher dispatcher;
    private String bridgeResult;      // __vodOnDone 收集的结果 JSON
    private String bridgeErr;
    private volatile boolean ready;

    private VodJs(Context c) {
        this.ctx = c.getApplicationContext();
        this.dispatcher = Dispatchers.getIO();
    }

    /** 后台线程惰性初始化；重复调用幂等。 */
    static void init(Context c) {
        synchronized (LOCK) {
            if (INSTANCE != null || INIT_ERR != null) return;
            final VodJs inst = new VodJs(c);
            new Thread(new Runnable() {
                public void run() {
                    try {
                        inst.buildEngine();
                        inst.ready = true;
                        Diag.log("VodJs engine ready");
                    } catch (Throwable t) {
                        INIT_ERR = t.getClass().getSimpleName() + ": " + t.getMessage();
                        Diag.log("VodJs init failed: " + INIT_ERR);
                    }
                }
            }, "vod-js-init").start();
            INSTANCE = inst;
        }
    }

    static boolean isReady() {
        synchronized (LOCK) { return INSTANCE != null && INSTANCE.ready; }
    }

    static String initError() {
        synchronized (LOCK) { return INIT_ERR; }
    }

    /**
     * 同步执行脚本并返回字符串结果。必须在后台线程调用（runBlocking 会阻塞当前线程）。
     */
    static String eval(String script) throws Exception {
        final VodJs self;
        synchronized (LOCK) {
            self = INSTANCE;
            if (self == null || !self.ready) throw new IllegalStateException("VodJs not ready: " + INIT_ERR);
        }
        return self.evalInternal(script, "vod.js");
    }

    /**
     * 加载 provider 源码并调用 getStreams(id,type,s,e)，返回结果 JSON。
     * 内部覆盖 bridgeResult 收集点播回调。必须在后台线程调用。
     */
    static String callProvider(String source, String id, String type, Integer season, Integer ep) throws Exception {
        final VodJs self;
        synchronized (LOCK) {
            self = INSTANCE;
            if (self == null || !self.ready) throw new IllegalStateException("VodJs not ready: " + INIT_ERR);
        }
        final String boot = self.readAsset("cctv_vod/bridge.js");
        // 用返回值模式：evaluate 的 awaitPromise=true 让引擎等待 Promise resolve 并解包为 JSON 字符串，
        // 不依赖 __vodOnDone 回调的时序（同步 fetch 下 Promise 链在 evaluate 内即可完成）。
        final String call = "(function(){\n"
                + "  var module = {exports:{}};\n"
                + "  var exports = module.exports;\n"
                + "  (function(){\n" + source + "\n})();\n"
                + "  var gs = (module.exports && module.exports.getStreams) || (typeof getStreams==='function' ? getStreams : null);\n"
                + "  if (typeof gs !== 'function') { __vodOnDone('[]', 'no getStreams'); return null; }\n"
                + "  var s = " + (season == null ? "null" : season.toString()) + ";\n"
                + "  var e = " + (ep == null ? "null" : ep.toString()) + ";\n"
                + "  Promise.resolve()\n"
                + "    .then(function(){ return gs(" + jsStr(id) + ", " + jsStr(type) + ", s, e); })\n"
                + "    .then(function(v){ __vodOnDone(JSON.stringify(v || []), null); return null; })\n"
                + "    .catch(function(err){ __vodOnDone('[]', String(err && (err.stack || err.message) || err)); return null; });\n"
                + "  return null;\n"
                + "})();\n";
        synchronized (self) {
            // P3b 真机实证：quickjs-kt 0.14.0 的 evaluateInternal(awaitPromise=true) 不返回
            // Promise 解包后的值（最小 mock 也返回 []），但会驱动 job 队列。因此结果改由
            // __vodOnDone 回调采集；awaitPromise 仍保留为 true 以确保 .then 被执行。
            self.bridgeResult = null;
            self.bridgeErr = null;
            self.evalInternalAwait(boot + "\n" + call, "provider.js", true);
            if (self.bridgeErr != null && !"null".equals(self.bridgeErr)) {
                Diag.log("VodJs provider error: " + self.bridgeErr);
            }
            return self.bridgeResult == null ? "[]" : self.bridgeResult;
        }
    }

    private void buildEngine() {
        // QuickJs.create(dispatcher) 走 Companion.create —— 实测 API
        try {
            engine = QuickJs.Companion.create(dispatcher);
        } catch (Exception e) {
            throw new RuntimeException("QuickJs.create failed: " + e.getMessage(), e);
        }
        // P3b：trybox provider 本地实测约 17.6s（TMDB + Redis + serverFn 三次往返），
        // 电视端更慢；同时 bridge.js 的 setTimeout 不再触发 Promise.race 超时分支，
        // 因此硬超时完全交给引擎。60s 覆盖最慢链路，仍由后台线程执行、不卡 UI。
        engine.setEvaluationTimeoutMillis(60000L);
        engine.setMemoryLimit(64L * 1024 * 1024);

        // 结果回调：JS 侧 __vodOnDone(json, err)
        engine.defineBinding("__vodOnDone", new FunctionBinding<Object>() {
            public Object invoke(Object[] args) {
                bridgeResult = args != null && args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "[]";
                bridgeErr = args != null && args.length > 1 && args[1] != null ? String.valueOf(args[1]) : null;
                return null;
            }
        });
        // console.log/error/warn
        engine.defineBinding("__vodLog", new FunctionBinding<Object>() {
            public Object invoke(Object[] args) {
                StringBuilder sb = new StringBuilder();
                if (args != null) for (Object o : args) sb.append(String.valueOf(o));
                Diag.log("VodJs.console: " + sb);
                return null;
            }
        });
        // fetch(url, method, headersJson, body) -> 同步 HTTP，返回 {ok,status,text,headersJson}
        engine.defineBinding("__vodFetch", new FunctionBinding<Object>() {
            public Object invoke(Object[] args) {
                try {
                    String url = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
                    String method = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "GET";
                    String headersJson = args.length > 2 && args[2] != null ? String.valueOf(args[2]) : "{}";
                    String body = args.length > 3 && args[3] != null ? String.valueOf(args[3]) : null;
                    return VodFetch.fetch(ctx, url, method, headersJson, body);
                } catch (Throwable t) {
                    return "{\"ok\":false,\"status\":0,\"text\":\"\",\"error\":" + jsStr(t.getMessage()) + "}";
                }
            }
        });
    }

    /** runBlocking 透传 Continuation，把 suspend evaluate 转为 Java 同步调用。 */
    private String evalInternal(String code, String name) throws Exception {
        Object r = evalInternalAwait(code, name, false);
        return r == null ? "" : String.valueOf(r);
    }

    /** 同上，但可指定 awaitPromise（true 时引擎等待 Promise resolve 并解包结果）。 */
    @SuppressWarnings("unchecked")
    private Object evalInternalAwait(String code, String name, final boolean awaitPromise) throws Exception {
        final String codeF = code, nameF = name;
        final QuickJs qjs = engine;
        return BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE,
                new Function2<CoroutineScope, Continuation, Object>() {
                    public Object invoke(CoroutineScope scope, Continuation cont) {
                        // evaluateInternal 与 evaluate 语义相同（后者仅多一层泛型包装，Kotlin 2.3.0
                        // 元数据使 javac 无法解析其 suspend 重载），这里透传外层 continuation。
                        Continuation<Object> c = (Continuation<Object>) cont;
                        return qjs.evaluateInternal(codeF, nameF, awaitPromise, c);
                    }
                });
    }

    private String readAsset(String path) {
        InputStream in = null;
        try {
            in = ctx.getAssets().open(path);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            Diag.log("VodJs readAsset failed " + path + ": " + t.getMessage());
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignore) {}
        }
    }

    /** JS 字符串字面量（含引号转义）。 */
    static String jsStr(String s) {
        if (s == null) return "''";
        StringBuilder b = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') b.append("\\\\");
            else if (c == '\'') b.append("\\'");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else b.append(c);
        }
        return b.append('\'').toString();
    }

    /** 供自检/外部：读取 bridge.js 源码。 */
    static String readBridgeAsset() {
        synchronized (LOCK) {
            if (INSTANCE == null) return "";
            return INSTANCE.readAsset("cctv_vod/bridge.js");
        }
    }

    /** 供自检：引擎版本（同步 getter，非 suspend）。 */
    static String version() {
        synchronized (LOCK) {
            if (INSTANCE == null || INSTANCE.engine == null) return null;
            return INSTANCE.engine.getVersion();
        }
    }
}
