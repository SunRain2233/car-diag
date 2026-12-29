package com.btprobe.diag;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;

/**
 * 本机 ADB 服务客户端。
 *
 * <p><b>动机</b>：{@code netstat -ln} 显示车机自己在 {@code 127.0.0.1:5037} 上监听 ——
 * 这正是 adb server 的标准端口。而 {@code adbd} 是以 root 运行的
 * （{@code ro.secure=0}、{@code init.svc.adbd=running}）。
 * 如果这个 server 已经连上了 adbd，那么 App 通过 localhost 说 ADB 协议
 * 就能拿到一个 <b>root shell</b> —— 不需要 su、不需要 OTG、不需要刷机。
 *
 * <p><b>协议</b>（ADB smart-socket，全部 ASCII）：
 * <pre>
 *   请求: 4 位十六进制长度 + 服务名字符串
 *   响应: "OKAY"  (成功)
 *         "FAIL" + 4 位十六进制长度 + 错误信息
 * </pre>
 * 常用服务名：
 * <ul>
 *   <li>{@code host:version}      —— 探活，返回服务器版本(hex)</li>
 *   <li>{@code host:devices}      —— 列出设备</li>
 *   <li>{@code host:transport-any} —— 绑定到任意一台设备</li>
 *   <li>{@code shell:<cmd>}       —— 执行命令（需先 transport）</li>
 * </ul>
 *
 * <p>注意：本类只做只读探测和命令执行，不涉及任何写入操作。
 */
public final class AdbLocal {

    public static final String HOST = "127.0.0.1";
    public static final int PORT = 5037;

    private AdbLocal() {
    }

    // ------------------------------------------------------------------
    //  底层
    // ------------------------------------------------------------------

    private static void send(OutputStream os, String service) throws Exception {
        String s = String.format(Locale.US, "%04x", service.length()) + service;
        os.write(s.getBytes("US-ASCII"));
        os.flush();
    }

    /** 读 4 字节状态。返回 "OKAY" / "FAIL" / 其它 */
    private static String readStatus(InputStream is) throws Exception {
        byte[] b = new byte[4];
        int n = 0;
        while (n < 4) {
            int r = is.read(b, n, 4 - n);
            if (r < 0) {
                throw new Exception("连接被关闭(读状态时 EOF)");
            }
            n += r;
        }
        return new String(b, "US-ASCII");
    }

    private static String readHexPayload(InputStream is) throws Exception {
        byte[] h = new byte[4];
        int n = 0;
        while (n < 4) {
            int r = is.read(h, n, 4 - n);
            if (r < 0) {
                throw new Exception("连接被关闭(读长度时 EOF)");
            }
            n += r;
        }
        int len = Integer.parseInt(new String(h, "US-ASCII"), 16);
        byte[] buf = new byte[len];
        int got = 0;
        while (got < len) {
            int r = is.read(buf, got, len - got);
            if (r < 0) {
                break;
            }
            got += r;
        }
        return new String(buf, 0, got, "UTF-8");
    }

    private static Socket connect(int timeoutMs) throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(HOST, PORT), timeoutMs);
        s.setSoTimeout(timeoutMs);
        return s;
    }

    // ------------------------------------------------------------------
    //  探测
    // ------------------------------------------------------------------

    /**
     * 探测 127.0.0.1:5037 到底是不是 ADB server，以及有没有可用设备。
     * 无论成功失败都不抛异常，全部结果写进返回值。
     */
    public static String probe() {
        StringBuilder sb = new StringBuilder();
        Socket s = null;
        try {
            sb.append("连接 ").append(HOST).append(':').append(PORT).append(" ... ");
            s = connect(4000);
            sb.append("TCP 已连上\n");
            InputStream is = s.getInputStream();
            OutputStream os = s.getOutputStream();

            // 1) host:version
            send(os, "host:version");
            String st = readStatus(is);
            sb.append("host:version -> ").append(st);
            if ("OKAY".equals(st)) {
                String v = readHexPayload(is);
                int ver = -1;
                try {
                    ver = Integer.parseInt(v, 16);
                } catch (Throwable ignored) {
                }
                sb.append("  版本=").append(v).append(" (0x").append(v).append(" = ").append(ver).append(")\n");
            } else if ("FAIL".equals(st)) {
                sb.append("  ").append(readHexPayload(is)).append('\n');
            } else {
                sb.append("  (不是 ADB 协议)\n");
                return sb.toString();
            }

            // 2) host:devices
            send(os, "host:devices");
            st = readStatus(is);
            sb.append("host:devices -> ").append(st);
            if ("OKAY".equals(st)) {
                String list = readHexPayload(is);
                sb.append('\n').append("  设备列表:\n");
                if (list.trim().isEmpty()) {
                    sb.append("    (空 —— server 起来了但没有连上任何设备)\n");
                } else {
                    String[] lines = list.split("\n");
                    for (int i = 0; i < lines.length; i++) {
                        if (!lines[i].trim().isEmpty()) {
                            sb.append("    ").append(lines[i].trim()).append('\n');
                        }
                    }
                }
            } else if ("FAIL".equals(st)) {
                sb.append("  ").append(readHexPayload(is)).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            sb.append("失败: ").append(t.getClass().getSimpleName())
                    .append(": ").append(t.getMessage());
            return sb.toString();
        } finally {
            closeQuietly(s);
        }
    }

    // ------------------------------------------------------------------
    //  shell
    // ------------------------------------------------------------------

    /**
     * 通过本机 adb server 执行一条 shell 命令。
     *
     * <p>流程：host:version 探活 → host:transport-any 绑定 → shell:cmd 执行。
     */
    public static String shell(String command, int timeoutMs) {
        StringBuilder sb = new StringBuilder();
        Socket s = null;
        try {
            s = connect(timeoutMs);
            InputStream is = s.getInputStream();
            OutputStream os = s.getOutputStream();

            send(os, "host:version");
            String st = readStatus(is);
            if (!"OKAY".equals(st)) {
                return "host:version 失败: " + st + (("FAIL".equals(st)) ? " " + readHexPayload(is) : "");
            }
            readHexPayload(is);

            send(os, "host:transport-any");
            st = readStatus(is);
            if (!"OKAY".equals(st)) {
                String msg = "FAIL".equals(st) ? readHexPayload(is) : "";
                return "host:transport-any 失败: " + st + " " + msg
                        + "\n(说明 server 在跑, 但没连上任何设备)";
            }

            send(os, "shell:" + command);
            st = readStatus(is);
            if (!"OKAY".equals(st)) {
                String msg = "FAIL".equals(st) ? readHexPayload(is) : "";
                return "shell 失败: " + st + " " + msg;
            }

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                int r;
                try {
                    r = is.read(buf);
                } catch (java.net.SocketTimeoutException te) {
                    break;
                }
                if (r < 0) {
                    break;
                }
                bos.write(buf, 0, r);
            }
            sb.append(new String(bos.toByteArray(), "UTF-8"));
            return sb.toString();
        } catch (Throwable t) {
            return "执行失败: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            closeQuietly(s);
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
