package com.zipfind.lite;

/** 列表中的一项：文件、目录，或可进入的压缩包 */
public class Item {

    public static final int KIND_DIR = 0;
    public static final int KIND_FILE = 1;
    public static final int KIND_ARCHIVE = 2;

    public String name;
    /** 文件系统绝对路径；在压缩包内时为包内相对路径（如 a/b/c.so） */
    public String path;
    /** 若该项位于压缩包内，这里是压缩包的绝对路径，否则为 null */
    public String container;
    /** 搜索结果的补充说明 */
    public String desc;

    public boolean dir;
    public int kind = KIND_FILE;
    public long size = -1;
    public long time = 0;
    public boolean rootOnly;

    public static Item dir(String name, String path, long time) {
        Item it = new Item();
        it.name = name;
        it.path = path;
        it.dir = true;
        it.kind = KIND_DIR;
        it.time = time;
        return it;
    }

    public static Item file(String name, String path, long size, long time) {
        Item it = new Item();
        it.name = name;
        it.path = path;
        it.size = size;
        it.time = time;
        it.kind = Util.isArchiveName(name) ? KIND_ARCHIVE : KIND_FILE;
        return it;
    }
}
