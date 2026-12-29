package com.btprobe.diag;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 直接调用车机自带 HSAE AutoSDK 的 Reverse 接口。
 *
 * <p><b>为什么这条路重要</b>：之前我们改的是 Android 的 Settings 库（`reverse.type`），
 * 那只是"存了一个值"，并没有真正通知 MCU。而 SDK 的
 * {@code Reverse.setReverseType()} 内部会调用 {@code setReverseTypeNotifyBsp()}，
 * <b>直接给 MCU 发串口命令</b> —— 这才是真正会改变硬件的路径。
 *
 * <p><b>加载方式</b>：{@code /system/framework/autosdk.jar}，由
 * {@code /system/etc/permissions/autosdk.jar.xml} 声明为共享库。
 * 两条路都试：
 * <ol>
 *   <li>manifest 里 {@code <uses-library>} 已挂载 → 直接 Class.forName</li>
 *   <li>没挂上 → 用 {@link dalvik.system.DexClassLoader} 直接从文件加载</li>
 * </ol>
 *
 * <p>所有调用都用反射，编译期不依赖 autosdk.jar。
 */
public final class ReverseSdk {

    public static final String CLS_REVERSE = "com.hsae.autosdk.reverse.Reverse";
    public static final String CLS_CONST = "com.hsae.autosdk.reverse.ReverseConst";
    public static final String JAR_PATH = "/system/framework/autosdk.jar";

    private static ClassLoader sLoader;
    private static String sLoadNote = "未加载";
    private static Object sReverse;
    private static String sError = "";

    private ReverseSdk() {
    }

    // ------------------------------------------------------------------
    //  加载
    // ------------------------------------------------------------------

    public static synchronized boolean load(Context ctx) {
        if (sLoader != null) {
            return true;
        }
        // 路线 1: 共享库已挂载
        try {
            Class<?> c = Class.forName(CLS_REVERSE);
            sLoader = c.getClassLoader();
            sLoadNote = "Class.forName 成功(uses-library 已生效)";
            return true;
        } catch (Throwable t) {
            sError = "Class.forName: " + t.getClass().getSimpleName();
        }
        // 路线 2: DexClassLoader 直接加载 jar
        try {
            // 注意: getCodeCacheDir() 是 API 21 才有的, 4.4 上调用会抛 NoSuchMethodError。
            // 这里只用 API 1 就有的 getCacheDir()。
            String cacheDir = ctx.getCacheDir().getAbsolutePath();
            dalvik.system.DexClassLoader cl = new dalvik.system.DexClassLoader(
                    JAR_PATH, cacheDir, null, ctx.getClassLoader());
            Class<?> c = cl.loadClass(CLS_REVERSE);
            if (c != null) {
                sLoader = cl;
                sLoadNote = "DexClassLoader 加载 " + JAR_PATH + " 成功";
                return true;
            }
        } catch (Throwable t) {
            sError += " / DexClassLoader: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        sLoadNote = "加载失败: " + sError;
        return false;
    }

    public static String loadNote() {
        return sLoadNote;
    }

    // ------------------------------------------------------------------
    //  常量（ReverseConst$xxx 里的 int 字段）
    // ------------------------------------------------------------------

    /** 列出 ReverseConst 的所有内部类名，如 ReverserType / CarType / TrackLine */
    public static List<String> constInnerNames() {
        List<String> out = new ArrayList<String>();
        String[] names = {
                "ReverserType", "CarType", "TrackLine", "AVMFrame", "AVMDisplay",
                "Language", "CarColor", "ReverseState", "Distance", "SonarDetection",
                "IconEnable", "InputAVMMode", "IntelligentEntry", "TurnLightState",
                "AVMBeepSound", "AVMBootAnimation"
        };
        for (int i = 0; i < names.length; i++) {
            out.add(names[i]);
        }
        return out;
    }

    /**
     * dump 某个内部类的所有 int 字段值。
     * 这些是 static final 还是实例字段都能读 —— 先试静态，再试构造实例。
     */
    public static String dumpConst(String innerName) {
        if (sLoader == null) {
            return innerName + ": (SDK 未加载)";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[ReverseConst$").append(innerName).append("] ");
        try {
            Class<?> c = Class.forName(CLS_CONST + "$" + innerName, false, sLoader);
            Object instance = null;
            try {
                // 非静态内部类需要外部类实例
                Class<?> outer = Class.forName(CLS_CONST, false, sLoader);
                Object outerObj = outer.getDeclaredConstructor().newInstance();
                java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor(outer);
                ctor.setAccessible(true);
                instance = ctor.newInstance(outerObj);
            } catch (Throwable ignored) {
            }

            Field[] fs = c.getDeclaredFields();
            List<String> parts = new ArrayList<String>();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (f.getName().startsWith("this$") || f.getName().startsWith("$")) {
                    continue;
                }
                if (f.getType() != int.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = Modifier.isStatic(f.getModifiers()) ? f.get(null)
                            : (instance == null ? null : f.get(instance));
                    if (v != null) {
                        parts.add(f.getName() + "=" + v);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (parts.isEmpty()) {
                sb.append("(读不到 int 字段值)");
            } else {
                for (int i = 0; i < parts.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(parts.get(i));
                }
            }
        } catch (Throwable t) {
            sb.append("失败: ").append(t.getClass().getSimpleName())
                    .append(": ").append(t.getMessage());
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    //  单例
    // ------------------------------------------------------------------

    public static synchronized Object reverse() {
        if (sReverse != null) {
            return sReverse;
        }
        if (sLoader == null) {
            return null;
        }
        try {
            Class<?> c = Class.forName(CLS_REVERSE, true, sLoader);
            Method m = c.getDeclaredMethod("getInstance");
            m.setAccessible(true);
            sReverse = m.invoke(null);
            return sReverse;
        } catch (Throwable t) {
            sError = "getInstance: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            return null;
        }
    }

    // ------------------------------------------------------------------
    //  调用
    // ------------------------------------------------------------------

    /** 无参调用，返回展示字符串 */
    public static String callNoArg(String method) {
        Object r = reverse();
        if (r == null) {
            return method + "(): SDK 未就绪 (" + sError + ")";
        }
        try {
            Method m = r.getClass().getMethod(method);
            m.setAccessible(true);
            Object v = m.invoke(r);
            return method + "() -> " + (v == null ? "null" : String.valueOf(v));
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            return method + "() 失败: " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }

    /** 带一个 int 参数的调用 */
    public static String callInt(String method, int arg) {
        Object r = reverse();
        if (r == null) {
            return method + "(" + arg + "): SDK 未就绪 (" + sError + ")";
        }
        try {
            Method best = null;
            Method[] ms = r.getClass().getMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!m.getName().equals(method)) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 1 && (ps[0] == int.class || ps[0] == Integer.class
                        || ps[0] == byte.class || ps[0] == Byte.class
                        || ps[0] == long.class || ps[0] == Long.class)) {
                    best = m;
                    break;
                }
            }
            if (best == null) {
                return method + "(" + arg + "): 找不到匹配的单参方法";
            }
            best.setAccessible(true);
            Class<?> pt = best.getParameterTypes()[0];
            Object boxed;
            if (pt == byte.class || pt == Byte.class) {
                boxed = Byte.valueOf((byte) arg);
            } else if (pt == long.class || pt == Long.class) {
                boxed = Long.valueOf((long) arg);
            } else {
                boxed = Integer.valueOf(arg);
            }
            Object v = best.invoke(r, boxed);
            return method + "(" + arg + ") -> " + (v == null ? "void/OK" : String.valueOf(v));
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            return method + "(" + arg + ") 失败: " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }

    /** 列出 Reverse 的全部 public 方法，便于确认 API */
    public static String listMethods() {
        Object r = reverse();
        Class<?> c;
        try {
            if (r != null) {
                c = r.getClass();
            } else if (sLoader != null) {
                c = Class.forName(CLS_REVERSE, false, sLoader);
            } else {
                return "SDK 未加载: " + sLoadNote;
            }
        } catch (Throwable t) {
            return "取类失败: " + t;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("类: ").append(c.getName()).append('\n');
        Method[] ms = c.getMethods();
        java.util.Arrays.sort(ms, new java.util.Comparator<Method>() {
            @Override
            public int compare(Method a, Method b) {
                return a.getName().compareTo(b.getName());
            }
        });
        int n = 0;
        for (int i = 0; i < ms.length; i++) {
            Method m = ms[i];
            if (m.getDeclaringClass() == Object.class) {
                continue;
            }
            StringBuilder sig = new StringBuilder("  ");
            sig.append(m.getName()).append('(');
            Class<?>[] ps = m.getParameterTypes();
            for (int k = 0; k < ps.length; k++) {
                if (k > 0) {
                    sig.append(", ");
                }
                sig.append(ps[k].getSimpleName());
            }
            sig.append(") : ").append(m.getReturnType().getSimpleName());
            sb.append(sig).append('\n');
            n++;
        }
        sb.append("共 ").append(n).append(" 个方法");
        return sb.toString();
    }
}
