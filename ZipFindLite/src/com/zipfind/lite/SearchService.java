package com.zipfind.lite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 系统级悬浮搜索框：在别的 App 上面浮着，输入关键字 → 列出压缩包里的命中文件，
 * 点一下直接跳到 MT 管理器定位那个压缩包。
 */
public class SearchService extends Service {

    public static volatile boolean ALIVE = false;

    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private View win;
    private LinearLayout container;
    private EditText kwEdit;
    private Button searchBtn;
    private TextView statusText;
    private ListView list;
    private View handle;
    private View grab;
    private View rzRight, rzBottom, rzCorner;
    private FrameLayout.LayoutParams containerLp;
    private int extW, extH;

    private boolean expanded = false;
    private final List<Item> hits = java.util.Collections.synchronizedList(new ArrayList<Item>());
    private long lastRefreshAt = 0;
    private boolean refreshScheduled = false;
    private HitAdapter adapter;
    private Searcher searcher;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String scope = "/storage/emulated/0";
    private boolean suffixExact = true;

    private int screenW, screenH;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ALIVE = true;
        SharedPreferences p = getSharedPreferences("zipfindlite", MODE_PRIVATE);
        scope = p.getString("scope", "/storage/emulated/0");
        suffixExact = p.getBoolean("suffixExact", true);
        startForegroundSafe();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;
        buildView();
        try {
            wm.addView(win, lp);
        } catch (Throwable t) {
            toast("悬浮窗添加失败，检查“显示在其他应用上层”权限");
            stopSelf();
        }
    }

    /** 前台服务：不然 App 一切到后台，悬浮框就容易被系统回收 */
    private void startForegroundSafe() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                NotificationChannel ch = new NotificationChannel("overlay",
                        "悬浮搜索框", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "overlay")
                    : new Notification.Builder(this);
            Intent open = new Intent(this, SearchActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int piFlag = Build.VERSION.SDK_INT >= 23
                    ? android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    : android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            android.app.PendingIntent pi =
                    android.app.PendingIntent.getActivity(this, 0, open, piFlag);
            b.setContentTitle("ZipFind Lite 悬浮搜索框在运行")
                    .setContentText("点这里回到 App，可关闭悬浮框")
                    .setSmallIcon(android.R.drawable.ic_menu_search)
                    .setContentIntent(pi)
                    .setOngoing(true);
            startForeground(1001, b.build());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "hide".equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        ALIVE = false;
        if (searcher != null) searcher.cancel();
        try {
            if (win != null && win.getParent() != null) wm.removeView(win);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(SearchService.this, s, Toast.LENGTH_SHORT).show();
            }
        });
    }

    // ------------------------------------------------------------------ 视图

    private void buildView() {
        container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2FFFFFF);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0xFFB9C6D6);
        container.setBackground(bg);
        container.setPadding(dp(6), dp(6), dp(6), dp(6));
        container.setElevation(dp(10));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);

        handle = new TextView(this);
        ((TextView) handle).setText("⠿");
        ((TextView) handle).setTextSize(16);
        ((TextView) handle).setTextColor(0xFF8A94A2);
        handle.setPadding(dp(4), 0, dp(6), 0);
        head.addView(handle, new LinearLayout.LayoutParams(dp(22), dp(36)));

        kwEdit = new EditText(this);
        kwEdit.setSingleLine(true);
        kwEdit.setTextSize(14);
        kwEdit.setTextColor(0xFF1A1A1A);
        kwEdit.setHintTextColor(0xFF9AA3AE);
        kwEdit.setHint("搜包内，如 .ko");
        kwEdit.setBackgroundColor(0x00000000);
        kwEdit.setPadding(dp(2), 0, dp(4), 0);
        kwEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        kwEdit.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        kwEdit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                startSearch();
                return true;
            }
        });
        kwEdit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!expanded) expand(true);
            }
        });
        head.addView(kwEdit, new LinearLayout.LayoutParams(0, dp(36), 1f));

        searchBtn = new Button(this);
        searchBtn.setText("搜");
        searchBtn.setTextSize(12);
        searchBtn.setMinWidth(0);
        searchBtn.setMinimumWidth(0);
        searchBtn.setPadding(dp(8), 0, dp(8), 0);
        searchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSearch();
            }
        });
        head.addView(searchBtn, new LinearLayout.LayoutParams(dp(42), dp(34)));

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(20);
        close.setTextColor(0xFF8A94A2);
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (expanded) collapse();
                else stopSelf();
            }
        });
        head.addView(close, new LinearLayout.LayoutParams(dp(28), dp(34)));

        container.addView(head);

        // 收起状态下盖一层透明抓取层：整条都能拖、都能点开，不用去戳那颗 ⠿
        grab = new View(this);
        grab.setBackgroundColor(0x00000000);

        statusText = new TextView(this);
        statusText.setTextSize(10);
        statusText.setTextColor(0xFF6C7A89);
        statusText.setPadding(dp(6), dp(2), dp(6), 0);
        statusText.setVisibility(View.GONE);
        container.addView(statusText);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setBackgroundColor(0x00FFFFFF);
        list.setVisibility(View.GONE);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Item it = hits.get(position);
                MtJump.locateArchive(SearchService.this, it.container, cb);
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                Item it = hits.get(position);
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", it.container));
                toast("已复制压缩包路径");
                return true;
            }
        });
        adapter = new HitAdapter();
        list.setAdapter(adapter);
        container.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout host = new FrameLayout(this);
        containerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        host.addView(container, containerLp);
        final FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        host.addView(grab, glp);
        // 抓取层高度对齐真实的条子高度，避免多出一大片看不见的触摸区
        container.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int orr, int ob) {
                if (expanded) return;
                int h = b - t;
                if (h > 0 && glp.height != h) {
                    glp.height = h;
                    grab.setLayoutParams(glp);
                }
            }
        });

        // 类似 Windows 的边框缩放：右边、下边、右下角
        rzRight = makeRzHandle();
        rzBottom = makeRzHandle();
        rzCorner = makeRzHandle();
        // 右下角画个小三角，提示这里能拉大小
        TextView tri = new TextView(this);
        tri.setText("◢");
        tri.setTextSize(13);
        tri.setTextColor(0x99A8B4C2);
        tri.setGravity(Gravity.BOTTOM | Gravity.RIGHT);
        ((FrameLayout) rzCorner).addView(tri, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(dp(16),
                ViewGroup.LayoutParams.MATCH_PARENT);
        rp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        host.addView(rzRight, rp);
        rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16));
        rp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        host.addView(rzBottom, rp);
        rp = new FrameLayout.LayoutParams(dp(34), dp(34));
        rp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
        host.addView(rzCorner, rp);

        rzRight.setOnTouchListener(new ResizeTouch(true, false));
        rzBottom.setOnTouchListener(new ResizeTouch(false, true));
        rzCorner.setOnTouchListener(new ResizeTouch(true, true));
        setHandlesVisible(false);

        win = host;
        lp = new WindowManager.LayoutParams(
                dp(215),
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(12);
        lp.y = dp(120);

        DragTouch drag = new DragTouch();
        grab.setOnTouchListener(drag);
        handle.setOnTouchListener(drag);
        statusText.setOnTouchListener(drag);

        // 上次拖到的位置与手调过的尺寸
        SharedPreferences pp = getSharedPreferences("zipfindlite", MODE_PRIVATE);
        lp.x = pp.getInt("ovX", dp(12));
        lp.y = pp.getInt("ovY", dp(120));
        // 默认别铺满屏：留出空间，面板才能左右拖动、右边框才能往两边拉
        extW = pp.getInt("ovW", Math.min(Math.max(dp(260), screenW - dp(20)), dp(330)));
        extH = pp.getInt("ovH", Math.min(dp(430), screenH / 2));
    }

    /**
     * 拖动：按下后整条跟着手指走，松手自动贴到最近的左/右边，
     * 位置记到偏好里，下次打开还在原地。
     */
    private final class DragTouch implements View.OnTouchListener {
        private float downX, downY;
        private int startX, startY;
        private boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true;
                    if (!moved) return true;
                    lp.x = (int) (startX + dx);
                    lp.y = (int) (startY + dy);
                    clampPos();
                    applyLayout();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (moved) {
                        savePos();
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (expanded) collapse();
                        else expand(true);
                    }
                    return true;
            }
            return false;
        }
    }

    private void savePos() {
        getSharedPreferences("zipfindlite", MODE_PRIVATE).edit()
                .putInt("ovX", lp.x).putInt("ovY", lp.y).apply();
    }

    /** 缩放手柄：一块几乎透明的区域，只有右下角画个斜线提示 */
    private View makeRzHandle() {
        FrameLayout v = new FrameLayout(this);
        v.setBackgroundColor(0x00000000);
        return v;
    }

    private void setHandlesVisible(boolean v) {
        int vis = v ? View.VISIBLE : View.GONE;
        if (rzRight != null) rzRight.setVisibility(vis);
        if (rzBottom != null) rzBottom.setVisibility(vis);
        if (rzCorner != null) rzCorner.setVisibility(vis);
    }

    private final class ResizeTouch implements View.OnTouchListener {
        private final boolean rx, ry;
        private float downX, downY;
        private int w0, h0, x0, y0;

        ResizeTouch(boolean rx, boolean ry) {
            this.rx = rx;
            this.ry = ry;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    w0 = lp.width;
                    h0 = lp.height;
                    x0 = lp.x;
                    y0 = lp.y;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (rx) {
                        int w = (int) (w0 + dx);
                        int maxW = Math.max(dp(240), screenW - x0);
                        lp.width = Math.max(dp(240), Math.min(w, maxW));
                    }
                    if (ry) {
                        int h = (int) (h0 + dy);
                        int maxH = Math.max(dp(220), screenH - y0);
                        lp.height = Math.max(dp(220), Math.min(h, maxH));
                    }
                    applyLayout();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    extW = lp.width;
                    extH = lp.height;
                    getSharedPreferences("zipfindlite", MODE_PRIVATE).edit()
                            .putInt("ovW", extW).putInt("ovH", extH).apply();
                    return true;
            }
            return false;
        }
    }

    private void clampPos() {
        int w = lp.width > 0 ? lp.width : dp(215);
        int maxX = Math.max(0, screenW - w);
        if (lp.x < 0) lp.x = 0;
        if (lp.x > maxX) lp.x = maxX;
        if (lp.y < 0) lp.y = 0;
        int h = lp.height > 0 ? lp.height : dp(60);
        int maxY = Math.max(0, screenH - h);
        if (lp.y > maxY) lp.y = maxY;
    }

    private void applyLayout() {
        try {
            wm.updateViewLayout(win, lp);
        } catch (Throwable ignored) {
        }
    }

    private final MtJump.Cb cb = new MtJump.Cb() {
        @Override
        public void status(final String s) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    statusText.setText(s);
                }
            });
        }

        @Override
        public void toast(final String s) {
            SearchService.this.toast(s);
        }
    };

    private void expand(final boolean focus) {
        expanded = true;
        statusText.setVisibility(View.VISIBLE);
        list.setVisibility(View.VISIBLE);
        lp.width = Math.max(dp(240), Math.min(extW, screenW - dp(8)));
        lp.height = Math.max(dp(220), extH);
        containerLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        // 展开后别跑到屏幕外面去
        if (lp.x + lp.width > screenW) lp.x = Math.max(0, screenW - lp.width);
        if (lp.y + lp.height > screenH) lp.y = Math.max(0, screenH - lp.height);
        setHandlesVisible(true);
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        grab.setVisibility(View.GONE);
        kwEdit.setFocusable(true);
        kwEdit.setFocusableInTouchMode(true);
        try {
            wm.updateViewLayout(win, lp);
        } catch (Throwable ignored) {
        }
        if (focus) {
            kwEdit.requestFocus();
            final InputMethodManager imm =
                    (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (imm != null) imm.showSoftInput(kwEdit, InputMethodManager.SHOW_IMPLICIT);
                }
            }, 120);
        }
    }

    private void collapse() {
        expanded = false;
        statusText.setVisibility(View.GONE);
        list.setVisibility(View.GONE);
        lp.width = dp(215);
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        containerLp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        setHandlesVisible(false);
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        grab.setVisibility(View.VISIBLE);
        kwEdit.setFocusable(false);
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(win.getWindowToken(), 0);
        try {
            wm.updateViewLayout(win, lp);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 搜索

    private void startSearch() {
        if (searcher != null) {
            searcher.cancel();
            searcher = null;
            searchBtn.setText("搜");
            statusText.setText("已停止 · 命中 " + hits.size() + " 条");
            return;
        }
        String kw = kwEdit.getText().toString().trim();
        if (kw.length() == 0) {
            toast("先输入关键字，比如 .ko");
            return;
        }
        SharedPreferences p = getSharedPreferences("zipfindlite", MODE_PRIVATE);
        scope = p.getString("scope", "/storage/emulated/0");
        suffixExact = p.getBoolean("suffixExact", true);
        if (!expanded) expand(false);
        hits.clear();
        adapter.notifyDataSetChanged();
        searchBtn.setText("停");
        statusText.setText("搜索中…");
        final Searcher s = new Searcher(this, scope, kw, suffixExact, new Searcher.Listener() {
            @Override
            public void onHit(final Item it) {
                hits.add(it);
                scheduleRefresh();
            }

            @Override
            public void onStatus(final int scanned, final int count) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        statusText.setText("扫描 " + scanned + " 个包 · 命中 " + count + " 条");
                    }
                });
            }

            @Override
            public void onDone(int scanned, int count, int skipped, long ms) {
                final String s2 = "扫描 " + scanned + " 个包 · 命中 " + count + " 条 · " + (ms / 1000) + "s"
                        + (skipped > 0 ? " · 跳过 " + skipped : "");
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        statusText.setText(s2);
                        searchBtn.setText("搜");
                    }
                });
            }
        });
        searcher = s;
        s.start();
    }

    /** 命中量可能上千，刷新合并到 ~7fps，避免每次都重排整个列表 */
    private void scheduleRefresh() {
        if (refreshScheduled) return;
        long now = android.os.SystemClock.uptimeMillis();
        long wait = Math.max(0, 140 - (now - lastRefreshAt));
        refreshScheduled = true;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshScheduled = false;
                lastRefreshAt = android.os.SystemClock.uptimeMillis();
                adapter.notifyDataSetChanged();
            }
        }, wait);
    }

    // ------------------------------------------------------------------ 列表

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
                box = new LinearLayout(SearchService.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(dp(6), dp(7), dp(6), dp(7));

                name = new TextView(SearchService.this);
                name.setTextSize(13);
                name.setTextColor(0xFF1A1A1A);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                box.addView(name);

                sub = new TextView(SearchService.this);
                sub.setTextSize(10);
                sub.setTextColor(0xFF7A8593);
                sub.setPadding(0, dp(1), 0, 0);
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
            String p = it.container + "!/" + (it.desc == null ? "" : it.desc);
            sub.setText(p + " · " + Util.human(it.size));
            return box;
        }
    }
}
