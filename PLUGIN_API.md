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

## 6. JSON 声明式插件（v1.9.4 起，BETA；v1.9.5 起内置调试工具为 Activity 窗口）

除第三方 App 通过 Binder 网关调用外，插件系统还支持**声明式 JSON 插件**。与上面的 App 插件不同：
JSON 插件不是 App、不执行任何代码，只声明要打开的界面与（可选）申请的受控能力；由 GPSHP 解析 JSON 并渲染/打开，数据全部来自宿主。

支持三种 `type`：

| type | 打开方式 | 内容 |
|---|---|---|
| `debug` | 应用内 **Activity 可移动调试窗口**（Dialog 风格浮动窗口，按住标题栏拖动、× 关闭） | 宿主底层**全部采集信息**（GNSS / 记录指标 / 全部传感器原始值 / 系统权限 / 插件状态 / 原样日志末尾） |
| `overlay` | 应用内可移动声明浮窗 | 只能从宿主 12 项白名单字段中选择显示 |
| `control`（v1.9.8） | 应用内 **Activity 可移动受控面板**（Dialog 风格浮动窗口） | 状态摘要 + 按 `actions` 声明生成的控制按钮（暂停 / 继续 / 计圈 / 停止并保存）；**打开前须用户逐项授权**，授权绑定 JSON 内容指纹 |

### 6.1 默认安装的「调试工具」是 Activity 可移动窗口

- 内置插件 `debug_tool`，名称「调试工具」，version `2.0`，**type `debug`**，标题「调试工具 · 底层数据」，刷新 1000 ms。
- 定义文件：`res/raw/debug_tool_plugin.json`（首部即 `{`，UTF-8 JSON 对象）。
- 默认已安装，不需手动加载；**插件系统关闭（或实验性功能总开关关闭）时不启用**，调试窗口立即关闭且无法打开。
- 打开方式：实验性功能 → 插件系统 →「JSON 插件」→ 点击「内置 · 调试工具（打开 Activity 调试窗口）」。
- 窗口行为：
  - 以 Dialog 风格的浮动 Activity 显示（不是系统悬浮窗，不申请「显示在其他应用上层」权限；切到其他 App 时不会覆盖显示）；
  - 按住标题栏可拖动窗口（位置保存在 `gpshp_state` 的 `debug_win_x / debug_win_y`），右上角 × 关闭，返回键同样关闭；
  - 按 `refresh_ms` 刷新（500–5000 ms，默认 1000 ms）；
  - 窗口打开时如果插件系统被关闭，立即结束（`onResume` 与每次刷新都校验）；
  - 开关不持久化：关闭窗口后需再次从插件列表打开。
- 窗口显示的全部底层信息（只读、仅本机、不联网、不落盘）：
  - **应用与设备**：时间、刷新间隔、版本与 versionCode、Android 版本 / API、厂商与型号；
  - **定位 GNSS**：定位状态与距今时间（未记录时为「上次缓存定位」）、坐标、海拔与来源（气压计 / GPS·北斗）、累计爬升、精度、速度（m/s + km/h）、航向、提供方与星座、GPS / 北斗 / GLONASS / Galileo 卫星数、气压；
  - **记录 / 运动**：记录服务状态（记录中 / 已暂停 / 未运行）、自动暂停、运动类型、当前文件名、轨迹点、距离、运动用时、卡路里、心率（当前 / 平均 / 最大）、心率设备名与连接状态 / RSSI、步数与来源、步频 / 平均、跳绳、计圈；
  - **传感器**：数据源（记录中的 `TrackService` SensorHub 或未记录时的独立预览 SensorHub）、SensorHub 完整摘要（注册数量 / 高度来源 / 当前海拔 / 气压 / 步数 / 罗盘 / 光照 / 接近 / 温度 / 湿度 / 罗盘来源 / 静止判定 / 步数来源 / 日志频率 / 缺失权限提示）、**全部传感器原始最新值**（按类型升序：类型名 + type + 数值 + 传感器名称）；
  - **系统 / 权限**：电量与充电、屏幕亮灭、定位开关、蓝牙状态、精确定位 / 后台定位 / 通知 / 活动识别 / 身体传感器授权状态、存储位置；
  - **实验性 / 插件**：实验性功能总开关、插件系统开关、已授权插件数、已装 JSON 插件数、刷新间隔；
  - **最近原样日志**：当天原样日志末尾 10 行（每行最多 150 字符，每 3 次刷新更新一次）。

### 6.2 插件 JSON 格式（type = debug）

```json
{
  "gpshp_plugin": 1,
  "id": "debug_tool",
  "name": "调试工具",
  "version": "2.0",
  "type": "debug",
  "debug": {
    "title": "调试工具 · 底层数据",
    "refresh_ms": 1000
  }
}
```

| 字段 | 必填 | 规则 |
|---|---|---|
| 文件首部 | 是 | 去掉 BOM / 空白后第一个字符必须是 `{`（纯 JSON 对象）；文件 ≤ 64 KB |
| `gpshp_plugin` | 是 | 整数 `1` |
| `id` | 是 | 小写字母开头，仅 `a-z 0-9 _`，1–32 位；`debug_tool` 为内置保留，用户插件不能覆盖 |
| `name` | 是 | 1–24 字 |
| `version` | 否 | 字符串或数字，≤16 字符，默认 `1.0` |
| `type` | 是 | `debug` 或 `overlay`（大小写不敏感） |
| `debug.title`（或 `overlay.title`） | 否 | 窗口标题，≤20 字，默认取 `name` |
| `debug.refresh_ms`（或 `overlay.refresh_ms`） | 否 | 整数，自动钳位到 500–5000，默认 1000 |
| `debug.fields` | 否 | `debug` 类型固定显示全部底层信息，不需要也不使用 `fields`（存在时忽略） |

### 6.3 插件 JSON 格式（type = overlay，声明浮窗）

`type = overlay` 保留原有的应用内字段浮窗，配置放在 `overlay` 块：

```json
{
  "gpshp_plugin": 1,
  "id": "my_plugin",
  "name": "我的插件",
  "version": "1.0",
  "type": "overlay",
  "overlay": {
    "title": "调试信息",
    "refresh_ms": 1000,
    "fields": ["time", "position", "record", "plugin_api"]
  }
}
```

`overlay.title`、`overlay.refresh_ms` 规则同上；`overlay.fields` 必填，非空数组（≤16 项），仅接受下表白名单字段，未知字段忽略、重复去重、全部未知则拒绝：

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

### 6.4 加载、存储与移除

- 入口：实验性功能 → 插件系统 →「JSON 插件」→「＋ 加载 JSON 插件文件…」，通过系统文件选择器选择 `.json`。
- v1.9.7 起还支持外置目录：总开关开启时创建 `GPSHP/BETA/plugins/`（与 `GPSHP/data` 同级；无直写权限时为 `Download/GPSHP/BETA/plugins/`），把 `.json` 放进去后，「JSON 插件」列表中会出现「BETA/plugins 发现的文件」分节（文件名、解析出的名称 / 版本 / type，或「无效：原因」），点击即可加载（同样经过 `JsonPlugin.parse` 校验与 8 个上限，不会自动加载，也不移动 / 删除文件）。
- v1.9.9 起「JSON 插件」弹窗为自定义滚动列表（顶部说明 + 三个分节：已安装的 JSON 插件 / BETA/plugins 发现的文件 / 加载与移除，底部「刷新」「关闭」），不再与说明文字共用同一 AlertDialog 的 message 区域；旧版在部分 ROM 上列表被长说明挤掉的问题已修复。
- 插件系统关闭时：不能加载、不能打开；已安装列表仍显示但所有插件处于未启用状态。
- 用户加载的插件保存在独立偏好文件 `gpshp_json_plugins`（键 `plugin_<id>` = 原始 JSON），**不随备份导出**，最多额外 8 个；可在「移除已加载的 JSON 插件…」中逐个移除。
- 不注入代码、不解析脚本、不访问文件 / 网络；`debug` 窗口只显示宿主采集的数据，`overlay` 的 `fields` 仅决定显示哪些宿主字段。

### 6.5 插件列表与逐插件启用 / 停用（v1.9.6 起）

「实验性功能 → 插件系统 → 插件列表（N）」是完整列表（不再是空提示），分两段：

1. **内置 / JSON 插件**：列出内置「调试工具」与用户加载的全部 JSON 插件（来源、type、版本、状态）。点击某一行可查看详情并**启用 / 停用**，已启用时还可直接打开。
   - 启用状态存于 `gpshp_json_plugins` 的 `enabled_<id>`（布尔，缺省视为启用），不随备份导出；移除用户插件时一并清除。
   - 停用后：不再能直接打开（在「JSON 插件」列表里标注「已停用」，点击只显示详情与「启用」按钮）；正在显示的 `DebugToolActivity` 在下一次刷新或 `onResume` 时检测到停用立即结束，声明浮窗立即收起。
   - 插件系统关闭 / 实验性功能总开关关闭时，全部 JSON 插件强制不启用（与逐项启用状态无关）。
   - `debug` / `overlay` 类型的 JSON 插件不经过 Binder 网关、不需要能力授权；`control` 类型不经过 Binder 网关，但需要用户在打开前逐项授权（`status` / `control`，见 6.6），授权同样只在本机、绑定插件 JSON 内容指纹，不随备份导出。
   - 第三方插件 App 的授权只针对其 App 包名 + 签名证书。
2. **第三方插件 App · 受控网关**：列出所有已安装且声明 `action = com.gpshp.tracker.action.PLUGIN` 的 App（应用名、包名、签名证书 SHA-256 前 16 位、授权状态与能力）。点击某一行进入能力勾选 / 授权 / 撤销弹窗；未发现时显示空状态与接入说明，点「刷新」重新扫描。
   - 「撤销全部授权」只清除第三方 App 授权记录（`gpshp_plugins`），不影响 JSON 插件。

### 6.6 受控插件 JSON 格式（type = control，v1.9.8 起）

`type = control` 是「JSON 时代」的受控能力：不需要单独装插件 App，在 JSON 里声明**申请的能力**（`caps`）与**允许的动作**（`actions`），由 GPSHP 渲染受控面板，用户逐项授权后才能读取状态摘要 / 控制已开始的记录。

```json
{
  "gpshp_plugin": 1,
  "id": "beta_control",
  "name": "BETA 受控示例",
  "version": "1.0",
  "type": "control",
  "control": {
    "title": "受控面板示例",
    "refresh_ms": 1000,
    "caps": ["status", "control"],
    "actions": ["pause", "resume", "lap", "stop"],
    "fields": ["record", "points", "distance", "hr"]
  }
}
```

配置放在 `control` 块内（`title` / `refresh_ms` 规则同 6.2）：

| 字段 | 必填 | 规则 |
|---|---|---|
| `control.caps` | 是 | 非空数组，元素只能是 `status`（读取记录状态摘要，不含坐标）或 `control`（控制已开始的记录）；大小写不敏感，重复合并为位 |
| `control.actions` | 否 | 数组，元素只能是 `pause` / `resume` / `lap` / `stop`（**没有 `start`**，插件不能启动新记录）；未写且 `caps` 含 `control` 时默认全部四个；声明了 `actions` 必须同时申请 `control`；不能为空数组 |
| `control.fields` | 否 | 数组（≤16 项），仅接受 6.3 白名单字段，未知字段忽略、全部未知则拒绝；用于在状态摘要下方追加显示宿主字段 |

**受控与授权模型**（与第三方插件 App 的信用模型一致，但不需要装 App）：

- **能力最小化**：JSON 只能申请 `status` / `control` 两位；用户授权时可只勾选其中一部分（默认只勾选只读的 `status`，`control` 必须用户手动勾选）；授权能力必须是申请能力的子集，不能超范围。实际放行 = 授权能力 ∩ 申请能力。
- **内容指纹绑定**：授权记录写入 `gpshp_json_plugins` 的 `grant_<id> = caps|grantedAtMs|<sha256(原始 JSON)>`。修改 / 重新加载同一 id 的 JSON（内容指纹变化）后原授权自动失效，需重新确认；加载（`install`）与移除插件时都会清掉旧授权。`debug_tool` 为内置保留 id。
- **三层门禁**：① 实验性功能总开关 + 插件系统开关（关闭时网关组件禁用，JSON 受控面板立即结束，授权保留但不可用）；② 插件已安装且在「插件列表」中启用（停用 / 移除后窗口下一次刷新或 `onResume` 立即结束）；③ 授权指纹与当前插件内容一致且覆盖所需能力位。
- **每次点击都重新校验**：动作按钮点击时重新读取当前插件与授权，校验「动作在该插件 `actions` 声明内」「授权覆盖 `control` 能力」「当前正在记录 / 状态允许」，再经 `PluginControl.exec` 执行——与 Binder 网关的 `pause / resume / lap / stop` **共用同一执行入口**；不提供 `start`，不读取坐标与轨迹文件。
- **状态摘要不含坐标**：`status` 只给记录状态（未开始 / 记录中 / 已暂停）、运动类型、用时、距离、轨迹点、心率、卡路里；`control.fields` 里若显式声明 `position` 等白名单字段，则按 overlay 同等规则在面板中显示（宿主渲染，插件本身不执行代码）。
- **审计**：每次打开面板写 `CONTROL_PANEL_OPEN|plugin=<id>`，每次授权写 `JSON_PLUGIN_GRANT|id=|caps=|fp=`，每次动作写 `JSON_PLUGIN_CONTROL|id=|cmd=|result=`，撤销写 `JSON_PLUGIN_REVOKE|id=`（均进原样日志 EVENT）。
- **界面**：受控面板是应用内 Dialog 风格浮动 Activity（`ControlPanelActivity`，`exported=false`、不进最近任务、不申请系统悬浮窗权限），按住标题栏拖动（位置存 `gpshp_state` 的 `control_win_x / control_win_y`）、× 关闭；面板底部有「授权管理 / 撤销」可随时改授权或撤销；未授予 `control` 时动作按钮显示「（未授权）」且不可点击。
- **示例**：`GPSHP/BETA/plugins/example_control.json`（首次创建 BETA 目录时写入；升级到 v1.9.8 后若不存在会补写，不覆盖已有文件）。

### 6.7 实验性功能外置目录 GPSHP/BETA（v1.9.7 起）

- 实验性功能总开关开启时，在 `GPSHP/data` 的同级创建 `GPSHP/BETA/`，按实验性功能分子目录；目前只有 `plugins/`：
  - `GPSHP/BETA/README.txt`、`GPSHP/BETA/plugins/README.txt`：目录与用法说明；
  - `GPSHP/BETA/plugins/example_overlay.json`：可加载的 overlay 示例插件（首次创建目录时写入，已存在不覆盖）；
  - `GPSHP/BETA/plugins/example_control.json`（v1.9.8 起）：受控面板示例（`type = control`，`caps = status + control`，四个动作）。
- 存储通道与轨迹数据一致（不新增权限）：直接存储 `/sdcard/GPSHP/BETA/...`；已授权 SAF 目录时逐级创建 `BETA` / `plugins`；Android 11+ 无上述权限时写入 `Download/GPSHP/BETA/...`（媒体存储）。
- 关闭实验性功能总开关或移除已加载插件时，不会删除 `GPSHP/BETA/` 与用户放入的文件。
- 「JSON 插件」列表只列出 `BETA/plugins/` 下文件名以 `.json` 结尾、不带路径、1 B–64 KB 的文件（最多 20 个），点击后才加载，不自动加载、不执行。
- 说明：`BetaDir` 只写文本说明与示例 JSON，不写代码 / 可执行文件。

### 6.8 变更记录


- **v1.9.4**：新增 JSON 声明式插件（`type = overlay`）与内置「调试工具」；默认安装、插件系统关闭即停用。
- **v1.9.5**：内置「调试工具」升级为 `type = debug` 的 **Activity 可移动调试窗口**，显示底层全部采集信息（GNSS / 记录 / 全部传感器原始值 / 系统权限 / 插件 / 原样日志）；`overlay` 仍保留为可选声明浮窗类型；新增 `DebugReport` 与 `DebugToolActivity`。
- **v1.9.6**：「授权插件」改为完整「插件列表」：内置 / JSON 插件逐项启用 / 停用（`enabled_<id>`），第三方插件 App 同屏列出并可逐个授权；空状态给出接入说明与「刷新」。停用的 JSON 插件无法打开，已打开的调试窗口 / 声明浮窗自动关闭。
- **v1.9.7**：新增实验性功能外置目录 `GPSHP/BETA/`（与 `data` 同级），内含 `plugins/` 插件目录、说明文件与示例 overlay 插件；「JSON 插件」列表会列出 `BETA/plugins/` 下的 `.json` 并支持点击加载；关闭总开关不删除目录与文件。
- **v1.9.8**：新增 JSON 受控插件 `type = control`（受控面板）：JSON 内声明 `caps`（`status` / `control`）与 `actions`（`pause` / `resume` / `lap` / `stop`，无 `start`）；打开前须用户逐项授权（默认只勾只读 `status`），授权记录 `grant_<id>` 绑定 JSON 内容指纹，内容变化 / 重新加载即失效；`ControlPanelActivity` 可移动受控面板每次点击都重新校验系统开关、启用状态、动作声明与授权，经共享的 `PluginControl.exec` 执行；第三方 App 网关同步复用 `PluginControl`；BETA 目录新增 `example_control.json`。
- **v1.9.9**：修复「JSON 插件」弹窗在部分 ROM 上只显示说明文字、不显示列表的问题——改为自定义滚动列表（ScrollView）：已安装的 JSON 插件逐行列出（已启用直接打开 / 已停用进详情 / 受控需授权显示「打开（需授权）」）、BETA/plugins 发现的文件逐行列出可点击加载、加载与移除入口独立成行，底部「刷新」「关闭」；点击行先收起当前列表再进入子流程。
- **v1.9.10**：修复通知权限误报「未授予」——Android 13 以下没有 `POST_NOTIFICATIONS` 运行时权限，旧逻辑直接 `checkSelfPermission` 永远返回 DENIED。新增 `NotifyPerm` 统一判定：13+ 查 `POST_NOTIFICATIONS`，所有版本再查通知总开关 `areNotificationsEnabled()`，异常不误报（返回 true）。
- **v1.9.11**：新增 **DEX 扩展插件**（`type` 不走 JSON，是独立的 `.dex` 文件加载）。详见 6.9 节。

### 6.9 DEX 扩展插件（v1.9.11 起，BETA，门槛最高，风险自负）

JSON 声明式插件（debug / overlay / control）只能看宿主已有数据 / 受控戳动作，**插件带不来新内容、新逻辑**。DEX 扩展插件让插件能**执行任意 Java 代码**，获得真正的扩展能力——代价是门槛最高、风险最大。

#### 6.9.1 形态

- 扩展插件是一个 **`.dex` 文件**（`d8` 编译产出），放 `GPSHP/BETA/plugins/ext/`；
- 文件名即插件 id：小写字母开头，只含 `a-z 0-9 _`，`.dex` 结尾（如 `my_ext.dex` → id = `my_ext`）；
- `.dex` 里需有且仅有一个类实现 `IGpshpExtension` 接口，宿主扫描 dex 所有类找到它（**类名自由命名**，无需固定）；
- 实现类必须有**无参 public 构造函数**；
- 单文件上限 **2 MB**。

#### 6.9.2 接口（插件实现）

```java
package com.gpshp.tracker;

public interface IGpshpExtension {
    String onLoad(GpshpHost host);              // 加载时自报元数据，返回 null=成功
    String onCommand(String command, String[] args);  // 执行命令，返回 null=不支持
    void onUnload();                            // 卸载时清理
}
```

#### 6.9.3 门面 GpshpHost（宿主暴露的受限能力，中等档）

```java
public interface GpshpHost {
    boolean register(String id, String name, String version);  // onLoad 时自报
    // 读状态（不含坐标）
    String statusSummary();
    boolean isTracking();
    boolean isPaused();
    int pointCount();
    double distanceMeters();
    int heartRate();
    // 调已有动作（无 start）
    boolean execAction(String action);   // pause / resume / lap / stop
    // 写自定义标记进轨迹
    boolean markWaypoint(String tag, String note);
    boolean setField(String key, String value);
}
```

**门面不暴露 `Context` / 文件句柄 / 网络**。但 DEX 可执行任意代码，反射仍可能绕过——门面是最小暴露，不是绝对沙箱。

#### 6.9.4 门槛（纵深防御，默认全关）

| 层 | 开关 | 键 |
|----|------|----|
| 1 | 实验性功能总开关 | `experimental_enabled` |
| 2 | 插件系统开关 | `plugin_enabled` |
| 3 | 可额外扩展插件批准 | `ext_plugin_approved` |
| 4 | 额外内容插件执行命令批准 | `ext_exec_approved` |
| 5 | 逐插件授权 + `.dex` 指纹 | `grant_ext_<id>` |

- 层3、层4 在 BETA 页面手动开启；层3未开时层4按钮禁用；
- 层4 从关→开且层3已开时**弹风险警告**（`ExtWarnDialog`，不可取消）：扩展插件可执行任意代码、不受官方可控、数据丢失 / 隐私泄露风险、概不负责；
- 层1 / 层2 任一关闭时，层3、层4 强制关闭（`ExtApproval.syncState`）。

#### 6.9.5 加载流程（ExtLoader）

1. 校验 5 层开关全开（`ExtApproval.isSystemReady`）；
2. 文件名 → 合法 id；
3. 读 `.dex` 字节 + 魔数校验（`dex\n`）+ SHA-256 指纹；
4. 校验授权 + 指纹一致（`ExtGrant.isGranted`）；
5. `DexClassLoader` 加载，optDir 用 `getCodeCacheDir()/ext/`；
6. 扫描 dex 所有类，找实现 `IGpshpExtension` 的非接口、非抽象类；
7. 实例化（无参 public 构造）→ `onLoad(host)` → 返回实例。

加载异常转错误文案，不抛堆栈给插件。

#### 6.9.6 授权（ExtGrant）

- `grant_ext_<id>` = `1|<ts>|<sha256(.dex 字节)>`，独立偏好 `gpshp_ext_plugins`，不随备份导出；
- `meta_ext_<id>` = `id|name|version`（插件 onLoad 自报，仅供列表显示）；
- `.dex` 内容改了指纹变，原授权自动失效，详情弹窗标注「已失效（.dex 内容已变）」，需重新授权。

#### 6.9.7 插件作者速写示例

```java
// MyExt.java（编译后 d8 出 my_ext.dex）
package com.gpshp.tracker;
import com.gpshp.tracker.*;

public class MyExt implements IGpshpExtension {
    private GpshpHost host;
    public String onLoad(GpshpHost host) {
        this.host = host;
        host.register("my_ext", "我的扩展", "1.0");
        return null;  // 加载成功
    }
    public String onCommand(String cmd, String[] args) {
        if ("status".equals(cmd)) return host.statusSummary();
        if ("lap".equals(cmd)) return host.execAction("lap") ? "ok" : "fail";
        return null;  // 不支持
    }
    public void onUnload() { }
}
```

编译：`javac -source 8 -target 8 -cp gpshp-api.jar MyExt.java` → `d8 --output my_ext.dex MyExt.class`（`gpshp-api.jar` 可从开源仓库的 `IGpshpExtension.java` / `GpshpHost.java` 打包）。

#### 6.9.8 安全边界（诚实说明）

DEX 可执行任意代码，门面只是**最小暴露**，不是**绝对沙箱**——插件仍可能通过反射拿到 `Context` / 联网 / 读文件。多重开关是**管控 + 用户知情批准**，不是物理隔绝。GPSHP 离线、无账号、不存敏感数据，恶意 DEX 能偷的主要是轨迹与定位，风险有但不至灾难级。**仅在你信任插件来源时安装。**
