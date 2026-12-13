package com.zipfind.lite;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ZipFind Lite：只做一件事 —— 在压缩包内部找文件名，点结果直接跳到 MT 管理器定位那个压缩包。
 */
public class SearchActivity extends Activity
        implements AdapterView.OnItemClickListener, AdapterView.OnItemLongClickListener {

    private static final int MAX_HITS = 3000;

    private final List<Item> hits = Collections.synchronizedList(new ArrayList<Item>());
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService walkPool = Executors.newSingleThreadExecutor();
    private final ExecutorService scanPool = Executors.newFixedThreadPool(3);
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final AtomicInteger pending = new AtomicInteger();
    private final Object scanDone = new Object();

    private volatile boolean running = false;
    private volatile boolean cancel = false;
    private volatile int scanned = 0;
    private volatile int skipped = 0;
    private int searchGen = 0;
    private long searchStart = 0;

    private SharedPreferences prefs;
    private String scope = "/storage/emulated/0";
    private boolean suffixExact = true;
    private boolean mtRestart = true;
    private boolean mtSelect = true;

    private FrameLayout root;
    private ListView list;
    private EditText kwEdit;
    private Button searchBtn;
    private TextView scopeText, statusText, overlayBtn;
    private HitAdapter adapter;

    private String mtPkgCache = null;
    private boolean mtChecked = false;
    private String lastMtFolder = null;

    // ------------------------------------------------------------------ 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("zipfindlite", MODE_PRIVATE);
        scope = prefs.getString("scope", "/storage/emulated/0");
        suffixExact = prefs.getBoolean("suffixExact", true);
        mtRestart = prefs.getBoolean("mtRestart", true);
        mtSelect = prefs.getBoolean("mtSelect", true);

        if (Build.VERSION.SDK_INT >= 24) {
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        }
        try {
            getWindow().setStatusBarColor(0xFF1565C0);
        } catch (Throwable ignored) {
        }

        buildUi();
        ensurePermission();
    }

    @Override
    protected void onDestroy() {
        cancel = true;
        searchGen++;
        ioPool.shutdownNow();
        walkPool.shutdownNow();
        scanPool.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 界面

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private static int color(int c) {
        return c;
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFFFFFFFF);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setBackgroundColor(0xFFFFFFFF);
        list.setClipToPadding(false);
        list.setOnItemClickListener(this);
        list.setOnItemLongClickListener(this);
        root.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 悬浮搜索卡片
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFFDCE3EC);
        card.setBackground(bg);
        card.setElevation(dp(8));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout row1 = new LinearLayout(this);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        kwEdit = new EditText(this);
        kwEdit.setSingleLine(true);
        kwEdit.setTextSize(16);
        kwEdit.setTextColor(0xFF1A1A1A);
        kwEdit.setHintTextColor(0xFF9AA3AE);
        kwEdit.setHint("搜压缩包里的文件名，如 .ko");
        kwEdit.setBackgroundColor(0x00000000);
        kwEdit.setPadding(dp(2), 0, dp(6), 0);
        kwEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        kwEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        kwEdit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                startSearch();
                return true;
            }
        });
        row1.addView(kwEdit, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchBtn = new Button(this);
        searchBtn.setText("搜索");
        searchBtn.setTextSize(13);
        searchBtn.setMinWidth(0);
        searchBtn.setMinimumWidth(0);
        searchBtn.setPadding(dp(14), 0, dp(14), 0);
        searchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSearch();
            }
        });
        row1.addView(searchBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        card.addView(row1);

        scopeText = new TextView(this);
        scopeText.setTextSize(11);
        scopeText.setTextColor(0xFF7A8593);
        scopeText.setPadding(dp(2), dp(4), 0, 0);
        scopeText.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scopeDialog();
            }
        });
        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        row2.addView(scopeText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        overlayBtn = new TextView(this);
        overlayBtn.setTextSize(11);
        overlayBtn.setTextColor(0xFF1565C0);
        overlayBtn.setTypeface(Typeface.DEFAULT_BOLD);
        overlayBtn.setPadding(dp(8), dp(4), dp(2), 0);
        overlayBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleOverlay();
            }
        });
        row2.addView(overlayBtn);
        card.addView(row2);

        statusText = new TextView(this);
        statusText.setTextSize(11);
        statusText.setTextColor(0xFF1565C0);
        statusText.setPadding(dp(2), dp(2), 0, 0);
        card.addView(statusText);

        int top = statusBarHeight() + dp(8);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.TOP;
        clp.leftMargin = dp(10);
        clp.rightMargin = dp(10);
        clp.topMargin = top;
        root.addView(card, clp);

        // 列表让开卡片
        final int topF = top;
        card.post(new Runnable() {
            @Override
            public void run() {
                list.setPadding(dp(4), topF + card.getHeight() + dp(10), dp(4), dp(16));
            }
        });

        adapter = new HitAdapter();
        list.setAdapter(adapter);
        setContentView(root);
        refreshChrome();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshOverlayLabel();
    }

    private void refreshOverlayLabel() {
        if (overlayBtn == null) return;
        overlayBtn.setText(SearchService.ALIVE ? "悬浮框：开" : "悬浮框：关");
    }

    private void toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            toast("先给“显示在其他应用上层”权限");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable ignored) {
            }
            return;
        }
        if (SearchService.ALIVE) {
            startService(new Intent(this, SearchService.class).setAction("hide"));
            toast("已关闭悬浮搜索框");
        } else {
            startService(new Intent(this, SearchService.class));
            toast("悬浮搜索框已开启，按住 ⠿ 可拖动");
        }
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshOverlayLabel();
            }
        }, 400);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) return getResources().getDimensionPixelSize(id);
        return dp(24);
    }

    private void refreshChrome() {
        scopeText.setText("范围：" + scope + "（点这里改）");
        if (!running && statusText.getText().length() == 0) {
            statusText.setText("只搜压缩包内部，不进包浏览");
        }
    }

    private void setStatus(final String s) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            statusText.setText(s);
        } else {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    statusText.setText(s);
                }
            });
        }
    }

    private void toast(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                android.widget.Toast.makeText(SearchActivity.this, s,
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void scopeDialog() {
        final EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(scope);
        e.setTextSize(14);
        new AlertDialog.Builder(this)
                .setTitle("搜索起点目录")
                .setView(e)
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String p = e.getText().toString().trim();
                        if (p.length() == 0) return;
                        if (p.endsWith("/") && p.length() > 1) p = p.substring(0, p.length() - 1);
                        scope = p;
                        prefs.edit().putString("scope", scope).apply();
                        refreshChrome();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ------------------------------------------------------------------ 权限

    private void ensurePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) return;
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Throwable ignored) {
                }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE}, 11);
            }
        }
    }

    // ------------------------------------------------------------------ 搜索

    private void startSearch() {
        if (running) {
            stopSearch();
            return;
        }
        final String kw = kwEdit.getText().toString().trim();
        if (kw.length() == 0) {
            toast("先输入关键字，比如 .ko");
            return;
        }
        final int gen = ++searchGen;
        hits.clear();
        adapter.notifyDataSetChanged();
        running = true;
        cancel = false;
        scanned = 0;
        skipped = 0;
        pending.set(0);
        searchStart = System.currentTimeMillis();
        searchBtn.setText("停止");
        setStatus("搜索中…");
        final File base = new File(scope);
        walkPool.submit(new Runnable() {
            @Override
            public void run() {
                walk(base, kw, gen);
            }
        });
    }

    private void stopSearch() {
        cancel = true;
        searchGen++;
        running = false;
        searchBtn.setText("搜索");
        setStatus("已停止 · 扫描 " + scanned + " 个包 · 命中 " + hits.size() + " 条");
        adapter.notifyDataSetChanged();
    }

    private void walk(File base, String kw, int gen) {
        ArrayDeque<File> stack = new ArrayDeque<File>();
        if (base.isDirectory()) {
            stack.push(base);
        } else if (Util.isArchiveName(base.getName())) {
            submitScan(base.getAbsolutePath(), kw, gen);
        }
        while (!stack.isEmpty() && !cancel && gen == searchGen) {
            File d = stack.pop();
            File[] kids = d.listFiles();
            if (kids == null) {
                // 无权限的目录（Android/data 之类）走 root
                if (!RootShell.get().isAvailable()) continue;
                List<Item> r = RootShell.get().list(d.getAbsolutePath());
                for (Item it : r) {
                    if (cancel || gen != searchGen) break;
                    if (it.dir) {
                        stack.push(new File(it.path));
                    } else if (it.kind == Item.KIND_ARCHIVE) {
                        submitScan(it.path, kw, gen);
                    }
                }
                postStatus(gen);
                continue;
            }
            for (File f : kids) {
                if (cancel || gen != searchGen) break;
                if (f.isDirectory()) {
                    stack.push(f);
                } else if (Util.isArchiveName(f.getName())) {
                    submitScan(f.getAbsolutePath(), kw, gen);
                }
            }
            postStatus(gen);
        }
        while (pending.get() > 0 && !cancel && gen == searchGen) {
            synchronized (scanDone) {
                try {
                    scanDone.wait(300);
                } catch (InterruptedException ignored) {
                }
            }
        }
        final int g = gen;
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (g != searchGen) return;
                finishSearch();
            }
        });
    }

    private void finishSearch() {
        running = false;
        searchBtn.setText("搜索");
        long ms = System.currentTimeMillis() - searchStart;
        String base = "扫描 " + scanned + " 个包 · 命中 " + hits.size() + " 条 · "
                + (ms / 1000) + "s";
        if (skipped > 0) base += " · 跳过 " + skipped + " 个（打不开/加密）";
        setStatus(base);
        adapter.notifyDataSetChanged();
        if (hits.size() == 0) toast("没找到，换个关键字试试");
    }

    private void submitScan(final String arc, final String kw, final int gen) {
        if (pending.get() > 32) return;
        pending.incrementAndGet();
        scanPool.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    scanArchive(arc, kw, gen);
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
    }

    private void scanArchive(String arc, String kw, int gen) {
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
            if (cancel || gen != searchGen) return;
            if (e.dir) continue;
            String base = e.path;
            int i = base.lastIndexOf('/');
            if (i >= 0) base = base.substring(i + 1);
            boolean ok = nameMatch(base, kw)
                    || (kw.indexOf('/') >= 0 && Util.matchPattern(e.path, kw));
            if (!ok) continue;
            Item it = new Item();
            it.name = base;
            it.path = e.path;
            it.container = arc;
            it.size = e.size;
            it.time = e.time;
            it.desc = i >= 0 ? e.path.substring(0, i) : "";
            addHit(it, gen);
        }
        postStatus(gen);
    }

    private void addHit(Item it, int gen) {
        if (gen != searchGen) return;
        synchronized (hits) {
            if (hits.size() >= MAX_HITS) return;
            hits.add(it);
        }
    }

    private void postStatus(final int gen) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (gen != searchGen || !running) return;
                statusText.setText("搜索中… 扫描 " + scanned + " 个包 · 命中 " + hits.size() + " 条");
                adapter.notifyDataSetChanged();
            }
        });
    }

    private boolean nameMatch(String name, String kw) {
        if (suffixExact && kw.length() > 1 && kw.charAt(0) == '.'
                && kw.indexOf('*') < 0 && kw.indexOf('?') < 0) {
            return name.toLowerCase(Locale.ROOT).endsWith(kw.toLowerCase(Locale.ROOT));
        }
        return Util.matchPattern(name, kw);
    }

    private File readable(File f) throws Exception {
        if (f.canRead()) return f;
        if (!RootShell.get().isAvailable()) throw new Exception("无权限且无 root");
        File dir = new File(getCacheDir(), "rootcopy");
        if (!dir.exists()) dir.mkdirs();
        String key = Integer.toHexString(f.getAbsolutePath().hashCode());
        File dst = new File(dir, key + "_" + f.getName());
        if (dst.exists() && dst.length() == f.length()) return dst;
        return RootShell.get().copyOut(f.getAbsolutePath(), dst);
    }

    // ------------------------------------------------------------------ 点击 / 长按

    @Override
    public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
        Item it = hits.get(position);
        jumpToArchiveInMt(it.container, null);
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
        final Item it = hits.get(position);
        final String[] items = {"用 MT 打开压缩包本身", "复制压缩包路径", "复制包内路径"};
        new AlertDialog.Builder(this)
                .setTitle(it.name)
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) {
                            jumpToMt(new File(it.container), 0, "已在 MT 打开压缩包", null);
                        } else if (which == 1) {
                            copy(it.container);
                        } else {
                            copy(it.container + "!/" + it.path);
                        }
                    }
                })
                .show();
        return true;
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", s));
        toast("已复制：" + s);
    }

    // ------------------------------------------------------------------ MT 跳转

    private String mtPackage() {
        if (mtChecked) return mtPkgCache;
        mtChecked = true;
        String[] pkgs = {"bin.mt.plus", "bin.mt.plus.canary"};
        for (String p : pkgs) {
            try {
                getPackageManager().getPackageInfo(p, 0);
                mtPkgCache = p;
                return p;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** MT 自己的定位格式：resource/folder + 文件路径，会让该文件在列表里被选中 */
    private boolean launchMtSelect(File f) {
        String pkg = mtPackage();
        if (pkg == null) return false;
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.fromFile(f), "resource/folder");
        i.setPackage(pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean launchMt(File f, boolean dir) {
        String pkg = mtPackage();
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
                startActivity(i);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** mode 0=文件 1=目录 2=定位选中 */
    private void jumpToMt(final File f, final int mode, final String okTip, final Runnable fallback) {
        if (mtPackage() == null) {
            if (fallback != null) fallback.run();
            else toast("没检测到 MT 管理器");
            return;
        }
        final String abs = f.getAbsolutePath();
        final String folder = mode == 1 ? abs : Util.parentOf(abs);
        final boolean repeat = folder != null && folder.equals(lastMtFolder);
        lastMtFolder = folder == null ? abs : folder;
        setStatus("正在跳转 MT…");
        ioPool.submit(new Runnable() {
            @Override
            public void run() {
                if (mtRestart && repeat) restartMtIfRunning();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        boolean ok = mode == 2 ? launchMtSelect(f) : launchMt(f, mode == 1);
                        if (!ok && mode == 2) {
                            File dir = f.isDirectory() ? f : new File(folder == null ? abs : folder);
                            ok = dir.isDirectory() && launchMt(dir, true);
                        }
                        if (ok) {
                            if (okTip != null) toast(okTip);
                            setStatus("已跳转 MT：" + abs);
                        } else if (fallback != null) {
                            fallback.run();
                        } else {
                            toast("MT 打不开：" + f.getName());
                        }
                    }
                });
            }
        });
    }

    private void restartMtIfRunning() {
        String pkg = mtPackage();
        if (pkg == null) return;
        if (!RootShell.get().isAvailable()) return;
        RootShell.get().run("am force-stop " + pkg + " >/dev/null 2>&1 &", 3000);
        try {
            Thread.sleep(200);
        } catch (InterruptedException ignored) {
        }
    }

    /** 点结果：跳到装着这个文件的压缩包（选中/或只开目录），不打开压缩包内容 */
    private void jumpToArchiveInMt(final String arc, final Runnable fallback) {
        final File f = new File(arc);
        final String parent = Util.parentOf(arc);
        final File dir = parent == null ? null : new File(parent);
        if (!f.exists()) {
            if (fallback != null) fallback.run();
            return;
        }
        if (mtSelect) {
            jumpToMt(f, 2, "已定位到 MT：" + f.getName(), new Runnable() {
                @Override
                public void run() {
                    if (dir != null && dir.isDirectory()) {
                        jumpToMt(dir, 1, "已打开 MT：" + dir.getAbsolutePath(), null);
                    } else if (fallback != null) {
                        fallback.run();
                    }
                }
            });
        } else if (dir != null && dir.isDirectory()) {
            jumpToMt(dir, 1, "已打开 MT：" + dir.getAbsolutePath() + "（压缩包 " + f.getName() + "）", fallback);
        } else if (fallback != null) {
            fallback.run();
        }
    }

    // ------------------------------------------------------------------ 适配器

    private class HitAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return hits.size();
        }

        @Override
        public Object getItem(int position) {
            return hits.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout box;
            TextView name, sub;
            if (convertView == null) {
                box = new LinearLayout(SearchActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(10), dp(9), dp(10), dp(9));

                name = new TextView(SearchActivity.this);
                name.setTextSize(15);
                name.setTextColor(0xFF1A1A1A);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                box.addView(name);

                sub = new TextView(SearchActivity.this);
                sub.setTextSize(11);
                sub.setTextColor(0xFF7A8593);
                sub.setPadding(0, dp(3), 0, 0);
                box.addView(sub);

                box.setTag(new TextView[]{name, sub});
            } else {
                box = (LinearLayout) convertView;
                TextView[] t = (TextView[]) box.getTag();
                name = t[0];
                sub = t[1];
            }
            Item it = hits.get(position);
            name.setText(it.name);
            String p = it.container;
            if (it.desc != null && it.desc.length() > 0) p = p + "!/" + it.desc;
            else p = p + "!/";
            sub.setText(p + "  ·  " + Util.human(it.size));
            return box;
        }
    }
}
