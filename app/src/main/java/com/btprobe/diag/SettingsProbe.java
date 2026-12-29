package com.btprobe.diag;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;

/**
 * 直接读写 Settings 数据库 —— 绕开 shell 里 `settings` 命令的权限限制。
 *
 * <p><b>为什么要这个类</b>: 用 shell 跑 `settings get secure reverse.type` 会报
 * {@code SecurityException: requires android.permission.ACCESS_CONTENT_PROVIDERS_EXTERNALLY},
 * 因为 {@code settings} 命令是以本 App 的 uid 去访问 provider 的。
 * 但 App 自己用 {@link android.content.ContentResolver} 访问就完全合法 ——
 * 读 Settings 不需要特殊权限，写 Settings 在 <b>API 19 上只需要 WRITE_SETTINGS（normal 权限，安装即授予）</b>。
 *
 * <p>这就给了我们一条<b>不需要 root</b> 就能修改车机运行时配置的路。
 */
public final class SettingsProbe {

    public static final String NS_SYSTEM = "system";
    public static final String NS_SECURE = "secure";
    public static final String NS_GLOBAL = "global";

    public static final String[] NAMESPACES = {NS_SYSTEM, NS_SECURE, NS_GLOBAL};

    /** 我们关心的键（倒车 / 摄像头 / 车型） */
    public static final String[] INTERESTING_KEYS = {
            "reverse.type",
            "car.type",
            "backcar.type",
            "backcar_type",
            "back_camera_orient",
            "camera.type",
            "avm.type",
            "install_non_market_apps",
            "adb_enabled",
            "development_settings_enabled",
    };

    private SettingsProbe() {
    }

    private static Uri uriOf(String ns) {
        if (NS_SECURE.equals(ns)) {
            return Settings.Secure.CONTENT_URI;
        }
        if (NS_GLOBAL.equals(ns)) {
            return Settings.Global.CONTENT_URI;
        }
        return Settings.System.CONTENT_URI;
    }

    // ------------------------------------------------------------------
    //  读
    // ------------------------------------------------------------------

    /** 读取 int，不存在或失败返回 def */
    public static int getInt(Context ctx, String ns, String key, int def) {
        try {
            if (NS_SECURE.equals(ns)) {
                return Settings.Secure.getInt(ctx.getContentResolver(), key, def);
            }
            if (NS_GLOBAL.equals(ns)) {
                return Settings.Global.getInt(ctx.getContentResolver(), key, def);
            }
            return Settings.System.getInt(ctx.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 读取 String，不存在返回 null */
    public static String getString(Context ctx, String ns, String key) {
        try {
            if (NS_SECURE.equals(ns)) {
                return Settings.Secure.getString(ctx.getContentResolver(), key);
            }
            if (NS_GLOBAL.equals(ns)) {
                return Settings.Global.getString(ctx.getContentResolver(), key);
            }
            return Settings.System.getString(ctx.getContentResolver(), key);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 判断某个键在某个 namespace 里到底存不存在。
     * 这是本类最有价值的能力 —— 之前 shell 版完全查不到。
     */
    public static boolean contains(Context ctx, String ns, String key) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uriOf(ns), null,
                    "name=?", new String[]{key}, null);
            return c != null && c.getCount() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    // ------------------------------------------------------------------
    //  写
    // ------------------------------------------------------------------

    /** 写入 int，返回是否成功 */
    public static boolean putInt(Context ctx, String ns, String key, int val) {
        try {
            if (NS_SECURE.equals(ns)) {
                return Settings.Secure.putInt(ctx.getContentResolver(), key, val);
            }
            if (NS_GLOBAL.equals(ns)) {
                return Settings.Global.putInt(ctx.getContentResolver(), key, val);
            }
            return Settings.System.putInt(ctx.getContentResolver(), key, val);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String describeError(Context ctx, String ns, String key, int val) {
        try {
            if (NS_SECURE.equals(ns)) {
                Settings.Secure.putInt(ctx.getContentResolver(), key, val);
            } else if (NS_GLOBAL.equals(ns)) {
                Settings.Global.putInt(ctx.getContentResolver(), key, val);
            } else {
                Settings.System.putInt(ctx.getContentResolver(), key, val);
            }
            return "OK";
        } catch (Throwable t) {
            return t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    // ------------------------------------------------------------------
    //  全量 dump
    // ------------------------------------------------------------------

    /** 列出某个 namespace 的全部 key=value */
    public static List<String> dump(Context ctx, String ns) {
        List<String> out = new ArrayList<String>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uriOf(ns), null, null, null, null);
            if (c == null) {
                out.add("(query 返回 null —— provider 拒绝了)");
                return out;
            }
            int nameIdx = c.getColumnIndex("name");
            int valIdx = c.getColumnIndex("value");
            if (nameIdx < 0 || valIdx < 0) {
                out.add("(cursor 列名异常, 拿到 " + c.getColumnCount() + " 列)");
                return out;
            }
            while (c.moveToNext()) {
                String k = c.getString(nameIdx);
                String v = c.getString(valIdx);
                out.add(k + " = " + v);
            }
            if (out.isEmpty()) {
                out.add("(空 —— 这个 namespace 没有可读项)");
            }
        } catch (Throwable t) {
            out.add("(dump 失败: " + t.getClass().getSimpleName() + ": " + t.getMessage() + ")");
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    /** 生成"倒车三键"的完整状态摘要 */
    public static String reverseSummary(Context ctx) {
        StringBuilder sb = new StringBuilder();
        String[] keys = {"reverse.type", "car.type", "backcar.type"};
        for (int i = 0; i < keys.length; i++) {
            sb.append(keys[i]).append(": ");
            boolean any = false;
            for (int j = 0; j < NAMESPACES.length; j++) {
                if (contains(ctx, NAMESPACES[j], keys[i])) {
                    sb.append(NAMESPACES[j]).append('=')
                            .append(getString(ctx, NAMESPACES[j], keys[i]))
                            .append(' ');
                    any = true;
                }
            }
            if (!any) {
                sb.append("(三个 namespace 都没有)");
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
