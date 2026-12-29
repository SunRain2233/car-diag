package com.btprobe.diag;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Locale;

/**
 * 调用车机 HSAE AutoSDK 的 AutoSettings —— 用于<b>写回产品型号</b>。
 *
 * <p><b>为什么这条最关键</b>：
 * 车机版本信息里"产品型号"从 {@code HS-N2164} 变成了 {@code HS_NONE}，
 * 说明 {@code persist.hsae.product.type} 丢了。
 * 而 {@code backcar.sh} 在该属性为空时会默认写 {@code product_type=1}（N2162），
 * 于是 MCU 按错车型配置视频通路 —— 倒车画面/引导线对不上。
 *
 * <p>官方 {@code Tools.apk} 的 {@code ProductUpdateActivity} 里，
 * "读取配置成功…点击确定系统重启"这个流程实际就是：
 * <pre>
 *   AutoSettings.getInstance().setProductType(productType);
 *   AutoSettings.getInstance().restartSystem();
 * </pre>
 * 我们不需要 U 盘上的 {@code hsae_product_detect} 文件，
 * <b>直接调这个方法就能写回型号</b>。
 *
 * <p>产品型号对照（来自 {@code Tools.apk/res/xml/productdetect.xml} 与 {@code backcar.sh}）：
 * <pre>
 *   1=HS-N2162  2=HS-N2163  3=HS-N2164  4=HS-N2165  5=HS-N2166
 *   6=HS-N2167  7=HS-N2168  8=HS-N2169  9=HS-N2163A 10=HS-N2163B
 *   11=HS-N2164A 12=HS-N2165A 13=HS-N2168A
 * </pre>
 */
public final class AutoSettingsSdk {

    public static final String CLS = "com.hsae.autosdk.settings.AutoSettings";

    /** productId -> 型号名（来自 productdetect.xml） */
    public static final String[] PRODUCT_NAMES = {
            "(无效)", "HS-N2162", "HS-N2163", "HS-N2164", "HS-N2165", "HS-N2166",
            "HS-N2167", "HS-N2168", "HS-N2169", "HS-N2163A", "HS-N2163B",
            "HS-N2164A", "HS-N2165A", "HS-N2168A"
    };

    private static ClassLoader sLoader;
    private static Object sInstance;
    private static String sNote = "未加载";

    private AutoSettingsSdk() {
    }

    public static String productName(int id) {
        if (id >= 0 && id < PRODUCT_NAMES.length) {
            return PRODUCT_NAMES[id];
        }
        return "(未知 id=" + id + ")";
    }

    // ------------------------------------------------------------------
    //  加载
    // ------------------------------------------------------------------

    public static synchronized boolean load(Context ctx) {
        if (sLoader != null) {
            return true;
        }
        try {
            Class<?> c = Class.forName(CLS);
            sLoader = c.getClassLoader();
            sNote = "Class.forName 成功";
            return true;
        } catch (Throwable t) {
            sNote = "Class.forName 失败: " + t.getClass().getSimpleName();
        }
        try {
            String cacheDir = ctx.getCacheDir().getAbsolutePath();
            dalvik.system.DexClassLoader cl = new dalvik.system.DexClassLoader(
                    ReverseSdk.JAR_PATH, cacheDir, null, ctx.getClassLoader());
            Class<?> c = cl.loadClass(CLS);
            if (c != null) {
                sLoader = cl;
                sNote = "DexClassLoader 成功";
                return true;
            }
        } catch (Throwable t) {
            sNote += " / DexClassLoader: " + t.getClass().getSimpleName();
        }
        return false;
    }

    public static String note() {
        return sNote;
    }

    public static synchronized Object instance() {
        if (sInstance != null) {
            return sInstance;
        }
        if (sLoader == null) {
            return null;
        }
        try {
            Class<?> c = Class.forName(CLS, true, sLoader);
            Method m = c.getDeclaredMethod("getInstance");
            m.setAccessible(true);
            sInstance = m.invoke(null);
            return sInstance;
        } catch (Throwable t) {
            sNote = "getInstance 失败: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            return null;
        }
    }

    // ------------------------------------------------------------------
    //  调用
    // ------------------------------------------------------------------

    public static String callNoArg(String method) {
        Object o = instance();
        if (o == null) {
            return method + "(): 实例不可用 (" + sNote + ")";
        }
        try {
            Method m = o.getClass().getMethod(method);
            m.setAccessible(true);
            Object v = m.invoke(o);
            String s;
            if (v == null) {
                s = "void/OK";
            } else if (v instanceof int[]) {
                int[] arr = (int[]) v;
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < arr.length; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(arr[i]);
                }
                s = sb.append(']').toString();
            } else {
                s = String.valueOf(v);
            }
            return method + "() -> " + s;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            return method + "() 失败: " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }

    /**
     * 调用单参数方法。参数先按 int 试，失败再按 String 试
     * （{@code setProductType(?)} 的参数类型在 DEX 里没解出来，两种都试一遍最稳）。
     */
    public static String callIntOrString(String method, String arg) {
        Object o = instance();
        if (o == null) {
            return method + "(" + arg + "): 实例不可用 (" + sNote + ")";
        }
        // 先找 int 参数版本
        Method target = null;
        Method[] ms = o.getClass().getMethods();
        for (int i = 0; i < ms.length; i++) {
            Method m = ms[i];
            if (!m.getName().equals(method)) {
                continue;
            }
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1) {
                continue;
            }
            if (ps[0] == int.class || ps[0] == Integer.class
                    || ps[0] == byte.class || ps[0] == Byte.class
                    || ps[0] == long.class || ps[0] == Long.class) {
                target = m;
                break;
            }
            if (target == null && (ps[0] == String.class || ps[0] == CharSequence.class)) {
                target = m;
            }
        }
        if (target == null) {
            return method + "(" + arg + "): 找不到单参数方法";
        }
        try {
            target.setAccessible(true);
            Class<?> pt = target.getParameterTypes()[0];
            Object boxed;
            if (pt == String.class || pt == CharSequence.class) {
                boxed = arg;
            } else if (pt == byte.class || pt == Byte.class) {
                boxed = Byte.valueOf((byte) Integer.parseInt(arg));
            } else if (pt == long.class || pt == Long.class) {
                boxed = Long.valueOf(Long.parseLong(arg));
            } else {
                boxed = Integer.valueOf(Integer.parseInt(arg));
            }
            Object v = target.invoke(o, boxed);
            return method + "(" + arg + ") [" + pt.getSimpleName() + "] -> "
                    + (v == null ? "void/OK" : String.valueOf(v));
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            return method + "(" + arg + ") 失败: " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage();
        }
    }

    /** 列出 AutoSettings 的方法（只看和 product / device / version 有关的，避免刷屏） */
    public static String listRelevantMethods() {
        Object o = instance();
        Class<?> c;
        try {
            if (o != null) {
                c = o.getClass();
            } else if (sLoader != null) {
                c = Class.forName(CLS, false, sLoader);
            } else {
                return "未加载: " + sNote;
            }
        } catch (Throwable t) {
            return "取类失败: " + t;
        }
        StringBuilder sb = new StringBuilder();
        Method[] ms = c.getMethods();
        int n = 0;
        for (int i = 0; i < ms.length; i++) {
            Method m = ms[i];
            String lower = m.getName().toLowerCase(Locale.US);
            if (m.getDeclaringClass() == Object.class) {
                continue;
            }
            if (!(lower.contains("product") || lower.contains("device")
                    || lower.contains("version") || lower.contains("restart")
                    || lower.contains("eqpin") || lower.contains("vehicle"))) {
                continue;
            }
            StringBuilder sig = new StringBuilder("  ").append(m.getName()).append('(');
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
        sb.append("共 ").append(n).append(" 个相关方法");
        return sb.toString();
    }

    /** 读一下静态字段里的常量（如果有） */
    public static String dumpFields() {
        if (sLoader == null) {
            return "未加载";
        }
        try {
            Class<?> c = Class.forName(CLS, false, sLoader);
            StringBuilder sb = new StringBuilder();
            Field[] fs = c.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v != null && (v instanceof Number || v instanceof String)) {
                        sb.append(f.getName()).append('=').append(v).append(' ');
                    }
                } catch (Throwable ignored) {
                }
            }
            return sb.length() == 0 ? "(没有可读静态常量)" : sb.toString();
        } catch (Throwable t) {
            return "失败: " + t;
        }
    }
}
