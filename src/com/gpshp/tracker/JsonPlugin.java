package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v1.9.4 实验性功能「插件系统（BETA）」的 JSON 声明式插件。
 *
 * 定位：
 *  · 插件文件是纯 JSON 文本（第一个非空字符必须是 {），不加载任何代码 / dex / 脚本；
 *  · 支持三种类型：
 *      - type = "debug"：打开内置的 {@link DebugToolActivity}（Activity 可移动窗口，
 *        显示底层全部采集信息：GNSS / 记录 / 全部传感器 / 系统 / 插件 / 原样日志）；
 *      - type = "overlay"：由宿主在应用内渲染一个按字段白名单显示的可移动调试浮窗；
 *      - type = "control"（v1.9.8）：受控面板（{@link ControlPanelActivity}）。在 JSON 里声明
 *        申请的能力（caps：status / control）与可用动作（actions：pause / resume / lap / stop），
 *        打开前必须由用户逐项授权（授权记录绑定本插件 JSON 内容指纹，内容一改自动失效），
 *        每次点击动作都重新校验「插件系统开启 + 插件已启用 + 授权覆盖」；
 *        只能读取不含坐标的状态摘要、只能控制已开始的记录，不能启动新记录、不能读坐标 / 文件；
 *  · 内置插件「调试工具」（id = debug_tool，type = debug）默认安装，插件系统关闭时不启用；
 *  · 字段只能从宿主白名单里选择，内容全部由宿主提供，插件无法读取文件、网络或任意数据；
 *  · 插件系统（PluginTrust.isSystemEnabled）关闭时，所有 JSON 插件（含内置）都不启用。
 *
 * 插件 JSON 示例（type = debug）：
 * {
 *   "gpshp_plugin": 1,
 *   "id": "debug_tool",
 *   "name": "调试工具",
 *   "version": "2.0",
 *   "type": "debug",
 *   "debug": { "title": "调试工具 · 底层数据", "refresh_ms": 1000 }
 * }
 *
 * 插件 JSON 示例（type = overlay）：
 * {
 *   "gpshp_plugin": 1,
 *   "id": "my_plugin",
 *   "name": "我的插件",
 *   "version": "1.0",
 *   "type": "overlay",
 *   "overlay": { "title": "调试信息", "refresh_ms": 1000, "fields": ["time", "position"] }
 * }
 */
public final class JsonPlugin {
    private JsonPlugin() {}

    public static final String KEY_SCHEMA = "gpshp_plugin";
    public static final int SCHEMA_VERSION = 1;
    public static final String TYPE_OVERLAY = "overlay";
    public static final String TYPE_DEBUG = "debug";
    /** v1.9.8 受控面板（状态摘要 + 控制已开始的记录，需逐项授权）。 */
    public static final String TYPE_CONTROL = "control";
    public static final String BUILTIN_ID = "debug_tool";
    public static final String BUILTIN_NAME = "调试工具";

    /** v1.9.8 JSON 插件的受控能力关键字（映射到 PluginApi 的 CAP_* 位）。 */
    public static final String CAP_KEY_STATUS = "status";
    public static final String CAP_KEY_CONTROL = "control";
    public static final String[] CAP_KEYS = {CAP_KEY_STATUS, CAP_KEY_CONTROL};
    private static final String[] CAP_LABELS = {
            "读取记录状态摘要（不含坐标）",
            "控制已开始的记录（暂停 / 继续 / 计圈 / 停止）"
    };
    /** v1.9.8 受控面板允许声明的动作（白名单）。 */
    public static final String[] ACTION_KEYS = {"pause", "resume", "lap", "stop"};
    private static final String[] ACTION_LABELS = {"暂停", "继续", "计圈", "停止并保存"};
    /** JSON 插件授权记录前缀（gpshp_json_plugins 偏好内，键 = grant_<id>）。 */
    public static final String GRANT_PREFIX = "grant_";

    /** 单个插件文件大小上限（UTF-8 字节）。 */
    public static final int MAX_BYTES = 64 * 1024;
    public static final int MAX_ID_LEN = 32;
    public static final int MAX_NAME_LEN = 24;
    public static final int MAX_TITLE_LEN = 20;
    public static final int MAX_VERSION_LEN = 16;
    public static final int MAX_FIELDS = 16;
    public static final int DEFAULT_REFRESH_MS = 1000;
    public static final int MIN_REFRESH_MS = 500;
    public static final int MAX_REFRESH_MS = 5000;
    /** 用户额外加载的 JSON 插件数量上限（内置调试工具不算）。 */
    public static final int MAX_USER_PLUGINS = 8;

    /** 用户加载的插件存储位置：独立偏好文件，不随备份导出。 */
    public static final String PREF_NAME = "gpshp_json_plugins";
    public static final String KEY_PREFIX = "plugin_";
    /** v1.9.6 单个 JSON 插件的启用状态（默认启用；停用后不出现在可打开列表、已打开的窗口自行结束）。 */
    public static final String ENABLED_PREFIX = "enabled_";

    /** 白名单调试字段（顺序即界面提示顺序）。 */
    public static final String[] FIELD_KEYS = {
            "time", "position", "accuracy", "satellites", "speed", "bearing",
            "hr", "record", "points", "distance", "plugin_api", "nearby"
    };

    private static final String[] FIELD_LABELS = {
            "时间", "最近定位", "定位精度", "卫星数", "速度", "罗盘方位",
            "心率", "记录状态", "轨迹点数", "累计距离", "插件 API", "周围广播"
    };

    /** 校验后的插件。 */
    public static final class Plugin {
        public final String id;
        public final String name;
        public final String version;
        public final String type;
        public final String title;
        public final int refreshMs;
        public final String[] fields;
        public final boolean builtin;
        /** 原始 JSON 文本（用户加载的插件会原样保存，便于再次解析）。 */
        public final String raw;
        /** v1.9.8 受控插件申请的能力位（PluginApi.CAP_STATUS / CAP_CONTROL；非 control 类型为 0）。 */
        public final int requestCaps;
        /** v1.9.8 受控插件声明的动作（pause / resume / lap / stop；非 control 类型为空数组）。 */
        public final String[] actions;

        Plugin(String id, String name, String version, String type, String title,
               int refreshMs, String[] fields, boolean builtin, String raw,
               int requestCaps, String[] actions) {
            this.id = id;
            this.name = name;
            this.version = version;
            this.type = type;
            this.title = title;
            this.refreshMs = refreshMs;
            this.fields = fields;
            this.builtin = builtin;
            this.raw = raw;
            this.requestCaps = requestCaps;
            this.actions = actions == null ? new String[0] : actions;
        }

        public boolean isControl() {
            return TYPE_CONTROL.equals(type);
        }
    }

    /** v1.9.8 JSON 插件授权记录：能力位 + 绑定内容指纹 + 授权时间。 */
    public static final class Grant {
        public final int caps;
        public final String fingerprint;
        public final long grantedAtMs;

        Grant(int caps, String fingerprint, long grantedAtMs) {
            this.caps = caps;
            this.fingerprint = fingerprint;
            this.grantedAtMs = grantedAtMs;
        }
    }

    /** 解析结果：plugin 非空表示成功，否则 error 为原因。 */
    public static final class Result {
        public final Plugin plugin;
        public final String error;

        Result(Plugin plugin, String error) {
            this.plugin = plugin;
            this.error = error;
        }

        public boolean ok() {
            return plugin != null;
        }
    }

    private static Result fail(String error) {
        return new Result(null, error);
    }

    // ===================== 纯逻辑：解析与校验 =====================

    public static boolean isValidId(String id) {
        if (id == null) return false;
        int n = id.length();
        if (n < 1 || n > MAX_ID_LEN) return false;
        char first = id.charAt(0);
        if (!(first >= 'a' && first <= 'z')) return false;
        for (int i = 1; i < n; i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    public static boolean isKnownField(String key) {
        if (key == null) return false;
        for (String k : FIELD_KEYS) {
            if (k.equals(key)) return true;
        }
        return false;
    }

    public static int fieldIndex(String key) {
        if (key == null) return -1;
        for (int i = 0; i < FIELD_KEYS.length; i++) {
            if (FIELD_KEYS[i].equals(key)) return i;
        }
        return -1;
    }

    public static String fieldLabel(String key) {
        int i = fieldIndex(key);
        return i < 0 ? "" : FIELD_LABELS[i];
    }

    public static String fieldListText() {
        StringBuilder sb = new StringBuilder();
        for (String k : FIELD_KEYS) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(k);
        }
        return sb.toString();
    }

    // ===================== v1.9.8 纯逻辑：受控能力 / 动作 =====================

    /** 能力关键字 → PluginApi 能力位；未知返回 0。 */
    public static int capBit(String key) {
        if (key == null) return 0;
        String k = key.trim().toLowerCase(Locale.US);
        if (CAP_KEY_STATUS.equals(k)) return PluginApi.CAP_STATUS;
        if (CAP_KEY_CONTROL.equals(k)) return PluginApi.CAP_CONTROL;
        return 0;
    }

    public static String capLabel(String key) {
        int bit = capBit(key);
        if (bit == PluginApi.CAP_STATUS) return CAP_LABELS[0];
        if (bit == PluginApi.CAP_CONTROL) return CAP_LABELS[1];
        return "";
    }

    public static String capKeyForBit(int bit) {
        if (bit == PluginApi.CAP_STATUS) return CAP_KEY_STATUS;
        if (bit == PluginApi.CAP_CONTROL) return CAP_KEY_CONTROL;
        return "";
    }

    public static String capListText() {
        return CAP_KEY_STATUS + " / " + CAP_KEY_CONTROL;
    }

    public static boolean isKnownAction(String key) {
        if (key == null) return false;
        return actionIndex(key) >= 0;
    }

    public static int actionIndex(String key) {
        if (key == null) return -1;
        String k = key.trim().toLowerCase(Locale.US);
        for (int i = 0; i < ACTION_KEYS.length; i++) {
            if (ACTION_KEYS[i].equals(k)) return i;
        }
        return -1;
    }

    public static String actionLabel(String key) {
        int i = actionIndex(key);
        return i < 0 ? "" : ACTION_LABELS[i];
    }

    public static String actionListText() {
        StringBuilder sb = new StringBuilder();
        for (String k : ACTION_KEYS) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(k);
        }
        return sb.toString();
    }

    /** 能力位 → 中文摘要（复用第三方插件同一套能力位）。 */
    public static String capsSummary(int bits) {
        return PluginApi.capsSummary(PluginApi.sanitizeCaps(bits));
    }

    /** 动作数组 → 中文摘要，例如「暂停 / 计圈」。 */
    public static String actionsSummary(String[] actions) {
        if (actions == null || actions.length == 0) return "无";
        StringBuilder sb = new StringBuilder();
        for (String a : actions) {
            String lb = actionLabel(a);
            if (lb.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(lb);
        }
        return sb.length() == 0 ? "无" : sb.toString();
    }

    /** 插件内容指纹（SHA-256）：授权绑定它，JSON 内容或被改动即失效。 */
    public static String fingerprint(Plugin p) {
        if (p == null || p.raw == null) return "";
        return PluginTrust.sha256Hex(p.raw.getBytes(StandardCharsets.UTF_8));
    }

    public static String encodeGrant(int caps, String fingerprint, long grantedAtMs) {
        return PluginApi.sanitizeCaps(caps) + "|" + grantedAtMs + "|"
                + (fingerprint == null ? "" : fingerprint);
    }

    /** 解析 JSON 插件授权记录；格式非法返回 null。 */
    public static Grant parseGrant(String raw) {
        if (raw == null) return null;
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 3) return null;
        int caps;
        long ts;
        try {
            caps = Integer.parseInt(parts[0]);
            ts = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (caps <= 0 || caps > PluginApi.CAP_ALL) return null;
        if (ts <= 0L) return null;
        if (!PluginTrust.isValidSigHex(parts[2])) return null;
        return new Grant(caps, parts[2].toLowerCase(Locale.US), ts);
    }

    /** 授权记录是否仍适用于该插件：指纹一致且至少有一项能力。 */
    public static boolean grantUsable(Grant g, Plugin p) {
        if (g == null || p == null) return false;
        if (g.caps <= 0) return false;
        String fp = fingerprint(p);
        return !fp.isEmpty() && fp.equalsIgnoreCase(g.fingerprint);
    }

    /** 授权是否覆盖所需能力位（不要求与申请一致，只看是否在授权范围内）。 */
    public static boolean grantCovers(Grant g, Plugin p, int needCap) {
        if (!grantUsable(g, p)) return false;
        int need = PluginApi.sanitizeCaps(needCap);
        if (need == 0) return false;
        return (g.caps & need) == need;
    }

    /** 授权能力必须是插件申请能力的子集（不能授权插件未申请的）。 */
    public static boolean isGrantSubset(int caps, Plugin p) {
        if (p == null) return false;
        int c = PluginApi.sanitizeCaps(caps);
        return c != 0 && (c & p.requestCaps) == c;
    }

    private static boolean isIntegral(Number n) {
        if (n == null) return false;
        if (n instanceof Long || n instanceof Integer) return true;
        double d = n.doubleValue();
        return !Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d);
    }

    /** 解析并校验插件 JSON。首部（第一个非空字符）必须是 {。 */
    public static Result parse(String text) {
        if (text == null) return fail("插件文件内容为空");
        String t = text;
        if (t.startsWith("\uFEFF")) t = t.substring(1);
        t = t.trim();
        if (t.isEmpty()) return fail("插件文件内容为空");
        if (t.charAt(0) != '{') {
            return fail("插件文件首部必须是 JSON 对象（第一个非空字符应为 {，不支持的格式）");
        }
        Map<String, Object> root;
        try {
            root = MiniJson.parseObject(t);
        } catch (MiniJson.ParseException e) {
            return fail("JSON 解析失败：" + e.getMessage());
        }

        Object sv = root.get(KEY_SCHEMA);
        if (!(sv instanceof Number) || !isIntegral((Number) sv)
                || ((Number) sv).intValue() != SCHEMA_VERSION) {
            return fail("不支持的插件格式（需要 \"" + KEY_SCHEMA + "\": " + SCHEMA_VERSION + "）");
        }

        Object tv = root.get("type");
        if (!(tv instanceof String)) return fail("缺少插件类型 type");
        String type = ((String) tv).trim().toLowerCase(Locale.US);
        boolean isDebug = TYPE_DEBUG.equals(type);
        boolean isControl = TYPE_CONTROL.equals(type);
        if (!isDebug && !isControl && !TYPE_OVERLAY.equals(type)) {
            return fail("不支持的插件类型：" + tv + "（支持 " + TYPE_DEBUG + " 调试窗口 / "
                    + TYPE_OVERLAY + " 声明浮窗 / " + TYPE_CONTROL + " 受控面板）");
        }

        Object iv = root.get("id");
        if (!(iv instanceof String) || !isValidId((String) iv)) {
            return fail("插件 id 非法（需小写字母开头，只含 a-z 0-9 _，最长 " + MAX_ID_LEN + " 位）");
        }
        String id = (String) iv;

        Object nv = root.get("name");
        if (!(nv instanceof String)) return fail("缺少插件名称 name");
        String name = ((String) nv).trim();
        if (name.isEmpty()) return fail("插件名称不能为空");
        if (name.length() > MAX_NAME_LEN) return fail("插件名称过长（最多 " + MAX_NAME_LEN + " 字）");

        String version = "1.0";
        Object vv = root.get("version");
        if (vv != null) {
            if (!(vv instanceof String) && !(vv instanceof Number)) {
                return fail("version 必须是字符串或数字");
            }
            version = String.valueOf(vv).trim();
            if (version.isEmpty()) version = "1.0";
            if (version.length() > MAX_VERSION_LEN) {
                return fail("version 过长（最多 " + MAX_VERSION_LEN + " 字符）");
            }
        }

        String cfgKey = isDebug ? "debug" : (isControl ? "control" : "overlay");
        Object ov = root.get(cfgKey);
        if (ov == null && isDebug) {
            // 兼容：debug 类型也接受 overlay 配置块（title / refresh_ms）
            ov = root.get("overlay");
            if (ov != null) cfgKey = "overlay";
        }
        if (!(ov instanceof Map)) return fail("缺少 " + cfgKey + " 配置");
        Map<?, ?> cfg = (Map<?, ?>) ov;

        String title = name;
        Object ttl = cfg.get("title");
        if (ttl != null) {
            if (!(ttl instanceof String)) return fail(cfgKey + ".title 必须是字符串");
            String s = ((String) ttl).trim();
            if (!s.isEmpty()) title = s;
            if (title.length() > MAX_TITLE_LEN) {
                return fail(cfgKey + ".title 过长（最多 " + MAX_TITLE_LEN + " 字）");
            }
        }

        int refresh = DEFAULT_REFRESH_MS;
        Object rv = cfg.get("refresh_ms");
        if (rv != null) {
            if (!(rv instanceof Number) || !isIntegral((Number) rv)) {
                return fail(cfgKey + ".refresh_ms 必须是整数");
            }
            long ms = ((Number) rv).longValue();
            if (ms < MIN_REFRESH_MS) ms = MIN_REFRESH_MS;
            if (ms > MAX_REFRESH_MS) ms = MAX_REFRESH_MS;
            refresh = (int) ms;
        }

        List<String> fields = new ArrayList<>();
        int requestCaps = 0;
        List<String> actions = new ArrayList<>();
        if (isDebug) {
            // debug 类型固定显示宿主的全部底层采集信息，不需要也不使用 fields 白名单
        } else if (isControl) {
            // ---- v1.9.8 受控能力声明 ----
            Object cv = cfg.get("caps");
            if (!(cv instanceof List) || ((List<?>) cv).isEmpty()) {
                return fail("control.caps 必须是非空数组（可用：" + capListText() + "）");
            }
            List<?> cl = (List<?>) cv;
            if (cl.size() > CAP_KEYS.length * 2) {
                return fail("control.caps 项过多（只支持 " + capListText() + "）");
            }
            for (Object o : cl) {
                if (!(o instanceof String)) return fail("control.caps 只能包含能力名（字符串）");
                int bit = capBit((String) o);
                if (bit == 0) {
                    return fail("control.caps 不支持的能力：" + o + "（可用：" + capListText() + "）");
                }
                requestCaps |= bit;
            }
            requestCaps = PluginApi.sanitizeCaps(requestCaps);
            if (requestCaps == 0) {
                return fail("control.caps 没有可用能力（可用：" + capListText() + "）");
            }
            Object av = cfg.get("actions");
            if (av != null) {
                if (!(av instanceof List)) return fail("control.actions 必须是数组（可用：" + actionListText() + "）");
                List<?> al = (List<?>) av;
                if (al.isEmpty()) return fail("control.actions 不能为空数组（不用请省略）");
                if (al.size() > ACTION_KEYS.length * 2) {
                    return fail("control.actions 项过多（可用：" + actionListText() + "）");
                }
                for (Object o : al) {
                    if (!(o instanceof String)) return fail("control.actions 只能包含动作名（字符串）");
                    String key = ((String) o).trim().toLowerCase(Locale.US);
                    if (!isKnownAction(key)) {
                        return fail("control.actions 不支持的动作：" + o + "（可用：" + actionListText() + "）");
                    }
                    if (!actions.contains(key)) actions.add(key);
                }
                if ((requestCaps & PluginApi.CAP_CONTROL) == 0) {
                    return fail("control.actions 需要同时申请 control 能力");
                }
            } else if ((requestCaps & PluginApi.CAP_CONTROL) != 0) {
                // 申请了 control 但未写 actions：默认允许全部四个动作
                for (String a : ACTION_KEYS) actions.add(a);
            }
            Object fv = cfg.get("fields");
            if (fv != null) {
                if (!(fv instanceof List)) return fail("control.fields 必须是数组");
                List<?> fl = (List<?>) fv;
                if (fl.size() > MAX_FIELDS) {
                    return fail("control.fields 字段过多（最多 " + MAX_FIELDS + " 个）");
                }
                for (Object o : fl) {
                    if (!(o instanceof String)) return fail("control.fields 只能包含字段名（字符串）");
                    String key = ((String) o).trim().toLowerCase(Locale.US);
                    if (!isKnownField(key)) continue;
                    if (!fields.contains(key)) fields.add(key);
                }
                if (fields.isEmpty()) {
                    return fail("control.fields 没有可用字段（可用字段：" + fieldListText() + "）");
                }
            }
        } else {
            Object fv = cfg.get("fields");
            if (!(fv instanceof List) || ((List<?>) fv).isEmpty()) {
                return fail(cfgKey + ".fields 必须是非空数组");
            }
            List<?> fl = (List<?>) fv;
            if (fl.size() > MAX_FIELDS) {
                return fail(cfgKey + ".fields 字段过多（最多 " + MAX_FIELDS + " 个）");
            }
            for (Object o : fl) {
                if (!(o instanceof String)) return fail(cfgKey + ".fields 只能包含字段名（字符串）");
                String key = ((String) o).trim().toLowerCase(Locale.US);
                if (!isKnownField(key)) continue;       // 未知字段忽略，保证向后兼容
                if (!fields.contains(key)) fields.add(key);
            }
            if (fields.isEmpty()) {
                return fail(cfgKey + ".fields 没有可用字段（可用字段：" + fieldListText() + "）");
            }
        }

        Plugin plugin = new Plugin(id, name, version, type, title, refresh,
                fields.toArray(new String[0]), BUILTIN_ID.equals(id), t,
                requestCaps, actions.toArray(new String[0]));
        return new Result(plugin, null);
    }

    // ===================== 纯逻辑：调试字段格式化 =====================

    /** 宿主状态快照（全部来自本机，不包含任何网络或外部输入）。 */
    public static final class Snapshot {
        public long timeMs;
        public boolean hasFix;
        public double lat, lon;
        public float accuracy, speed, bearing;
        public int gpsSats, beidouSats;
        public int hr, avgHr;
        public boolean tracking, paused;
        public int points;
        public double distM;
        public boolean pluginSystemOn;
        public int pluginGrants;
        public boolean nearbyBroadcasting;
        public int nearbyRadiusM, nearbyPeers;
    }

    private static int normalizeBearing(float bearing) {
        if (Float.isNaN(bearing) || Float.isInfinite(bearing)) return 0;
        int b = Math.round(bearing);
        return ((b % 360) + 360) % 360;
    }

    /** 按字段白名单生成一行调试文案；未知字段返回 null。 */
    public static String formatField(String key, Snapshot s) {
        if (key == null || s == null) return null;
        switch (key) {
            case "time":
                return "时间 " + new SimpleDateFormat("HH:mm:ss", Locale.US)
                        .format(new Date(s.timeMs > 0 ? s.timeMs : System.currentTimeMillis()));
            case "position":
                if (!s.hasFix) return "坐标 —（尚无定位）";
                return String.format(Locale.US, "坐标 %.6f, %.6f", s.lat, s.lon);
            case "accuracy":
                if (!s.hasFix || s.accuracy <= 0) return "精度 —";
                return String.format(Locale.US, "精度 ±%.1f m", s.accuracy);
            case "satellites":
                if (s.gpsSats + s.beidouSats <= 0) return "卫星 —";
                return String.format(Locale.US, "卫星 GPS %d · 北斗 %d", s.gpsSats, s.beidouSats);
            case "speed":
                if (!s.hasFix) return "速度 —";
                return String.format(Locale.US, "速度 %.1f m/s", s.speed);
            case "bearing":
                return String.format(Locale.US, "罗盘方位 %d°", normalizeBearing(s.bearing));
            case "hr":
                if (s.hr <= 0) return "心率 —（未连接）";
                if (s.avgHr > 0) {
                    return String.format(Locale.US, "心率 %d bpm · 平均 %d", s.hr, s.avgHr);
                }
                return String.format(Locale.US, "心率 %d bpm", s.hr);
            case "record":
                return "记录 " + (!s.tracking ? "未开始" : (s.paused ? "已暂停" : "记录中"));
            case "points":
                return String.format(Locale.US, "轨迹点 %d", s.points);
            case "distance":
                if (s.distM < 0) return "距离 —";
                if (s.distM < 1000.0) {
                    return String.format(Locale.US, "距离 %.0f m", s.distM);
                }
                return String.format(Locale.US, "距离 %.2f km", s.distM / 1000.0);
            case "plugin_api":
                if (!s.pluginSystemOn) return "插件 API 已关闭";
                return String.format(Locale.US, "插件 API 已开放 · 已授权 %d 个", s.pluginGrants);
            case "nearby":
                if (!s.nearbyBroadcasting) {
                    return String.format(Locale.US, "周围广播 未开启（范围 %d m）", s.nearbyRadiusM);
                }
                return String.format(Locale.US, "周围广播 已开启 · %d m · 发现 %d 台",
                        s.nearbyRadiusM, s.nearbyPeers);
            default:
                return null;
        }
    }

    /** 按插件声明的字段顺序拼出浮窗文本。 */
    public static String format(Plugin p, Snapshot s) {
        if (p == null || s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String key : p.fields) {
            String line = formatField(key, s);
            if (line == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    // ===================== Android 侧：内置插件与存储 =====================

    public static String readAll(InputStream in, int maxBytes) throws IOException {
        if (in == null) throw new IOException("无法打开插件文件");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0, n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("插件文件过大（上限 " + (maxBytes / 1024) + " KB）");
            }
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 读取内置插件「调试工具」（res/raw/debug_tool_plugin.json）；异常返回 null。 */
    public static Plugin builtin(Context ctx) {
        if (ctx == null) return null;
        InputStream in = null;
        try {
            in = ctx.getResources().openRawResource(R.raw.debug_tool_plugin);
            String text = readAll(in, MAX_BYTES);
            Result r = parse(text);
            return r.ok() ? r.plugin : null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    /** 已加载的用户 JSON 插件（不含内置调试工具）。 */
    public static List<Plugin> userPlugins(Context ctx) {
        List<Plugin> out = new ArrayList<>();
        if (ctx == null) return out;
        Map<String, ?> all = prefs(ctx).getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            if (k == null || !k.startsWith(KEY_PREFIX)) continue;
            Object v = e.getValue();
            if (!(v instanceof String)) continue;
            Result r = parse((String) v);
            if (!r.ok() || r.plugin.builtin) continue;
            if (!k.equals(KEY_PREFIX + r.plugin.id)) continue;
            out.add(r.plugin);
        }
        return out;
    }

    /** 已装插件总列表：内置「调试工具」排第一，其后是用户加载的 JSON 插件。 */
    public static List<Plugin> installed(Context ctx) {
        List<Plugin> out = new ArrayList<>();
        Plugin b = builtin(ctx);
        if (b != null) out.add(b);
        out.addAll(userPlugins(ctx));
        return out;
    }

    /** v1.9.8 按 id 找当前已装插件（内置或已加载用户插件）；找不到返回 null。 */
    public static Plugin findInstalled(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty() || !isValidId(id)) return null;
        if (BUILTIN_ID.equals(id)) return builtin(ctx);
        String raw = prefs(ctx).getString(KEY_PREFIX + id, null);
        if (raw == null) return null;
        Result r = parse(raw);
        if (!r.ok() || !id.equals(r.plugin.id) || r.plugin.builtin) return null;
        return r.plugin;
    }

    // ===================== v1.9.8 Android 侧：JSON 插件受控授权 =====================

    /** 读取 JSON 插件授权记录（原始记录，不校验启用 / 系统开关）。 */
    public static Grant grantFor(Context ctx, String id) {
        if (ctx == null || id == null || !isValidId(id)) return null;
        return parseGrant(prefs(ctx).getString(GRANT_PREFIX + id, null));
    }

    /** 授权当前是否有效可用：插件系统开启 + 授权指纹与当前插件内容一致。 */
    public static boolean isGranted(Context ctx, Plugin p) {
        if (ctx == null || p == null || !p.isControl()) return false;
        if (!PluginTrust.isSystemEnabled(ctx)) return false;
        return grantUsable(grantFor(ctx, p.id), p);
    }

    /**
     * 为受控 JSON 插件保存授权：caps 必须是插件申请能力的非空子集；
     * 授权绑定插件当前 JSON 内容指纹（内容修改后原授权自动失效）。
     */
    public static boolean authorizeControl(Context ctx, Plugin p, int caps) {
        if (ctx == null || p == null || !p.isControl()) return false;
        if (!PluginTrust.isSystemEnabled(ctx)) return false;
        if (!isInstalled(ctx, p.id)) return false;
        if (!isGrantSubset(caps, p)) return false;
        int c = PluginApi.sanitizeCaps(caps);
        String fp = fingerprint(p);
        if (fp.isEmpty()) return false;
        boolean ok = prefs(ctx).edit().putString(GRANT_PREFIX + p.id,
                encodeGrant(c, fp, System.currentTimeMillis())).commit();
        if (ok) RawLogger.write(ctx, "EVENT", "JSON_PLUGIN_GRANT|id=" + p.id + "|caps=" + c
                + "|fp=" + PluginTrust.shortSig(fp));
        return ok;
    }

    /** 撤销受控 JSON 插件授权。 */
    public static boolean revokeControl(Context ctx, String id) {
        if (ctx == null || id == null || !isValidId(id)) return false;
        boolean ok = prefs(ctx).edit().remove(GRANT_PREFIX + id).commit();
        if (ok) RawLogger.write(ctx, "EVENT", "JSON_PLUGIN_REVOKE|id=" + id);
        return ok;
    }

    /** 纯逻辑：启用状态文案（可单测）。 */
    public static String enabledLabel(boolean enabled) {
        return enabled ? "已启用" : "已停用";
    }

    /** 用户偏好里的启用状态（不含插件系统总开关），默认启用。 */
    public static boolean isEnabledPref(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) return false;
        return prefs(ctx).getBoolean(ENABLED_PREFIX + id, true);
    }

    /** 插件是否仍然装在本机（内置调试工具固定视为已安装；用户插件看偏好里是否还有记录）。 */
    public static boolean isInstalled(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) return false;
        if (BUILTIN_ID.equals(id)) return true;
        if (!isValidId(id)) return false;
        return prefs(ctx).contains(KEY_PREFIX + id);
    }

    /** 插件当前是否可用：插件系统开启、插件仍已安装 且 未被停用。 */
    public static boolean isEnabled(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) return false;
        if (!PluginTrust.isSystemEnabled(ctx)) return false;
        if (!isInstalled(ctx, id)) return false;
        return isEnabledPref(ctx, id);
    }

    /** 启用 / 停用单个 JSON 插件（插件系统关闭时不可更改）。返回是否写入成功。 */
    public static boolean setEnabled(Context ctx, String id, boolean on) {
        if (ctx == null || id == null || id.isEmpty()) return false;
        if (!PluginTrust.isSystemEnabled(ctx)) return false;
        if (!isValidId(id)) return false;
        boolean ok = prefs(ctx).edit().putBoolean(ENABLED_PREFIX + id, on).commit();
        if (ok) RawLogger.write(ctx, "EVENT", "JSON_PLUGIN_ENABLED|id=" + id + "|on=" + on);
        return ok;
    }

    public static int installedCount(Context ctx) {
        int n = builtin(ctx) != null ? 1 : 0;
        return n + userPlugins(ctx).size();
    }

    /**
     * 保存用户加载的 JSON 插件：成功返回 null，失败返回原因。
     * 不允许覆盖内置插件 id；数量上限 MAX_USER_PLUGINS。
     */
    public static String install(Context ctx, Result r) {
        if (ctx == null) return "上下文为空";
        if (r == null || !r.ok()) return r == null ? "解析结果为空" : r.error;
        Plugin p = r.plugin;
        if (BUILTIN_ID.equals(p.id)) return "id「" + BUILTIN_ID + "」是内置插件保留的，不能被覆盖";
        if (!isValidId(p.id)) return "插件 id 非法";
        SharedPreferences sp = prefs(ctx);
        String key = KEY_PREFIX + p.id;
        boolean exists = sp.contains(key);
        if (!exists && userPlugins(ctx).size() >= MAX_USER_PLUGINS) {
            return "已加载的 JSON 插件过多（最多 " + MAX_USER_PLUGINS + " 个）";
        }
        // v1.9.8 内容变化后原受控授权自动失效：重新加载同一 id 时清掉旧授权，需重新确认
        boolean ok = sp.edit().putString(key, p.raw).remove(GRANT_PREFIX + p.id).commit();
        if (!ok) return "保存插件失败";
        RawLogger.write(ctx, "EVENT", "JSON_PLUGIN_LOAD|id=" + p.id + "|fields=" + p.fields.length
                + "|caps=" + p.requestCaps);
        return null;
    }

    /** 移除用户加载的 JSON 插件；内置插件不可移除。 */
    public static boolean remove(Context ctx, String id) {
        if (ctx == null || id == null || BUILTIN_ID.equals(id)) return false;
        boolean ok = prefs(ctx).edit().remove(KEY_PREFIX + id)
                .remove(ENABLED_PREFIX + id).remove(GRANT_PREFIX + id).commit();
        if (ok) RawLogger.write(ctx, "EVENT", "JSON_PLUGIN_REMOVE|id=" + id);
        return ok;
    }
}
