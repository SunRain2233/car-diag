package com.btprobe.diag;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 车机现场诊断的命令执行器（v1.1 修复版）。
 *
 * <p><b>v1.0 的致命 bug</b>: 用了 {@code Process.waitFor(long, TimeUnit)}，
 * 那是 API 26 才有的方法，Android 4.4（API 19）上抛 {@code NoSuchMethodError}，
 * 被 catch 后误判成"su 不可用"，导致所有需要 root 的诊断全部失效。
 *
 * <p><b>v1.1 的修法</b>:
 * <ul>
 *   <li>用 {@code exitsWithin()} 自己起线程等 {@code exitValue()}，不碰 API 26 方法</li>
 *   <li>把 {@code < /dev/null} 拼进命令 —— 很多 su 实现会等 stdin 确认，不注释就永远挂着</li>
 *   <li>同时尝试 {@code su -c} / {@code /system/xbin/su -c} / {@code su 0} 三种写法</li>
 *   <li>每次探测都打印<b>原始输出</b>，不再把异常当成"不可用"</li>
 * </ul>
 *
 * <p><b>安全约定</b>: 写操作（setprop / reboot / dd）只由用户点按钮触发，并先备份。
 */
public final class ShellRunner {

    public interface Sink {
        void onLine(String line);

        void onDone(String tag, boolean rootUsed, int exitCode, long ms);
    }

    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final int CMD_TIMEOUT_MS = 20000;

    /** su 探测超时: 命令已带 &lt; /dev/null, 不会等输入, 8 秒足够 */
    private static final int SU_TIMEOUT_MS = 8000;

    private static ShellRunner sInstance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<String> transcript = new ArrayList<String>();
    private volatile boolean running;
    private volatile Boolean rootCache;
    private volatile String rootHow = "";
    private volatile String rootDetail = "";

    private ShellRunner() {
    }

    public static synchronized ShellRunner get() {
        if (sInstance == null) {
            sInstance = new ShellRunner();
        }
        return sInstance;
    }

    public boolean isRunning() {
        return running;
    }

    public void clearTranscript() {
        synchronized (transcript) {
            transcript.clear();
        }
    }

    public List<String> transcript() {
        synchronized (transcript) {
            return new ArrayList<String>(transcript);
        }
    }

    /**
     * 往 transcript 里追加一行"界面自己产生的说明文字"。
     *
     * <p>为什么需要它: UI 层的 append() 只更新屏幕列表, 而导出走的是 transcript。
     * 之前 Settings 的读取结果只 append 到 UI, 所以导出的文件里什么都没有 —— 这个坑必须补上。
     */
    public void note(String line) {
        append(line);
    }

    public String transcriptText() {
        StringBuilder sb = new StringBuilder();
        synchronized (transcript) {
            for (int i = 0; i < transcript.size(); i++) {
                sb.append(transcript.get(i)).append('\n');
            }
        }
        return sb.toString();
    }

    public String rootStateText() {
        if (rootCache == null) {
            return "未探测";
        }
        if (!rootCache) {
            return "su 不可用";
        }
        return "su 可用（" + rootHow + "）";
    }

    public String rootDetail() {
        return rootDetail;
    }

    // ==================================================================
    //  1. 低层执行: 带超时, 不用 API 26 方法
    // ==================================================================

    /** 一次命令执行的结果 */
    public static final class Result {
        public int exitCode = -1;
        public String out = "";
        public boolean timedOut;
        public String error = "";

        public boolean ok() {
            return !timedOut && error.length() == 0 && exitCode == 0;
        }

        public String oneLine() {
            String s = out.replace('\n', ' ').trim();
            if (s.length() > 160) {
                s = s.substring(0, 160) + "...";
            }
            return "exit=" + exitCode + (timedOut ? " TIMEOUT" : "") + "  " + s;
        }
    }

    /**
     * 执行命令数组（不经过 shell，避免引号问题）。
     *
     * @param cmd     argv
     * @param timeout 毫秒
     */
    public Result exec(String[] cmd, int timeout) {
        Result r = new Result();
        Process p = null;
        ExecutorService pool = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process fp = p;

            // 读完 stdout（阻塞式，但用线程包起来做超时）
            pool = Executors.newFixedThreadPool(2);
            final StringBuilder sb = new StringBuilder();
            Future<Void> reader = pool.submit(new Callable<Void>() {
                @Override
                public Void call() throws Exception {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(fp.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                    return null;
                }
            });

            // 等退出（轮询 exitValue，不碰 waitFor(timeout)）
            long deadline = System.currentTimeMillis() + timeout;
            boolean exited = false;
            while (System.currentTimeMillis() < deadline) {
                try {
                    r.exitCode = p.exitValue();
                    exited = true;
                    break;
                } catch (IllegalThreadStateException notYet) {
                    Thread.sleep(50);
                }
            }
            if (!exited) {
                r.timedOut = true;
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
            try {
                reader.get(2, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
            }
            r.out = sb.toString();
        } catch (Throwable t) {
            r.error = describe(t);
        } finally {
            if (pool != null) {
                pool.shutdownNow();
            }
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return r;
    }

    /**
     * 通过 sh 执行一行命令，stdin 强制接 /dev/null。
     * 这一步是 su 探测成功的关键：不接 /dev/null，很多 su 会等"是否允许"而挂住。
     */
    public Result execShell(String commandLine, int timeout) {
        // 用子 shell 包起来: ( 命令 ) </dev/null 2>&1
        // 这样既能给 su 一个 /dev/null 的 stdin(避免它等确认框而挂死),
        // 又不会破坏命令内部的管道 —— 如果直接写 "cmd | grep x < /dev/null",
        // 重定向会绑到 grep 上, 把管道吃掉, grep 反而什么都收不到。
        String wrapped = "( " + commandLine + " ) </dev/null 2>&1";
        return exec(new String[]{"/system/bin/sh", "-c", wrapped}, timeout);
    }

    // ==================================================================
    //  2. root 探测（真正的修复点）
    // ==================================================================

    /**
     * 逐一尝试几种 su 调用方式，把<b>每一次的原始输出</b>都记下来。
     * 只要能拿到 uid=0 就判定成功。
     */
    public boolean detectRoot() {
        if (rootCache != null) {
            return rootCache;
        }
        append("");
        append("########## su 能力探测（v1.1 修复版） ##########");

        String[][] candidates = new String[][]{
                {"su -c id", "su -c"},
                {"/system/xbin/su -c id", "/system/xbin/su -c"},
                {"su 0 id", "su 0"},
                {"/system/bin/su -c id", "/system/bin/su -c"},
                {"/system/xbin/su -c 'id'", "/system/xbin/su -c (带引号)"},
        };

        boolean ok = false;
        String usedHow = "";
        StringBuilder detail = new StringBuilder();

        for (int i = 0; i < candidates.length; i++) {
            String cmdLine = candidates[i][0];
            String label = candidates[i][1];
            append("  [尝试] " + cmdLine);
            Result r = execShell(cmdLine, SU_TIMEOUT_MS);
            String out = r.out == null ? "" : r.out.trim();
            append("     -> exit=" + r.exitCode + (r.timedOut ? " (超时)" : "")
                    + (r.error.length() > 0 ? " err=" + r.error : ""));
            if (out.length() > 0) {
                String[] ol = out.split("\n");
                for (int k = 0; k < ol.length && k < 4; k++) {
                    append("     | " + ol[k]);
                }
            }
            detail.append(label).append(": ").append(r.oneLine()).append('\n');

            if (!r.timedOut && out.contains("uid=0") && out.contains("gid=0")) {
                ok = true;
                usedHow = label;
                append("     ** 命中: 拿到 uid=0 **");
                break;
            }
        }

        rootCache = ok;
        rootHow = usedHow;
        rootDetail = detail.toString();
        append("########## su 探测结论: " + (ok ? "可用 (" + usedHow + ")" : "不可用") + " ##########");
        if (!ok) {
            append("  提示: 若所有尝试都是 exit=255 或 Permission denied，说明 su 只允许特定 uid；");
            append("        若是 exit=0 但输出为空，说明 su 是个空壳；");
            append("        若是超时，说明 su 在等确认，需要 root 管理器点『允许』。");
        }
        return ok;
    }

    // ==================================================================
    //  3. 任务执行
    // ==================================================================

    public void runScript(final String tag, final String body, final boolean useRoot, final Sink sink) {
        if (running) {
            if (sink != null) {
                sink.onLine("!! 上一个任务还在跑, 请稍候");
            }
            return;
        }
        running = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                Result r = new Result();
                try {
                    append("");
                    append("########## " + TIME.format(new Date()) + " 开始: " + tag
                            + (useRoot ? "  [root]" : "  [普通权限]") + " ##########");

                    File sh = writeScript(tag, body);
                    if (sh == null) {
                        append("!! 无法写入脚本");
                        return;
                    }

                    String scriptPath = sh.getAbsolutePath();
                    if (useRoot) {
                        // su -c "sh /path < /dev/null"  —— 三种 su 写法里兼容性最好的
                        r = execShell("su -c \"/system/bin/sh " + scriptPath + " 2>&1\"", 180000);
                        if (r.exitCode != 0 && r.out != null && r.out.contains("uid=0") == false) {
                            // 退一步试绝对路径
                            append("  [重试] 用 /system/xbin/su");
                            Result r2 = execShell("/system/xbin/su -c \"/system/bin/sh " + scriptPath + " 2>&1\"", 180000);
                            if (r2.out != null && r2.out.length() > 0) {
                                r = r2;
                            }
                        }
                    } else {
                        r = exec(new String[]{"/system/bin/sh", scriptPath}, 180000);
                    }

                    if (r.out != null) {
                        String[] ls = r.out.split("\n");
                        for (int i = 0; i < ls.length; i++) {
                            append(ls[i]);
                            emit(sink, ls[i]);
                        }
                    }
                    if (r.error.length() > 0) {
                        append("!! " + r.error);
                        emit(sink, "!! " + r.error);
                    }
                    append("########## 结束: " + tag + "  exit=" + r.exitCode
                            + (r.timedOut ? " TIMEOUT" : "")
                            + "  用时 " + (System.currentTimeMillis() - t0) + "ms ##########");
                } catch (Throwable t) {
                    String d = describe(t);
                    append("!! 执行异常: " + d);
                    emit(sink, "!! 执行异常: " + d);
                } finally {
                    running = false;
                    final Result fr = r;
                    final long ms = System.currentTimeMillis() - t0;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (sink != null) {
                                sink.onDone(tag, useRoot, fr.exitCode, ms);
                            }
                        }
                    });
                }
            }
        }, "diag-runner").start();
    }

    private File writeScript(String tag, String body) {
        try {
            File dir = new File("/data/local/tmp");
            if (!dir.exists() || !dir.canWrite()) {
                dir = new File("/sdcard");
            }
            String safe = tag.replaceAll("[^A-Za-z0-9_]", "_");
            File f = new File(dir, "cardiag_" + safe + ".sh");
            FileOutputStream fos = new FileOutputStream(f);
            OutputStreamWriter w = new OutputStreamWriter(fos, "UTF-8");
            w.write("#!/system/bin/sh\n");
            w.write(body);
            w.write("\n");
            w.flush();
            w.close();
            try {
                f.setExecutable(true, false);
                f.setReadable(true, false);
            } catch (Throwable ignored) {
            }
            append("  [脚本] " + f.getAbsolutePath() + "  (" + f.length() + " 字节)");
            return f;
        } catch (Throwable t) {
            append("  [脚本] 写入失败: " + describe(t));
            return null;
        }
    }

    // ==================================================================
    //  4. 落盘
    // ==================================================================

    /** 报告输出目录: 优先 /sdcard/car-diag (文件管理器一眼能找到), 失败退回 App 私有目录 */
    public File reportDir() {
        File[] cands = new File[]{
                new File("/sdcard/car-diag"),
                new File("/storage/sdcard0/car-diag"),
                new File("/mnt/sdcard/car-diag")
        };
        for (int i = 0; i < cands.length; i++) {
            try {
                if (!cands[i].exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    cands[i].mkdirs();
                }
                if (cands[i].isDirectory() && cands[i].canWrite()) {
                    return cands[i];
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            File ext = DiagApp.ctx().getExternalFilesDir(null);
            if (ext != null) {
                File sub = new File(ext, "car-diag");
                if (!sub.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    sub.mkdirs();
                }
                return sub;
            }
        } catch (Throwable ignored) {
        }
        return DiagApp.ctx().getFilesDir();
    }

    /**
     * 把当前会话记录整体导出成一份文件。
     *
     * <p>为什么不再追加已有内容: 之前是每次把整个 transcript 重写一遍, 文件里全是重复。
     * v1.2 改成<b>一份文件对应一次导出</b>, 内容 = 设备头 + 本次全部输出。
     */
    public String saveToFile(String tag) {
        try {
            File sub = reportDir();
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String safe = tag == null ? "report" : tag.replaceAll("[^A-Za-z0-9_]", "_");
            File f = new File(sub, "cardiag_" + safe + "_" + stamp + ".txt");

            StringBuilder sb = new StringBuilder(64 * 1024);
            sb.append("=====================================================\n");
            sb.append(" car-diag 现场诊断报告\n");
            sb.append(" 生成时间 : ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
            sb.append(" 任务标签 : ").append(tag).append('\n');
            sb.append(" 设备型号 : ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n');
            sb.append(" Android  : ").append(android.os.Build.VERSION.RELEASE).append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n");
            sb.append(" 构建标识 : ").append(android.os.Build.DISPLAY).append('\n');
            sb.append(" root状态 : ").append(rootStateText()).append('\n');
            sb.append("=====================================================\n\n");
            sb.append(transcriptText());

            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            append("  [报告] 已导出: " + f.getAbsolutePath() + "  (" + f.length() + " 字节)");
            return f.getAbsolutePath();
        } catch (Throwable t) {
            append("  [报告] 导出失败: " + describe(t));
            return null;
        }
    }

    public String reportPathHint() {
        try {
            return reportDir().getAbsolutePath();
        } catch (Throwable t) {
            return "(外部存储不可用)";
        }
    }

    // ------------------------------------------------------------------

    private void append(String line) {
        synchronized (transcript) {
            transcript.add(line);
            while (transcript.size() > 8000) {
                transcript.remove(0);
            }
        }
    }

    private void emit(final Sink sink, final String line) {
        if (sink == null) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                sink.onLine(line);
            }
        });
    }

    public static String describe(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null ? "" : (": " + m));
    }
}
