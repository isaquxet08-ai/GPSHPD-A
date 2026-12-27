package com.gpshp.tracker;

/**
 * v1.9.11 扩展插件门面：宿主暴露给 DEX 插件的受限能力集合。
 *
 * 设计原则：
 *  · 门面是宿主与插件之间唯一的交互通道；
 *  · 不暴露 Context / 文件句柄 / 网络 / ClassLoader ——插件拿不到这些；
 *  · 能力分三档（本版为「中等」）：
 *      - 读状态：记录状态摘要（不含坐标）、是否记录中、点数、距离、心率；
 *      - 调已有动作：pause / resume / lap / stop（不能 start，不能越权启动新记录）；
 *      - 写自定义标记：往当前轨迹写带 tag/note 的标记点、写自定义字段；
 *  · 所有方法都由宿主在主线程或受控线程调用，插件不应假设线程上下文；
 *  · 插件不应长期持有 host 引用做轮询——onUnload 后 host 方法会失效（返回默认值）。
 *
 * 注意：DEX 插件可执行任意代码，门面只是「最小暴露」而非「绝对沙箱」。
 * 插件仍可能通过反射绕过门面拿到 Context，风险由安装者承担。
 */
public interface GpshpHost {

    /**
     * 插件在 onLoad 时调用，自报元数据。宿主记录后用于列表显示与日志。
     *
     * @param id      插件 id（小写字母开头，a-z 0-9 _，最长 32 位；应与 .dex 文件名一致）
     * @param name    显示名（最长 24 字）
     * @param version 版本（最长 16 字符）
     * @return true 表示宿主接受了元数据；false 表示 id 非法或已被占用
     */
    boolean register(String id, String name, String version);

    // ===================== 读状态（不含坐标） =====================

    /** 记录状态摘要文本（与受控面板 status 一致，不含坐标）。 */
    String statusSummary();

    /** 当前是否正在记录。 */
    boolean isTracking();

    /** 当前记录是否已暂停。 */
    boolean isPaused();

    /** 当前轨迹点数。 */
    int pointCount();

    /** 当前累计距离（米）。未记录或无数据返回 -1。 */
    double distanceMeters();

    /** 当前心率（bpm）。未连接返回 0。 */
    int heartRate();

    // ===================== 调用已有动作 =====================

    /**
     * 执行一个已有动作。
     *
     * @param action pause / resume / lap / stop（不支持 start）
     * @return true 表示执行成功；false 表示动作不支持或前置条件不满足（如未记录）
     */
    boolean execAction(String action);

    // ===================== 写自定义标记进轨迹 =====================

    /**
     * 往当前轨迹写一个带标签与备注的标记点（不计入距离，只记录位置 + 时间 + 标记）。
     *
     * @param tag  标签（简短，如 "water" / "rest"）
     * @param note 备注（可空）
     * @return true 表示写入成功；false 表示未在记录中或无定位
     */
    boolean markWaypoint(String tag, String note);

    /**
     * 写一个自定义字段到当前记录元数据（key-value，用于导出时附加）。
     *
     * @param key   字段名（小写字母开头，a-z 0-9 _，最长 32 位）
     * @param value 字段值（最长 128 字符）
     * @return true 表示写入成功
     */
    boolean setField(String key, String value);

    // ===================== BETA 目录文件系统（v1.9.14） =====================
    //  仅限 GPSHP/BETA/ 及其子目录；路径校验 .. 不越界；仅直接存储模式可用。
    //  为终端式扩展插件（shell.dex）提供 ls/cat/pwd 等指令的后端。

    /** 当前工作目录（相对 BETA 根的路径，根目录返回 ""，如 "plugins" 或 "plugins/rules"）。 */
    String betaCwd();

    /** 切换工作目录（相对路径，支持 .. 与 /；校验最终路径不越界 BETA 根）。 */
    boolean betaCd(String relPath);

    /** 列出目录内容（相对 cwd；null 表示当前目录）。每行一个条目，目录后加 /。失败返回错误说明。 */
    String betaLs(String relPath);

    /** 读文件内容（相对 cwd）。失败返回 null。 */
    String betaCat(String relPath);

    /** 写文件（相对 cwd，覆盖）。 */
    boolean betaWrite(String relPath, String content);

    /** 创建目录（相对 cwd，含父目录）。 */
    boolean betaMkdir(String relPath);

    /** 删除文件或空目录（相对 cwd）。 */
    boolean betaRm(String relPath);

    /**
     * v1.9.15 私有命令后端：加载 GPSHP/data/ 下的轨迹存档到主界面。
     * 仅允许纯文件名（a-z A-Z 0-9 _ . -，不含路径分隔符与 ..），
     * 支持 .data 与 .edata；加密存档由宿主弹密码框解密后加载。
     *
     * @param name 存档文件名（如 "20261227_120000.data"）
     * @return true 表示请求已送达宿主
     */
    boolean loadArchive(String name);
}
