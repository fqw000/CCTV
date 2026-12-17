package com.cctv.live;

import java.util.ArrayList;
import java.util.List;

/**
 * 点播数据模型（movie / series）。VOD-P1：纯数据结构，不依赖播放器、不依赖 AndroidX。
 *
 * 设计要点：
 *  - Item = 海报卡片 + 详情公共字段；series 的 videos[] 为分集表。
 *  - Stream = 一个可播线路；url 直连，ytId/externalUrl 为协议保留；
 *    providerId 非空表示"该线路需经本地 provider 解析"（nuvio JS 钩子，VOD-P1 只标记不执行）。
 *  - Progress = 继续观看（itemId + videoId 定位）。
 */
final class Vod {
    private Vod() {}

    static final String TYPE_MOVIE = "movie";
    static final String TYPE_SERIES = "series";

    /** 目录卡片 / 详情主体 */
    static final class Item {
        String id = "";
        String type = "";           // movie | series
        String name = "";
        String poster = "";         // 海报 URL
        String backdrop = "";       // 详情背景 URL
        String logo = "";
        String releaseInfo = "";    // "2008" / "2011-2019"
        String runtime = "";        // "120m"
        String rating = "";         // imdbRating "8.6"
        String description = "";
        String addonUrl = "";       // 来源 addon，详情页多线路聚合用
        List<String> genres = new ArrayList<String>();
        List<Video> videos = new ArrayList<Video>();
    }

    /** 分集（series 才有） */
    static final class Video {
        String id = "";             // 形如 tt0944947:1:1
        String title = "";
        String released = "";
        String thumbnail = "";
        String overview = "";
        int season = -1;            // season=0 为特辑，UI 需单列
        int episode = -1;
    }

    /** 播放线路。一个 Item/Video 可有多条（来自多个 addon）。 */
    static final class Stream {
        String name = "";           // 清晰度标注，如 "1080p"
        String description = "";
        String url = "";            // 直连播放地址
        String ytId = "";           // 协议保留：YouTube
        String externalUrl = "";    // 协议保留：外部播放器
        String headers = "";        // behaviorHints.proxyHeaders.request → "K: V|K2: V2"
        String providerId = "";     // 非空 = 需本地 provider 解析（nuvio 钩子）
        boolean notWebReady = false;
        String addonUrl = "";
        /** 连通性探测：0=未测，1=可用，2=失效（CDN 按源 IP 拒绝等）。 */
        int reachable = 0;
    }

    /** 字幕轨道（Stremio /subtitles 资源）。VideoView 不支持外挂渲染，UI 展示并记录选择。 */
    static final class Subtitle {
        String id = "";
        String url = "";
        String lang = "";
        String label = "";
        String sourceUrl = "";
    }

    /** 观看进度 */
    static final class Progress {
        String itemId = "";
        String videoId = "";
        long positionMs = 0;
        long durationMs = 0;
        boolean watched = false;
    }

    /** manifest 声明的目录入口；VOD-P4：记录来源，支持多 addon 目录聚合。 */
    static final class Catalog {
        String type = "";
        String id = "";
        String name = "";
        String sourceUrl = "";   // 来源 addon base（fav 为空）
        String sourceName = "";  // 来源显示名
    }

    /** addon 源配置 */
    static final class Source {
        String name = "";
        String url = "";            // base URL，如 https://v3-cinemeta.strem.io
        boolean builtin = false;
        boolean enabled = true;
        boolean provider = false;   // true = nuvio scrapers 仓库；false = Stremio addon
        Source(String n, String u, boolean b) { name = n; url = u; builtin = b; }
        Source() {}
    }
}
