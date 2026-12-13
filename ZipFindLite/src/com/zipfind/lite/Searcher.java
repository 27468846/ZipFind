package com.zipfind.lite;

import android.content.Context;

import java.io.File;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 只搜压缩包内部的搜索引擎（Activity 和悬浮窗共用）。
 * 回调都在后台线程，调用方自己 post 到主线程。
 */
public class Searcher {

    public interface Listener {
        void onHit(Item it);

        void onStatus(int scanned, int hits);

        void onDone(int scanned, int hits, int skipped, long ms);
    }

    private static final int MAX_HITS = 3000;
    /** 纯垃圾/缓存目录，扫了也没意义，跳过能省不少时间 */
    private static final String[] SKIP = {"/.thumbnails", "/LOST.DIR", "/$RECYCLE.BIN",
            "/.trash", "/.Trash", "/Android/data/com.google.android", "/MIUI/debug_log"};

    private final Context ctx;
    private final String scope;
    private final String kw;
    private final String kwLower;
    private final boolean suffixExact;
    private final Listener listener;

    private final ExecutorService walkPool = Executors.newSingleThreadExecutor();
    private final ExecutorService scanPool = Executors.newFixedThreadPool(3);
    private final AtomicInteger pending = new AtomicInteger();
    private final Object scanDone = new Object();

    private volatile boolean cancel = false;
    /** 命中数量到上限，提前收工（不是用户点停止） */
    private volatile boolean capped = false;
    private volatile int scanned = 0;
    private volatile int skipped = 0;
    private volatile int hitCount = 0;
    private long startAt = 0;

    public Searcher(Context ctx, String scope, String kw, boolean suffixExact, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.scope = scope;
        this.kw = kw;
        this.kwLower = kw.toLowerCase(Locale.ROOT);
        this.suffixExact = suffixExact;
        this.listener = l;
    }

    public void start() {
        startAt = System.currentTimeMillis();
        walkPool.submit(new Runnable() {
            @Override
            public void run() {
                walk(new File(scope));
            }
        });
    }

    public void cancel() {
        cancel = true;
        walkPool.shutdownNow();
        scanPool.shutdownNow();
        synchronized (scanDone) {
            scanDone.notifyAll();
        }
    }

    public int scannedCount() {
        return scanned;
    }

    public int hitCount() {
        return hitCount;
    }

    private void walk(File base) {
        ArrayDeque<File> stack = new ArrayDeque<File>();
        if (base.isDirectory()) {
            stack.push(base);
        } else if (Util.isArchiveName(base.getName())) {
            submitScan(base.getAbsolutePath());
        }
        while (!stack.isEmpty() && !cancel && !capped) {
            File d = stack.pop();
            File[] kids = d.listFiles();
            if (kids == null) {
                if (!RootShell.get().isAvailable()) continue;
                List<Item> r = RootShell.get().list(d.getAbsolutePath());
                for (Item it : r) {
                    if (cancel || capped) break;
                    if (it.dir) {
                        if (!skipDir(it.path)) stack.push(new File(it.path));
                    } else if (it.kind == Item.KIND_ARCHIVE) {
                        submitScan(it.path);
                    }
                }
                postStatus();
                continue;
            }
            for (File f : kids) {
                if (cancel || capped) break;
                if (f.isDirectory()) {
                    if (!skipDir(f.getAbsolutePath())) stack.push(f);
                } else if (Util.isArchiveName(f.getName())) {
                    submitScan(f.getAbsolutePath());
                }
            }
            postStatus();
        }
        while (pending.get() > 0 && !cancel && !capped) {
            synchronized (scanDone) {
                try {
                    scanDone.wait(300);
                } catch (InterruptedException ignored) {
                }
            }
        }
        if (!cancel) {
            listener.onDone(scanned, hitCount, skipped, System.currentTimeMillis() - startAt);
        }
        // 用完就收，避免每次搜索都留下几条常驻线程
        walkPool.shutdown();
        scanPool.shutdown();
    }

    private void submitScan(final String arc) {
        if (pending.get() > 32) return;
        pending.incrementAndGet();
        try {
            scanPool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        scanArchive(arc);
                    } catch (Throwable ignored) {
                    } finally {
                        if (pending.decrementAndGet() == 0) {
                            synchronized (scanDone) {
                                scanDone.notifyAll();
                            }
                        }
                    }
                }
            });
        } catch (Throwable t) {
            pending.decrementAndGet();
        }
    }

    private void scanArchive(String arc) {
        File f;
        try {
            f = readable(new File(arc));
        } catch (Throwable t) {
            skipped++;
            return;
        }
        ArchiveReader r;
        try {
            r = ArchiveReader.open(f, arc);
        } catch (Throwable t) {
            skipped++;
            return;
        }
        scanned++;
        for (ArchiveReader.Ent e : r.entries) {
            if (cancel) return;
            if (e.dir) continue;
            String base = e.path;
            int i = base.lastIndexOf('/');
            if (i >= 0) base = base.substring(i + 1);
            boolean ok = nameMatch(base)
                    || (kw.indexOf('/') >= 0 && Util.matchPattern(e.path, kw));
            if (!ok) continue;
            Item it = new Item();
            it.name = base;
            it.path = e.path;
            it.container = arc;
            it.size = e.size;
            it.time = e.time;
            it.desc = i >= 0 ? e.path.substring(0, i) : "";
            if (hitCount >= MAX_HITS) {
                capped = true;
                return;
            }
            hitCount++;
            listener.onHit(it);
        }
        postStatus();
    }

    private void postStatus() {
        listener.onStatus(scanned, hitCount);
    }

    private boolean nameMatch(String name) {
        if (suffixExact && kw.length() > 1 && kw.charAt(0) == '.'
                && kw.indexOf('*') < 0 && kw.indexOf('?') < 0) {
            return name.toLowerCase(Locale.ROOT).endsWith(kwLower);
        }
        return Util.matchPattern(name, kw);
    }

    private static boolean skipDir(String path) {
        for (String s : SKIP) {
            if (path.endsWith(s)) return true;
        }
        return false;
    }

    private File readable(File f) throws Exception {
        if (f.canRead()) return f;
        if (!RootShell.get().isAvailable()) throw new Exception("无权限且无 root");
        File dir = new File(ctx.getCacheDir(), "rootcopy");
        if (!dir.exists()) dir.mkdirs();
        String key = Integer.toHexString(f.getAbsolutePath().hashCode());
        File dst = new File(dir, key + "_" + f.getName());
        if (dst.exists() && dst.length() == f.length()) return dst;
        return RootShell.get().copyOut(f.getAbsolutePath(), dst);
    }
}
