package com.cctv.live;

import java.util.List;

/**
 * EPG 数据源行为接口（V10.36）。
 *
 * 注意与 {@code Sources.EpgSource} 的区别：
 * - Sources.EpgSource 是"用户配置里的一条 EPG 地址"（name / url / builtin）；
 * - 本接口是"能把频道 key 解析成节目单的解析器"，一种源一个实现。
 *
 * EpgRepo 只负责调度、缓存、回调，不再在 fetch() 里用 if/else 区分源类型。
 */
interface EpgSource {

    /** 拉取单个频道的节目单；失败返回 null 或空列表。
     *  @param ch  频道 key
     *  @param d   yyyyMMdd
     *  @param tag 当前源标识，用于本地缓存 key 隔离 */
    List<EpgRepo.Program> fetch(String ch, String d, String tag);

    /** 源是否可用：用cctv1试拉一次，不写入内存缓存。 */
    boolean available(String d, String tag);
}
