package com.btprobe.diag;

import android.app.Activity;
import android.graphics.Color;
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

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 精简版界面 (LiteActivity)。
 *
 * <p>目的: 一个可以安全发给其他车主的“只读探测 + 轨迹线开关”。
 *
 * <p><b>本界面不提供</b>:
 * <ul>
 *   <li>写产品型号 / 改车型</li>
 *   <li>setReverseType / setVehicleType</li>
 *   <li>修改 Settings 库</li>
 *   <li>打开 adb / 执行 shell</li>
 * </ul>
 *
 * <p><b>只提供</b>:
 * <ol>
 *   <li>读取设备信息、检查 HSAE Reverse SDK 是否可用</li>
 *   <li>轨迹线 ON / OFF（{@code reqDisplayTrackLine}）</li>
 *   <li>导出日志到 /sdcard/car-diag/</li>
 * </ol>
 *
 * <p>典型用途: 换过主机、带 360 全景的车倒车时出现“两套引导线”，
 * 先确认主机这一侧有没有 HSAE SDK，再尝试关掉主机自己画的那条线。
 */
public class LiteActivity extends Activity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder log = new StringBuilder();

    private TextView outView;
    private ScrollView scrollView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("车机诊断 · 精简版");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(6), dp(10), dp(6));
        root.setBackgroundColor(Color.parseColor("#101418"));

        TextView title = new TextView(this);
        title.setText("车机诊断 · 精简版  (只读探测 / 轨迹线开关)");
        title.setTextColor(Color.parseColor("#FF8BD1FF"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setPadding(0, 0, 0, dp(6));
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(makeButton("读取状态", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log.setLength(0);
                probe();
                render();
            }
        }));
        row.addView(makeButton("轨迹线 OFF", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTrack(0);
            }
        }));
        row.addView(makeButton("轨迹线 ON", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTrack(1);
            }
        }));
        row.addView(makeButton("导出日志", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportLog();
            }
        }));
        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.parseColor("#0B0E11"));

        TextView out = new TextView(this);
        out.setTextColor(Color.parseColor("#D8E1E8"));
        out.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        out.setTypeface(android.graphics.Typeface.MONOSPACE);
        out.setMovementMethod(ScrollingMovementMethod.getInstance());
        out.setPadding(dp(8), dp(6), dp(8), dp(6));
        scroll.addView(out, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        this.outView = out;
        this.scrollView = scroll;
        setContentView(root);

        probe();
        render();
    }

    private Button makeButton(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void note(String line) {
        log.append(line).append('\n');
    }

    private void render() {
        if (outView != null) {
            outView.setText(log.toString());
        }
        if (scrollView != null) {
            scrollView.post(new Runnable() {
                @Override
                public void run() {
                    scrollView.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    // ------------------------------------------------------------------
    //  探测
    // ------------------------------------------------------------------

    private void probe() {
        note("car-diag-lite v" + BuildConfig.VERSION_NAME);
        note("设备  : " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        note("系统  : Android " + android.os.Build.VERSION.RELEASE
                + " (API " + android.os.Build.VERSION.SDK_INT + ")");
        note("构建  : " + android.os.Build.DISPLAY);
        note("标识  : " + safeProp("ro.build.display.id"));
        note("产品型号: " + safeProp("persist.hsae.product.type")
                + " (" + safeProp("persist.hsae.product.type.done") + ")");
        note("产品名称: " + safeProp("persist.hsae.product.model"));
        note("");
        note("================ HSAE Reverse SDK ================");
        boolean ok = ReverseSdk.load(this);
        note("加载   : " + (ok ? "成功" : "失败") + " —— " + ReverseSdk.loadNote());
        if (!ok) {
            note("");
            note("这台车机可能不是 HSAE 平台，或 SDK 路径不同。");
            note("本工具就不适用了。");
            return;
        }
        note("");
        note("--- 常量 ---");
        note("  " + ReverseSdk.dumpConst("TrackLine"));
        note("  " + ReverseSdk.dumpConst("ReverserType"));
        note("  " + ReverseSdk.dumpConst("CarType"));
        note("");
        note("--- 当前状态 ---");
        note("  " + ReverseSdk.callNoArg("getCameraType"));
        note("  " + ReverseSdk.callNoArg("getVehicleType"));
        note("  " + ReverseSdk.callNoArg("getFrameType"));
        note("  " + ReverseSdk.callNoArg("getReverseState"));
        note("  " + ReverseSdk.callNoArg("getQuickReverseState"));
    }

    // ------------------------------------------------------------------
    //  轨迹线开关
    // ------------------------------------------------------------------

    private void toggleTrack(final int onOff) {
        note("");
        note("================ reqDisplayTrackLine(" + onOff + ") ================");
        boolean ok = ReverseSdk.load(this);
        if (!ok) {
            note("SDK 未加载: " + ReverseSdk.loadNote());
            render();
            return;
        }
        note("  " + ReverseSdk.callInt("reqDisplayTrackLine", onOff));
        note("  (0 = OFF, 1 = ON)");
        render();
        DiagApp.toast("已发送: 轨迹线 " + (onOff == 0 ? "OFF" : "ON"));
    }

    // ------------------------------------------------------------------
    //  导出
    // ------------------------------------------------------------------

    private void exportLog() {
        try {
            File dir = new File("/sdcard/car-diag");
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File f = new File(dir, "car-diag-lite-" + stamp + ".txt");
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(log.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            note("");
            note("已导出: " + f.getAbsolutePath());
            render();
            DiagApp.toast("已导出: " + f.getAbsolutePath());
        } catch (Throwable t) {
            note("");
            note("导出失败: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            render();
        }
    }

    private String safeProp(String key) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{
                    "/system/bin/sh", "-c", "getprop " + key});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line = r.readLine();
            r.close();
            if (line == null || line.trim().isEmpty()) {
                return "(空)";
            }
            return line.trim();
        } catch (Throwable t) {
            return "(读不到)";
        }
    }
}
