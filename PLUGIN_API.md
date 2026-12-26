# GPSHP 插件接口说明（Plugin Gateway v1，BETA）

> 状态：实验性功能（BETA），默认关闭。协议与能力随时可能调整或移除。
> 本文档描述的是「插件系统」的受控网关：GPSHP 不加载插件代码、不向插件暴露轨迹文件或坐标。

## 1. 定位与安全模型（信用规则）

- 插件是**独立安装的第三方 App**，只能通过 Android Binder 调用 GPSHP 的网关服务，不注入代码、不动态加载 dex。
- **默认关闭**：总开关在「更多功能 → 实验性功能（BETA）」，插件系统开关在「实验性功能」面板内；两者都打开才生效。
- **关闭即断**：
  - 清单中 `PluginGatewayService` 声明 `android:enabled="false"`；
  - 开启插件系统时应用调用 `setComponentEnabledSetting(ENABLED)`，关闭时 `DISABLED`，其他应用无法解析或绑定该服务；
  - 每次 `onBind` 与每次 `onTransact` 都重新校验开关、调用方包名、签名与能力位；关闭瞬间，已持有 Binder 的插件后续调用全部返回 `RESULT_DISABLED`。
- **按包名 + 签名授权**：用户必须在 GPSHP 内逐个授权插件，授权记录绑定插件签名证书的 SHA-256；插件换签名（重打包、非官方更新）后授权自动失效。
- **能力最小化**（v1）：
  | 能力 | 位 | 说明 |
  |---|---|---|
  | `CAP_STATUS` | `1` | 读取记录状态摘要：是否记录中 / 暂停 / 运动类型 / 运动用时 / 距离 / 点数 / 当前心率 / 平均心率 / 卡路里。**不含坐标、不含轨迹文件、不含历史记录**。 |
  | `CAP_CONTROL` | `2` | 控制**已开始**的记录：暂停 / 继续 / 计圈 / 停止并保存。 |

  插件**不能启动新记录**、不能读取坐标或 `.data` 文件、不能修改设置。
- 授权记录保存在独立偏好文件（`gpshp_plugins`），不随备份 / 恢复导出。
- 每次调用写入本机原样日志（`EVENT|PLUGIN_CALL|pkg=…|cmd=…|result=…`，不含敏感数据）。

## 2. 插件 App 需要的声明

插件 App 在自己的清单中：

1. 任意一个 Activity（通常是启动页）声明发现用 action，GPSHP 用它列出可授权插件：

```xml
<intent-filter>
    <action android:name="com.gpshp.tracker.action.PLUGIN" />
</intent-filter>
```

2. 绑定网关服务时使用显式组件与 action：

```java
Intent i = new Intent("com.gpshp.tracker.action.PLUGIN_GATEWAY");
i.setComponent(new ComponentName("com.gpshp.tracker",
        "com.gpshp.tracker.PluginGatewayService"));
bindService(i, conn, Context.BIND_AUTO_CREATE);
```

用户在 GPSHP 中开启插件系统并授权该插件后，绑定才会成功；否则 `bindService` 返回 `false`。

## 3. 协议

Binder 描述符：`com.gpshp.tracker.plugin.IGateway`

| 事务号 | 名称 | 输入 | 输出（顺序） |
|---|---|---|---|
| 1 | `TX_HANDSHAKE` | 仅接口令牌 | `int status`, `int apiVersion`, `int caps`, `String message` |
| 2 | `TX_REQUEST` | 接口令牌 + `String cmd` | `int status`, `String message`, `String data` |

所有调用先执行 `reply.writeNoException()`；客户端先 `reply.readException()` 再按上表读取。`status` 取值：

| 值 | 含义 |
|---|---|
| 0 | `RESULT_OK` |
| 1 | `RESULT_ERROR` |
| 2 | `RESULT_DENIED`（未授权 / 签名变更 / 能力不足） |
| 3 | `RESULT_DISABLED`（插件系统已关闭） |
| 4 | `RESULT_UNSUPPORTED`（未知命令） |
| 5 | `RESULT_PERMISSION` |

当前 `API_VERSION = 1`。客户端应检查握手返回的 `apiVersion`，不兼容时停止调用。

### 命令

| `cmd` | 所需能力 | 说明 |
|---|---|---|
| `status` | `CAP_STATUS` | 返回状态摘要（`key=value` 每行一项） |
| `pause` | `CAP_CONTROL` | 暂停当前记录（已暂停时返回成功） |
| `resume` | `CAP_CONTROL` | 继续当前记录（未暂停时返回失败） |
| `lap` | `CAP_CONTROL` | 手动计圈（暂停中失败） |
| `stop` | `CAP_CONTROL` | 停止并保存当前记录 |

`status` 的 `data` 示例：

```
running=1
paused=0
workout=RUN
elapsed_s=125
distance_m=432
points=48
hr_bpm=0
avg_hr_bpm=0
kcal=26
api=1
```

`running=0` 时其余统计为上次值或 0；插件控制类命令在 `running=0` 时一律返回 `RESULT_ERROR`。

### 客户端示例（Java）

```java
static final String DESCRIPTOR = "com.gpshp.tracker.plugin.IGateway";

Bundle call(IBinder gateway, String cmd) throws Exception {
    Parcel data = Parcel.obtain();
    Parcel reply = Parcel.obtain();
    try {
        data.writeInterfaceToken(DESCRIPTOR);
        if (cmd != null) data.writeString(cmd);
        boolean ok = gateway.transact(cmd == null ? 1 : 2, data, reply, 0);
        if (!ok) return null;
        reply.readException();
        int status;
        Bundle out = new Bundle();
        if (cmd == null) {
            status = reply.readInt();
            out.putInt("status", status);
            out.putInt("apiVersion", reply.readInt());
            out.putInt("caps", reply.readInt());
            out.putString("message", reply.readString());
        } else {
            status = reply.readInt();
            out.putInt("status", status);
            out.putString("message", reply.readString());
            out.putString("data", reply.readString());
        }
        return out;
    } finally {
        reply.recycle();
        data.recycle();
    }
}
```

（实际使用时请放在后台线程，不要阻塞主线程。）

## 4. 限制与已知问题

- v1 不允许插件启动新记录（避免后台静默启动定位 / 录音类隐私风险，也避开 Android 12+ 后台启动前台服务的限制）。
- 状态快照在 GPSHP 记录服务内更新，插件调用 `status` 可能比真实状态滞后 1 秒左右。
- 插件系统关闭时不会自动撤销已有授权，但所有调用都会被拒绝；重新开启后已授权插件可继续使用。
- 卸载插件后其授权记录仍在；可在「授权插件」里看到「已授权」但无法调用（签名取不到），建议手动撤销，或使用「撤销全部」。
- 部分 ROM 会限制后台绑定服务；若绑定失败，请确认 GPSHP 未被强行停止、插件系统已开启且已授权。

## 5. 变更记录

- **v1（GPSHP v1.9.3）**：初始协议；两项能力（状态摘要 / 控制已开始的记录）；Binder 网关默认禁用；按包名 + 签名授权。

## 6. JSON 声明式插件（v1.9.4，BETA）

除第三方 App 通过 Binder 网关调用外，插件系统还支持**声明式 JSON 插件**。与上面的 App 插件不同：
JSON 插件不是 App、不执行任何代码，只描述一个「调试信息浮窗」；由 GPSHP 解析 JSON 并渲染，数据全部来自宿主白名单。

### 6.1 默认安装的「调试工具」

- 内置插件 `debug_tool`，名称「调试工具」，version `1.0`，type `overlay`，标题「调试信息」，刷新 1000 ms，12 个字段。
- 定义文件：`res/raw/debug_tool_plugin.json`（首部即 `{`，UTF-8 JSON 对象）。
- 默认已安装，不需手动加载；**插件系统关闭（或实验性功能总开关关闭）时不启用**，浮窗立即收起且无法打开。
- 打开方式：实验性功能 → 插件系统 →「JSON 插件」→ 点击「内置 · 调试工具」。打开后在应用内屏幕顶部出现可移动浮窗，按住拖动，右上角 × 关闭；不申请系统悬浮窗权限（不会盖到其他 App 上）。
- 浮窗位置 / 开关不持久化：重新打开应用后需要再次点击打开。

### 6.2 插件 JSON 格式

```json
{
  "gpshp_plugin": 1,
  "id": "debug_tool",
  "name": "调试工具",
  "version": "1.0",
  "type": "overlay",
  "overlay": {
    "title": "调试信息",
    "refresh_ms": 1000,
    "fields": ["time", "position", "record", "plugin_api"]
  }
}
```

校验规则（不满足时加载失败并显示原因）：

| 字段 | 必填 | 规则 |
|---|---|---|
| 文件首部 | 是 | 去掉 BOM / 空白后第一个字符必须是 `{`（纯 JSON 对象）；文件 ≤ 64 KB |
| `gpshp_plugin` | 是 | 整数 `1` |
| `id` | 是 | 小写字母开头，仅 `a-z 0-9 _`，1–32 位；`debug_tool` 为内置保留，用户插件不能覆盖 |
| `name` | 是 | 1–24 字 |
| `version` | 否 | 字符串或数字，≤16 字符，默认 `1.0` |
| `type` | 是 | 仅 `overlay`（大小写不敏感） |
| `overlay.title` | 否 | 浮窗标题，≤20 字，默认取 `name` |
| `overlay.refresh_ms` | 否 | 整数，自动钳位到 500–5000，默认 1000 |
| `overlay.fields` | 是 | 非空数组，≤16 项；仅接受下表白名单字段，未知字段忽略，重复去重；全部未知则拒绝 |

白名单字段（内容由宿主提供，插件无法读取任意数据）：

| 字段 | 含义 |
|---|---|
| `time` | 当前时间 `HH:mm:ss` |
| `position` | 最近定位经纬度（无定位显示 `—`） |
| `accuracy` | 最近定位精度（± 米） |
| `satellites` | GPS / 北斗卫星数 |
| `speed` | 最近定位速度（m/s） |
| `bearing` | 罗盘方位角（0–359°） |
| `hr` | 当前心率与平均心率（未连接显示 `—`） |
| `record` | 记录状态：未开始 / 记录中 / 已暂停 |
| `points` | 轨迹点数 |
| `distance` | 累计距离（<1 km 用 m，否则 km） |
| `plugin_api` | 插件 API 开关与已授权插件数量 |
| `nearby` | 周围广播开关、半径、发现设备数 |

### 6.3 加载、存储与移除

- 入口：实验性功能 → 插件系统 →「JSON 插件」→「＋ 加载 JSON 插件文件…」，通过系统文件选择器选择 `.json`。
- 插件系统关闭时：不能加载、不能打开；已安装列表仍显示但所有插件处于未启用状态。
- 用户加载的插件保存在独立偏好文件 `gpshp_json_plugins`（键 `plugin_<id>` = 原始 JSON），**不随备份导出**，最多额外 8 个；可在「移除已加载的 JSON 插件…」中逐个移除。
- 仅应用内浮层：不注入代码、不解析脚本、不访问文件 / 网络，`fields` 仅决定显示哪些宿主字段。

### 6.4 变更记录

- **v1.9.4**：新增 JSON 声明式插件与内置「调试工具」；默认安装、插件系统关闭即停用。
