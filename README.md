# GPSHP Tracker

> 约 305 KB 的 Android 原生轨迹与运动记录器：免费 GNSS 定位、红线实时绘线、跑步 / 跳绳运动模式（配速 / 次数 / 计圈 / 语音 / 目标）、BLE 心率设备、免费街道 / 卫星双底图、全传感器融合、原样日志、GPX / KML / CSV 与活动图导出、新手引导、换机备份 / 恢复、GPX 导入、夜间模式与简单模式。无第三方库、无广告、无联网上传。

[![Platform](https://img.shields.io/badge/Android-7.0%20(API%2024)%20%E2%80%93%2016%20(API%2036)-3DDC84?logo=android&logoColor=white)](#)
[![Language](https://img.shields.io/badge/Language-Java%208-orange)](#)
[![Dependencies](https://img.shields.io/badge/Dependencies-none-blue)](#)
[![APK](https://img.shields.io/badge/APK-~305%20KB-lightgrey)](#)
[![License](https://img.shields.io/badge/License-MIT-green)](LICENSE)

## 特性

- **多星座 GNSS**：使用系统 `LocationManager` / `GnssStatus`，支持 GPS、北斗、GLONASS、Galileo；实时显示参与定位的 GPS / 北斗卫星数，无网络也能记录（数据直接落盘）。
- **红线轨迹**：白色描边 + 红色主线，起点绿点、终点红点、当前位置蓝色方位箭头；可切换按速度着色。
- **跑步 / 跳绳运动模式**：室外跑步、快走 / 散步、越野跑、冲刺 / 间歇、跳绳、自由记录；实时配速、步频 / 跳绳频次、心率区间、卡路里、自动 / 手动计圈、自动暂停、语音播报、距离 / 时间 / 卡路里 / 次数目标。
- **跳绳**：用加速度计合量峰值估次数与频次（阈值 4.0 m/s²、滞回 1.2 m/s²、180 ms 不应期）；室内没有 GNSS 也能记录次数 / 用时 / 卡路里 / 心率，保存为不含 `POINT` 行的 `.data`；按次数手动计圈，卡路里按每分钟次数套 MET（8.8 / 11.8 / 12.3 / 12.6）。
- **BLE 心率设备**：标准 BLE 心率服务（0x180D），支持开启「心率广播」的心率带、运动手表或手环；扫描列表优先显示声明 0x180D 的设备并标注 `[心率广播]`，小米 / 红米手环会额外提示先在官方 App 开启心率广播；另支持**小米 / 华米老款私有协议**（手环 3–6 等）：本地导入 32 位 auth key，Huami 经典 AES-128-ECB 认证后启动 0x2A37 连续心率，密钥只存本机、不联网不上传；**小米手环 9 Pro** 自 2025 年 10 月固件起新增「蓝牙心率广播」，直接走标准 0x180D、不需要密钥；扫描点选后需再次确认才绑定，绑定后自动连接、断线重连，不依赖厂商 SDK / 云服务；未绑定时界面明确显示「未绑定」。
- **地图双箭头**：蓝色箭头为本机（主设备）；绑定的手环 / 手表连接后，在附近显示黄色箭头 + 蓝牙 RSSI 距离区间（如“约 1.5–3 米”），标签注明「蓝牙距离示意 · 非方位」。距离仅按信号强度粗估（1 米参考 -59 dBm、路径损耗指数 2.0，每 2.5 秒轮询并平滑），BLE 无法测向；暂停 / 停止 / 断线 / 解绑后自动隐藏，不写入 `.data`、不进活动图导出。
- **免费双底图，无需 API Key**：OpenStreetMap 街道底图 ⇄ Esri World Imagery 卫星影像；无网络或瓦片未就绪时自动用父 / 子级瓦片垫底，最后回退为离线经纬网格。
- **周边瓦片全缩放级别预下载**：手动预缓存与自动补瓦片除当前视野外，会补齐周边 Z3–Z19 全部缩放级别（当前级别优先；已存在 / 无影像跳过）；缩小到国家 / 大陆级（Z≤5）时只下当前级别。缩放时用已缓存的父级放大 / 子级拼合兜底，不闪白；磁盘缓存上限 80 MB，自动按时间淘汰。
- **启动校准检查**：首次进入及之后每 7 天自动提示校准；位置 / 海拔 / 加速度自动校准，罗盘精度低时引导画 8 字（实时显示精度、进度与磁场强度）；「传感器」面板可随时重开。
- **罗盘方位抗抖动**：方位角改由旋转矩阵的水平投影加权求得（平放用机身顶端、竖握用背面朝向），避免竖握时角度被放大；9 帧中值 + 分级低通 + 持续转向才快跟随，箭头不再因轻微转动甩出几十度。
- **全传感器接入**：气压计、加速度、陀螺仪、磁力计、光线、接近、温度、湿度、计步、重力、线性加速度、旋转矢量等全部枚举注册；有硬件就用硬件，没有就自动回退到基本算法，并在 `.data` 与界面标注来源。
- **静止防漂移（ZUPT）**：室内 / 弱信号下卫星几何差时位置会缓慢游走；当线性加速度判定静止 + GNSS 速度低 + 计步未增加持续 0.8 秒，冻结轨迹，真正走动立即恢复。
- **海拔防突跳**：垂直 / 水平精度差或星数不足时只更新水平位置；海拔单次变化超过 25 m 视为异常，连续 15 次稳定才重新锚定。
- **罗盘防抖**：优先旋转矢量，依次回退地磁旋转矢量、方向、重力+地磁、定位方向；圆周中值 + 自适应低通 + 死区 + 磁干扰屏蔽，原始读数仍原样记日志。
- **原样日志**：`Location.toString()`、NMEA、卫星状态、传感器原始读数、崩溃堆栈一字不改写入按天日志，方便排查问题。
- **数据格式 `.data`**：UTF-8 纯文本，一次记录 = 一个文件，同一会话固定覆盖同一个文件；保存时机只有停止记录、切后台 / 锁屏、手动保存。
- **轨迹导出**：GPX 1.1 / KML / CSV，写入 `GPSHP/exports/`。
- **活动图 PNG**：1080×1560 带底图、红线、距离 / 用时 / 配速、海拔 / 爬升 / 步数、账户与坐标轴；导出前自动补齐视野内缺失瓦片，输出到 `CAMM PhotoAddress` 文件夹。
- **地图视角**：开始 / 继续记录时恢复跟随，首个定位点立即居中；冷启动默认中心使用上次最后定位位置（本机偏好，无记录时回退北京）；定位前显示「正在搜索卫星，定位后自动跳转」。
- **新手引导与后台保活**：首次启动四屏向导（欢迎 / 权限用途 / 后台保活 / 离线隐私；老用户升级自动跳过）；之后每次启动（7 天内最多一次）静默检查电池优化白名单、后台定位、通知权限，缺项时给出本机厂商（小米 / 华为 / 荣耀 / OPPO 一加 realme / vivo iQOO / 魅族 / 三星）的路径提示；「更多功能」可随时重跑。
- **记录管理**：历史记录列表点击某条可查看概况并加载 / 重命名 / 删除 / 分享摘要；重命名自动过滤非法字符并防重名。
- **换机备份 / 恢复**：全部 `.data` 轨迹 + 应用设置打包为纯离线 zip（保存到 `GPSHP/backup/`，公开目录不可写时回退 `Download/GPSHP/backup/`）；恢复时校验条目名与大小、不覆盖同名记录、拒绝任何蓝牙密钥；换机或卸载前可自主迁移。
- **分享与 GPX 导入**：系统分享面板发送纯文字运动摘要（不含经纬度）或带文字摘要的活动图；可导入其他 App 导出的 `.gpx`（解析经纬度 / 海拔 / 时间 / 心率，转存为 `.data` 并加载）。
- **夜间模式与简单模式**：夜间模式压暗地图并切换深色界面配色（活动图导出仍为日间）；简单模式隐藏账户 / 权限 / 存储 / 日志 / 诊断 / 传感器等高级按钮并放大字体。
- **低电量与定位异常提示**：记录中电量 ≤15% 且未充电提醒一次；超过 20 秒未收到定位时在地图提示检查开阔处或定位诊断。
- **通知栏快捷操作与桌面快捷方式**：前台通知带「暂停 / 继续」「停止并保存」；长按桌面图标可直接「开始记录轨迹」。
- **实验性功能（BETA）容器**：类似系统「开发者选项」——不确定、不稳定的功能统一收进这里，不混入主界面正式功能；以后新增 BETA 功能只需在容器里加一项。需先在「更多功能 → 实验性功能（BETA）」开启总开关（默认关闭），主界面功能栏才出现「实验性功能」按钮；点开为底部浮层面板，默认关闭、离开页面 / 切后台 / 锁屏自动停止；**仅供应用内部使用，不向其他应用或外部设备开放任何 API / 接口**。首项实验：**向周围广播自己**（默认关闭，半径 10 / 30 / **50（默认）** / 100 / 200 米可选）：通过 BLE 广播（纯离线、无服务器、无配对）发送昵称、最近位置、运动状态与朝向；附近同样打开本页的 GPSHP 设备会在地图上以**与本机相同的箭头 + 光谱彩色 + 箭头下方昵称**显示（每台设备按地址分配稳定的光谱色相），列表同时显示状态、地理距离 / 方位或 RSSI 估算与信号强度；Android 12+ 需「附近的设备」权限。第二项实验：**插件系统（BETA，默认关闭）**：受控 Binder 网关，只允许在应用内逐个授权（按包名 + 签名证书 SHA-256 绑定）的第三方 App 读取状态摘要（不含坐标 / 轨迹）并控制已开始的记录（暂停 / 继续 / 计圈 / 停止并保存）；插件不能启动新记录、不能读取轨迹或坐标。网关服务在清单中 `enabled=false`，关闭插件系统（或关闭实验性功能总开关）即禁用组件并让已绑定插件的后续调用全部被拒；不动态加载插件代码。协议见 [PLUGIN_API.md](PLUGIN_API.md)。插件系统同时支持**JSON 声明式插件**（纯 JSON 文本、首部即 `{`、不加载代码）：内置插件「调试工具」默认安装（`type = debug`），插件系统开启后点开是一个 **Activity 可移动调试窗口**（Dialog 风格浮动窗口，按住标题栏拖动、× 关闭，不申请系统悬浮窗权限），实时显示底层全部采集信息：GNSS（坐标 / 海拔 / 精度 / 速度 / 航向 / 卫星 / 气压）、记录与运动指标、心率设备、全部传感器原始最新值与 SensorHub 摘要、系统状态与权限、插件状态、原样日志末尾；也可从文件加载其他 JSON 插件（`type = debug` 打开同一调试窗口，`type = overlay` 按字段白名单显示应用内声明浮窗，或 `type = control` 打开受控面板——在 JSON 里声明 `caps`（`status` / `control`）与 `actions`（`pause` / `resume` / `lap` / `stop`，无 `start`），打开前须用户逐项授权（默认只勾只读 `status`），授权绑定 JSON 内容指纹、内容改动即失效，面板每次点击都重新校验并走与网关相同的执行入口，最多 8 个）。插件系统关闭时内置与已加载的 JSON 插件全部不启用、调试窗口立即关闭。格式与字段见 [PLUGIN_API.md](PLUGIN_API.md) 第 6 节。
- **记录体验**：暂停 / 继续、低功耗息屏降频、轨迹回放、速度着色、按天自动分段（默认关）、崩溃 / 被杀后恢复未保存轨迹（`recovery.data`）。
- **快捷入口**：Android 7.0+ 原生快捷设置磁贴与 2×2 桌面小组件，下拉 / 桌面一键开始、暂停、继续记录，显示距离、用时与心率；BETA「Intent 自动化出口」默认关闭，开启后可响应本机 `AUTO_*` 广播。
- **360° 卫星雷达（BETA，默认关闭）**：中心天顶、外圈地平的 360° 极坐标雷达图，绿点标卫星、点选查看方位 / 仰角 / 信噪比 / 星座 / 斜距；三源叠加——本机 GNSS/NMEA 实测、本地 TLE + SGP4/SDP4 轨道推算（CelesTrak 免费拉取或手动导入 `.tle` 离线使用）、用户自配 Web SDR 前端 API（KiwiSDR `/status` 或自定义 JSON / 文本卫星端点）；只读取节点，不上传本机坐标或轨迹。
- **极简体积**：59 个 Java 源文件 + 极少量资源，无 AndroidX、无第三方库、无地图 / 网络 / 图片SDK，APK 约 305 KB。

## 支持范围

| 项目 | 说明 |
| --- | --- |
| 最低系统 | Android 7.0（API 24） |
| 目标系统 | Android 16（API 36） |
| 包名 | `com.gpshp.tracker` |
| 语言 | Java 8（纯手写构建，无 Gradle） |
| 依赖 | 仅 Android 系统 API，无第三方库 |

## 构建

需要：JDK（含 `javac`、`keytool`）、Android SDK `platforms/android-36` 与 `build-tools/36.0.0`。

```bash
export ANDROID_HOME=/path/to/android-sdk
./build.sh
# 输出：build/GPSHP_Tracker_v1.9.1.apk
```

- 首次运行会自动在 `keystore/gpshp-release.jks` 生成本地签名密钥，密码写入 `keystore/gpshp-release.jks.pass`；两者都在 `.gitignore` 中，**不会入库**。请自行备份，丢失后无法覆盖升级同一包名的已安装版本。
- 也可以用环境变量指定自己的密钥：`GPSHP_KEYSTORE`、`GPSHP_KEY_ALIAS`、`GPSHP_KEYSTORE_PASS`。
- 应用不依赖 Gradle；若想用 Android Studio 打开，可自行添加 Gradle 配置，源码与资源结构保持标准（`src/`、`res/`、`AndroidManifest.xml`）。

## 安装与权限

安装 APK 后，首次使用请授予「精确位置」（建议同时允许后台定位以便持续记录）。其余权限都在需要时由应用内按钮引导：

| 权限 | 用途 |
| --- | --- |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | GNSS 与网络定位 |
| `ACCESS_BACKGROUND_LOCATION` | 切后台 / 锁屏后继续记录 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_LOCATION` | 前台定位服务 |
| `WAKE_LOCK` | 息屏期间保持定位 |
| `WRITE_EXTERNAL_STORAGE`、`MANAGE_EXTERNAL_STORAGE`（Android 11+ 引导） | 写入公共存储 `GPSHP/data`、`GPSHP/logs`、`GPSHP/tiles` |
| `ACTIVITY_RECOGNITION`（Android 10+） | 计步传感器 `STEP_COUNTER` / `STEP_DETECTOR` |
| `BODY_SENSORS`（Android 14+） | 心率等体感传感器（可选） |
| `POST_NOTIFICATIONS`（Android 13+） | 前台服务通知 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`（引导，可拒绝） | 降低后台被系统杀掉的概率 |
| `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`（Android 12+）、`BLUETOOTH` / `BLUETOOTH_ADMIN`（≤ Android 11） | 扫描并连接 BLE 心率设备（仅在绑定界面申请；扫描标记不使用位置信息） |
| `BLUETOOTH_ADVERTISE`（Android 12+） | 实验性功能「向周围广播自己」（仅在实验性功能页手动开启时使用） |
| `VIBRATE` | 计圈 / 目标完成 / 自动暂停的震动提示 |

Android 11+ 公共存储授权方式（应用内「存储授权」）：推荐开启「允许管理所有文件」；也可用文件夹选择器授权 `GPSHP` 目录（SAF）；兜底写入 `Download/GPSHP/data/`。

## 文件位置

| 内容 | 路径 |
| --- | --- |
| 轨迹数据 `.data` | `/storage/emulated/0/GPSHP/data/` |
| 原样日志 / 崩溃日志 | `/storage/emulated/0/GPSHP/logs/`（默认保留 7 天，可调 3/7/14/30 天） |
| 瓦片缓存 | `/storage/emulated/0/GPSHP/tiles/`（街道）、`tiles/sat/`（卫星），上限 80 MB |
| 轨迹导出 | `/storage/emulated/0/GPSHP/exports/` |
| 活动图 PNG | `/storage/emulated/0/CAMM PhotoAddress/`（Android 11+ 无直接权限时为 `Pictures/CAMM PhotoAddress/`） |

## `.data` 文件格式（v1.3，向后兼容 v1.0–v1.2）

UTF-8 纯文本，坐标为 WGS-84：

```text
HEADER|GPSHP|1.3|保存时间
ACCOUNT|账户名|账户ID
SESSION|会话ID|开始时间|最后保存时间|ACTIVE|STOPPED
NAV|GPS|BEIDOU|GLONASS|GALILEO|NETWORK
ALT|SOURCE=BAROMETER|GNSS|P0_HPA=1013.25
WORKOUT|TYPE=RUN|GOAL_TYPE=DISTANCE|GOAL_VALUE=5.00|WEIGHT_KG=60.0|AUTO_PAUSE=1|VOICE=1
POINT|时间戳ms|纬度|经度|海拔m|精度m|速度m/s|provider|星座|GPS星数|北斗星数|气压hPa|高度来源|心率bpm|步频spm
SENSOR|时间戳ms|类型=原始值@传感器名;...
LAP|序号|开始ms|用时ms|距离m|平均心率|平均步频|auto|manual|跳绳次数
FOOTER|POINTS=n|DISTANCE_M=x|DURATION_S=y|ELEV_GAIN_M=x|ELEV_LOSS_M=x|MAX_ALT_M=x|MIN_ALT_M=x|STEPS=n|STEP_SOURCE=...|START=t|END=t|WORKOUT=RUN|MOVING_S=x|CALORIES=x|AVG_HR=x|MAX_HR=x|AVG_CADENCE=x|JUMPS=x
```

- `WORKOUT`：运动类型（`FREE` / `RUN` / `WALK` / `TRAIL` / `SPRINT` / `JUMP`）、目标类型（`NONE` / `DISTANCE` / `TIME` / `CALORIES` / `JUMPS`）与目标值、体重、自动暂停、语音播报。
- `LAP`：每圈的距离、运动用时、平均心率、平均步频、跳绳次数；`auto` 为自动计圈（跑步 1 km、冲刺 400 m），`manual` 为手动计圈（跳绳按次数）。
- `JUMPS` / `FOOTER` 的 `JUMPS`：跳绳累计次数；`POINT` 的 `cadence` 列在跳绳模式下表示频次（次/分）。室内跳绳可没有 `POINT` 行，`DURATION_S` / `MOVING_S` / `JUMPS` / `AVG_HR` / `MAX_HR` 仍完整保存。
- 兼容性：旧版解析器会忽略新增的 `WORKOUT` / `LAP` 行、`POINT` 末尾两列与 `LAP` / `FOOTER` 末尾字段；新版解析旧文件时运动类型缺省为 `FREE`、心率 / 步频 / 跳绳次数缺省为 0、运动用时回退为总时长。
- 保存策略：一次记录只对应一个 `.data` 文件；同一会话始终覆盖同一个文件；只在「停止记录」、切后台 / 锁屏 / 按 Home 或手动保存时写盘，不会每画一个点就写一次。加载历史后点「继续当天记录」，新点追加到同一条记录。

## 传感器优先 / 无硬件回退

| 用途 | 优先使用的传感器 | 无硬件 / 无权限时的回退 |
| --- | --- | --- |
| 蓝色方位箭头 | 旋转矢量 > 地磁旋转矢量 > ORIENTATION > 重力+地磁 | `Location.getBearing()` 运动方向 |
| 海拔 / 爬升 | 气压计（标准大气压公式 + GPS 校准 p0） | GNSS 海拔 + 精度门限 + 突跳保护 |
| 静止 / 漂移抑制 | 线性加速度 > 加速度模长波动 | GNSS 速度与位移阈值基本算法 |
| 步数 | `STEP_COUNTER` > `STEP_DETECTOR` | 总距离 ÷ 0.7 m 步幅估算（标注 `ESTIMATED`） |
| 跳绳次数 | 加速度合量峰值（慢跟随重力基线，阈值 4.0 m/s²，回落到 1.2 m/s² 重新预备，不应期 180 ms） | 无加速度计无法计次（仍可按用时 / 心率 / 卡路里记录） |
| 光照 / 接近 / 温湿度 | 对应环境传感器 | 不显示，不影响轨迹与定位 |

所有原始读数一字不改写入 `RAW_SENSOR` 日志；回退与来源在 `.data` 的 `SENSOR`、`FOOTER` 与界面中标注。

## 原样日志

- 文件：`GPSHP/logs/GPSHP_RAW_yyyyMMdd.log` 与 `GPSHP_CRASH_yyyyMMdd.log`，按天追加。
- 原则：只记录、不加工、不清洗、不转换坐标系。
- 主要记录：`RAW_LOCATION_IN`（原始 `Location.toString()` 全文）、`RAW_NMEA`、`RAW_GNSS`、`RAW_LOCATION_ACCEPTED` / `RAW_LOCATION_DROPPED`、`RAW_SENSOR_LIST`、`RAW_SENSOR`、`EVENT` / `ERROR` 以及未捕获异常堆栈。
- 应用内「原样日志」可查看与分享；「定位诊断」显示权限、定位开关、卫星数、实际存储路径。

> 日志可能包含精确坐标与设备信息，分享前请自行评估。

## 底图来源与使用限制

应用本身不包含任何地图数据，仅在显示地图或导出活动图时向以下**第三方免费服务**请求瓦片，二者均无需 API Key，但**不随本项目分发**，使用时必须遵守各自的条款：

- **OpenStreetMap**：瓦片地址 `https://tile.openstreetmap.org/{z}/{x}/{y}.png`，数据 © OpenStreetMap contributors（ODbL）。请遵守 [OSM 瓦片使用政策](https://operations.osmfoundation.org/policies/tiles/)：保留署名、禁止大批量抓取；高流量场景请自建瓦片服务或使用商业服务商。
- **Esri World Imagery**：瓦片地址 `https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}`，影像 © Esri, Maxar, Earthstar Geographics 等。免费服务适用于个人 / 非商业的轻量底图展示，请保留署名；商用或大规模使用请向 Esri 获取授权。超出影像覆盖的级别（部分区域 Z19）会返回「Map data not yet available」占位图，应用会自动识别并改用上一级父瓦片。

应用内置瓦片缓存上限 80 MB，自动预取只下载当前视野外扩一圈缺失的瓦片并跳过已知无影像的块，避免对公共瓦片服务造成压力。如需更换底图源，修改 `TileMapView.java` 中的 `TILE_HOSTS` / `SAT_HOSTS` 即可。

## 隐私说明

- 所有轨迹、日志、缓存只保存在本机存储，应用没有任何统计、上报或云端同步代码。
- 「备份与恢复」生成的 zip 只写入公共存储 `GPSHP/backup/`（或 `Download/GPSHP/backup/`），为普通明文 zip，由用户自行保管与传递；其中不包含蓝牙认证密钥（`hr_auth_key*` 永远跳过）。
- 唯一的网络请求是向上述底图服务获取瓦片；不携带账号、设备标识或轨迹信息（仅带固定 `User-Agent: GPSHP-Tracker/1.0`）。
- 账户名与账户 ID 完全由用户自行填写，仅写入 `.data` 文件。
- 实验性功能「向周围广播」只是本机蓝牙 BLE 广播，不连接任何服务器；广播内容仅含昵称、最近位置、运动状态、朝向和范围半径，仅在实验性功能页处于前台且手动开启时发出，离开页面 / 切到后台自动停止，默认关闭。
- 实验性功能「JSON 插件」为声明式：只解析 JSON（不加载代码 / dex / 脚本）；`type = debug` 打开应用内 Activity 可移动调试窗口（显示宿主本机底层采集信息，不申请系统悬浮窗权限、不会显示在其他 App 上方），`type = overlay` 按宿主白名单字段显示应用内声明浮窗，`type = control` 打开受控面板（状态摘要 + 暂停 / 继续 / 计圈 / 停止，需逐项授权，授权绑定 JSON 内容指纹 `grant_<id> = caps|ts|sha256`，内容修改 / 重新加载即失效；每次动作都重新校验系统开关、启用状态、动作声明与授权，无 `start`、不读坐标）；内置「调试工具」（`res/raw/debug_tool_plugin.json`）默认安装，用户加载的 JSON 插件存独立偏好文件 `gpshp_json_plugins`，均不随备份导出；插件系统关闭时全部不启用。
- 实验性功能（BETA）容器默认不向任何外部应用开放接口；仅当用户手动开启「插件系统（BETA）」并在应用内逐个授权插件后，才通过默认禁用、按包名 + 签名证书授权的 Binder 网关开放两项受限能力（状态摘要 / 控制已开始的记录）；关闭插件系统或实验性功能总开关即禁用网关组件并拒绝所有已绑定调用。授权记录保存在独立偏好文件，不随备份导出。

## 源码结构

```text
AndroidManifest.xml
res/                                 图标与少量字符串 / 颜色 / 样式
src/com/gpshp/tracker/
  MainActivity.java                  主界面、权限引导、历史记录、设置、导出入口
  TrackService.java                  前台定位服务、过滤 / 平滑 / ZUPT、暂停、恢复快照、自动保存
  SensorHub.java                     全传感器注册、罗盘 / 计步 / 静止 / 海拔融合与回退
  TileMapView.java                   地图渲染、瓦片缓存与父 / 子级兜底、自动预取、轨迹回放、活动图导出
  TilePlan.java                      瓦片预下载缩放级别规划（全级别 / 国家级别）
  CalibrationDialog.java             启动校准检查（自动项提示 + 罗盘手动引导）
  ExportPlan.java                    活动图视野与缩放级别的纯计算（补图与绘制共用）
  PublicSupport.java                 OEM 保活指引、引导文案、分享摘要、记录文件名规范化
  NearbyRadio.java                   实验性功能：BLE 周围广播与发现（载荷编解码、距离 / 方位、光谱色相分配）
  Experimental.java                  实验性功能（BETA）注册表：总开关、条目元数据、默认关闭与仅内部使用声明
  PluginApi.java                     插件网关协议常量与纯逻辑（事务号、能力位、命令校验、包名校验）
  PluginTrust.java                   插件信任存储：包名 + 签名证书固定、能力授权、开关与组件状态同步
  PluginGatewayService.java          插件网关服务：默认禁用的 Binder 网关，双重门禁 + 状态摘要 + 控制已开始的记录
  MiniJson.java                      极简 JSON 解析器（无第三方依赖、限制嵌套深度，供声明式插件使用）
  JsonPlugin.java                    JSON 声明式插件：解析校验（debug / overlay / control 类型）、caps / actions 受控声明、字段白名单格式化、受控授权（内容指纹绑定）、内置调试工具与用户插件存储
  PluginControl.java                 受控面板与 Binder 网关共用的记录状态摘要（不含坐标）与控制执行（pause / resume / lap / stop，无 start）
  JsonGrantDialog.java               受控 JSON 插件的逐项授权弹窗（默认只勾只读 status，可撤销，绑定内容指纹）
  ControlPanelActivity.java          受控面板：应用内 Activity 可移动窗口（状态摘要 / 声明字段 / 动作按钮，每次点击重新校验，插件系统关闭或停用即结束）
  BetaDir.java                       实验性功能外置目录 GPSHP/BETA（与 data 同级）：创建 BETA/plugins、说明与示例插件、列出目录中的 JSON 插件
  DebugReport.java                   调试窗口纯文本报告：GNSS / 记录 / 传感器 / 系统 / 插件 / 日志分区格式化
  DebugToolActivity.java             调试工具：应用内 Activity 可移动窗口（拖动、刷新、底层数据采集，插件系统关闭即停用）
  NotifyPerm.java                    通知权限统一判定与文案（13+ 查 POST_NOTIFICATIONS，所有版本查通知总开关，避免旧系统误报）
  GpxImporter.java                   GPX 导入解析（经纬度 / 海拔 / 时间 / 心率）
  BackupRestore.java                 换机备份 / 恢复（zip 打包与校验、设置序列化，跳过密钥）
  Workout.java                       运动类型、配速、跳绳 MET 卡路里、心率区间、计圈距离等纯计算
  BleHrClient.java                   BLE 标准心率服务（0x180D）扫描 / 连接 / 重连
  WorkoutVoice.java                  系统 TTS 语音播报与震动提示
  GpshpData.java                     .data 编解码与统计算法
  TrackPoint.java                    轨迹点模型与距离计算
  TrackStore.java                    轨迹目录 / 历史记录 / 保存与读取
  StorageBackends.java               直接存储 / SAF / MediaStore 后端兼容
  RawLogger.java                     原样日志与崩溃堆栈
  TrackExporter.java                 GPX / KML / CSV 导出
  PhotoStore.java                    活动图 PNG 保存到 CAMM PhotoAddress
  NmeaSky.java                       NMEA GGA / GSA / GSV 解析与星历 / DOP 纯逻辑
  Sgp4Core.java / Sgp4ElsetRec.java  Vallado SGP4/SDP4 轨道传播算法（Public Domain / Unlicense）
  Sgp4.java                          TLE 解析、轨道传播、TEME→ECEF→方位仰角
  TleStore.java                      CelesTrak 免费 TLE 拉取（6 小时节流）与本地缓存 / 导入
  SdrNode.java                       Web SDR 前端 API 适配（KiwiSDR /status、JSON、纯文本）
  SkyActivity.java                   360° 极坐标卫星雷达（实时经纬度 + 手机仰角指向 + 三源叠加）
  PhoneAttitude.java                 手机姿态方位/仰角、球面角距与视场判定
  DeviceCompat.java                  小米/红米 HyperOS 识别、保活指引与定位间隔适配
  RecordTileService.java             快捷设置磁贴（一键开始 / 暂停 / 继续）
  RecordWidgetProvider.java          2×2 桌面小组件（状态 / 距离 / 用时 / 心率）
  AutoActionReceiver.java            小组件点击与 BETA 自动化 Intent 出口
build.sh                             手工构建脚本（aapt2 → javac → d8 → zipalign → apksigner）
CHANGELOG.md                         版本记录
```

## 版本记录

当前版本 **v1.9.18**。完整历史见 [CHANGELOG.md](CHANGELOG.md)，主要包括：原样日志、保存策略重构、Android 7–16 存储与崩溃兼容、全传感器融合、双底图、缩放兜底与全缩放级别补瓦片、活动图导出补图、启动校准与罗盘画 8 字引导、静止防漂移与海拔保护、跑步 / 跳绳运动模式、BLE 心率设备与地图手环黄色距离箭头、罗盘抗抖动、面向普通用户的新手引导 / 后台保活自检 / 记录管理 / 换机备份恢复 / 分享 / GPX 导入 / 夜间模式 / 简单模式 / 低电量与定位异常提示 / 通知栏操作 / 实验性功能（BETA）容器·周围广播·插件系统网关·JSON 声明式插件·调试工具 Activity 可移动窗口·插件列表（JSON 插件逐项启用停用 + 第三方插件授权）·BETA 外置目录（BETA/plugins 插件发现）·JSON 受控插件（type = control，逐项授权 + 内容指纹绑定 + 受控面板）。JSON 插件弹窗改为自定义滚动列表（修复部分 ROM 上只显示说明不显示列表）。通知权限按系统版本统一判定（修复 Android 13 以下误报未授予）。

## 已知限制

- 手机没有 SDR 射频前端：无法直接接收 1575.42 MHz GPS L1 射频，公开 Web SDR（KiwiSDR / WebSDR，10 kHz–30 MHz 短波）也不对外提供 GPS 卫星解调流。360° 雷达图中「本机 GNSS」是芯片实测，「TLE + SGP4」是本地轨道推算，Web SDR 节点仅在自建前端提供方位仰角时才会绘制对应点位；KiwiSDR `/status` 只显示该节点本地 GPS 跟踪数，不代表用户头顶的实时射频接收。
- 室内、地下、金属遮挡等弱信号环境下，GNSS 仍可能出现漂移或定位失败；ZUPT 只能抑制「人没动却画线」，无法让卫星在室内定位。
- 蓝色箭头指向磁北，与真北存在磁偏角；受磁干扰时可在室外手持画 8 字校准（进入应用会自动检测罗盘精度，也可在「传感器」面板点「传感器校准」重开）。
- Esri 影像对部分区域 / 缩放级别没有覆盖，此时显示上一级放大影像或经纬网格。
- 免费瓦片服务可能限流或不可达，此时仅显示已缓存瓦片或经纬网格，红线记录不受影响。
- Android 厂商的后台限制差异很大；如需长时间息屏记录，请同时允许后台定位并关闭电池优化。
- 运动模式的心率支持标准 BLE 心率广播（0x180D）以及小米 / 华米老款 Huami 经典认证（手环 3–6 等，需本地导入 32 位 auth key）。**手环 7（Zepp OS，ECDH/2021 分块协议）、手环 7 Pro / 8 / 9 / 10、红米 / 小米手表（Xiaomi protobuf 协议）暂未实现私有协议**，这些新款优先使用官方「心率广播」（本应用不接厂商 SDK、不联网、不要求账号授权）；其中**小米手环 9 Pro 需将固件升级到 2025 年 10 月及以后版本，并在手环「设置 → 蓝牙心率广播」开启**，之后即可被 GPSHP 直接扫描绑定，不需要填写密钥；若具体手表不支持心率广播，需要按型号另行适配。语音播报依赖系统中文 TTS 引擎，没有时静默降级。
- 地图黄色手环箭头来自蓝牙 RSSI 距离估算：手机无法通过标准 BLE 得知手环方向，所以箭头位置只是示意（标签已注明“非方位”）；RSSI 易受人体遮挡与环境影响，显示的是大致距离区间，不是精确测距。
- 没有计步传感器的机型步频按速度与步幅估算；卡路里为体重 + 距离 / 速度的估算值，不构成医学或训练建议。
- 实验性功能外置目录 `GPSHP/BETA/`（与 `data` 同级）在总开关开启时创建，内含 `plugins/`；Android 11+ 无「所有文件访问」且未授权 SAF 目录时，实际位置在 `Download/GPSHP/BETA/plugins/`（媒体存储），面板上的「插件目录」会显示真实路径；关闭总开关不删除目录与其中的文件。
- 实验性功能「JSON 插件」不加载外部代码、不执行脚本、不提供系统级悬浮窗：`type = debug` 的调试窗口是应用内浮动 Activity（切到其他 App 时不会覆盖显示），仅在插件系统开启时可用；未开始记录时窗口显示独立预览传感器数据与上次缓存定位，不采集 GNSS；窗口位置会保存，开关不持久化（重新打开应用需再次点击打开）；`type = overlay` 可用字段限定为白名单，未知字段会被忽略。
- 实验性功能「插件系统」v1 仅支持控制已开始的记录，不能由插件启动新记录；状态摘要不含坐标与轨迹文件；插件必须已安装、签名与授权记录一致，且需在 GPSHP 内手动授权；关闭插件系统后所有调用被拒（包括已绑定的插件）。「插件列表」中第三方 App 一栏仅列出已安装且声明 `com.gpshp.tracker.action.PLUGIN` 的插件 App；未安装时显示空状态与接入说明，属正常现象。
- 实验性功能「向周围广播」依赖手机蓝牙 BLE 广播/扫描：部分机型需系统支持多广播（不支持时会提示）；广播半径为设备侧的接收过滤阈值，同时按信号强度调整发射功率，实际蓝牙可达距离受环境、遮挡与机型发射功率影响；RSSI 距离与光谱色相不是测距 / 测向；两台设备需同时打开实验性功能页并有一方开启「向周围广播」。
- 跳绳次数由加速度峰值估算，准确性受手机放置位置（口袋 / 手持）和跳跃幅度影响，仅作运动参考；没有轨迹点的室内跳绳记录只保存为 `.data`，不会导出 GPX / CSV / 活动图。

## 许可

[MIT](LICENSE)。可自由使用、修改、分发；第三方地图瓦片服务受其各自条款约束，不在本许可证覆盖范围内。
