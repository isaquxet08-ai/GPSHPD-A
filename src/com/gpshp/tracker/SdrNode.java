package com.gpshp.tracker;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.9.16 BETA · Web SDR 前端 API 适配器。
 *
 * 支持三种真实存在的输出格式（默认关闭，用户在 BETA 面板手动配置端点）：
 *  1) KiwiSDR 公开 /status：解析 GPS: acquire ..., track N, good M, fixes K
 *     （公开接口只给节点本地跟踪数，不含每星方位，不会凭空造点）；
 *  2) 自建 Web SDR 前端 JSON：{"satellites":[{"name":"GPS PRN21","az":210,"el":45,"snr":38}]}
 *     （同时兼容 SatChecker 风格 azimuth_deg / altitude_deg）；
 *  3) 纯文本行：NAME AZ EL [SNR]，空格或逗号分隔，# 开头为注释。
 *
 * 端点可以是 http(s):// URL，也可以是 host:port（TCP 明文，读一包即关闭）。
 * 只读取节点公开输出，不向节点上传本机位置或轨迹。
 */
public final class SdrNode {
    private SdrNode() {}

    public static final String PREF = "gpshp_state";
    public static final String KEY_ENDPOINT = "websdr_endpoint";
    private static final int MAX_BYTES = 64 * 1024;

    private static final Pattern KIWI_GPS = Pattern.compile(
            "GPS:\\s*[^<\\r\\n]*?track\\s*(\\d+)\\s*,\\s*good\\s*(\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern KIWI_FIXES = Pattern.compile(
            "fixes\\s*([0-9.]+[kKmM]?)", Pattern.CASE_INSENSITIVE);

    public static final class Result {
        public final List<NmeaSky.Sat> sats = new ArrayList<>();
        public String status = "";
        public String error = "";
        public boolean ok;
    }

    public static String loadEndpoint(Context ctx) {
        if (ctx == null) return "";
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_ENDPOINT, "");
    }

    public static void saveEndpoint(Context ctx, String endpoint) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (endpoint == null || endpoint.trim().isEmpty()) sp.edit().remove(KEY_ENDPOINT).apply();
        else sp.edit().putString(KEY_ENDPOINT, endpoint.trim()).apply();
    }

    /** 把 host[:port] 补全为 http://...；KiwiSDR 根地址补 /status。 */
    public static String normalize(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            if (s.contains("/") || s.contains(":")) return "http://" + s;
            return "";
        }
        return s;
    }

    /** 从配置端点读取并解析（在网络线程调用）。 */
    public static Result query(String rawEndpoint) {
        Result r = new Result();
        String ep = normalize(rawEndpoint);
        if (ep.isEmpty()) {
            // 允许 host:port 走 TCP 明文
            String hostPort = rawEndpoint == null ? "" : rawEndpoint.trim();
            String text = readTcp(hostPort);
            if (text == null) { r.error = "端点格式应为 http(s)://... 或 host:port"; return r; }
            return parse(text);
        }
        String text = readHttp(ep);
        if (text == null) {
            // KiwiSDR 根地址自动尝试 /status
            if (ep.endsWith(":8073") || ep.endsWith(":8073/")) {
                text = readHttp(ep.replaceAll("/?$", "/status"));
            }
        }
        if (text == null) { r.error = "连接 Web SDR 端点失败"; return r; }
        return parse(text);
    }

    /** 纯解析（可单测）。 */
    public static Result parse(String text) {
        Result r = new Result();
        if (text == null || text.trim().isEmpty()) { r.error = "空响应"; return r; }
        String t = text.trim();
        if (t.startsWith("{") || t.startsWith("[")) {
            parseJson(t, r);
        } else {
            parseTextLines(text, r);
            Matcher m = KIWI_GPS.matcher(text);
            if (m.find()) {
                String fixes = "";
                Matcher fm = KIWI_FIXES.matcher(text);
                if (fm.find()) fixes = ", fixes " + fm.group(1);
                r.status = "Web SDR 节点 GPS：track " + m.group(1)
                        + " / good " + m.group(2) + fixes;
            }
        }
        if (r.sats.isEmpty() && r.status.isEmpty()) r.error = "未识别到卫星数据";
        else r.ok = true;
        return r;
    }

    private static void parseTextLines(String text, Result r) {
        String[] lines = text.split("\r?\n");
        for (String line : lines) {
            if (line == null) continue;
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#") || s.startsWith("//")) continue;
            String[] f = s.split("[,\\s]+");
            if (f.length < 3) continue;
            // 找第一对连续数值列作为 az / el，之前所有列合并为名称（兼容 "GPS PRN05 120 35 41"）
            int k = -1;
            for (int i = 1; i + 1 < f.length; i++) {
                if (canFloat(f[i]) && canFloat(f[i + 1])) { k = i; break; }
            }
            if (k < 0) continue;
            try {
                StringBuilder nb = new StringBuilder();
                for (int i = 0; i < k; i++) {
                    if (i > 0) nb.append(' ');
                    nb.append(f[i]);
                }
                String name = nb.toString();
                float az = Float.parseFloat(f[k]);
                float el = Float.parseFloat(f[k + 1]);
                float snr = k + 2 < f.length && canFloat(f[k + 2])
                        ? Float.parseFloat(f[k + 2]) : -1f;
                if (az < 0 || az > 360 || el < -90 || el > 90) continue;
                r.sats.add(new NmeaSky.Sat(name, guessConst(name), az, el, snr, true));
            } catch (NumberFormatException ignored) { }
        }
    }

    @SuppressWarnings("unchecked")
    private static void parseJson(String text, Result r) {
        try {
            Object root = MiniJson.parse(text);
            Object arr = null;
            if (root instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) root;
                arr = m.get("satellites");
                if (arr == null) arr = m.get("sats");
                if (arr == null) arr = m.get("data");
                if (arr == null) {
                    Object gps = m.get("gps");
                    if (gps instanceof Map) {
                        Object tr = ((Map<String, Object>) gps).get("track");
                        Object gd = ((Map<String, Object>) gps).get("good");
                        if (tr != null) r.status = "Web SDR 节点 GPS：track " + tr
                                + (gd == null ? "" : " / good " + gd);
                    }
                }
            } else if (root instanceof List) {
                arr = root;
            }
            if (!(arr instanceof List)) return;
            List<Object> list = (List<Object>) arr;
            List<String> fields = null;
            if (root instanceof Map) {
                Object ff = ((Map<String, Object>) root).get("fields");
                if (ff instanceof List) {
                    fields = new ArrayList<>();
                    for (Object o : (List<Object>) ff) if (o != null) fields.add(String.valueOf(o));
                }
            }
            for (Object item : list) {
                if (item instanceof Map) {
                    Map<String, Object> m = (Map<String, Object>) item;
                    String name = str(m, "name", "sat", "id");
                    Float az = num(m, "az", "azimuth", "azimuth_deg");
                    Float el = num(m, "el", "elev", "elevation", "elevation_deg", "altitude_deg");
                    Float snr = num(m, "snr", "cno", "cn0", "db");
                    if (az == null || el == null || az < 0 || az > 360 || el < -90 || el > 90) continue;
                    String c = str(m, "constellation", "const", "system");
                    int ci = c == null ? guessConst(name == null ? "" : name) : constellationFromText(c);
                    r.sats.add(new NmeaSky.Sat(
                            name == null ? "SAT" : name, ci, az, el,
                            snr == null ? -1f : snr, true));
                } else if (item instanceof List && fields != null) {
                    // SatChecker 风格：data = [[...]], fields = [...]
                    List<Object> row = (List<Object>) item;
                    int ia = fields.indexOf("azimuth_deg");
                    int ie = fields.indexOf("altitude_deg");
                    int in = fields.indexOf("name");
                    if (ia < 0 || ie < 0 || ia >= row.size() || ie >= row.size()) continue;
                    try {
                        float az = Float.parseFloat(String.valueOf(row.get(ia)));
                        float el = Float.parseFloat(String.valueOf(row.get(ie)));
                        String name = in >= 0 && in < row.size() ? String.valueOf(row.get(in)) : "SAT";
                        r.sats.add(new NmeaSky.Sat(name, guessConst(name), az, el, -1f, true));
                    } catch (NumberFormatException ignored) { }
                }
            }
        } catch (Throwable ignored) { }
    }

    private static int constellationFromText(String c) {
        String s = c.toUpperCase(Locale.US);
        if (s.contains("BEIDOU") || s.equals("BDS")) return NmeaSky.CONST_BEIDOU;
        if (s.contains("GLONASS") || s.equals("GLO")) return NmeaSky.CONST_GLONASS;
        if (s.contains("GALILEO") || s.equals("GAL")) return NmeaSky.CONST_GALILEO;
        if (s.contains("QZSS")) return NmeaSky.CONST_QZSS;
        if (s.contains("GPS") || s.equals("GP")) return NmeaSky.CONST_GPS;
        return guessConst(s);
    }

    private static int guessConst(String name) {
        if (name == null) return NmeaSky.CONST_UNKNOWN;
        String n = name.toUpperCase(Locale.US);
        if (n.contains("BEIDOU") || n.contains("BDS") || n.startsWith("BD")) return NmeaSky.CONST_BEIDOU;
        if (n.contains("GLONASS") || n.startsWith("GL")) return NmeaSky.CONST_GLONASS;
        if (n.contains("GALILEO") || n.startsWith("GA")) return NmeaSky.CONST_GALILEO;
        if (n.contains("GPS") || n.startsWith("GP") || n.startsWith("PRN")) return NmeaSky.CONST_GPS;
        return NmeaSky.CONST_UNKNOWN;
    }

    private static boolean canFloat(String s) {
        if (s == null || s.isEmpty()) return false;
        try { Float.parseFloat(s); return true; }
        catch (NumberFormatException e) { return false; }
    }

    private static String str(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            Object o = m.get(k);
            if (o != null) return String.valueOf(o);
        }
        return null;
    }

    private static Float num(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            Object o = m.get(k);
            if (o == null) continue;
            try { return Float.parseFloat(String.valueOf(o)); }
            catch (NumberFormatException ignored) { }
        }
        return null;
    }

    private static String readHttp(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(6000);
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > MAX_BYTES) break;
            }
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private static String readTcp(String hostPort) {
        int c = hostPort.lastIndexOf(':');
        if (c <= 0 || c == hostPort.length() - 1) return null;
        String host = hostPort.substring(0, c);
        int port;
        try { port = Integer.parseInt(hostPort.substring(c + 1)); }
        catch (NumberFormatException e) { return null; }
        if (port < 1 || port > 65535) return null;
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new java.net.InetSocketAddress(host, port), 4000);
            s.setSoTimeout(4000);
            InputStream in = s.getInputStream();
            byte[] buf = new byte[4096];
            StringBuilder sb = new StringBuilder();
            int n;
            while (sb.length() < MAX_BYTES && (n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) { }
        }
    }
}
