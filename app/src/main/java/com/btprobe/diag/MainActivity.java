package com.btprobe.diag;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 车机现场诊断界面。
 *
 * <p>给"手上只有手机、没有电脑"的场景用：所有诊断都在车机上点按钮完成，
 * 结果直接显示在屏幕上（可拍照/拍照发给别人），同时写进文件。
 *
 * <p>按钮设计遵循"先只读、再写入"：前几个按钮全是只读，写操作（setprop / reboot）
 * 单独放、且会先提示。
 */
public class MainActivity extends Activity implements ShellRunner.Sink {

    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private TextView statusView;
    private TextView outputView;
    private ScrollView outScroll;
    private final List<String> lines = new ArrayList<String>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** 跑完要自动导出的任务标签(null=不导出) */
    private String autoExportTag;
    private final ShellRunner runner = ShellRunner.get();
    private boolean rootReady;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("车机诊断工具");
        buildUi();
        startRootProbe();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ==================================================================
    //  界面
    // ==================================================================

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Color.parseColor("#FF101216"));
        int p = dp(8);
        root.setPadding(p, p, p, p);

        // ---------------- 左列: 状态 + 按钮 ----------------
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#FF3DDC84"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setText("● 启动中… 正在探测 su");
        left.addView(statusView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText("点按钮开始。结果会显示在右侧，并写入\n" + runner.reportPathHint());
        hint.setTextColor(Color.parseColor("#FF8A8F98"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        hint.setPadding(0, dp(3), 0, dp(6));
        left.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView btnScroll = new ScrollView(this);
        LinearLayout btnCol = new LinearLayout(this);
        btnCol.setOrientation(LinearLayout.VERTICAL);

        btnCol.addView(btn("① 一键快速诊断", "#1E5B3A", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsRoot("QUICK", DiagScripts.QUICK);
            }
        }));
        btnCol.addView(btn("★ su 能力测试(最优先)", "#8B1E1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsRoot("ROOT_TEST", DiagScripts.ROOT_TEST);
            }
        }));
        btnCol.addView(btn("② 倒车专项(属性+设置)", "#1E5B3A", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsRoot("REVERSE", DiagScripts.REVERSE);
            }
        }));
        btnCol.addView(btn("③ 读 eMMC 里实际存的 bootargs", "#24405C", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsRoot("READ_EMMC", DiagScripts.READ_EMMC);
            }
        }));
        btnCol.addView(btn("④ 备份倒车配置区(只读)", "#24405C", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("备份 eMMC 倒车配置区",
                        "将把 eMMC 上 512KB 处 8KB、2MB 处 320KB 的内容备份到 /sdcard/。\n"
                                + "这是纯读取操作，不会修改 eMMC。\n\n继续吗？",
                        "BACKUP", DiagScripts.BACKUP);
            }
        }));

        btnCol.addView(btn("─ 以下为写入操作, 谨慎 ─", null, null));

        btnCol.addView(btn("开启无线 adb (5555)", "#5C3A1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("开启 adb over TCP 5555",
                        "将设置 service.adb.tcp.port=5555 并重启 adbd。\n\n"
                                + "成功后手机连同一WiFi即可用 adb connect <车机IP>:5555（root shell）。\n"
                                + "需要 root。\n\n继续？",
                        "ENABLE_ADB_TCP", DiagScripts.ENABLE_ADB_TCP);
            }
        }));
        btnCol.addView(btn("设置 back_camera_orient = 0", "#5C3A1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("设置 back_camera_orient = 0",
                        "将 setprop back_camera_orient 0（当前值应该也是 0，用于验证写入通道）。\n\n继续？",
                        "SET_ORIENT_0", DiagScripts.setCameraOrient(0));
            }
        }));
        btnCol.addView(btn("设置 backcar = rvm(单倒车)", "#5C3A1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                trySetProp("rvm");
            }
        }));
        btnCol.addView(btn("设置 backcar = avm(全景)", "#5C3A1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                trySetProp("avm");
            }
        }));
        btnCol.addView(btn("重启车机(验证模式)", "#5C1E1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("确认重启")
                        .setMessage("将执行 reboot。\n\n重启后请挂倒挡观察画面是否有变化。")
                        .setPositiveButton("重启", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                runAsRoot("REBOOT", "echo reboot\necho '===== REBOOT DONE ====='\nreboot\n");
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        }));

        btnCol.addView(btn("─ 导出报告 ─", null, null));

        btnCol.addView(btn("保存报告到文件", "#2C2C30", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String path = runner.saveToFile("manual");
                DiagApp.toast("已保存: " + path);
            }
        }));
        btnCol.addView(btn("复制全部内容", "#2C2C30", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyAll();
            }
        }));
        btnCol.addView(btn("清空输出", "#2C2C30", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lines.clear();
                renderOutput();
                runner.clearTranscript();
            }
        }));

        btnCol.addView(btn("═══ 产品型号恢复 (根因修复) ═══", null, null));

        btnCol.addView(btn("★★★ 读产品型号 + 型号对照表 ★★★", "#8B5A00", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                productProbe();
            }
        }));
        btnCol.addView(btn("★★★ 写产品型号 = 3 (HS-N2164) ★★★", "#8B1E1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                productWrite(3);
            }
        }));
        btnCol.addView(btn("写产品型号(手动选 1-13)", "#8B1E1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                productPick();
            }
        }));
        btnCol.addView(btn("重启系统 (AutoSettings)", "#5C1E1E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                productRestart();
            }
        }));
        btnCol.addView(btn("打开升级工具(ProductUpdateActivity)", "#4A4A00", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchToolsActivity("com.hsae.d531mc.tools.ProductUpdateActivity");
            }
        }));
        btnCol.addView(btn("打开产线烧录(PLBurnActivity)", "#4A4A00", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchToolsActivity("com.hsae.d531mc.tools.PLBurnActivity");
            }
        }));
        btnCol.addView(btn("═══ 本机 ADB 通道 (可能拿到 root) ═══", null, null));

        btnCol.addView(btn("★ 探测本机 adb server (5037)", "#8B1E5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adbProbe();
            }
        }));
        btnCol.addView(btn("★ 通过 adb 执行 id (验证 root)", "#8B1E5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adbShellDialog("id");
            }
        }));
        btnCol.addView(btn("★ 通过 adb 读 /proc/cmdline", "#8B1E5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adbShellDialog("cat /proc/cmdline");
            }
        }));
        btnCol.addView(btn("★ 通过 adb 读倒车配置区", "#8B1E5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adbShellDialog("dd if=/dev/block/mmcblk3 bs=1 skip=524288 count=512 2>/dev/null");
            }
        }));
        btnCol.addView(btn("通过 adb 执行自定义命令", "#8B1E5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                adbShellDialog(null);
            }
        }));
        btnCol.addView(btn("═ HSAE Reverse SDK (能发MCU命令) ═", null, null));

        btnCol.addView(btn("★★ SDK 全量探测并导出 ★★", "#0B4A5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkFullProbe();
            }
        }));
        btnCol.addView(btn("读 MCU 状态(camera/vehicle/frame)", "#0B4A5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkReadState();
            }
        }));
        btnCol.addView(btn("★ setReverseType (真发MCU命令)", "#7A4A0B", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkPickCall("setReverseType", "ReverserType");
            }
        }));
        btnCol.addView(btn("★ setVehicleType (真发MCU命令)", "#7A4A0B", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkPickCall("setVehicleType", "CarType");
            }
        }));
        btnCol.addView(btn("reqDisplayTrackLine (轨迹线开关)", "#0B4A5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkPickCall("reqDisplayTrackLine", "TrackLine");
            }
        }));
        btnCol.addView(btn("reqAVMSwitchScreen (切换视角)", "#0B4A5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkPickCall("reqAVMSwitchScreen", "AVMFrame");
            }
        }));
        btnCol.addView(btn("reqEnterAVMSettingFrame (AVM设置界面)", "#0B4A5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkCallDialog("reqEnterAVMSettingFrame", -1);
            }
        }));
        btnCol.addView(btn("reqCurrentAVMSettingValue (读AVM设置)", "#0B4A5E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sdkCallDialog("reqCurrentAVMSettingValue", -1);
            }
        }));
        btnCol.addView(btn("─ Settings 库 (免root读写) ─", null, null));

        btnCol.addView(btn("读 reverse.type / car.type", "#4A2E7A", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dumpReverseSettings();
            }
        }));
        btnCol.addView(btn("全量导出 Settings(3个命名空间)", "#4A2E7A", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dumpAllSettings();
            }
        }));
        btnCol.addView(btn("★ 改 reverse.type (倒车模式)", "#7A4A0B", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String[] items = {
                        "reverse.type = 0  (当前值)",
                        "reverse.type = 1  ← 若当前是 AVM, 优先试这个",
                        "reverse.type = 2",
                        "reverse.type = 3",
                        "── 先读当前值, 记录原值 ──"
                };
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("修改 reverse.type")
                        .setItems(items, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which == 4) {
                                    dumpReverseSettings();
                                } else {
                                    writeSettingDialog("reverse.type", which);
                                }
                            }
                        })
                        .show();
            }
        }));
        btnCol.addView(btn("★ 改 car.type (车型编号)", "#7A4A0B", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String[] items = {
                        "car.type = 0  (当前值)",
                        "car.type = 1",
                        "car.type = 2",
                        "car.type = 3",
                        "── 注意: 该值可能由 MCU 上报, 写入会被覆盖 ──"
                };
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("修改 car.type")
                        .setItems(items, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (which == 4) {
                                    dumpReverseSettings();
                                } else {
                                    writeSettingDialog("car.type", which);
                                }
                            }
                        })
                        .show();
            }
        }));
        btnCol.addView(btn("─ 一键全量报告 ─", null, null));

        btnCol.addView(btn("★★★ 跑全量报告并导出 ★★★", "#0B5E2E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("全量报告")
                        .setMessage("将依次采集:\n"
                                + "  0 设备摘要 / 1 身份与 su / 2 破解核心\n"
                                + "  3 倒车属性 / 4 Settings库 / 5 启动参数\n"
                                + "  6 关键文件md5 / 7 显示帧缓冲 / 8 ADB网络\n"
                                + "  9 关键进程 / 10 倒车链路日志 + MCU版本\n\n"
                                + "跑完会自动导出到:\n  " + runner.reportPathHint() + "\n\n"
                                + (rootReady ? "当前 su 可用, 会尝试提权读取 eMMC/cmdline。"
                                : "当前 su 不可用, 部分内容(需root)会显示 Permission denied。")
                                + "\n\n继续？")
                        .setPositiveButton("开始", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                lines.clear();
                                runner.clearTranscript();
                                renderOutput();
                                runAsRootThenExport("FULL_REPORT", DiagScripts.FULL_REPORT);
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        }));

        btnCol.addView(btn("抓倒车日志(挂挡后自动抓)", "#0B5E2E", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                captureReverseLog();
            }
        }));

        btnScroll.addView(btnCol, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        left.addView(btnScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(left, new LinearLayout.LayoutParams(dp(240), ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- 右列: 输出 ----------------
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.leftMargin = dp(8);

        TextView outTitle = new TextView(this);
        outTitle.setText("输出（可左右拖动看长行）");
        outTitle.setTextColor(Color.parseColor("#FF64B5F6"));
        outTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        outTitle.setTypeface(Typeface.DEFAULT_BOLD);
        right.addView(outTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        outScroll = new ScrollView(this);
        outScroll.setBackgroundColor(Color.parseColor("#FF0E1013"));
        outputView = new TextView(this);
        outputView.setTextColor(Color.parseColor("#FFD8DEE9"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        outputView.setTypeface(Typeface.MONOSPACE);
        outputView.setTextIsSelectable(true);
        outputView.setHorizontallyScrolling(true);
        outputView.setMovementMethod(new ScrollingMovementMethod());
        outScroll.addView(outputView, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        right.addView(outScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(right, rlp);
        setContentView(root);
    }

    private Button btn(String text, String bg, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setAllCaps(false);
        if (bg != null) {
            b.setBackgroundColor(Color.parseColor(bg));
        } else {
            b.setBackgroundColor(Color.TRANSPARENT);
            b.setTextColor(Color.parseColor("#FF6B7280"));
            b.setEnabled(false);
        }
        b.setTextColor(Color.WHITE);
        if (l != null) {
            b.setOnClickListener(l);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        b.setLayoutParams(lp);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ==================================================================
    //  root 探测
    // ==================================================================

    private void startRootProbe() {
        append("正在探测 su 权限…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = runner.detectRoot();
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        rootReady = ok;
                        updateStatus();
                        append("");
                        if (ok) {
                            append("✔ su 可用 —— 可以执行需要 root 的诊断与写入。");
                        } else {
                            append("✘ su 不可用 —— 只能做普通权限能读的诊断。");
                            append("  这本身也是一条重要结论：说明普通 App 拿不到 root。");
                            append("  替代方案见下方说明。");
                        }
                        renderOutput();
                    }
                });
            }
        }, "root-probe").start();
    }

    private void updateStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("root: ").append(runner.rootStateText());
        if (runner.isRunning()) {
            sb.append("    运行中…");
        }
        sb.append('\n').append(runner.reportPathHint());
        statusView.setText(sb.toString());
    }

    // ==================================================================
    //  执行
    // ==================================================================

    private void runAsRoot(String tag, String script) {
        if (runner.isRunning()) {
            DiagApp.toast("上一个任务还在跑");
            return;
        }
        updateStatus();
        runner.runScript(tag, script, rootReady, this);
    }

    /** 跑完自动导出到 /sdcard/car-diag/ */
    private void runAsRootThenExport(String tag, String script) {
        if (runner.isRunning()) {
            DiagApp.toast("上一个任务还在跑");
            return;
        }
        autoExportTag = tag;
        updateStatus();
        runner.runScript(tag, script, rootReady, this);
    }

    /**
     * 抓倒车瞬间日志。
     *
     * <p>流程: 清空 logcat → 提示用户挂倒挡 → 等 12 秒 → dump 关键 tag → 导出。
     * 这样抓到的才是"挂倒挡那一刻"的 RVM/V4L2/MCU 交互，而不是历史噪声。
     */
    private void captureReverseLog() {
        if (runner.isRunning()) {
            DiagApp.toast("上一个任务还在跑");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("抓倒车瞬间日志")
                .setMessage("流程:\n\n"
                        + "1. 点「开始」后日志缓冲区会被清空\n"
                        + "2. 你立刻挂倒挡，并停留约 10 秒\n"
                        + "3. 12 秒后自动抓取并导出\n\n"
                        + "提示: 挂挡前可以先回桌面，抓取不影响。\n\n继续？")
                .setPositiveButton("开始", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        doCaptureReverseLog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doCaptureReverseLog() {
        lines.clear();
        runner.clearTranscript();
        renderOutput();
        append("准备抓取倒车日志…");
        final boolean askRoot = rootReady;

        new Thread(new Runnable() {
            @Override
            public void run() {
                // 1) 清空缓冲区
                String clear = askRoot ? "su -c 'logcat -c'" : "logcat -c";
                ShellRunner.Result cr = runner.execShell(clear, 6000);
                append("清空 logcat: " + cr.oneLine());

                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        DiagApp.toast("日志已清空 —— 请立刻挂倒挡！");
                        append("");
                        append(">>> 请现在挂倒挡，停留约 10 秒 <<<");
                        renderOutput();
                    }
                });

                // 2) 等用户操作
                try {
                    Thread.sleep(12000);
                } catch (InterruptedException ignored) {
                    return;
                }

                // 3) 抓取
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        DiagApp.toast("开始抓取…");
                        append("");
                        append(">>> 抓取中 <<<");
                        renderOutput();
                        runAsRootThenExport("REVERSE_LOG", DiagScripts.REVERSE_LOG);
                    }
                });
            }
        }, "reverse-capture").start();
    }

    // ==================================================================
    //  Settings 免 root 读写
    // ==================================================================

    // ==================================================================
    //  产品型号恢复
    // ==================================================================

    private void productProbe() {
        note("");
        note("########## 产品型号探测 ##########");
        boolean ok = AutoSettingsSdk.load(this);
        note("AutoSettings 加载: " + (ok ? "成功" : "失败") + "  —— " + AutoSettingsSdk.note());

        note("--- 型号对照表(来自 Tools.apk/res/xml/productdetect.xml) ---");
        for (int i = 1; i < AutoSettingsSdk.PRODUCT_NAMES.length; i++) {
            note("  productId=" + i + "  ->  " + AutoSettingsSdk.PRODUCT_NAMES[i]
                    + (i == 3 ? "   ★ 你的车(HS-N2164)" : ""));
        }

        note("--- 当前值 ---");
        note("  系统属性 persist.hsae.product.type = "
                + getPropValue("persist.hsae.product.type"));
        note("  系统属性 persist.hsae.product.type.done = "
                + getPropValue("persist.hsae.product.type.done"));
        note("  系统属性 persist.hsae.product.model = "
                + getPropValue("persist.hsae.product.model"));
        note("  系统属性 persist.hsae.product.device = "
                + getPropValue("persist.hsae.product.device"));

        note("--- SDK 方法 ---");
        String methods = AutoSettingsSdk.listRelevantMethods();
        String[] ml = methods.split("\n");
        for (int i = 0; i < ml.length; i++) {
            note("  " + ml[i]);
        }
        note("--- SDK 静态常量 ---");
        note("  " + AutoSettingsSdk.dumpFields());

        note("--- 调用读接口 ---");
        note("  " + AutoSettingsSdk.callNoArg("getDeviceIdEx"));
        note("  " + AutoSettingsSdk.callNoArg("getDeviceID"));
        note("  " + AutoSettingsSdk.callNoArg("getUbootVersion"));

        renderOutput();
        String p = runner.saveToFile("PRODUCT_PROBE");
        note("");
        note("已导出: " + p);
        renderOutput();
        DiagApp.toast("探测完成");
    }

    private String getPropValue(String key) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{
                    "/system/bin/sh", "-c", "getprop " + key});
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            r.close();
            if (line == null || line.trim().isEmpty()) {
                return "(空/未设置)";
            }
            return line.trim();
        } catch (Throwable t) {
            return "(读取失败)";
        }
    }

    private void productPick() {
        final String[] items = new String[AutoSettingsSdk.PRODUCT_NAMES.length - 1];
        for (int i = 1; i < AutoSettingsSdk.PRODUCT_NAMES.length; i++) {
            items[i - 1] = "productId=" + i + "  " + AutoSettingsSdk.PRODUCT_NAMES[i]
                    + (i == 3 ? "   ★你的车" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("选择产品型号")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        productWrite(which + 1);
                    }
                })
                .show();
    }

    private void productWrite(final int productId) {
        new AlertDialog.Builder(this)
                .setTitle("写入产品型号 = " + productId
                        + " (" + AutoSettingsSdk.productName(productId) + ")")
                .setMessage("将调用:\n"
                        + "  AutoSettings.setProductType(" + productId + ")\n\n"
                        + "这是官方升级工具写型号用的同一个接口。\n"
                        + "写入后通常需要重启才完全生效。\n\n"
                        + (productId == 3 ? "★ 3 = HS-N2164，就是你原本的型号。\n\n" : "")
                        + "继续？")
                .setPositiveButton("写入", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        doProductWrite(productId);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doProductWrite(final int productId) {
        note("");
        note("########## 写产品型号 = " + productId
                + " (" + AutoSettingsSdk.productName(productId) + ") ##########");
        AutoSettingsSdk.load(this);
        note("加载: " + AutoSettingsSdk.note());
        note("  写入前 persist.hsae.product.type = " + getPropValue("persist.hsae.product.type"));
        note("  调用 " + AutoSettingsSdk.callIntOrString("setProductType", String.valueOf(productId)));
        // 等一会儿让服务处理
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                note("  写入后 persist.hsae.product.type = " + getPropValue("persist.hsae.product.type"));
                note("  写入后 persist.hsae.product.type.done = " + getPropValue("persist.hsae.product.type.done"));
                note("");
                note("如果上面显示 = " + productId + " 就说明成功了。");
                note("然后点「重启系统」或手动重启，再去版本信息页确认产品型号。");
                renderOutput();
                String p = runner.saveToFile("PRODUCT_WRITE");
                note("已导出: " + p);
                renderOutput();
                DiagApp.toast("写入完成, 请看输出");
            }
        }, 2500);
    }

    private void productRestart() {
        new AlertDialog.Builder(this)
                .setTitle("重启系统")
                .setMessage("将调用 AutoSettings.restartSystem()（和官方升级工具里点确定后重启的流程一样）。\n\n"
                        + "重启后请检查:\n"
                        + "1. 版本信息页的产品型号是否变回 HS-N2164\n"
                        + "2. 倒车画面/引导线是否正常\n\n继续？")
                .setPositiveButton("重启", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        note("");
                        note("########## 调用 restartSystem ##########");
                        AutoSettingsSdk.load(MainActivity.this);
                        note("  " + AutoSettingsSdk.callNoArg("restartSystem"));
                        renderOutput();
                        String p = runner.saveToFile("SYSTEM_RESTART");
                        note("已导出: " + p);
                        renderOutput();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void launchToolsActivity(String cls) {
        try {
            android.content.Intent it = new android.content.Intent();
            it.setClassName("com.hsae.d531mc.tools", cls);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
            note("");
            note("已启动: " + cls);
            renderOutput();
            DiagApp.toast("已启动");
        } catch (Throwable t) {
            note("");
            note("启动失败: " + cls + " -> " + t.getClass().getSimpleName() + ": " + t.getMessage());
            renderOutput();
            DiagApp.toast("启动失败: " + t.getMessage());
        }
    }

    // ==================================================================
    //  本机 ADB 通道
    // ==================================================================

    private void adbProbe() {
        note("");
        note("########## 探测本机 adb server ##########");
        note("目标: " + AdbLocal.HOST + ":" + AdbLocal.PORT);
        final String result = AdbLocal.probe();
        String[] rl = result.split("\n");
        for (int i = 0; i < rl.length; i++) {
            note("  " + rl[i]);
        }
        note("");
        note("--- 判读 ---");
        if (result.contains("OKAY") && result.contains("host:version ->") && !result.contains("(空")) {
            note("  ✅ 本机确实有 adb server 且有设备连接 —— 可以尝试执行 shell");
        } else if (result.contains("版本=")) {
            note("  ⚠️ adb server 存在，但设备列表为空 —— 说明 server 没连上 adbd");
            note("     这不代表没用: 可以试试直接 transport-any 看会不会自动连");
        } else {
            note("  ❌ 不是 adb 协议，或者连不上");
        }
        renderOutput();
        String p = runner.saveToFile("ADB_PROBE");
        note("已导出: " + p);
        renderOutput();
        DiagApp.toast("探测完成");
    }

    private void adbShellDialog(final String preset) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(preset == null ? "" : preset);
        et.setHint("输入 shell 命令");
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11);
        new AlertDialog.Builder(this)
                .setTitle("通过本机 adb 执行")
                .setView(et)
                .setMessage("会先 host:version → host:transport-any → shell:<命令>")
                .setPositiveButton("执行", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String cmd = et.getText().toString().trim();
                        if (cmd.isEmpty()) {
                            DiagApp.toast("命令为空");
                            return;
                        }
                        note("");
                        note("########## adb shell: " + cmd + " ##########");
                        final String out = AdbLocal.shell(cmd, 15000);
                        String[] ol = out.split("\n");
                        for (int i = 0; i < ol.length; i++) {
                            note("  " + ol[i]);
                        }
                        note("--- 输出结束(共 " + ol.length + " 行) ---");
                        renderOutput();
                        String p = runner.saveToFile("ADB_SHELL");
                        note("已导出: " + p);
                        renderOutput();
                        DiagApp.toast("执行完成");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ==================================================================
    //  HSAE Reverse SDK
    // ==================================================================

    /** 全量探测: 加载状态 + 常量值 + 方法表 + MCU 状态 */
    private void sdkFullProbe() {
        note("");
        note("########## HSAE Reverse SDK 全量探测 ##########");
        boolean ok = ReverseSdk.load(this);
        note("加载: " + (ok ? "成功" : "失败") + "  —— " + ReverseSdk.loadNote());

        note("--- ReverseConst 常量值(这些才是真正要填的数) ---");
        java.util.List<String> names = ReverseSdk.constInnerNames();
        for (int i = 0; i < names.size(); i++) {
            note("  " + ReverseSdk.dumpConst(names.get(i)));
        }

        note("--- Reverse 方法表 ---");
        String methods = ReverseSdk.listMethods();
        String[] ml = methods.split("\n");
        for (int i = 0; i < ml.length; i++) {
            note("  " + ml[i]);
        }

        note("--- MCU 当前状态 ---");
        String[] getters = {"getCameraType", "getVehicleType", "getFrameType",
                "getReverseState", "getQuickReverseState"};
        for (int i = 0; i < getters.length; i++) {
            note("  " + ReverseSdk.callNoArg(getters[i]));
        }

        renderOutput();
        String p = runner.saveToFile("SDK_PROBE");
        note("");
        note("已导出: " + p);
        renderOutput();
        DiagApp.toast("SDK 探测完成");
    }

    private void sdkReadState() {
        note("");
        note("########## MCU 状态读取 ##########");
        ReverseSdk.load(this);
        note("加载: " + ReverseSdk.loadNote());
        String[] getters = {"getCameraType", "getVehicleType", "getFrameType",
                "getReverseState", "getQuickReverseState"};
        for (int i = 0; i < getters.length; i++) {
            note("  " + ReverseSdk.callNoArg(getters[i]));
        }
        renderOutput();
        DiagApp.toast("读取完成");
    }

    /** 先探测出常量的真实数值, 再让用户按名字选 */
    private void sdkPickCall(final String method, String constName) {
        ReverseSdk.load(this);
        final java.util.List<int[]> vals = new java.util.ArrayList<int[]>();
        final java.util.List<String> labels = new java.util.ArrayList<String>();

        // 从 dumpConst 的文本里解析 "NAME=数字"
        String dump = ReverseSdk.dumpConst(constName);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([A-Za-z_][A-Za-z0-9_]*)=(\\d+)").matcher(dump);
        while (m.find()) {
            labels.add(m.group(1) + " = " + m.group(2));
            vals.add(new int[]{Integer.parseInt(m.group(2))});
        }
        if (labels.isEmpty()) {
            note("常量 " + constName + " 解析失败: " + dump);
            renderOutput();
            DiagApp.toast("常量读取失败, 请先跑 SDK 全量探测");
            return;
        }
        final String[] items = labels.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle(method + "  —— 选值")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        sdkCallDialog(method, vals.get(which)[0]);
                    }
                })
                .show();
    }

    private void sdkCallDialog(final String method, final int value) {
        ReverseSdk.load(this);
        String msg = value < 0
                ? "将调用 " + method + "()\n\n这会<b>真正向 MCU 发命令</b>，可能立即改变倒车画面。\n继续？"
                : "将调用 " + method + "(" + value + ")\n\n这会<b>真正向 MCU 发命令</b>，可能立即改变倒车画面。\n继续？";
        new AlertDialog.Builder(this)
                .setTitle("调用 " + method)
                .setMessage(msg.replace("<b>", "").replace("</b>", ""))
                .setPositiveButton("执行", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        note("");
                        note("########## 调用 " + method + " ##########");
                        note("加载: " + ReverseSdk.loadNote());
                        String r = value < 0 ? ReverseSdk.callNoArg(method)
                                : ReverseSdk.callInt(method, value);
                        note("  " + r);
                        note("--- 调用后再读一次状态 ---");
                        String[] getters = {"getCameraType", "getVehicleType", "getFrameType"};
                        for (int i = 0; i < getters.length; i++) {
                            note("  " + ReverseSdk.callNoArg(getters[i]));
                        }
                        renderOutput();
                        String p = runner.saveToFile("SDK_CALL");
                        note("已导出: " + p);
                        renderOutput();
                        DiagApp.toast("已调用 " + method);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** UI + 导出双写: 界面要看的, 导出文件里也必须有 */
    private void note(String s) {
        append(s);
        runner.note(s);
    }

    /** 读 reverse.type / car.type 在三个 namespace 里的真实状态 */
    private void dumpReverseSettings() {
        note("");
        note("########## Settings 库读取(免root) ##########");
        note("WRITE_SETTINGS=" + checkPermission("android.permission.WRITE_SETTINGS")
                + "  READ_SETTINGS=" + checkPermission("android.permission.READ_SETTINGS"));
        note("--- 倒车关键键 ---");
        note(SettingsProbe.reverseSummary(this));
        note("--- 逐键逐 namespace 明细 ---");
        for (int i = 0; i < SettingsProbe.INTERESTING_KEYS.length; i++) {
            String key = SettingsProbe.INTERESTING_KEYS[i];
            StringBuilder sb = new StringBuilder("  ").append(key).append(":");
            boolean any = false;
            for (int j = 0; j < SettingsProbe.NAMESPACES.length; j++) {
                String ns = SettingsProbe.NAMESPACES[j];
                if (SettingsProbe.contains(this, ns, key)) {
                    sb.append("  ").append(ns).append("=").append(SettingsProbe.getString(this, ns, key));
                    any = true;
                }
            }
            if (!any) {
                sb.append("  (不存在)");
            }
            note(sb.toString());
        }
        // 三个 namespace 全量 dump(只列和倒车/摄像头/安装相关的行, 避免上千行)
        note("--- 三个 namespace 中与 reverse/camera/install 相关的项 ---");
        String[] filters = {"reverse", "car", "backcar", "back_camera", "avm", "camera", "install", "adb"};
        for (int i = 0; i < SettingsProbe.NAMESPACES.length; i++) {
            String ns = SettingsProbe.NAMESPACES[i];
            java.util.List<String> all = SettingsProbe.dump(this, ns);
            int hit = 0;
            for (int k = 0; k < all.size(); k++) {
                String line = all.get(k);
                String lower = line.toLowerCase(java.util.Locale.US);
                for (int q = 0; q < filters.length; q++) {
                    if (lower.contains(filters[q])) {
                        note("  [" + ns + "] " + line);
                        hit++;
                        break;
                    }
                }
            }
            note("  [" + ns + "] 命中 " + hit + " 项 / 共 " + all.size() + " 项");
        }
        renderOutput();
        String p = runner.saveToFile("SETTINGS_READ");
        note("");
        note("已导出: " + p);
        renderOutput();
        DiagApp.toast("读取完成, 已导出");
    }

    /** 把三个 namespace 全量导出 */
    private void dumpAllSettings() {
        note("");
        note("########## Settings 全量导出 ##########");
        note("WRITE_SETTINGS=" + checkPermission("android.permission.WRITE_SETTINGS"));
        for (int i = 0; i < SettingsProbe.NAMESPACES.length; i++) {
            String ns = SettingsProbe.NAMESPACES[i];
            note("");
            note("===== namespace: " + ns + " =====");
            java.util.List<String> list = SettingsProbe.dump(this, ns);
            for (int k = 0; k < list.size(); k++) {
                note("  " + list.get(k));
            }
            note("  (共 " + list.size() + " 项)");
        }
        renderOutput();
        String p = runner.saveToFile("SETTINGS_DUMP");
        note("");
        note("已导出: " + p);
        renderOutput();
        DiagApp.toast("已导出 Settings");
    }

    private void writeSettingDialog(final String key, final int value) {
        new AlertDialog.Builder(this)
                .setTitle("写 " + key + " = " + value)
                .setMessage("会写入三个 namespace(system/secure/global)里<原本就存在>的那个, 不会新建。\n\n"
                        + "改完建议重启车机观察倒车画面。\n"
                        + "请先点「读 reverse.type / car.type」记录原值。\n\n继续？")
                .setPositiveButton("写入", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        writeSetting(key, value);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void writeSetting(final String key, final int value) {
        note("");
        note("########## 写入 " + key + " = " + value + " ##########");
        boolean anyOk = false;
        for (int j = 0; j < SettingsProbe.NAMESPACES.length; j++) {
            final String ns = SettingsProbe.NAMESPACES[j];
            boolean existed = SettingsProbe.contains(this, ns, key);
            if (!existed) {
                note("  [" + ns + "] 键不存在, 跳过(不新建, 避免污染)");
                continue;
            }
            String before = SettingsProbe.getString(this, ns, key);
            boolean ok = SettingsProbe.putInt(this, ns, key, value);
            String after = SettingsProbe.getString(this, ns, key);
            if (ok) {
                anyOk = true;
                note("  [" + ns + "] 原值=" + before + "  ->  新值=" + after);
            } else {
                note("  [" + ns + "] 写入失败(返回 false)");
            }
        }
        note(anyOk ? ">>> 写入成功, 请重启车机后观察倒车画面" : ">>> 没有写入任何项(键都不存在或全失败)");
        renderOutput();
        String p = runner.saveToFile("SETTINGS_WRITE");
        note("已导出: " + p);
        renderOutput();
        DiagApp.toast(anyOk ? "写入成功" : "写入失败(见输出)");
    }
    private String checkPermission(String perm) {
        try {
            return (checkCallingOrSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    ? "GRANTED" : "DENIED";
        } catch (Throwable t) {
            return "?";
        }
    }

    private void trySetProp(final String value) {
        if (!rootReady) {
            new AlertDialog.Builder(this)
                    .setTitle("需要 root")
                    .setMessage("su 不可用，无法执行 setprop。\n\n"
                            + "可以先用「① 一键快速诊断」把结果发出来，我们再决定别的办法。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("设置 user.backcar.type = " + value)
                .setMessage("将执行:\n\nsetprop user.backcar.type " + value + "\n\n"
                        + "user.* 属性重启会丢，需要点「重启车机」后观察倒车画面。\n"
                        + "建议先跑「④ 备份倒车配置区」。\n\n继续？")
                .setPositiveButton("执行", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        runAsRoot("SETPROP_" + value, DiagScripts.setBackcarType(value));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirm(String title, String msg, final String tag, final String script) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("继续", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        runAsRoot(tag, script);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ==================================================================
    //  ShellRunner.Sink
    // ==================================================================

    @Override
    public void onLine(String line) {
        append(line);
    }

    @Override
    public void onDone(String tag, boolean rootUsed, int exitCode, long ms) {
        append("");
        append("【" + tag + " 完成】root=" + rootUsed + "  exit=" + exitCode + "  用时 " + ms + "ms");
        renderOutput();
        updateStatus();

        // 需要自动导出的任务
        if (autoExportTag != null && autoExportTag.equals(tag)) {
            autoExportTag = null;
            final String path = runner.saveToFile(tag);
            append("");
            append("================================================");
            append(" 报告已导出: " + path);
            append(" 目录: " + runner.reportPathHint());
            append(" 用文件管理器打开该目录即可拷到 U 盘");
            append("================================================");
            renderOutput();
            DiagApp.toast("已导出: " + path);
        } else {
            DiagApp.toast(tag + " 完成, exit=" + exitCode);
        }
    }

    // ==================================================================
    //  渲染
    // ==================================================================

    private void append(String line) {
        lines.add(TIME.format(new Date()) + "  " + line);
        while (lines.size() > 5000) {
            lines.remove(0);
        }
        handler.post(new Runnable() {
            @Override
            public void run() {
                renderOutput();
            }
        });
    }

    private void renderOutput() {
        StringBuilder sb = new StringBuilder(lines.size() * 40);
        for (int i = 0; i < lines.size(); i++) {
            sb.append(lines.get(i)).append('\n');
        }
        outputView.setText(sb.toString());
        outScroll.post(new Runnable() {
            @Override
            public void run() {
                outScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void copyAll() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("=== car-diag 报告 ===\n");
            sb.append("设备: ").append(android.os.Build.MANUFACTURER).append(' ')
                    .append(android.os.Build.MODEL).append(" / Android ")
                    .append(android.os.Build.VERSION.RELEASE).append('\n');
            sb.append("root: ").append(runner.rootStateText()).append('\n');
            sb.append(runner.transcriptText());
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("cardiag", sb.toString()));
            DiagApp.toast("已复制 " + sb.length() + " 字符");
        } catch (Throwable t) {
            DiagApp.toast("复制失败: " + ShellRunner.describe(t));
        }
    }
}
