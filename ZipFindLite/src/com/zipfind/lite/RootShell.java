package com.zipfind.lite;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 常驼 root shell：启动一次 su，之后把命令写进它的标准输入。
 * （不使用 su -c 形式，避免部分管理器不支持）
 */
public final class RootShell {

    private static RootShell inst;

    public static synchronized RootShell get() {
        if (inst == null) inst = new RootShell();
        return inst;
    }

    private static final String EOF = "\u0000__ZF_EOF__";

    private Process proc;
    private BufferedWriter out;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<String>();
    private volatile boolean dead = false;
    private int seq = 0;
    private Boolean avail;

    private RootShell() {
    }

    public synchronized boolean isAvailable() {
        if (avail == null) {
            avail = Boolean.valueOf(start());
        }
        return avail.booleanValue();
    }

    private boolean start() {
        try {
            proc = new ProcessBuilder("su").redirectErrorStream(true).start();
            out = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), "UTF-8"));
            final BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String line;
                        while ((line = br.readLine()) != null) queue.offer(line);
                    } catch (Throwable ignored) {
                    } finally {
                        dead = true;
                        queue.offer(EOF);
                    }
                }
            }, "su-reader");
            t.setDaemon(true);
            t.start();
            String id = execRaw("id -u", 10000);
            if (id != null && id.trim().replace("\n", "").startsWith("0")) return true;
            dead = true;
            return false;
        } catch (Throwable t) {
            dead = true;
            return false;
        }
    }

    public synchronized String run(String cmd, int timeoutMs) {
        if (dead) return null;
        if (!isAvailable()) return null;
        return execRaw(cmd, timeoutMs);
    }

    private String execRaw(String cmd, int timeoutMs) {
        int id;
        synchronized (this) {
            id = ++seq;
        }
        final String token = "__ZFDONE_" + id + "__";
        try {
            out.write(cmd);
            out.write("\n");
            out.write("echo " + token + ":$?\n");
            out.flush();
        } catch (Throwable t) {
            dead = true;
            return null;
        }
        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) return sb.length() == 0 ? null : sb.toString();
            String line;
            try {
                line = queue.poll(remain, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return null;
            }
            if (line == null) return sb.length() == 0 ? null : sb.toString();
            if (line.equals(EOF)) {
                dead = true;
                return sb.length() == 0 ? null : sb.toString();
            }
            if (line.startsWith(token)) return sb.toString();
            sb.append(line).append('\n');
            if (sb.length() > 24 * 1024 * 1024) return sb.toString();
        }
    }

    /** 用 root 列目录，返回直接子项 */
    public List<Item> list(String dir) {
        List<Item> res = new ArrayList<Item>();
        String cmd = "find " + Util.q(dir) + " -mindepth 1 -maxdepth 1 -exec sh -c '"
                + "for f in \"$@\"; do "
                + "if [ -d \"$f\" ]; then k=d; else k=f; fi; "
                + "s=$(stat -c %s \"$f\" 2>/dev/null || echo 0); "
                + "t=$(stat -c %Y \"$f\" 2>/dev/null || echo 0); "
                + "printf \"%s|%s|%s|%s\\n\" \"$k\" \"$s\" \"$t\" \"$f\"; "
                + "done' sh {} + 2>/dev/null";
        String text = run(cmd, 60000);
        if (text == null) return res;
        String[] lines = text.split("\n");
        for (String line : lines) {
            if (line.length() < 6) continue;
            int p1 = line.indexOf('|');
            if (p1 < 0) continue;
            int p2 = line.indexOf('|', p1 + 1);
            if (p2 < 0) continue;
            int p3 = line.indexOf('|', p2 + 1);
            if (p3 < 0) continue;
            String kind = line.substring(0, p1);
            long size = Util.parseLong(line.substring(p1 + 1, p2));
            long time = Util.parseLong(line.substring(p2 + 1, p3)) * 1000L;
            String path = line.substring(p3 + 1);
            if (path.length() == 0 || path.equals(dir)) continue;
            String name = Util.baseName(path);
            if (name.length() == 0) continue;
            Item it;
            if (kind.equals("d")) {
                it = Item.dir(name, path, time);
            } else {
                it = Item.file(name, path, size, time);
            }
            it.rootOnly = true;
            res.add(it);
        }
        return res;
    }

    public boolean del(String path) {
        String r = run("rm -rf -- " + Util.q(path) + " && echo OK", 30000);
        return r != null && r.contains("OK");
    }

    public boolean move(String from, String to) {
        String r = run("mv -f -- " + Util.q(from) + " " + Util.q(to) + " && echo OK", 30000);
        return r != null && r.contains("OK");
    }

    public boolean mkdirs(String path) {
        String r = run("mkdir -p -- " + Util.q(path) + " && echo OK", 30000);
        return r != null && r.contains("OK");
    }

    /** 把 root 才能读的文件复制到可读位置，返回副本 */
    public File copyOut(String src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        if (dst.exists()) dst.delete();
        String r = run("cp -f -- " + Util.q(src) + " " + Util.q(dst.getAbsolutePath()) + " && echo OK", 20 * 60 * 1000);
        if (r == null || !r.contains("OK") || !dst.exists()) {
            throw new Exception("没有权限读取（root 复制失败）：" + Util.baseName(src));
        }
        return dst;
    }

    /** root 侧递归列出全部路径（文件与目录），用于受限目录内搜索 */
    public List<String> findAll(String dir, int limit) {
        List<String> res = new ArrayList<String>();
        String cmd = "find " + Util.q(dir) + " -mindepth 1 -exec sh -c 'for f in \"$@\"; do echo \"$f\"; done' sh {} + 2>/dev/null";
        String text = run(cmd, 120000);
        if (text == null) return res;
        for (String line : text.split("\n")) {
            if (line.length() == 0) continue;
            res.add(line);
            if (res.size() >= limit) break;
        }
        return res;
    }
}
