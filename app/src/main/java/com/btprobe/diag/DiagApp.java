package com.btprobe.diag;

import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * 极简 Application。
 */
public class DiagApp extends Application {

    private static Context sCtx;
    private static Handler sMain;

    @Override
    public void onCreate() {
        super.onCreate();
        sCtx = this;
        sMain = new Handler(Looper.getMainLooper());
    }

    public static Context ctx() {
        return sCtx;
    }

    public static Handler main() {
        if (sMain == null) {
            sMain = new Handler(Looper.getMainLooper());
        }
        return sMain;
    }

    public static void toast(final String msg) {
        main().post(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(sCtx, msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
