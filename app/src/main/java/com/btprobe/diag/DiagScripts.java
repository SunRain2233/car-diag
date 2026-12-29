package com.btprobe.diag;

/**
 * 现场诊断脚本（v1.2）。
 *
 * <p>设计目标：<b>一次跑完，导出一份文件，别人拿到就能判断问题</b>。
 * 所以脚本按"排查顺序"分节，每节都有明确标题，输出可直接阅读。
 *
 * <p>命令只用 Android 4.4 自带的 toolbox（ls/cat/getprop/dd/md5/grep/ps/netstat/logcat），
 * 不依赖 busybox。
 */
public final class DiagScripts {

    private DiagScripts() {
    }

    // ==================================================================
    //  全量报告 —— 主力功能
    // ==================================================================
    public static final String FULL_REPORT = ""
            + "echo '########## 0. 设备摘要 ##########'\n"
            + "getprop ro.build.display.id\n"
            + "getprop ro.build.date\n"
            + "getprop ro.build.type\n"
            + "getprop ro.build.tags\n"
            + "getprop ro.secure\n"
            + "getprop ro.debuggable\n"
            + "getprop ro.product.model\n"
            + "getprop ro.product.brand\n"
            + "getprop ro.serialno\n"

            + "echo '########## 1. 身份与 su ##########'\n"
            + "id\n"
            + "echo '--- su 文件 ---'\n"
            + "ls -l /system/xbin/su\n"
            + "ls -l /system/bin/su\n"
            + "echo '--- su -c id ---'\n"
            + "su -c id\n"
            + "echo \"su_exit=$?\"\n"

            + "echo '########## 2. 破解核心 com.himedia.usb ##########'\n"
            + "pm list packages -f | grep -i himedia\n"
            + "pm path com.himedia.usb\n"
            + "dumpsys package com.himedia.usb | grep -E 'versionName|versionCode|INSTALL_PACKAGES|userId|requested permissions'\n"

            + "echo '########## 3. 倒车相关属性 ##########'\n"
            + "getprop user.backcar.type\n"
            + "getprop back_camera_name\n"
            + "getprop back_camera_orient\n"
            + "getprop persist.hsae.product.model\n"
            + "getprop persist.hsae.product.type\n"
            + "getprop persist.hsae.product.flag\n"
            + "getprop persist.hsae.eq.pin\n"
            + "getprop persist.hsae.eq.pin.done\n"
            + "getprop ro.sf.hwrotation\n"
            + "getprop ro.sf.lcd_density\n"
            + "echo '--- 过滤全部相关属性 ---'\n"
            + "getprop | grep -iE 'hsae|backcar|back_camera|reverse|avm|camera|traj'\n"

            + "echo '########## 4. Settings 数据库 ##########'\n"
            + "for ns in secure system global; do\n"
            + "  for k in reverse.type car.type backcar.type back_camera_orient camera.type avm.type install_non_market_apps;\n"
            + "  do\n"
            + "    v=$(settings get $ns $k 2>&1)\n"
            + "    echo \"$ns/$k = $v\"\n"
            + "  done\n"
            + "done\n"

            + "echo '########## 5. 启动参数(需 root) ##########'\n"
            + "echo '--- /proc/cmdline ---'\n"
            + "cat /proc/cmdline\n"
            + "echo '--- /cache/backtmp ---'\n"
            + "cat /cache/backtmp\n"
            + "echo '--- eMMC 512KB 处 512 字节 ---'\n"
            + "dd if=/dev/block/mmcblk3 bs=1 skip=524288 count=512\n"
            + "echo ''\n"

            + "echo '########## 6. 关键文件 md5 ##########'\n"
            + "echo '[/system/media/Traj.bin]'\n"
            + "ls -l /system/media/Traj.bin\n"
            + "md5 /system/media/Traj.bin\n"
            + "echo '[/system/bin/backcar.sh]'\n"
            + "ls -l /system/bin/backcar.sh\n"
            + "md5 /system/bin/backcar.sh\n"
            + "echo '[/system/lib/libmcud.so]'\n"
            + "ls -l /system/lib/libmcud.so\n"
            + "md5 /system/lib/libmcud.so\n"
            + "echo '[/system/lib/hw/camera.imx6.so]'\n"
            + "ls -l /system/lib/hw/camera.imx6.so\n"
            + "md5 /system/lib/hw/camera.imx6.so\n"
            + "echo '[/dev/fastcamera]'\n"
            + "ls -l /dev/fastcamera\n"

            + "echo '########## 7. 显示 / 帧缓冲 ##########'\n"
            + "for f in /sys/class/graphics/fb0/virtual_size /sys/class/graphics/fb0/stride /sys/class/graphics/fb0/bits_per_pixel /sys/class/graphics/fb0/rotate /sys/class/graphics/fb1/virtual_size /sys/class/graphics/fb1/stride; do\n"
            + "  echo \"$f = $(cat $f 2>/dev/null)\"\n"
            + "done\n"
            + "wm size\n"
            + "wm density\n"

            + "echo '########## 8. ADB 与网络 ##########'\n"
            + "getprop init.svc.adbd\n"
            + "getprop service.adb.tcp.port\n"
            + "getprop persist.adb.tcp.port\n"
            + "getprop sys.usb.config\n"
            + "getprop persist.sys.usb.config\n"
            + "echo '--- 网络地址 ---'\n"
            + "getprop dhcp.wlan0.ipaddress\n"
            + "getprop dhcp.wlan0.gateway\n"
            + "getprop dhcp.usb1.ipaddress\n"
            + "echo '--- 监听端口 ---'\n"
            + "netstat -ln\n"

            + "echo '########## 9. 关键进程 ##########'\n"
            + "ps | grep -iE 'backcar|mcu|rvc|reverse|camera|himedia'\n"
            + "ps | grep adbd\n"

            + "echo '########## 10. 倒车链路日志 ##########'\n"
            + "logcat -d -v time | grep -iE 'RVM|librvc|FBClear|StartCapture|VIDIOC|ak8859|fastcamera|pic width|color table|RvcSet' | /system/bin/busybox tail -n 120\n"
            + "echo '########## 10b. MCU 版本 ##########'\n"
            + "logcat -d -v time | grep -iE 'AssistMutual|version=NTDA3' | /system/bin/busybox tail -n 10\n"
            + "echo '########## 10c. 崩溃记录 ##########'\n"
            + "logcat -d -b crash -v time | /system/bin/busybox tail -n 40\n"
            + "echo '===== FULL REPORT DONE ====='\n";

    // ==================================================================
    //  单项
    // ==================================================================

    public static final String QUICK = ""
            + "echo '----- [1] 身份 -----'\n"
            + "id\n"
            + "echo '----- [2] 版本 -----'\n"
            + "getprop ro.build.display.id\n"
            + "getprop ro.build.date\n"
            + "echo '----- [3] adb -----'\n"
            + "getprop init.svc.adbd\n"
            + "getprop ro.secure\n"
            + "getprop sys.usb.config\n"
            + "echo '----- [4] 倒车属性 -----'\n"
            + "getprop user.backcar.type\n"
            + "getprop back_camera_name\n"
            + "getprop back_camera_orient\n"
            + "echo '----- [5] 关键文件 -----'\n"
            + "ls -l /system/media/Traj.bin\n"
            + "ls -l /dev/fastcamera\n"
            + "echo '----- [6] cmdline / backtmp -----'\n"
            + "cat /proc/cmdline\n"
            + "cat /cache/backtmp\n"
            + "echo '----- [7] 倒车日志 -----'\n"
            + "logcat -d -v time | grep -iE 'RVM|librvc|StartCapture|pic width|ak8859|fastcamera' | /system/bin/busybox tail -n 60\n"
            + "echo '===== QUICK DONE ====='\n";

    public static final String REVERSE = ""
            + "echo '----- 倒车属性 -----'\n"
            + "getprop user.backcar.type\n"
            + "getprop back_camera_name\n"
            + "getprop back_camera_orient\n"
            + "echo '----- settings get 逐个查 -----'\n"
            + "for ns in secure system global; do\n"
            + "  for k in reverse.type car.type backcar backcar_type back_camera_orient camera_type avm_type;\n"
            + "  do\n"
            + "    v=$(settings get $ns $k 2>&1)\n"
            + "    echo \"$ns/$k = $v\"\n"
            + "  done\n"
            + "done\n"
            + "echo '----- 倒车相关文件 -----'\n"
            + "ls -l /system/media/Traj.bin\n"
            + "ls -l /system/bin/backcar.sh\n"
            + "ls -l /dev/fastcamera\n"
            + "echo '===== REVERSE DONE ====='\n";

    public static final String BACKUP = ""
            + "echo '----- 分区 -----'\n"
            + "cat /proc/partitions\n"
            + "echo '----- 备份 eMMC 512KB 处 8KB -----'\n"
            + "dd if=/dev/block/mmcblk3 of=/sdcard/car-diag/bk_bootargs_512k.bin bs=1024 skip=512 count=8\n"
            + "ls -l /sdcard/car-diag/bk_bootargs_512k.bin\n"
            + "echo '----- 备份 eMMC 2MB 起 320KB -----'\n"
            + "dd if=/dev/block/mmcblk3 of=/sdcard/car-diag/bk_traj_2m.bin bs=1024 skip=2048 count=320\n"
            + "ls -l /sdcard/car-diag/bk_traj_2m.bin\n"
            + "echo '===== BACKUP DONE ====='\n";

    public static final String READ_EMMC = ""
            + "echo '----- eMMC 0x80000 处前 512 字节 -----'\n"
            + "dd if=/dev/block/mmcblk3 bs=1 skip=524288 count=512\n"
            + "echo ''\n"
            + "echo '----- /proc/cmdline -----'\n"
            + "cat /proc/cmdline\n"
            + "echo '----- /cache/backtmp -----'\n"
            + "cat /cache/backtmp\n"
            + "echo '===== READ_EMMC DONE ====='\n";

    public static final String ROOT_TEST = ""
            + "echo '----- id(自身) -----'\n"
            + "id\n"
            + "echo '----- su -c id -----'\n"
            + "su -c id\n"
            + "echo \"exit=$?\"\n"
            + "echo '----- /system/xbin/su -c id -----'\n"
            + "/system/xbin/su -c id\n"
            + "echo \"exit=$?\"\n"
            + "echo '----- su 文件权限 -----'\n"
            + "ls -l /system/xbin/su\n"
            + "ls -l /system/bin/su\n"
            + "echo '===== ROOT_TEST DONE ====='\n";

    public static final String REVERSE_LOG = ""
            + "echo '----- 倒车视频链路 ##########'\n"
            + "logcat -d -v time | grep -iE 'RVM|librvc|FBClear|StartCapture|VIDIOC|ak8859|fastcamera|pic width|color table|RvcSet|reverse' | /system/bin/busybox tail -n 200\n"
            + "echo '----- MCU 交互 ##########'\n"
            + "logcat -d -v time | grep -iE 'McuReceiver|McuManager|setReverseType|vehicleType' | /system/bin/busybox tail -n 80\n"
            + "echo '===== REVERSE_LOG DONE ====='\n";

    public static String setBackcarType(String value) {
        return ""
                + "echo '----- 当前值 -----'\n"
                + "getprop user.backcar.type\n"
                + "echo '----- setprop user.backcar.type " + value + " -----'\n"
                + "setprop user.backcar.type " + value + "\n"
                + "echo \"exit=$?\"\n"
                + "getprop user.backcar.type\n"
                + "echo '注: user.* 属性不持久, 重启后丢失'\n"
                + "echo '===== SETPROP DONE ====='\n";
    }

    public static String setCameraOrient(int value) {
        return ""
                + "echo '----- 当前值 -----'\n"
                + "getprop back_camera_orient\n"
                + "echo '----- setprop back_camera_orient " + value + " -----'\n"
                + "setprop back_camera_orient " + value + "\n"
                + "echo \"exit=$?\"\n"
                + "getprop back_camera_orient\n"
                + "echo '===== SETPROP DONE ====='\n";
    }

    public static final String ENABLE_ADB_TCP = ""
            + "echo '----- 当前 -----'\n"
            + "getprop service.adb.tcp.port\n"
            + "getprop persist.adb.tcp.port\n"
            + "echo '----- 设置 5555 -----'\n"
            + "setprop service.adb.tcp.port 5555\n"
            + "setprop persist.adb.tcp.port 5555\n"
            + "echo \"setprop exit=$?\"\n"
            + "echo '----- 重启 adbd -----'\n"
            + "stop adbd\n"
            + "start adbd\n"
            + "echo \"adbd exit=$?\"\n"
            + "sleep 2\n"
            + "getprop init.svc.adbd\n"
            + "netstat -ln\n"
            + "echo '===== ENABLE_ADB_TCP DONE ====='\n";
}
