package com.gpshp.tracker;

/**
 * v1.9.17 BETA · 手机姿态指向与球面角距计算（纯 Java，可单测）。
 *
 * 把 SensorManager.getRotationMatrix() 得到的旋转矩阵 R 视为
 * 「设备坐标 → 世界坐标（东 E / 北 N / 天 U）」的转置映射，
 * 从而取出手机某个轴在世界坐标中的方向，换算成方位角（0–360°，正北为 0）
 * 与仰角（-90..90°，地平为 0，天顶 90°）。
 *
 * 支持两种瞄准轴：
 *  · AXIS_TOP：手机长轴上边缘（把手机竖起来顶部指向天空，最自然的指星握法）；
 *  · AXIS_SCREEN：屏幕正面法线（把手机平举、屏幕朝天）。
 *
 * 与 SGP4 算出的卫星地平坐标使用同一套 ENU 定义，因此可直接求角距。
 */
public final class PhoneAttitude {
    private PhoneAttitude() {}

    public static final int AXIS_TOP = 0;
    public static final int AXIS_SCREEN = 1;

    private static final double DEG = 180.0 / Math.PI;
    private static final double RAD = Math.PI / 180.0;

    /** 手机当前指向（与卫星地平坐标同口径）。 */
    public static final class Aim {
        public final float az;
        public final float el;

        public Aim(float az, float el) {
            this.az = (az % 360f + 360f) % 360f;
            this.el = Math.max(-90f, Math.min(90f, el));
        }
    }

    /**
     * 由 getRotationMatrix 输出的行主序 9 元素矩阵求设备指定轴的世界指向。
     * 世界轴顺序为 [E, N, U]，因此 world = R^T * device：
     *  · 设备 Y 轴（顶部）世界分量 = (R[1], R[4], R[7])；
     *  · 设备 Z 轴（屏幕法线）世界分量 = (R[2], R[5], R[8])。
     * 返回 null 表示矩阵无效或磁场异常（向量模长明显偏离单位长度）。
     */
    public static Aim fromRotationMatrix(float[] r, int axis) {
        if (r == null || r.length < 9) return null;
        float e, n, u;
        if (axis == AXIS_SCREEN) {
            e = r[2]; n = r[5]; u = r[8];
        } else {
            e = r[1]; n = r[4]; u = r[7];
        }
        double norm = Math.sqrt((double) e * e + (double) n * n + (double) u * u);
        if (!(norm > 0.5 && norm < 1.5)) return null;
        double el = Math.asin(Math.max(-1.0, Math.min(1.0, u / norm))) * DEG;
        double az = (Math.atan2(e, n) * DEG + 360.0) % 360.0;
        return new Aim((float) az, (float) el);
    }

    /** 两个地平方向（方位角/仰角，单位度）之间的球面角距，单位度。 */
    public static float angleBetween(float az1, float el1, float az2, float el2) {
        double a1 = az1 * RAD, e1 = el1 * RAD;
        double a2 = az2 * RAD, e2 = el2 * RAD;
        double x1 = Math.cos(e1) * Math.sin(a1);
        double y1 = Math.cos(e1) * Math.cos(a1);
        double z1 = Math.sin(e1);
        double x2 = Math.cos(e2) * Math.sin(a2);
        double y2 = Math.cos(e2) * Math.cos(a2);
        double z2 = Math.sin(e2);
        double dot = x1 * x2 + y1 * y2 + z1 * z2;
        if (dot > 1.0) dot = 1.0;
        if (dot < -1.0) dot = -1.0;
        return (float) (Math.acos(dot) * DEG);
    }

    /** 目标方向是否落在以 aim 为中心、角半径 coneDeg 的圆锥视场内。 */
    public static boolean inCone(Aim aim, float az, float el, float coneDeg) {
        if (aim == null || coneDeg < 0) return false;
        return angleBetween(aim.az, aim.el, az, el) <= coneDeg;
    }
}
