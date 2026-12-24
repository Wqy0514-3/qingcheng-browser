package com.qingcheng.browser.core;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * ZIP 解析守卫（v1.2.0 引入，v1.3.0 从 FileOpener 拆成独立纯 Java 类，便于自动化测试）。
 *
 * 统一限制：条目数、单条解压大小、累计解压大小、单条压缩率；
 * close() 幂等，保证 ZipInputStream 一定关闭（不泄漏文件描述符）。
 * 超过任何一项上限时：readCurrent 返回 null、aborted 置 true，调用方应整份放弃。
 */
public final class ZipGuard implements Closeable {

    /** ZIP 类文档（xlsx/pptx/epub/odt）最多允许的条目数，防大量小条目拖垮解析 */
    public static final int MAX_ENTRIES = 2000;
    /** ZIP 单个条目解压后的最大字节数 */
    public static final long MAX_ENTRY_BYTES = 50L * 1024 * 1024;
    /** ZIP 所有条目解压后的累计最大字节数 */
    public static final long MAX_TOTAL_BYTES = 200L * 1024 * 1024;
    /** 单个条目的最大压缩率（解压/压缩），超过视为异常压缩包 */
    public static final int MAX_RATIO = 100;

    /** 统计从底层流真实读到的压缩字节数（JDK/Android 的 ZipInputStream 没有 getBytesRead） */
    private static final class CountingInputStream extends FilterInputStream {
        long count;

        CountingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long s = super.skip(n);
            count += s;
            return s;
        }
    }

    private final ZipInputStream zip;
    private final CountingInputStream counter;
    private ZipEntry current;
    private int entries;
    private long total;
    private boolean aborted;
    private boolean closed;

    public ZipGuard(File file) throws IOException {
        this(new FileInputStream(file));
    }

    public ZipGuard(InputStream in) {
        this.counter = new CountingInputStream(in);
        this.zip = new ZipInputStream(this.counter);
    }

    /**
     * 取下一个条目；超过条目数上限时置 aborted 并返回 null（视为异常压缩包）。
     */
    public ZipEntry next() throws IOException {
        if (aborted || closed) {
            return null;
        }
        ZipEntry e = zip.getNextEntry();
        current = e;
        if (e != null && ++entries > MAX_ENTRIES) {
            aborted = true;
            current = null;
            return null;
        }
        return e;
    }

    /** 当前条目的名字（没有时为 null） */
    public String currentName() {
        return current == null ? null : current.getName();
    }

    /**
     * 读取当前条目的全部内容（UTF-8）。
     * 超过单条上限、累计上限或压缩率异常时返回 null，由调用方放弃解析。
     */
    public String readCurrent() throws IOException {
        return readCurrent(Charset.forName("UTF-8"));
    }

    /** 按指定字符集读取当前条目；超限返回 null */
    public String readCurrent(Charset charset) throws IOException {
        ZipEntry cur = current;
        if (cur == null) {
            return "";
        }
        long compressed = cur.getCompressedSize();
        long startRead = counter.count;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long entryBytes = 0;
        int len;
        while ((len = zip.read(buffer)) > 0) {
            entryBytes += len;
            total += len;
            if (entryBytes > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                aborted = true;
                return null;
            }
            // 流式压缩率检查（v1.3.0 修正）：
            // ZipInputStream 对带数据描述符的条目（ZipOutputStream 默认写法）拿到的
            // compressedSize 常常是 -1，v1.2.0 只信它，导致压缩率这道防线在真实
            // 文件上形同虚设。这里在拿不到头信息时，改用底层计数流统计到的「已读
            // 压缩字节数」（含少量头部/预读，只会更宽松，不会误伤正常文档）来估算。
            long compressedSeen = compressed;
            if (compressedSeen <= 0) {
                compressedSeen = counter.count - startRead;
            }
            if (compressedSeen > 0 && entryBytes > compressedSeen * MAX_RATIO) {
                aborted = true;
                return null;
            }
            bos.write(buffer, 0, len);
        }
        return bos.toString(charset.name());
    }

    /** 条目数是否已超上限（整份文件视为异常压缩包） */
    public boolean isAborted() {
        return aborted;
    }

    public int entryCount() {
        return entries;
    }

    public long totalBytes() {
        return total;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            zip.close();
        } catch (Exception ignored) {
        }
    }
}