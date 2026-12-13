package com.zipfind.lite;

import android.webkit.MimeTypeMap;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Util {

    private Util() {
    }

    public static final String[] ARCHIVE_EXT = {
            ".zip", ".apk", ".jar", ".aar", ".war", ".xpi", ".epub", ".ipa", ".kmz", ".whl",
            ".7z", ".rar",
            ".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz"
    };

    public static boolean isArchiveName(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        for (String e : ARCHIVE_EXT) {
            if (n.endsWith(e)) return true;
        }
        return false;
    }

    public static String human(long b) {
        if (b < 0) return "未知";
        if (b < 1024) return b + " B";
        if (b < 1024L * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(Locale.US, "%.2f GB", b / 1073741824.0);
    }

    public static String time(long ms) {
        if (ms <= 0) return "";
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(ms));
        } catch (Throwable t) {
            return "";
        }
    }

    public static String mimeOf(String name) {
        if (name == null) return "*/*";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "*/*";
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime != null) return mime;
        if (ext.equals("apk")) return "application/vnd.android.package-archive";
        if (ext.equals("zip") || ext.equals("jar") || ext.equals("7z") || ext.equals("rar"))
            return "application/octet-stream";
        return "*/*";
    }

    public static String extOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    public static String baseName(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }

    public static String parentOf(String path) {
        if (path == null) return null;
        int i = path.lastIndexOf('/');
        if (i <= 0) return "/";
        return path.substring(0, i);
    }

    /** shell 单引号转义 */
    public static String q(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    public static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String msg(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        if (m == null || m.length() == 0) m = t.getClass().getSimpleName();
        return m;
    }

    /** 通配符匹：* 任意串，? 单字符；没有通配符时按“包含”处理，全部忽略大小写 */
    public static boolean matchPattern(String text, String pattern) {
        if (pattern == null || pattern.length() == 0) return true;
        if (text == null) text = "";
        String s = text.toLowerCase(Locale.ROOT);
        String p = pattern.toLowerCase(Locale.ROOT);
        if (p.indexOf('*') < 0 && p.indexOf('?') < 0) return s.contains(p);
        if (p.charAt(0) != '*') p = "*" + p;
        if (p.charAt(p.length() - 1) != '*') p = p + "*";
        int si = 0, pi = 0, star = -1, mark = 0;
        while (si < s.length()) {
            if (pi < p.length() && (p.charAt(pi) == '?' || p.charAt(pi) == s.charAt(si))) {
                si++;
                pi++;
            } else if (pi < p.length() && p.charAt(pi) == '*') {
                star = pi++;
                mark = si;
            } else if (star != -1) {
                pi = star + 1;
                si = ++mark;
            } else {
                return false;
            }
        }
        while (pi < p.length() && p.charAt(pi) == '*') pi++;
        return pi == p.length();
    }
}
