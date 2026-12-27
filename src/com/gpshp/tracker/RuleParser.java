package com.gpshp.tracker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * v1.9.13 规则文件解析器：把 JSON 文本解析成 {@link RuleEngine.Rule} 列表。
 * 用 {@link MiniJson} 解析（纯 Java，不引第三方库）。
 *
 * 规则文件格式见 {@link RuleEngine} 类注释。
 * 解析失败（JSON 语法错 / 字段缺失 / 值类型错）返回空列表，不抛异常。
 */
public final class RuleParser {
    private RuleParser() {}

    /** 解析规则 JSON。失败或无规则返回空列表。 */
    @SuppressWarnings("unchecked")
    public static List<RuleEngine.Rule> parse(String json) {
        List<RuleEngine.Rule> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        Map<String, Object> root;
        try {
            root = MiniJson.parseObject(json);
        } catch (Exception e) {
            return out;
        }
        Object rulesObj = root.get("rules");
        if (!(rulesObj instanceof List)) return out;
        List<Object> arr = (List<Object>) rulesObj;
        for (Object o : arr) {
            if (!(o instanceof Map)) continue;
            RuleEngine.Rule r = parseRule((Map<String, Object>) o);
            if (r != null && RuleEngine.isValid(r)) out.add(r);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static RuleEngine.Rule parseRule(Map<String, Object> m) {
        RuleEngine.Rule r = new RuleEngine.Rule();
        r.id = asString(m.get("id"));
        r.name = asString(m.get("name"));
        r.action = asString(m.get("then"));
        if (r.id == null || r.action == null) return null;
        Object when = m.get("when");
        if (!(when instanceof Map)) return null;
        Map<String, Object> w = (Map<String, Object>) when;
        r.metric = asString(w.get("metric"));
        r.op = asString(w.get("op"));
        r.value = asDouble(w.get("value"));
        Object ev = w.get("every");
        r.every = ev instanceof Boolean && (Boolean) ev;
        // 也可以在规则顶层声明 once: true（等价于 every: false）
        Object once = m.get("once");
        if (once instanceof Boolean && (Boolean) once) r.every = false;
        return r;
    }

    private static String asString(Object o) {
        if (o == null) return null;
        return o.toString();
    }

    private static double asDouble(Object o) {
        if (o == null) return 0;
        if (o instanceof Number) return ((Number) o).doubleValue();
        try { return Double.parseDouble(o.toString()); } catch (Exception e) { return 0; }
    }
}
