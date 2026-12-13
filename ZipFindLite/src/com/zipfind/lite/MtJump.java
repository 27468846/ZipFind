package com.zipfind.lite;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 把“跳到 MT 管理器定位压缩包”这件事集中在一处，Activity 和悬浮窗共用。
 * mode: 0=用 MT 打开文件本身  1=打开目录  2=定位（把该文件在列表里选中）
 */
public final class MtJump {

    public interface Cb {
        void status(String s);

        void toast(String s);
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile String pkgCache = null;
    private static volatile boolean pkgChecked = false;
    private static volatile String lastFolder = null;

    private MtJump() {
    }

    public static boolean hasMt(Context c) {
        return pkg(c) != null;
    }

    private static String pkg(Context c) {
        if (pkgChecked) return pkgCache;
        pkgChecked = true;
        String[] pkgs = {"bin.mt.plus", "bin.mt.plus.canary"};
        for (String p : pkgs) {
            try {
                c.getPackageManager().getPackageInfo(p, 0);
                pkgCache = p;
                return p;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 点包内命中项：定位到装着它的压缩包（选中该压缩包，或退回只打开所在目录） */
    public static void locateArchive(final Context ctx, final String arc, final Cb cb) {
        final File f = new File(arc);
        if (!f.exists()) {
            if (cb != null) cb.toast("压缩包不见了：" + arc);
            return;
        }
        SharedPreferences p = ctx.getSharedPreferences("zipfindlite", Context.MODE_PRIVATE);
        boolean select = p.getBoolean("mtSelect", true);
        final String parent = Util.parentOf(arc);
        final File dir = parent == null ? null : new File(parent);
        if (select) {
            go(ctx, f, 2, "已定位到 MT：" + f.getName(), new Runnable() {
                @Override
                public void run() {
                    if (dir != null && dir.isDirectory()) {
                        go(ctx, dir, 1, "已打开 MT：" + dir.getAbsolutePath(), null, cb);
                    }
                }
            }, cb);
        } else if (dir != null && dir.isDirectory()) {
            go(ctx, dir, 1, "已打开 MT：" + dir.getAbsolutePath() + "（压缩包 " + f.getName() + "）", null, cb);
        }
    }

    /** 用 MT 打开压缩包本身（进包浏览） */
    public static void openArchive(Context ctx, String arc, Cb cb) {
        go(ctx, new File(arc), 0, "已在 MT 打开压缩包", null, cb);
    }

    public static void go(final Context ctx, final File f, final int mode,
                          final String okTip, final Runnable fallback, final Cb cb) {
        if (pkg(ctx) == null) {
            if (cb != null) cb.toast("没检测到 MT 管理器");
            if (fallback != null) UI.post(fallback);
            return;
        }
        final String abs = f.getAbsolutePath();
        final String folder = mode == 1 ? abs : Util.parentOf(abs);
        final boolean repeat = folder != null && folder.equals(lastFolder);
        lastFolder = folder == null ? abs : folder;
        if (cb != null) cb.status("正在跳转 MT…");
        IO.submit(new Runnable() {
            @Override
            public void run() {
                SharedPreferences p = ctx.getSharedPreferences("zipfindlite", Context.MODE_PRIVATE);
                boolean restart = p.getBoolean("mtRestart", true);
                if (restart && repeat) restartMt(ctx);
                UI.post(new Runnable() {
                    @Override
                    public void run() {
                        boolean ok = mode == 2 ? launchSelect(ctx, f) : launch(ctx, f, mode == 1);
                        if (!ok && mode == 2) {
                            File dir = f.isDirectory() ? f : new File(folder == null ? abs : folder);
                            ok = dir.isDirectory() && launch(ctx, dir, true);
                        }
                        if (ok) {
                            if (cb != null) {
                                if (okTip != null) cb.toast(okTip);
                                cb.status("已跳转 MT：" + abs);
                            }
                        } else if (fallback != null) {
                            fallback.run();
                        } else if (cb != null) {
                            cb.toast("MT 打不开：" + f.getName());
                        }
                    }
                });
            }
        });
    }

    private static void restartMt(Context ctx) {
        String pkg = pkg(ctx);
        if (pkg == null) return;
        if (!RootShell.get().isAvailable()) return;
        RootShell.get().run("am force-stop " + pkg + " >/dev/null 2>&1 &", 3000);
        try {
            Thread.sleep(200);
        } catch (InterruptedException ignored) {
        }
    }

    private static boolean launchSelect(Context c, File f) {
        String pkg = pkg(c);
        if (pkg == null) return false;
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(f), "resource/folder");
        i.setPackage(pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            c.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean launch(Context c, File f, boolean dir) {
        String pkg = pkg(c);
        if (pkg == null) return false;
        String[] types = dir
                ? new String[]{"resource/folder", "*/*"}
                : new String[]{"*/*", "application/octet-stream"};
        for (String type : types) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.fromFile(f), type);
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                c.startActivity(i);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }
}
