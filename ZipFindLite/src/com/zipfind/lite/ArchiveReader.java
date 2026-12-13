package com.zipfind.lite;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import com.github.junrar.rarfile.FileHeader;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 统一压缩包读取：zip/apk/jar、7z、rar、tar、tar.gz、tar.bz2、tar.xz。
 * 打开时把条目索引读进内存，之后浏览、搜索、解压都基于这份索引。
 */
public class ArchiveReader {

    public static final int T_ZIP = 1;
    public static final int T_7Z = 2;
    public static final int T_RAR = 3;
    public static final int T_TAR = 4;
    public static final int T_TGZ = 5;
    public static final int T_TBZ2 = 6;
    public static final int T_TXZ = 7;

    private static final int MAX_ENTRIES = 300000;

    public static class Ent {
        public final String path;
        public final boolean dir;
        public final long size;
        public final long time;

        Ent(String p, boolean d, long s, long t) {
            path = p;
            dir = d;
            size = s;
            time = t;
        }
    }

    public interface Progress {
        void onEntry(String name, int done, int total);
    }

    public final File file;
    public final String displayPath;
    public final int type;
    public final List<Ent> entries = new ArrayList<Ent>();
    public boolean truncated;

    /** zip 文件名编码：中文压缩包多数是 GBK；带 UTF-8 标记的条目会自动按 UTF-8 解 */
    private String enc = "GBK";

    private ArchiveReader(File f, String dp, int t) {
        file = f;
        displayPath = dp;
        type = t;
    }

    public static String typeName(int t) {
        switch (t) {
            case T_ZIP: return "ZIP";
            case T_7Z: return "7Z";
            case T_RAR: return "RAR";
            case T_TAR: return "TAR";
            case T_TGZ: return "TAR.GZ";
            case T_TBZ2: return "TAR.BZ2";
            case T_TXZ: return "TAR.XZ";
            default: return "?";
        }
    }

    public static int detectType(File f) {
        byte[] head = new byte[8];
        int n = 0;
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            n = in.read(head);
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(in);
        }
        if (n >= 4 && head[0] == 'P' && head[1] == 'K') return T_ZIP;
        if (n >= 6 && (head[0] & 0xff) == 0x37 && (head[1] & 0xff) == 0x7A
                && (head[2] & 0xff) == 0xBC && (head[3] & 0xff) == 0xAF) return T_7Z;
        if (n >= 4 && head[0] == 'R' && head[1] == 'a' && head[2] == 'r' && head[3] == '!') return T_RAR;
        if (n >= 2 && (head[0] & 0xff) == 0x1F && (head[1] & 0xff) == 0x8B) return T_TGZ;
        if (n >= 3 && head[0] == 'B' && head[1] == 'Z' && head[2] == 'h') return T_TBZ2;
        if (n >= 6 && (head[0] & 0xff) == 0xFD && head[1] == '7' && head[2] == 'z' && head[3] == 'X') return T_TXZ;

        String nm = f.getName().toLowerCase(Locale.ROOT);
        if (nm.endsWith(".tar.gz") || nm.endsWith(".tgz")) return T_TGZ;
        if (nm.endsWith(".tar.bz2") || nm.endsWith(".tbz2") || nm.endsWith(".tbz")) return T_TBZ2;
        if (nm.endsWith(".tar.xz") || nm.endsWith(".txz")) return T_TXZ;
        if (nm.endsWith(".tar")) return T_TAR;
        if (nm.endsWith(".7z")) return T_7Z;
        if (nm.endsWith(".rar")) return T_RAR;
        return T_ZIP;
    }

    public static ArchiveReader open(File readable, String displayPath) throws IOException {
        ArchiveReader r = new ArchiveReader(readable, displayPath, detectType(readable));
        r.build();
        return r;
    }

    private void build() throws IOException {
        switch (type) {
            case T_ZIP:
                buildZip();
                break;
            case T_7Z:
                build7z();
                break;
            case T_RAR:
                buildRar();
                break;
            default:
                buildTar();
                break;
        }
    }

    private void buildZip() throws IOException {
        ZipFile zf;
        try {
            zf = new ZipFile(file, "GBK");
        } catch (Throwable t1) {
            try {
                zf = new ZipFile(file, "UTF-8");
                enc = "UTF-8";
            } catch (Throwable t2) {
                throw new IOException("无法解析 ZIP：" + Util.msg(t2));
            }
        }
        try {
            Enumeration<ZipArchiveEntry> en = zf.getEntries();
            while (en.hasMoreElements()) {
                if (entries.size() >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                ZipArchiveEntry e = en.nextElement();
                add(e.getName(), e.isDirectory(), e.getSize(), e.getTime());
            }
        } finally {
            closeQuietly(zf);
        }
    }

    private void build7z() throws IOException {
        SevenZFile sz = null;
        try {
            sz = new SevenZFile(file);
            SevenZArchiveEntry e;
            while ((e = sz.getNextEntry()) != null) {
                if (entries.size() >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                Date d = e.getLastModifiedDate();
                add(e.getName(), e.isDirectory(), e.getSize(), d == null ? 0 : d.getTime());
            }
        } finally {
            closeQuietly(sz);
        }
    }

    private void buildRar() throws IOException {
        com.github.junrar.Archive ar = null;
        try {
            ar = new com.github.junrar.Archive(file);
            for (FileHeader h : ar.getFileHeaders()) {
                if (entries.size() >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                Date d = h.getMTime();
                add(h.getFileName(), h.isDirectory(), h.getFullUnpackSize(), d == null ? 0 : d.getTime());
            }
        } catch (com.github.junrar.exception.RarException e) {
            throw new IOException("无法解析 RAR：" + Util.msg(e));
        } finally {
            if (ar != null) {
                try {
                    ar.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void buildTar() throws IOException {
        InputStream in = null;
        TarArchiveInputStream tis = null;
        try {
            in = openRaw();
            tis = new TarArchiveInputStream(in, "UTF-8");
            TarArchiveEntry e;
            while ((e = tis.getNextEntry()) != null) {
                if (entries.size() >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                Date d = e.getModTime();
                add(e.getName(), e.isDirectory(), e.getSize(), d == null ? 0 : d.getTime());
            }
        } finally {
            closeQuietly(tis);
            closeQuietly(in);
        }
    }

    private void add(String raw, boolean isDir, long size, long time) {
        if (raw == null) return;
        String n = raw.replace('\\', '/');
        while (n.startsWith("/")) n = n.substring(1);
        boolean d = isDir || n.endsWith("/");
        while (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        if (n.length() == 0) return;
        entries.add(new Ent(n, d, size < 0 ? -1 : size, time));
    }

    private InputStream openRaw() throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(file), 256 * 1024);
        switch (type) {
            case T_TGZ:
                return new GzipCompressorInputStream(in, true);
            case T_TBZ2:
                return new BZip2CompressorInputStream(in, true);
            case T_TXZ:
                return new XZCompressorInputStream(in, true);
            default:
                return in;
        }
    }

    /** 列出某个包内目录的直接子项（目录在前由调用方排序） */
    public List<Item> list(String inner) {
        String pre = inner == null ? "" : inner;
        while (pre.startsWith("/")) pre = pre.substring(1);
        if (pre.length() > 0 && !pre.endsWith("/")) pre = pre + "/";

        Map<String, Item> dirs = new LinkedHashMap<String, Item>();
        List<Item> files = new ArrayList<Item>();

        for (Ent e : entries) {
            if (!e.path.startsWith(pre)) continue;
            String rest = e.path.substring(pre.length());
            if (rest.length() == 0) continue;
            int i = rest.indexOf('/');
            if (i < 0) {
                if (e.dir) {
                    if (!dirs.containsKey(rest)) {
                        Item it = new Item();
                        it.name = rest;
                        it.path = pre + rest;
                        it.dir = true;
                        it.kind = Item.KIND_DIR;
                        it.time = e.time;
                        dirs.put(rest, it);
                    }
                } else {
                    Item it = new Item();
                    it.name = rest;
                    it.path = e.path;
                    it.size = e.size;
                    it.time = e.time;
                    it.kind = Item.KIND_FILE;
                    files.add(it);
                }
            } else {
                String d = rest.substring(0, i);
                if (!dirs.containsKey(d)) {
                    Item it = new Item();
                    it.name = d;
                    it.path = pre + d;
                    it.dir = true;
                    it.kind = Item.KIND_DIR;
                    dirs.put(d, it);
                }
            }
        }
        List<Item> out = new ArrayList<Item>(dirs.values());
        out.addAll(files);
        return out;
    }

    public InputStream openStream(String path) throws IOException {
        switch (type) {
            case T_ZIP: {
                final ZipFile zf = new ZipFile(file, enc);
                ZipArchiveEntry e = zf.getEntry(path);
                if (e == null) {
                    zf.close();
                    throw new IOException("包内条目不存在：" + path);
                }
                final InputStream in = zf.getInputStream(e);
                return new FilterInputStream(in) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            zf.close();
                        }
                    }
                };
            }
            case T_7Z: {
                final SevenZFile sz = new SevenZFile(file);
                SevenZArchiveEntry e;
                while ((e = sz.getNextEntry()) != null) {
                    if (e.getName().replace('\\', '/').equals(path)) {
                        final InputStream in = sz.getInputStream(e);
                        return new FilterInputStream(in) {
                            @Override
                            public void close() throws IOException {
                                try {
                                    super.close();
                                } finally {
                                    sz.close();
                                }
                            }
                        };
                    }
                }
                sz.close();
                throw new IOException("包内条目不存在：" + path);
            }
            case T_RAR: {
                final com.github.junrar.Archive ar;
                try {
                    ar = new com.github.junrar.Archive(file);
                } catch (com.github.junrar.exception.RarException e) {
                    throw new IOException("无法解析 RAR：" + Util.msg(e));
                }
                for (FileHeader h : ar.getFileHeaders()) {
                    if (h.getFileName().replace('\\', '/').equals(path)) {
                        final InputStream in = ar.getInputStream(h);
                        return new FilterInputStream(in) {
                            @Override
                            public void close() throws IOException {
                                try {
                                    super.close();
                                } finally {
                                    ar.close();
                                }
                            }
                        };
                    }
                }
                ar.close();
                throw new IOException("包内条目不存在：" + path);
            }
            default: {
                final InputStream raw = openRaw();
                TarArchiveInputStream tis = new TarArchiveInputStream(raw, "UTF-8");
                TarArchiveEntry e;
                while ((e = tis.getNextEntry()) != null) {
                    if (!e.isDirectory() && e.getName().replace('\\', '/').equals(path)) {
                        final TarArchiveInputStream inner = tis;
                        return new FilterInputStream(inner) {
                            @Override
                            public void close() throws IOException {
                                try {
                                    super.close();
                                } finally {
                                    raw.close();
                                }
                            }
                        };
                    }
                }
                raw.close();
                throw new IOException("包内条目不存在：" + path);
            }
        }
    }

    public void extract(String path, File out) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IOException("无法创建目录：" + parent.getAbsolutePath());
        }
        InputStream in = openStream(path);
        OutputStream os = null;
        try {
            os = new FileOutputStream(out);
            copy(in, os);
        } finally {
            closeQuietly(in);
            closeQuietly(os);
        }
    }

    /** 把包内某个目录（或单个文件）解压到 destRoot，返回解压的文件数 */
    public int extractDir(String inner, File destRoot, Progress p) throws IOException {
        String pre = inner == null ? "" : inner;
        while (pre.startsWith("/")) pre = pre.substring(1);
        if (pre.length() > 0 && !pre.endsWith("/")) pre = pre + "/";

        int total = 0;
        for (Ent e : entries) {
            if (!e.dir && e.path.startsWith(pre)) total++;
        }
        if (total == 0) throw new IOException("没有可解压的文件");

        if (!destRoot.exists() && !destRoot.mkdirs() && !destRoot.exists()) {
            throw new IOException("无法创建目录：" + destRoot.getAbsolutePath());
        }

        int[] done = new int[]{0};
        if (type == T_ZIP) {
            ZipFile zf = new ZipFile(file, enc);
            try {
                for (Ent e : entries) {
                    if (e.dir || !e.path.startsWith(pre)) continue;
                    ZipArchiveEntry ze = zf.getEntry(e.path);
                    if (ze == null) continue;
                    File out = safeChild(destRoot, e.path.substring(pre.length()));
                    if (out == null) continue;
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    InputStream in = zf.getInputStream(ze);
                    OutputStream os = new FileOutputStream(out);
                    try {
                        copy(in, os);
                    } finally {
                        closeQuietly(in);
                        closeQuietly(os);
                    }
                    done[0]++;
                    if (p != null) p.onEntry(e.path, done[0], total);
                }
            } finally {
                zf.close();
            }
            return done[0];
        }

        if (type == T_7Z) {
            SevenZFile sz = new SevenZFile(file);
            try {
                SevenZArchiveEntry e;
                byte[] buf = new byte[256 * 1024];
                while ((e = sz.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String nm = e.getName().replace('\\', '/');
                    boolean want = nm.startsWith(pre);
                    OutputStream os = null;
                    if (want) {
                        File out = safeChild(destRoot, nm.substring(pre.length()));
                        if (out != null) {
                            File parent = out.getParentFile();
                            if (parent != null) parent.mkdirs();
                            os = new FileOutputStream(out);
                        }
                    }
                    int n;
                    while ((n = sz.read(buf)) > 0) {
                        if (os != null) os.write(buf, 0, n);
                    }
                    if (os != null) {
                        os.close();
                        done[0]++;
                        if (p != null) p.onEntry(nm, done[0], total);
                    }
                }
            } finally {
                sz.close();
            }
            return done[0];
        }

        if (type == T_RAR) {
            com.github.junrar.Archive ar;
            try {
                ar = new com.github.junrar.Archive(file);
            } catch (com.github.junrar.exception.RarException e) {
                throw new IOException("无法解析 RAR：" + Util.msg(e));
            }
            try {
                for (FileHeader h : ar.getFileHeaders()) {
                    if (h.isDirectory()) continue;
                    String nm = h.getFileName().replace('\\', '/');
                    if (!nm.startsWith(pre)) continue;
                    File out = safeChild(destRoot, nm.substring(pre.length()));
                    if (out == null) continue;
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    OutputStream os = new FileOutputStream(out);
                    try {
                        try {
                            ar.extractFile(h, os);
                        } catch (com.github.junrar.exception.RarException e) {
                            throw new IOException("RAR 解压失败：" + Util.msg(e));
                        }
                    } finally {
                        closeQuietly(os);
                    }
                    done[0]++;
                    if (p != null) p.onEntry(nm, done[0], total);
                }
            } finally {
                try {
                    ar.close();
                } catch (Throwable ignored) {
                }
            }
            return done[0];
        }

        // TAR / TGZ / TBZ2 / TXZ
        InputStream raw = openRaw();
        TarArchiveInputStream tis = new TarArchiveInputStream(raw, "UTF-8");
        try {
            TarArchiveEntry e;
            while ((e = tis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String nm = e.getName().replace('\\', '/');
                boolean want = nm.startsWith(pre);
                if (want) {
                    File out = safeChild(destRoot, nm.substring(pre.length()));
                    if (out != null) {
                        File parent = out.getParentFile();
                        if (parent != null) parent.mkdirs();
                        OutputStream os = new FileOutputStream(out);
                        try {
                            copy(tis, os);
                        } finally {
                            closeQuietly(os);
                        }
                        done[0]++;
                        if (p != null) p.onEntry(nm, done[0], total);
                    }
                }
            }
        } finally {
            closeQuietly(tis);
            closeQuietly(raw);
        }
        return done[0];
    }

    private static File safeChild(File root, String rel) {
        if (rel == null || rel.length() == 0) return null;
        String[] parts = rel.split("/");
        File cur = root;
        for (String part : parts) {
            if (part.length() == 0 || part.equals(".")) continue;
            if (part.equals("..")) return null;
            cur = new File(cur, part);
        }
        return cur;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[128 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    public void close() {
        // 索引读取时已关闭底层文件，这里只清引用
        entries.clear();
    }
}
