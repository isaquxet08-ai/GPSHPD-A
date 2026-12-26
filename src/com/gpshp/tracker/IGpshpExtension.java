package com.gpshp.tracker;

/**
 * v1.9.11 扩展插件（DEX）入口接口。
 *
 * 定位：
 *  · 扩展插件是一个 .dex 字节码文件（d8 编译产出），放入 GPSHP/BETA/plugins/ext/；
 *  · .dex 里必须有且仅有一个类实现本接口，宿主扫描到后实例化并调用；
 *  · 扩展插件可执行任意 Java 代码，能力远大于 JSON 声明式插件——因此门槛更高：
 *      实验性功能总开关 → 插件系统开关 → 可额外扩展插件批准 → 额外内容插件执行命令批准
 *      → 逐插件授权（绑定 .dex 内容 SHA-256 指纹，内容改了自动失效）；
 *  · 宿主只通过 {@link GpshpHost} 门面与插件交互，不传入 Context / 文件句柄 / 网络对象；
 *  · 但 DEX 反射仍可能绕过门面，扩展插件本质不受官方可控，风险由安装者承担。
 *
 * 生命周期：
 *  onLoad   —— 宿主实例化后调用一次，插件在此调 host.register(id,name,version) 自报元数据；
 *  onCommand —— 宿主转发的命令调用（来自受控面板 / 规则触发 / 用户操作）；
 *  onUnload —— 宿主卸载时调用，插件清理资源。
 *
 * 插件作者约定：
 *  · 实现类可自由命名，宿主扫描 .dex 里所有类找本接口的实现；
 *  · .dex 里实现本接口的类应只有一个，否则取第一个并记日志；
 *  · 构造函数必须是无参 public，否则无法实例化。
 */
public interface IGpshpExtension {

    /**
     * 加载时调用：插件在此向宿主自报 id / name / version，并可保存 host 引用供后续使用。
     *
     * @param host 宿主门面（受限能力，不暴露 Context）
     * @return null 表示加载成功；非空字符串表示加载失败原因（宿主将记录并卸载）
     */
    String onLoad(GpshpHost host);

    /**
     * 执行一条命令。
     *
     * @param command 命令名（小写，由宿主或受控面板传入）
     * @param args    命令参数（可为空数组，不为 null）
     * @return 命令结果文本（可为空串）；返回 null 表示该命令不支持
     */
    String onCommand(String command, String[] args);

    /**
     * 卸载时调用，插件清理资源、停止后台动作。宿主调用后不再持有插件实例。
     */
    void onUnload();
}
