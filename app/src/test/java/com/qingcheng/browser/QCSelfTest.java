package com.qingcheng.browser;

import com.qingcheng.browser.core.B64;
import com.qingcheng.browser.core.BlobCodec;
import com.qingcheng.browser.core.DeskStateMachine;
import com.qingcheng.browser.core.DeskStateMachine.Event;
import com.qingcheng.browser.core.DeskStateMachine.State;
import com.qingcheng.browser.core.DesktopSpec;
import com.qingcheng.browser.core.DocumentTextExtractor;
import com.qingcheng.browser.core.DownloadNaming;
import com.qingcheng.browser.core.FormBookCodec;
import com.qingcheng.browser.core.ImageBudget;
import com.qingcheng.browser.core.ImageHtml;
import com.qingcheng.browser.core.PdfBudget;
import com.qingcheng.browser.core.PreviewRedirectPolicy;
import com.qingcheng.browser.core.TranslateConfig;
import com.qingcheng.browser.core.UpdatePolicy;
import com.qingcheng.browser.core.ZipGuard;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 青橙浏览器零依赖自测（v1.3.0 阶段 5）。
 *
 * 为什么不引 JUnit：
 *   - 项目规则要求「不随意增加第三方依赖」，且构建环境离线，没有 junit jar；
 *   - 被测逻辑全部拆到了 com.qingcheng.browser.core（纯 Java，无 Android 依赖），
 *     用 JDK 自带的编译器 + 反射就能跑，不需要任何外部依赖。
 *
 * 运行方式：在仓库根目录执行 `gradlew.bat qcSelfTest`（或 `./gradlew qcSelfTest`），
 * 也可以手动：`java -cp <编译输出目录> com.qingcheng.browser.QCSelfTest`。
 */
public final class QCSelfTest {

    private static int total = 0;
    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    private QCSelfTest() {
    }

    // ============================================================
    //  迷你测试框架
    // ============================================================

    private interface Case {
        void run() throws Exception;
    }

    private static void test(String name, Case c) {
        total++;
        try {
            c.run();
            passed++;
            System.out.println("[PASS] " + name);
        } catch (Throwable t) {
            String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
            failures.add(name + " -> " + msg);
            System.out.println("[FAIL] " + name + " -> " + msg);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void eq(Object expected, Object actual, String what) {
        boolean same = expected == null ? actual == null : expected.equals(actual);
        if (!same) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static void eqNum(long expected, long actual, String what) {
        if (expected != actual) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static void near(double expected, double actual, double eps, String what) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static byte[] zipOf(String[][] entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (String[] e : entries) {
            zos.putNextEntry(new ZipEntry(e[0]));
            if (e.length > 1 && e[1] != null) {
                zos.write(e[1].getBytes(StandardCharsets.UTF_8));
            }
            zos.closeEntry();
        }
        zos.close();
        return bos.toByteArray();
    }

    private static File writeTemp(String dir, String name, byte[] data) throws Exception {
        File f = new File(dir, name);
        FileOutputStream fos = new FileOutputStream(f);
        try {
            fos.write(data);
        } finally {
            fos.close();
        }
        return f;
    }

    // ============================================================
    //  入口
    // ============================================================

    public static int run() throws Exception {
        total = 0;
        passed = 0;
        failures.clear();
        File tmp = Files.createTempDirectory("qc_selftest_").toFile();

        testB64();
        testZipGuard(tmp);
        testDocumentTextExtractor(tmp);
        testPdfBudget();
        testImageBudget();
        testImageHtml();
        testUpdatePolicy();
        testFormBookCodec();
        testPreviewRedirectPolicy();
        testBlobCodec();
        testDownloadNaming();
        testDeskStateMachine();
        testDesktopSpec();
        testDesktopFingerprint();
        testTranslateConfig();

        System.out.println("====================================================");
        System.out.println("QCSelfTest TOTAL=" + total + " PASSED=" + passed + " FAILED=" + (total - passed));
        for (String f : failures) {
            System.out.println("  FAILED: " + f);
        }
        System.out.println("====================================================");
        return total == passed ? 0 : 1;
    }

    public static void main(String[] args) throws Exception {
        System.exit(run());
    }

    // ============================================================
    //  1) B64
    // ============================================================

    private static void testB64() {
        test("B64.编码标准向量", () -> {
            eq("", B64.encode(new byte[0]), "空");
            eq("aGVsbG8=", B64.encode("hello".getBytes(StandardCharsets.UTF_8)), "hello");
            eq("aGVsbG8h", B64.encode("hello!".getBytes(StandardCharsets.UTF_8)), "hello!");
            eq("aGVsbG8hIQ==", B64.encode("hello!!".getBytes(StandardCharsets.UTF_8)), "hello!!");
        });
        test("B64.解码与容错", () -> {
            eq("hello", new String(B64.decode("aGVsbG8="), StandardCharsets.UTF_8), "带补位");
            eq("hello", new String(B64.decode("aGVsbG8"), StandardCharsets.UTF_8), "缺补位");
            eq("hello!", new String(B64.decode("aGVs\nbG8h"), StandardCharsets.UTF_8), "含换行");
            eq(0, B64.decode("").length, "空串");
            boolean threw = false;
            try {
                B64.decode("a*bc");
            } catch (IllegalArgumentException e) {
                threw = true;
            }
            check(threw, "非法字符应抛 IllegalArgumentException");
        });
        test("B64.全字节往返", () -> {
            byte[] all = new byte[256];
            for (int i = 0; i < 256; i++) {
                all[i] = (byte) i;
            }
            byte[] back = B64.decode(B64.encode(all));
            check(Arrays.equals(all, back), "0..255 往返应完全一致");
        });
    }

    // ============================================================
    //  2) ZipGuard
    // ============================================================

    private static void testZipGuard(File tmp) {
        test("ZipGuard.正常读取与关闭", () -> {
            byte[] zip = zipOf(new String[][]{{"a.txt", "hello"}, {"dir/b.txt", "世界"}});
            ZipGuard g = new ZipGuard(new ByteArrayInputStream(zip));
            try {
                ZipEntry e1 = g.next();
                eq("a.txt", e1.getName(), "第一条");
                eq("hello", g.readCurrent(), "第一条内容");
                ZipEntry e2 = g.next();
                eq("dir/b.txt", e2.getName(), "第二条");
                eq("世界", g.readCurrent(), "第二条内容");
                check(g.next() == null, "读完后 next 应为 null");
                check(!g.isAborted(), "正常 zip 不应 aborted");
                eqNum(2, g.entryCount(), "条目数");
                check(g.totalBytes() > 0, "累计字节应大于 0");
            } finally {
                g.close();
                g.close();   // 幂等
            }
        });
        test("ZipGuard.条目数超上限(2000)", () -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zos = new ZipOutputStream(bos);
            // 用 stored 模式快速塞 2001 个空条目
            for (int i = 0; i < ZipGuard.MAX_ENTRIES + 1; i++) {
                ZipEntry e = new ZipEntry("f" + i + ".txt");
                zos.putNextEntry(e);
                zos.write(0);
                zos.closeEntry();
            }
            zos.close();
            ZipGuard g = new ZipGuard(new ByteArrayInputStream(bos.toByteArray()));
            try {
                int count = 0;
                while (g.next() != null) {
                    count++;
                }
                eqNum(ZipGuard.MAX_ENTRIES, count, "最多返回 MAX_ENTRIES 条");
                check(g.isAborted(), "超上限应置 aborted");
            } finally {
                g.close();
            }
        });
        test("ZipGuard.压缩率炸弹(比值>100)", () -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zos = new ZipOutputStream(bos);
            zos.putNextEntry(new ZipEntry("bomb.txt"));
            byte[] zeros = new byte[300_000];
            zos.write(zeros);
            zos.closeEntry();
            zos.close();
            ZipGuard g = new ZipGuard(new ByteArrayInputStream(bos.toByteArray()));
            try {
                check(g.next() != null, "第一条存在");
                eq(null, g.readCurrent(), "高压缩率条目应返回 null");
                check(g.isAborted(), "应置 aborted");
            } finally {
                g.close();
            }
        });
        test("ZipGuard.单条超50MB", () -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zos = new ZipOutputStream(bos);
            zos.putNextEntry(new ZipEntry("big.bin"));
            byte[] chunk = new byte[1024 * 1024];
            for (int i = 0; i < 51; i++) {
                zos.write(chunk);
            }
            zos.closeEntry();
            zos.close();
            ZipGuard g = new ZipGuard(new ByteArrayInputStream(bos.toByteArray()));
            try {
                check(g.next() != null, "条目存在");
                eq(null, g.readCurrent(), "超过单条 50MB 上限应返回 null");
                check(g.isAborted(), "应置 aborted");
                check(g.next() == null, "aborted 之后 next 直接返回 null");
            } finally {
                g.close();
            }
        });
    }

    // ============================================================
    //  3) DocumentTextExtractor
    // ============================================================

    private static void testDocumentTextExtractor(File tmp) {
        test("DocumentTextExtractor.stripTags/XML实体", () -> {
            eq("Hello 世界", DocumentTextExtractor.stripTags("<p>Hello <b>世界</b></p><script>alert(1)</script>").trim(), "剥标签");
            eq("", DocumentTextExtractor.stripTags(null), "null 安全");
        });
        test("DocumentTextExtractor.extractXmlText", () -> {
            eq("你好世界", DocumentTextExtractor.extractXmlText("<w:p><w:t>你好</w:t><w:tab/><w:t>世界</w:t></w:p>", false), "w:t");
            eq("42替换后", DocumentTextExtractor.extractXmlText("<c><v>42</v><t>替换后</t></c>", true), "t + v");
        });
        test("DocumentTextExtractor.extractRtfText", () -> {
            String rtf = "{\\rtf1\\ansi\\deff0 Hello \\par World}";
            String t = DocumentTextExtractor.extractRtfText(rtf);
            check(t != null && t.contains("Hello") && t.contains("World"), "应包含正文: " + t);
            check(!t.contains("\\rtf1"), "不应包含控制字");
            eq(null, DocumentTextExtractor.extractRtfText("{\\rtf1 }"), "无文字返回 null");
        });
        test("DocumentTextExtractor.extractOfficeText(docx/xlsx 结构)", () -> {
            byte[] zip = zipOf(new String[][]{
                    {"word/document.xml", "<w:document><w:body><w:p><w:r><w:t>第一段</w:t></w:r></w:p>"
                            + "<w:p><w:r><w:t>第二段</w:t></w:r></w:p></w:body></w:document>"},
                    {"xl/sharedStrings.xml", "<sst><si><t>单元格A</t></si></sst>"},
                    {"xl/worksheets/sheet1.xml", "<worksheet><sheetData><row><c><v>1</v></c><c><v>2</v></c></row></sheetData></worksheet>"},
                    {"[Content_Types].xml", "<Types/>"}
            });
            File f = writeTemp(tmp.getAbsolutePath(), "t.docx", zip);
            String text = DocumentTextExtractor.extractOfficeText(f);
            check(text != null && text.contains("第一段") && text.contains("第二段")
                    && text.contains("单元格A") && text.contains("12"), "Office 文本应完整: " + text);
        });
        test("DocumentTextExtractor.extractOfficeText(炸弹 zip 返回 null)", () -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zos = new ZipOutputStream(bos);
            zos.putNextEntry(new ZipEntry("word/document.xml"));
            // 入口内容是真实可见文字（不是空格），保证只有「压缩率守卫」能拦住它
            zos.write("<w:document><w:body><w:p><w:r><w:t>".getBytes(StandardCharsets.UTF_8));
            byte[] pad = new byte[400_000];
            Arrays.fill(pad, (byte) 'a');
            zos.write(pad);
            zos.write("</w:t></w:r></w:p></w:body></w:document>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.close();
            File f = writeTemp(tmp.getAbsolutePath(), "bomb.docx", bos.toByteArray());
            eq(null, DocumentTextExtractor.extractOfficeText(f), "高压缩率 docx 应被拒绝");
        });
        test("DocumentTextExtractor.extractOdfText", () -> {
            byte[] zip = zipOf(new String[][]{
                    {"mimetype", "application/vnd.oasis.opendocument.text"},
                    {"content.xml", "<office:document-content><text:p>第一段</text:p>"
                            + "<text:p>第二段 &amp; 更多</text:p></office:document-content>"}
            });
            File f = writeTemp(tmp.getAbsolutePath(), "t.odt", zip);
            String text = DocumentTextExtractor.extractOdfText(f);
            check(text != null && text.contains("第一段") && text.contains("第二段 & 更多"), "odt 文本: " + text);
            check(text.contains("\n"), "段落之间应有换行");
        });
        test("DocumentTextExtractor.extractEpubText", () -> {
            byte[] zip = zipOf(new String[][]{
                    {"mimetype", "application/epub+zip"},
                    {"OEBPS/chapter1.xhtml", "<html><body><h1>Chapter One</h1><p>第一回 &nbsp;开始</p></body></html>"}
            });
            File f = writeTemp(tmp.getAbsolutePath(), "t.epub", zip);
            String text = DocumentTextExtractor.extractEpubText(f);
            check(text != null && text.contains("Chapter One") && text.contains("第一回"), "epub 文本: " + text);
        });
        test("DocumentTextExtractor.extractLegacyOfficeText", () -> {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bos.write("Hello World".getBytes("UTF-16LE"));
            bos.write(new byte[]{0, 0, 0, 0});
            bos.write("第二段文字".getBytes("UTF-16LE"));
            File f = writeTemp(tmp.getAbsolutePath(), "t.doc", bos.toByteArray());
            String text = DocumentTextExtractor.extractLegacyOfficeText(f);
            check(text != null && text.contains("Hello World") && text.contains("第二段文字"), "legacy 文本: " + text);
        });
        test("DocumentTextExtractor.readText(UTF-8 / GBK / 超限)", () -> {
            File u = writeTemp(tmp.getAbsolutePath(), "u.txt", "你好，青橙".getBytes(StandardCharsets.UTF_8));
            eq("你好，青橙", DocumentTextExtractor.readText(u), "UTF-8");
            File g = writeTemp(tmp.getAbsolutePath(), "g.txt", "中文GBK内容".getBytes(Charset.forName("GBK")));
            eq("中文GBK内容", DocumentTextExtractor.readText(g), "GBK 自动识别");
            eq(null, DocumentTextExtractor.readText(null), "null 安全");
        });
    }

    // ============================================================
    //  4) PdfBudget
    // ============================================================

    private static void testPdfBudget() {
        test("PdfBudget.pagesToRender", () -> {
            eqNum(0, PdfBudget.pagesToRender(0), "0 页");
            eqNum(0, PdfBudget.pagesToRender(-5), "负数");
            eqNum(50, PdfBudget.pagesToRender(50), "50 页");
            eqNum(200, PdfBudget.pagesToRender(230), "230 页截到 200");
            eqNum(200, PdfBudget.pagesToRender(Integer.MAX_VALUE), "极大值");
        });
        test("PdfBudget.fitPagePixels 普通页面不缩", () -> {
            long[] p = PdfBudget.fitPagePixels(612, 792, 2);
            eqNum(1224, p[0], "宽");
            eqNum(1584, p[1], "高");
        });
        test("PdfBudget.fitPagePixels 超大页面等比降采样到 8M 像素内", () -> {
            long[] p = PdfBudget.fitPagePixels(20000, 20000, 2);
            long pixels = p[0] * p[1];
            check(pixels <= PdfBudget.MAX_PAGE_PIXELS, "单页像素应 ≤ 8M，实际 " + pixels);
            check(pixels > PdfBudget.MAX_PAGE_PIXELS / 2, "不应过度缩小，实际 " + pixels);
            near(1.0, (double) p[0] / p[1], 0.01, "宽高比保持");
        });
        test("PdfBudget.fitsBudget 边界", () -> {
            check(PdfBudget.fitsBudget(0, 2000, 2000), "0 + 4M 应通过");
            check(PdfBudget.fitsBudget(44_000_000L, 2000, 2000), "44M + 4M = 48M 刚好通过");
            check(!PdfBudget.fitsBudget(44_000_001L, 2000, 2000), "44M+1 + 4M 应拒绝");
            check(!PdfBudget.fitsBudget(0, 100_000, 100_000), "单页超限应拒绝");
            check(!PdfBudget.fitsBudget(-1, 10, 10), "负数已用应拒绝");
            check(!PdfBudget.fitsBudget(0, 0, 10), "零尺寸应拒绝");
        });
        test("PdfBudget.A4 页面(612x792 @2x)总预算最多 24 页", () -> {
            long total = 0;
            int rendered = 0;
            long[] p = PdfBudget.fitPagePixels(612, 792, PdfBudget.DEFAULT_SCALE);
            for (int i = 0; i < PdfBudget.pagesToRender(500); i++) {
                if (!PdfBudget.fitsBudget(total, p[0], p[1])) {
                    break;
                }
                total += p[0] * p[1];
                rendered++;
            }
            eqNum(24, rendered, "48M / 1.937M = 24 页");
            check(total <= PdfBudget.MAX_TOTAL_PIXELS, "总像素不超预算");
        });
    }

    // ============================================================
    //  5) ImageBudget
    // ============================================================

    private static void testImageBudget() {
        test("ImageBudget.withinBudget", () -> {
            check(ImageBudget.withinBudget(4000, 3000), "12MP 通过");
            check(!ImageBudget.withinBudget(10000, 5000), "50MP 超限");
            check(!ImageBudget.withinBudget(13000, 100), "单边 13000 超限");
            check(ImageBudget.withinBudget(0, 0), "非法尺寸不触发缩放");
        });
        test("ImageBudget.sampleSize", () -> {
            eqNum(1, ImageBudget.sampleSize(4000, 3000), "小图不变");
            eqNum(2, ImageBudget.sampleSize(8000, 6000), "48MP 降到 1/2（12MP ≤ 20MP）");
            eqNum(32, ImageBudget.sampleSize(100000, 100000), "极大图降到 1/32");
            check(ImageBudget.sampleSize(500, 100) == 1, "细长小图不变");
            int big = ImageBudget.sampleSize(100000, 100000);
            check(big <= ImageBudget.MAX_SAMPLE && big >= 2, "极大图 sample 应在 2..64");
        });
        test("ImageBudget.scaleRatio", () -> {
            near(1.0, ImageBudget.scaleRatio(4000, 3000), 1e-9, "12MP 不缩");
            near(Math.sqrt(40.0 / 128.0), ImageBudget.scaleRatio(16000, 8000), 1e-9, "128MP 按面积缩");
            near(12000.0 / 20000.0, ImageBudget.scaleRatio(20000, 1000), 1e-9, "20000 宽按单边缩");
            double r = ImageBudget.scaleRatio(16000, 8000);
            check((long) (16000 * r) * (long) (8000 * r) <= ImageBudget.MAX_PIXELS, "缩放后像素 ≤ 40M");
        });
    }

    // ============================================================
    //  6) ImageHtml（图片查看页：双击切换适应/原始大小）
    // ============================================================

    private static void testImageHtml() {
        test("ImageHtml.包含双击切换与两种模式样式", () -> {
            String html = ImageHtml.build("https://qc.local/files/a.png");
            check(html.contains("<img id=\"qcimg\" src=\"https://qc.local/files/a.png\""), "图片地址");
            check(html.contains("class=\"fit\""), "默认适应屏幕");
            check(html.contains("body.actual img{max-width:none;max-height:none;"), "原始大小样式");
            check(html.contains("addEventListener('dblclick'"), "dblclick 监听");
            check(html.contains("addEventListener('touchend'"), "触摸双击兜底");
            check(html.contains("mode=(mode==='fit')?'actual':'fit'"), "切换逻辑");
            check(html.contains("原始大小"), "提示文案");
            check(html.contains("适应屏幕"), "提示文案");
            check(html.contains("maximum-scale=8.0"), "仍允许双指缩放");
        });
        test("ImageHtml.转义图片地址与空值", () -> {
            String html = ImageHtml.build("https://a/b\"><script>");
            // 注意：页面本身带一段正常的 <script>，所以这里检查的是注入地址有没有逃出 src 属性
            check(!html.contains("src=\"https://a/b\">"), "地址里的引号必须转义，不能逃出属性");
            check(html.contains("src=\"https://a/b&quot;&gt;&lt;script&gt;\""), "转义结果");
            check(ImageHtml.build(null).contains("src=\"\""), "null 地址安全");
        });
    }

    // ============================================================
    //  7) UpdatePolicy（UpdateChecker.isAllowedHttpsUrl / isSha256Hex）
    // ============================================================

    private static void testUpdatePolicy() {
        test("UpdatePolicy.isAllowedHost", () -> {
            check(UpdatePolicy.isAllowedHost("www.myqykj.com"), "myqykj");
            check(UpdatePolicy.isAllowedHost("qy69.cn"), "qy69");
            check(UpdatePolicy.isAllowedHost("WWW.QY69.CN"), "大小写不敏感");
            check(!UpdatePolicy.isAllowedHost("myqykj.com.evil.com"), "后缀混淆");
            check(!UpdatePolicy.isAllowedHost("cdn.myqykj.com"), "子域名不放行");
            check(!UpdatePolicy.isAllowedHost("evil.com"), "外部域名");
            check(!UpdatePolicy.isAllowedHost(null), "null");
        });
        test("UpdatePolicy.isAllowedHttpsUrl 合法地址", () -> {
            check(UpdatePolicy.isAllowedHttpsUrl("https://www.myqykj.com/qingcheng/version.json", false), "version.json");
            check(UpdatePolicy.isAllowedHttpsUrl("https://qy69.cn/downloads/qingcheng-browser-v1.3.0.apk", true), "apk");
            check(UpdatePolicy.isAllowedHttpsUrl("https://www.myqykj.com/downloads/app.APK?t=1", true), "大写后缀+查询串");
            check(!UpdatePolicy.isAllowedHttpsUrl("https://www.myqykj.com/qingcheng/version.json", true), "非 apk 路径 requireApk 应拒");
        });
        test("UpdatePolicy.isAllowedHttpsUrl 非法地址", () -> {
            check(!UpdatePolicy.isAllowedHttpsUrl("http://www.myqykj.com/qingcheng/version.json", false), "非 HTTPS");
            check(!UpdatePolicy.isAllowedHttpsUrl("https://www.myqykj.com.evil.com/a.apk", true), "域名后缀混淆");
            check(!UpdatePolicy.isAllowedHttpsUrl("https://www.myqykj.com@evil.com/a.apk", true), "userInfo 混淆");
            check(!UpdatePolicy.isAllowedHttpsUrl("https://evil.com/?u=https://www.myqykj.com/a.apk", true), "参数里夹带");
            check(!UpdatePolicy.isAllowedHttpsUrl("ftp://www.myqykj.com/a.apk", true), "ftp");
            check(!UpdatePolicy.isAllowedHttpsUrl("javascript:alert(1)", false), "javascript");
            check(!UpdatePolicy.isAllowedHttpsUrl("file:///data/local/tmp/a.apk", true), "file");
            check(!UpdatePolicy.isAllowedHttpsUrl("", false), "空串");
            check(!UpdatePolicy.isAllowedHttpsUrl(null, false), "null");
            StringBuilder longUrl = new StringBuilder("https://www.myqykj.com/");
            while (longUrl.length() <= UpdatePolicy.MAX_URL_LENGTH) {
                longUrl.append('a');
            }
            check(!UpdatePolicy.isAllowedHttpsUrl(longUrl.toString(), false), "超长地址");
        });
        test("UpdatePolicy.isSha256Hex", () -> {
            String ok = "497cc80e083bd11988d1a4faa2c282ce9d7f208678a47a69dabf2d1ed5b9dd31";
            check(UpdatePolicy.isSha256Hex(ok), "真实摘要");
            check(UpdatePolicy.isSha256Hex(ok.toUpperCase()), "大写也可");
            check(UpdatePolicy.isSha256Hex("0000000000000000000000000000000000000000000000000000000000000000"), "全 0");
            check(!UpdatePolicy.isSha256Hex(ok.substring(1)), "63 位");
            check(!UpdatePolicy.isSha256Hex(ok + "0"), "65 位");
            check(!UpdatePolicy.isSha256Hex(ok.substring(0, 63) + "g"), "非十六进制字符");
            check(!UpdatePolicy.isSha256Hex(" " + ok.substring(1)), "含空格");
            check(!UpdatePolicy.isSha256Hex(null), "null");
            check(!UpdatePolicy.isSha256Hex(""), "空串");
        });
        test("UpdatePolicy.readLimited", () -> {
            byte[] data = "0123456789".getBytes(StandardCharsets.UTF_8);
            check(Arrays.equals(data, UpdatePolicy.readLimited(new ByteArrayInputStream(data), 10)), "刚好等于上限可读");
            byte[] d2 = UpdatePolicy.readLimited(new ByteArrayInputStream(data), 5);
            check(d2 == null, "超过上限返回 null");
            check(UpdatePolicy.readLimited(null, 5) == null, "null 输入流");
            // 超限后流必须已关闭
            final boolean[] closed = {false};
            InputStream in = new ByteArrayInputStream(data) {
                @Override
                public void close() {
                    closed[0] = true;
                    try {
                        super.close();
                    } catch (java.io.IOException ignored) {
                    }
                }
            };
            UpdatePolicy.readLimited(in, 3);
            check(closed[0], "超限也必须关闭流");
        });
        test("UpdatePolicy.sanitizeApkName", () -> {
            eq("x.apk", UpdatePolicy.sanitizeApkName("../../evil/../x.apk", "1.3.0"), "去掉路径");
            eq("bad_name_.apk", UpdatePolicy.sanitizeApkName("bad:name?.apk", "1.3.0"), "危险字符替换");
            eq("青橙浏览器-v1.3.0.apk", UpdatePolicy.sanitizeApkName("noext.txt", "1.3.0"), "非 apk 用默认名");
            eq("青橙浏览器-v1.3.0.apk", UpdatePolicy.sanitizeApkName("", "1.3.0"), "空名用默认名");
            eq("青橙浏览器-v1.3.0.apk", UpdatePolicy.sanitizeApkName(null, "1.3.0"), "null 用默认名");
            eq("青橙浏览器-v1.3.0.apk", UpdatePolicy.sanitizeApkName(".hidden.apk", "1.3.0"), "点开头用默认名");
            String longName = UpdatePolicy.sanitizeApkName("a".repeat(200) + ".apk", "1.3.0");
            check(longName.length() <= 80 && longName.endsWith(".apk"), "超长名截断到 80 内: " + longName.length());
        });
    }

    // ============================================================
    //  8) FormBookCodec（FormBook 迁移）
    // ============================================================

    private static String legacyEncode(String plain) {
        byte[] b = plain.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (b[i] ^ FormBookCodec.LEGACY_MASK);
        }
        return B64.encode(b);
    }

    private static void testFormBookCodec() {
        test("FormBookCodec.legacyDecode 老格式密码解码", () -> {
            String plain = "P@ssw0rd 密码!";
            eq(plain, FormBookCodec.legacyDecode(legacyEncode(plain)), "异或+Base64 往返");
            eq("", FormBookCodec.legacyDecode(null), "null");
            eq("", FormBookCodec.legacyDecode(""), "空串");
            eq("", FormBookCodec.legacyDecode("!!!非法base64!!!"), "非法输入返回空串不抛异常");
        });
        test("FormBookCodec.isEncrypted / isLegacy", () -> {
            check(FormBookCodec.isEncrypted("v2:abc"), "v2 密文");
            check(!FormBookCodec.isEncrypted("{\"u\":\"a\"}"), "老 JSON 不是密文");
            check(!FormBookCodec.isEncrypted(null), "null");
            check(FormBookCodec.isLegacy("{\"u\":\"a\",\"p\":\"x\",\"t\":\"\"}"), "老 JSON 是老格式");
            check(!FormBookCodec.isLegacy("v2:abc"), "v2 不是老格式");
            check(!FormBookCodec.isLegacy(""), "空串不是老格式");
            check(!FormBookCodec.isLegacy(null), "null 不是老格式");
        });
        test("FormBookCodec.migrationDecision 迁移决策", () -> {
            String legacy = "{\"u\":\"张三\",\"p\":\"xxx\",\"t\":\"\"}";
            eqNum(FormBookCodec.DECISION_REPLACE, FormBookCodec.migrationDecision(legacy, "v2:AAAA"), "老数据+合法密文 → 覆盖");
            eqNum(FormBookCodec.DECISION_KEEP, FormBookCodec.migrationDecision(legacy, "v2:"), "只有前缀 → 保留老数据");
            eqNum(FormBookCodec.DECISION_KEEP, FormBookCodec.migrationDecision(legacy, null), "加密失败(null) → 保留");
            eqNum(FormBookCodec.DECISION_KEEP, FormBookCodec.migrationDecision(legacy, "plaintext"), "非 v2 结果 → 保留");
            eqNum(FormBookCodec.DECISION_SKIP, FormBookCodec.migrationDecision("v2:AAAA", "v2:BBBB"), "已是新格式 → 跳过");
            eqNum(FormBookCodec.DECISION_SKIP, FormBookCodec.migrationDecision("", "v2:AAAA"), "空值 → 跳过");
            eqNum(FormBookCodec.DECISION_SKIP, FormBookCodec.migrationDecision(null, "v2:AAAA"), "null → 跳过");
        });
        test("FormBookCodec.payloadJson / parsePayload 往返（含特殊字符）", () -> {
            String u = "张\"三\\李";
            String p = "密码\n换行\t制表\"引号\"\\反斜杠";
            String t = "13800000000";
            String json = FormBookCodec.payloadJson(u, p, t);
            FormBookCodec.Fields f = FormBookCodec.parsePayload(json);
            eq(u, f.user, "账号");
            eq(p, f.pass, "密码");
            eq(t, f.phone, "手机号");
            eq("{\"u\":\"\",\"p\":\"\",\"t\":\"\"}", FormBookCodec.payloadJson(null, null, null), "null 字段输出空串");
        });
        test("FormBookCodec.parsePayload 容错", () -> {
            FormBookCodec.Fields a = FormBookCodec.parsePayload("{\"u\":\"张三\",\"p\":\"abc\",\"t\":123}");
            eq("张三", a.user, "数字手机号按缺失处理");
            eq("abc", a.pass, "密码");
            eq("", a.phone, "数字 t 不解析");
            FormBookCodec.Fields b = FormBookCodec.parsePayload("{\"x\":{\"a\":\"u\"},\"u\":\"real\",\"p\":true}");
            eq("real", b.user, "跳过嵌套对象后仍能解析后续字段");
            eq("", b.pass, "布尔值按空串");
            FormBookCodec.Fields c = FormBookCodec.parsePayload("not a json");
            eq("", c.user, "非法 JSON");
            eq("", c.pass, "非法 JSON");
            eq("", c.phone, "非法 JSON");
            FormBookCodec.Fields d = FormBookCodec.parsePayload(null);
            eq("", d.user, "null 安全");
        });
    }

    // ============================================================
    //  9) PreviewRedirectPolicy（Previewer 重定向）
    // ============================================================

    private static void testPreviewRedirectPolicy() {
        test("PreviewRedirectPolicy.originOf", () -> {
            eq("https://a.com", PreviewRedirectPolicy.originOf("https://A.com:443/x/y.pdf"), "默认 443 省略");
            eq("https://a.com", PreviewRedirectPolicy.originOf("https://a.com/x"), "无端口");
            eq("http://a.com", PreviewRedirectPolicy.originOf("http://a.com:80/x"), "默认 80 省略");
            eq("http://a.com:8080", PreviewRedirectPolicy.originOf("http://a.com:8080/x"), "非默认端口保留");
            eq("https://a.com:8443", PreviewRedirectPolicy.originOf("https://a.com:8443/x"), "https 8443");
            eq(null, PreviewRedirectPolicy.originOf("ftp://a.com/x"), "ftp 不允许");
            eq(null, PreviewRedirectPolicy.originOf("javascript:alert(1)"), "javascript 不允许");
            eq(null, PreviewRedirectPolicy.originOf("data:text/html,hi"), "data 不允许");
            eq(null, PreviewRedirectPolicy.originOf("https:///nohost"), "无主机");
            eq(null, PreviewRedirectPolicy.originOf(""), "空串");
            eq(null, PreviewRedirectPolicy.originOf(null), "null");
        });
        test("PreviewRedirectPolicy.maySendSensitive（同源+不降级）", () -> {
            String start = "https://a.com";
            check(PreviewRedirectPolicy.maySendSensitive(start, true, "https://a.com", "https://a.com/x"), "同源 https 允许");
            check(!PreviewRedirectPolicy.maySendSensitive(start, true, "https://b.com", "https://b.com/x"), "跨域剥离");
            check(!PreviewRedirectPolicy.maySendSensitive(start, true, "https://a.com:8443", "https://a.com:8443/x"), "换端口算跨源");
            check(!PreviewRedirectPolicy.maySendSensitive(start, true, "http://a.com", "http://a.com/x"), "https→http 降级剥离");
            check(PreviewRedirectPolicy.maySendSensitive("http://a.com", false, "http://a.com", "http://a.com/x"), "http 同源不降级允许");
            check(!PreviewRedirectPolicy.maySendSensitive(start, true, null, "https://a.com/x"), "解析失败剥离");
            check(!PreviewRedirectPolicy.maySendSensitive(null, false, "https://a.com", "https://a.com/x"), "无起始源剥离");
        });
        test("PreviewRedirectPolicy.resolveNext", () -> {
            String cur = "https://a.com/dir/sub/a.pdf";
            eq("https://a.com/b.pdf", PreviewRedirectPolicy.resolveNext(cur, "/b.pdf"), "绝对路径");
            eq("https://a.com/dir/c.pdf", PreviewRedirectPolicy.resolveNext(cur, "../c.pdf"), "相对上级");
            eq("https://a.com/dir/sub/d.pdf", PreviewRedirectPolicy.resolveNext(cur, "d.pdf"), "同目录");
            eq("https://cdn.x/a.pdf", PreviewRedirectPolicy.resolveNext(cur, "//cdn.x/a.pdf"), "协议相对");
            eq("http://a.com/b.pdf", PreviewRedirectPolicy.resolveNext(cur, "http://a.com/b.pdf"), "降级目标本身合法（由敏感头策略拦截）");
            eq(null, PreviewRedirectPolicy.resolveNext(cur, "javascript:alert(1)"), "javascript 拒绝");
            eq(null, PreviewRedirectPolicy.resolveNext(cur, "file:///etc/passwd"), "file 拒绝");
            eq(null, PreviewRedirectPolicy.resolveNext(cur, "data:text/html,x"), "data 拒绝");
            eq(null, PreviewRedirectPolicy.resolveNext(cur, ""), "空 Location");
            eq(null, PreviewRedirectPolicy.resolveNext(cur, null), "null Location");
        });
        test("PreviewRedirectPolicy.isLoop（循环跳转）", () -> {
            Set<String> visited = new HashSet<>();
            check(!PreviewRedirectPolicy.isLoop(visited, "https://a.com/1"), "首次不是循环");
            visited.add("https://a.com/1");
            check(PreviewRedirectPolicy.isLoop(visited, "https://a.com/1"), "重复即循环");
            check(!PreviewRedirectPolicy.isLoop(visited, "https://a.com/2"), "不同地址不是循环");
            check(PreviewRedirectPolicy.isLoop(null, "https://a.com/1"), "visited 为 null 视为异常终止");
            check(PreviewRedirectPolicy.isLoop(visited, null), "url 为 null 视为异常终止");
        });
        test("PreviewRedirectPolicy.isRedirectCode / 次数上限", () -> {
            for (int c : new int[]{301, 302, 303, 307, 308}) {
                check(PreviewRedirectPolicy.isRedirectCode(c), c + " 是重定向");
            }
            for (int c : new int[]{200, 204, 300, 304, 400, 404, 500}) {
                check(!PreviewRedirectPolicy.isRedirectCode(c), c + " 不是重定向");
            }
            eqNum(5, PreviewRedirectPolicy.MAX_REDIRECTS, "最多 5 跳");
        });
        test("PreviewRedirectPolicy.模拟跳转链（循环/超限终止）", () -> {
            // 正常 3 跳：/1 → /2 → /3 → /4
            String cur = "https://a.com/1";
            Set<String> visited = new HashSet<>();
            int hops = 0;
            String target = "https://a.com/4";
            while (hops < 10) {
                if (PreviewRedirectPolicy.isLoop(visited, cur)) {
                    cur = null;
                    break;
                }
                visited.add(cur);
                if (cur.equals(target)) {
                    break;
                }
                if (hops >= PreviewRedirectPolicy.MAX_REDIRECTS) {
                    cur = null;
                    break;
                }
                hops++;
                cur = PreviewRedirectPolicy.resolveNext(cur, "/" + (hops + 1));
            }
            eq("https://a.com/4", cur, "正常链到达终点");
            eqNum(3, hops, "3 次跳转");

            // 循环跳转：/a → /b → /a
            Set<String> seen = new HashSet<>();
            String a = "https://a.com/a";
            check(!PreviewRedirectPolicy.isLoop(seen, a), "a 首次");
            seen.add(a);
            String b = PreviewRedirectPolicy.resolveNext(a, "/b");
            check(!PreviewRedirectPolicy.isLoop(seen, b), "b 首次");
            seen.add(b);
            String back = PreviewRedirectPolicy.resolveNext(b, "/a");
            check(PreviewRedirectPolicy.isLoop(seen, back), "回到 a 应识别为循环");
        });
    }

    // ============================================================
    //  10) BlobCodec（QCBlob dataURL 大小上限 + blob 保存命名）
    // ============================================================

    private static void testBlobCodec() {
        test("BlobCodec.checkBlobPayload（Native 端大小上限）", () -> {
            eq(null, BlobCodec.checkBlobPayload("{\"data\":\"data:text/plain,a\"}"), "小内容通过");
            eq("内容格式异常，无法保存", BlobCodec.checkBlobPayload(null), "null");
            eq("内容格式异常，无法保存", BlobCodec.checkBlobPayload(""), "空串");
            // 构造刚超上限的 payload（只测长度判定，不解析）
            int over = BlobCodec.MAX_BLOB_PAYLOAD_CHARS + 1;
            char[] big = new char[over];
            Arrays.fill(big, 'a');
            eq(BlobCodec.MSG_TOO_BIG, BlobCodec.checkBlobPayload(new String(big)), "超上限拒绝并提示 20MB");
            char[] exact = new char[BlobCodec.MAX_BLOB_PAYLOAD_CHARS];
            Arrays.fill(exact, 'b');
            eq(null, BlobCodec.checkBlobPayload(new String(exact)), "刚好等于上限放行（交给后续校验）");
        });
        test("BlobCodec.checkBlobDataUrl", () -> {
            eq(null, BlobCodec.checkBlobDataUrl("data:image/png;base64,AAAA"), "合法 dataURL");
            eq("内容格式异常，无法保存", BlobCodec.checkBlobDataUrl("https://a.com/x"), "非 data: 开头");
            eq("内容格式异常，无法保存", BlobCodec.checkBlobDataUrl(null), "null");
            eq(BlobCodec.MSG_TOO_BIG, BlobCodec.checkBlobDataUrl("data:," + "x".repeat(BlobCodec.MAX_BLOB_DATAURL_CHARS)), "dataURL 超上限");
            // 20MB 原始字节的 dataURL 长度应在上限之内（保证 JS 侧正常内容不被误杀）
            long b64Len = (BlobCodec.MAX_BLOB_BYTES + 2) / 3 * 4;
            check(b64Len + 64 < BlobCodec.MAX_BLOB_DATAURL_CHARS, "20MB 原文的 Base64 长度必须小于上限");
            check(BlobCodec.MAX_BLOB_PAYLOAD_CHARS > BlobCodec.MAX_BLOB_DATAURL_CHARS, "payload 上限需大于 dataURL 上限");
        });
        test("BlobCodec.decodeDataUrl base64 / 纯文本 / 错误", () -> {
            byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
            BlobCodec.Decoded d = BlobCodec.decodeDataUrl("data:image/png;base64," + B64.encode(png));
            check(d.ok, "png 应解码成功: " + d.error);
            eq("image/png", d.mime, "mime");
            check(Arrays.equals(png, d.bytes), "字节一致");
            BlobCodec.Decoded t = BlobCodec.decodeDataUrl("data:text/plain,hello%20world");
            check(t.ok, "纯文本应解码成功");
            eq("text/plain", t.mime, "文本 mime");
            eq("hello world", new String(t.bytes, StandardCharsets.UTF_8), "URL 解码");
            BlobCodec.Decoded noMime = BlobCodec.decodeDataUrl("data:;base64," + B64.encode(png));
            check(noMime.ok, "无 mime 应成功");
            eq("image/png", noMime.mime, "按文件头嗅探");
            check(!BlobCodec.decodeDataUrl("no-comma").ok, "没有逗号应失败");
            check(!BlobCodec.decodeDataUrl("data:image/png;base64,!!!").ok, "非法 base64 应失败");
            check(!BlobCodec.decodeDataUrl("data:text/plain,").ok, "空内容应失败");
            check(!BlobCodec.decodeDataUrl("data:image/png;base64," + B64.encode(png), 10).ok, "超过 maxChars 应失败");
            check(!BlobCodec.decodeDataUrl(null).ok, "null 应失败");
        });
        test("BlobCodec.sniffMime", () -> {
            eq("image/png", BlobCodec.sniffMime(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0}), "PNG");
            eq("image/jpeg", BlobCodec.sniffMime(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}), "JPEG");
            eq("image/gif", BlobCodec.sniffMime("GIF89a".getBytes(StandardCharsets.US_ASCII)), "GIF");
            eq("image/webp", BlobCodec.sniffMime("RIFF0000WEBPVP8 ".getBytes(StandardCharsets.US_ASCII)), "WEBP");
            eq("image/bmp", BlobCodec.sniffMime(new byte[]{'B', 'M', 0, 0}), "BMP");
            eq("application/octet-stream", BlobCodec.sniffMime(new byte[]{1, 2, 3, 4}), "未知");
            eq("application/octet-stream", BlobCodec.sniffMime(null), "null");
        });
        test("BlobCodec.extForMime / guessExtension", () -> {
            eq(".png", BlobCodec.extForMime("image/png"), "png");
            eq(".jpg", BlobCodec.extForMime("image/jpeg"), "jpeg");
            eq(".jpg", BlobCodec.extForMime("image/jpg"), "jpg");
            eq(".svg", BlobCodec.extForMime("image/svg+xml"), "svg");
            eq(".apk", BlobCodec.guessExtension("application/vnd.android.package-archive"), "apk");
            eq(".mp4", BlobCodec.guessExtension("video/mp4"), "mp4");
            eq(".pdf", BlobCodec.guessExtension("application/pdf"), "pdf");
            eq(".bin", BlobCodec.guessExtension(null), "null");
        });
        test("BlobCodec.buildSaveName", () -> {
            String stamp = "20261224_120000";
            eq("图片_20261224_120000.png", BlobCodec.buildSaveName(null, "image/png", stamp), "默认图片名");
            eq("文件_20261224_120000.pdf", BlobCodec.buildSaveName("", "application/pdf", stamp), "默认文件名");
            eq("a_b_c.png", BlobCodec.buildSaveName("a/b:c", "image/png", stamp), "非法字符替换");
            eq("report.pdf", BlobCodec.buildSaveName("report", "application/pdf", stamp), "无后缀补全");
            eq("报表.xlsx", BlobCodec.buildSaveName("报表.xlsx", "application/octet-stream", stamp), "已有后缀保留");
            eq("x.bin", BlobCodec.buildSaveName("x", null, stamp), "无 mime");
        });
        test("BlobCodec.nextName", () -> {
            eq("a (2).apk", BlobCodec.nextName("a.apk"), "首次重名");
            eq("a (3).apk", BlobCodec.nextName("a (2).apk"), "继续递增");
            eq("noext (2)", BlobCodec.nextName("noext"), "无后缀");
            eq("file", BlobCodec.nextName(null), "null 安全");
            String second = BlobCodec.nextName(BlobCodec.nextName("a.apk"));
            eq("a (3).apk", second, "连续两次递增");
            check(!second.equals(BlobCodec.nextName("a.apk")), "与第一次结果不同");
        });
    }

    // ============================================================
    //  11) DownloadNaming
    // ============================================================

    private static void testDownloadNaming() {
        test("DownloadNaming.normalizeUrl / lastPathSegment", () -> {
            eq("https://a.com/x", DownloadNaming.normalizeUrl("https://a.com/x#frag"), "去掉锚点");
            eq("", DownloadNaming.normalizeUrl(null), "null");
            eq("file.apk", DownloadNaming.lastPathSegment("https://a.com/dir/file.apk?t=1#h"), "带查询串");
            eq(null, DownloadNaming.lastPathSegment("https://a.com/"), "只有根路径");
            eq(null, DownloadNaming.lastPathSegment("https://a.com"), "无路径");
            eq(null, DownloadNaming.lastPathSegment(null), "null");
        });
        test("DownloadNaming.decodeFileName", () -> {
            eq("文件.docx", DownloadNaming.decodeFileName("%E6%96%87%E4%BB%B6.docx"), "UTF-8 百分号编码");
            eq("文档.txt", DownloadNaming.decodeFileName("%CE%C4%B5%B5.txt"), "GBK 百分号编码");
            eq("a+b.txt", DownloadNaming.decodeFileName("a+b.txt"), "加号保留");
            eq("报告.pdf", DownloadNaming.decodeFileName("\"%E6%8A%A5%E5%91%8A.pdf\""), "去掉两头引号");
            eq(null, DownloadNaming.decodeFileName(null), "null");
        });
        test("DownloadNaming.parseFileName 优先级", () -> {
            long now = 1700000000000L;
            // 1) linkName 最优先
            eq("网页名.zip", DownloadNaming.parseFileName("网页名.zip",
                    "attachment; filename=\"server.pdf\"", "https://a.com/x.bin", "application/zip", now), "linkName 优先");
            // 2) Content-Disposition
            eq("report.pdf", DownloadNaming.parseFileName(null,
                    "attachment; filename=\"report.pdf\"", "https://a.com/x", "application/pdf", now), "普通 filename");
            eq("报告.pdf", DownloadNaming.parseFileName(null,
                    "attachment; filename*=UTF-8''%E6%8A%A5%E5%91%8A.pdf", "https://a.com/x", "application/pdf", now), "filename*");
            // 3) URL 最后一段
            eq("文件.docx", DownloadNaming.parseFileName(null, null,
                    "https://a.com/d/%E6%96%87%E4%BB%B6.docx?x=1", "application/msword", now), "URL 段解码");
            // 4) 兜底
            eq("download_1700000000000.pdf", DownloadNaming.parseFileName(null, null,
                    "https://a.com/", "application/pdf", now), "兜底 download_时间戳 + 后缀");
            eq("download_1700000000000.bin", DownloadNaming.parseFileName(null, null,
                    "https://a.com", null, now), "完全无信息时按未知类型补 .bin");
        });
        test("DownloadNaming.parseFileName 清洗与补后缀", () -> {
            long now = 1L;
            eq("a_b_.pdf", DownloadNaming.parseFileName("a/b?.pdf", null, null, null, now), "非法字符替换");
            eq("manual.apk", DownloadNaming.parseFileName("manual", null, null,
                    "application/vnd.android.package-archive", now), "按 mime 补 .apk");
            eq("x.png", DownloadNaming.parseFileName("x", null, null, "image/png", now), "按 mime 补 .png");
            eq("名.bin", DownloadNaming.parseFileName("名", null, null, "text/plain", now), "无后缀按 mime 补后缀");
        });
    }

    // ============================================================
    //  12) DeskStateMachine（鼠标状态机）
    // ============================================================

    private static void testDeskStateMachine() {
        test("DeskStateMachine.单指点击循环", () -> {
            State s = State.IDLE;
            s = DeskStateMachine.next(s, Event.DOWN);
            eq(State.PRESSED, s, "按下 → PRESSED");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "松手 → IDLE");
        });
        test("DeskStateMachine.单指拖光标循环", () -> {
            State s = DeskStateMachine.next(State.IDLE, Event.DOWN);
            s = DeskStateMachine.next(s, Event.MOVE_SLOP);
            eq(State.DRAG_CURSOR, s, "超过容差 → DRAG_CURSOR");
            s = DeskStateMachine.next(s, Event.MOVE_SLOP);
            eq(State.DRAG_CURSOR, s, "持续拖动保持 DRAG_CURSOR");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "松手 → IDLE");
        });
        test("DeskStateMachine.双击按住拖动元素循环（v1.3.2）", () -> {
            State s = DeskStateMachine.next(State.IDLE, Event.DOWN);
            eq(State.PRESSED, s, "第二下按下 → PRESSED");
            s = DeskStateMachine.next(s, Event.MOVE_DRAG);
            eq(State.DRAG_ELEMENT, s, "按住左键拖元素 → DRAG_ELEMENT");
            s = DeskStateMachine.next(s, Event.MOVE_DRAG);
            eq(State.DRAG_ELEMENT, s, "持续拖动保持 DRAG_ELEMENT");
            s = DeskStateMachine.next(s, Event.MOVE_SLOP);
            eq(State.DRAG_ELEMENT, s, "DRAG_ELEMENT 中收到 MOVE_SLOP 不改变状态");
            s = DeskStateMachine.next(s, Event.POINTER_DOWN);
            eq(State.TWO_PENDING, s, "拖元素途中落第二指 → TWO_PENDING");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "松手 → IDLE");
            State s2 = DeskStateMachine.next(DeskStateMachine.next(State.IDLE, Event.DOWN), Event.MOVE_DRAG);
            eq(State.IDLE, DeskStateMachine.next(s2, Event.UP), "拖元素松手 → IDLE");
        });
        test("DeskStateMachine.复制模式选字循环", () -> {
            State s = DeskStateMachine.next(State.IDLE, Event.DOWN);
            s = DeskStateMachine.next(s, Event.MOVE_SELECT);
            eq(State.SELECTING, s, "进入 SELECTING");
            s = DeskStateMachine.next(s, Event.MOVE_SLOP);
            eq(State.SELECTING, s, "SELECTING 中再超出容差不改变状态");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "松手 → IDLE");
        });
        test("DeskStateMachine.双指滚动循环", () -> {
            State s = DeskStateMachine.next(State.IDLE, Event.DOWN);
            s = DeskStateMachine.next(s, Event.POINTER_DOWN);
            eq(State.TWO_PENDING, s, "第二指落下 → TWO_PENDING");
            s = DeskStateMachine.next(s, Event.TWO_SCROLL);
            eq(State.TWO_SCROLL, s, "判定滚动 → TWO_SCROLL");
            s = DeskStateMachine.next(s, Event.POINTER_UP);
            eq(State.TWO_SCROLL, s, "抬起一指仍在本次手势内");
            s = DeskStateMachine.next(s, Event.TWO_PINCH);
            eq(State.TWO_SCROLL, s, "滚动判定后不会再变捏合");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "全部抬起 → IDLE");
        });
        test("DeskStateMachine.双指捏合/转交流程", () -> {
            State s = DeskStateMachine.next(State.IDLE, Event.DOWN);
            s = DeskStateMachine.next(s, Event.POINTER_DOWN);
            s = DeskStateMachine.next(s, Event.TWO_PINCH);
            eq(State.TWO_PINCH, s, "判定捏合 → TWO_PINCH");
            s = DeskStateMachine.next(s, Event.MOVE_SLOP);
            eq(State.TWO_PINCH, s, "转交期间保持 TWO_PINCH");
            s = DeskStateMachine.next(s, Event.POINTER_DOWN);
            eq(State.TWO_PINCH, s, "第三指落下不改变");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "UP → IDLE");
        });
        test("DeskStateMachine.选字中途落第二指 → TWO_PENDING", () -> {
            State s = DeskStateMachine.next(State.PRESSED, Event.MOVE_SELECT);
            s = DeskStateMachine.next(s, Event.POINTER_DOWN);
            eq(State.TWO_PENDING, s, "SELECTING + POINTER_DOWN → TWO_PENDING");
            s = DeskStateMachine.next(s, Event.UP);
            eq(State.IDLE, s, "TWO_PENDING 收到 UP 直接归零 → IDLE");
            s = DeskStateMachine.next(s, Event.RESET);
            eq(State.IDLE, s, "RESET → IDLE");
        });
        test("DeskStateMachine.任意状态收到 DOWN/UP/CANCEL/RESET 的归零规则", () -> {
            for (State st : State.values()) {
                eq(State.PRESSED, DeskStateMachine.next(st, Event.DOWN), st + " + DOWN → PRESSED");
                eq(State.IDLE, DeskStateMachine.next(st, Event.UP), st + " + UP → IDLE");
                eq(State.IDLE, DeskStateMachine.next(st, Event.CANCEL), st + " + CANCEL → IDLE");
                eq(State.IDLE, DeskStateMachine.next(st, Event.RESET), st + " + RESET → IDLE");
                eq(st, DeskStateMachine.next(st, null), st + " + null 事件保持不变");
            }
            eq(State.IDLE, DeskStateMachine.next(null, Event.MOVE_SLOP), "null 状态按 IDLE 处理");
            eq(State.PRESSED, DeskStateMachine.next(null, Event.DOWN), "null 状态 + DOWN → PRESSED");
        });
        test("DeskStateMachine.IDLE 收到其它事件保持不变", () -> {
            Event[] evs = {Event.MOVE_SLOP, Event.MOVE_DRAG, Event.MOVE_SELECT, Event.POINTER_DOWN, Event.TWO_SCROLL, Event.TWO_PINCH, Event.POINTER_UP};
            for (Event ev : evs) {
                eq(State.IDLE, DeskStateMachine.next(State.IDLE, ev), "IDLE + " + ev + " → IDLE");
            }
        });
        test("DeskStateMachine.状态谓词", () -> {
            check(DeskStateMachine.isTwoGesture(State.TWO_PENDING), "TWO_PENDING");
            check(DeskStateMachine.isTwoGesture(State.TWO_SCROLL), "TWO_SCROLL");
            check(DeskStateMachine.isTwoGesture(State.TWO_PINCH), "TWO_PINCH");
            check(!DeskStateMachine.isTwoGesture(State.PRESSED), "PRESSED 不是双指");
            check(!DeskStateMachine.isTwoGesture(State.SELECTING), "SELECTING 不是双指");
            check(DeskStateMachine.isSelecting(State.SELECTING), "SELECTING");
            check(!DeskStateMachine.isSelecting(State.DRAG_CURSOR), "DRAG_CURSOR 不是选字");
            check(DeskStateMachine.isDraggingElement(State.DRAG_ELEMENT), "DRAG_ELEMENT");
            check(!DeskStateMachine.isDraggingElement(State.DRAG_CURSOR), "DRAG_CURSOR 不是拖元素");
            check(!DeskStateMachine.isDraggingElement(State.PRESSED), "PRESSED 不是拖元素");
            check(DeskStateMachine.isStreaming(State.TWO_PINCH), "TWO_PINCH 正在转交");
            check(!DeskStateMachine.isStreaming(State.TWO_PENDING), "TWO_PENDING 还没开始转交");
            check(!DeskStateMachine.isStreaming(State.TWO_SCROLL), "TWO_SCROLL 不是转交");
        });
    }

    // ============================================================
    //  13) DesktopSpec（DesktopProfile 统一配置）
    // ============================================================

    private static void testDesktopSpec() {
        test("DesktopSpec.UA 与 viewport 一致", () -> {
            String ua = DesktopSpec.userAgent();
            check(ua.contains("Windows NT 10.0; Win64; x64"), "Windows UA");
            check(ua.contains("Chrome/" + DesktopSpec.CHROME_FULL), "Chrome 完整版本来自同一常量");
            check(ua.contains("Safari/537.36"), "Safari 尾巴");
            eq("width=1600, user-scalable=yes", DesktopSpec.viewportContent(), "viewport content");
            eq(1600, DesktopSpec.VIEWPORT_WIDTH, "布局宽度 1600");
            check(DesktopSpec.viewportMeta().contains("content=\"" + DesktopSpec.viewportContent() + "\""), "meta 与 content 同源");
            eq(DesktopSpec.VIEWPORT_WIDTH, DesktopSpec.SCREEN_WIDTH, "屏幕宽 = 布局宽");
            eq(900, DesktopSpec.SCREEN_HEIGHT, "屏幕高 900");
        });
        test("DesktopSpec.scalePercentForCssWidth", () -> {
            eqNum(0, DesktopSpec.scalePercentForCssWidth(0f), "0 宽");
            eqNum(0, DesktopSpec.scalePercentForCssWidth(-10f), "负宽");
            eqNum(50, DesktopSpec.scalePercentForCssWidth(800f), "800dp → 50%");
            eqNum(100, DesktopSpec.scalePercentForCssWidth(1600f), "1600dp → 100%");
            eqNum(100, DesktopSpec.scalePercentForCssWidth(2000f), "更宽封顶 100%");
            eqNum(25, DesktopSpec.scalePercentForCssWidth(390f), "390dp 低于下限取 25%");
            eqNum(25, DesktopSpec.scalePercentForCssWidth(200f), "极小宽度取 25%");
            eqNum(68, DesktopSpec.scalePercentForCssWidth(1080f), "1080dp → 68%");
        });
        test("DesktopSpec.Client Hints 同源", () -> {
            String[][] headers = DesktopSpec.clientHintHeaders();
            Set<String> names = new HashSet<>();
            for (String[] h : headers) {
                names.add(h[0]);
                check(h[1] != null && !h[1].isEmpty(), h[0] + " 值不能为空");
            }
            check(names.contains("Sec-CH-UA-Mobile"), "必须覆盖 Sec-CH-UA-Mobile");
            check(names.contains("Sec-CH-UA"), "Sec-CH-UA");
            check(names.contains("Sec-CH-UA-Full-Version-List"), "Full-Version-List");
            check(names.contains("Sec-CH-UA-Platform"), "Platform");
            for (String[] h : headers) {
                if ("Sec-CH-UA-Mobile".equals(h[0])) {
                    eq("?0", h[1], "Mobile 必须是 ?0");
                }
                if ("Sec-CH-UA".equals(h[0])) {
                    eq(DesktopSpec.secChUa(), h[1], "Sec-CH-UA 与 secChUa() 一致");
                }
                if ("Sec-CH-UA-Full-Version-List".equals(h[0])) {
                    eq(DesktopSpec.secChUaFullVersionList(), h[1], "Full-Version-List 一致");
                }
            }
            check(DesktopSpec.secChUa().contains("\"Chromium\";v=\"" + DesktopSpec.CHROME_MAJOR + "\""), "Chromium 版本");
            check(DesktopSpec.secChUaFullVersionList().contains(DesktopSpec.CHROME_FULL), "完整版本");
            eq(DesktopSpec.userAgent(), DesktopSpec.userAgent(), "userAgent 稳定");
        });
        test("DesktopSpec.brandsJs", () -> {
            String shortJs = DesktopSpec.brandsJs(false);
            String fullJs = DesktopSpec.brandsJs(true);
            eq("[{brand:'Chromium',version:'120'},{brand:'Google Chrome',version:'120'},{brand:'Not_A Brand',version:'24'}]",
                    shortJs, "major 版本数组");
            eq("[{brand:'Chromium',version:'120.0.0.0'},{brand:'Google Chrome',version:'120.0.0.0'},{brand:'Not_A Brand',version:'24.0.0.0'}]",
                    fullJs, "完整版本数组");
        });
    }

    // ============================================================
    //  14) DesktopFingerprint（纯 Java，依赖 DesktopSpec）
    // ============================================================

    private static void testDesktopFingerprint() {
        test("DesktopFingerprint.js 使用统一配置（1600/900/Chrome 120/Windows）", () -> {
            String js = DesktopFingerprint.js();
            check(js.contains("var SW=1600,SH=900;"), "屏幕尺寸来自 DesktopSpec");
            check(js.contains("var brandShort=" + DesktopSpec.brandsJs(false) + ";"), "brandShort 来自 DesktopSpec");
            check(js.contains("var brandFull=" + DesktopSpec.brandsJs(true) + ";"), "brandFull 来自 DesktopSpec");
            check(js.contains("var want='width=1600, user-scalable=yes';"), "viewport 来自 DesktopSpec");
            check(js.contains("uaFullVersion:'120.0.0.0'"), "uaFullVersion 来自 DesktopSpec");
            check(js.contains("platform:'Windows'"), "platform");
            check(js.contains("platformVersion:'15.0.0'"), "platformVersion");
            check(!js.contains("1280"), "不应残留旧的 1280 配置");
            check(js.contains("__qcDesktopFp"), "幂等标记");
        });
        test("DesktopFingerprint.injectIntoHtml", () -> {
            String html = "<html><head><title>t</title></head><body>hi</body></html>";
            String out = DesktopFingerprint.injectIntoHtml(html);
            check(out != null && out.contains("__qcDesktopFp"), "应注入脚本");
            int headEnd = out.indexOf("<head>") + "<head>".length();
            check(out.indexOf("<script") >= headEnd, "脚本插在 head 之后");
            check(out.endsWith("</body></html>"), "原内容保留");
            eq(null, DesktopFingerprint.injectIntoHtml(null), "null 安全");
        });
    }

    // ============================================================
    //  15) TranslateConfig（v1.4.0 AI 翻译纯逻辑）
    // ============================================================

    private static void testTranslateConfig() {
        test("TranslateConfig.语言表", () -> {
            eq("auto", TranslateConfig.SOURCE_LANGUAGES[0].code, "源语言第一个是自动检测");
            eq("自动检测", TranslateConfig.SOURCE_LANGUAGES[0].label, "自动检测显示名");
            boolean hasAuto = false;
            for (TranslateConfig.Language l : TranslateConfig.TARGET_LANGUAGES) {
                if ("auto".equals(l.code)) {
                    hasAuto = true;
                }
            }
            check(!hasAuto, "目标语言不能选自动检测");
            eq("zh-CN", TranslateConfig.target("auto").code, "目标语言传 auto 回退成简体中文");
            eq("zh-CN", TranslateConfig.target("不存在").code, "未知目标语言回退成简体中文");
            eq("zh-CN", TranslateConfig.find("不存在").code, "未知源语言回退成简体中文");
            eq("auto", TranslateConfig.find("auto").code, "auto 原样返回");
            eq("English", TranslateConfig.find("en").promptName, "英文 prompt 名");
            eq("简体中文", TranslateConfig.labelOf("zh-CN"), "labelOf");
            eq(TranslateConfig.SOURCE_LANGUAGES.length, TranslateConfig.sourceLabels().length, "源语言标签数量");
            eq(TranslateConfig.TARGET_LANGUAGES.length, TranslateConfig.targetLabels().length, "目标语言标签数量");
        });
        test("TranslateConfig.接口地址归一化", () -> {
            eq("", TranslateConfig.resolveEndpoint(null), "null");
            eq("", TranslateConfig.resolveEndpoint("   "), "空白");
            eq("", TranslateConfig.resolveEndpoint("javascript:alert(1)"), "非 http 协议拒绝");
            eq("", TranslateConfig.resolveEndpoint("ftp://example.com/v1"), "ftp 拒绝");
            eq("", TranslateConfig.resolveEndpoint("https://exa mple.com"), "含空格拒绝");
            eq("", TranslateConfig.resolveEndpoint("https://"), "无主机拒绝");
            eq("https://api.deepseek.com/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("https://api.deepseek.com"), "只填域名补 /v1/chat/completions");
            eq("https://api.deepseek.com/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("  https://api.deepseek.com/v1/  "), "带 /v1 和首尾空格");
            eq("https://api.deepseek.com/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("https://api.deepseek.com/v1/chat/completions"),
                    "完整地址原样保留");
            eq("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("https://dashscope.aliyuncs.com/compatible-mode/v1"),
                    "通义千问 compatible-mode");
            eq("https://open.bigmodel.cn/api/paas/v4/chat/completions",
                    TranslateConfig.resolveEndpoint("https://open.bigmodel.cn/api/paas/v4"),
                    "智谱 v4");
            eq("http://192.168.1.5:11434/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("http://192.168.1.5:11434/v1"),
                    "局域网 http 保留");
            eq("http://192.168.1.5:11434/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("192.168.1.5:11434/v1"),
                    "局域网没写协议按 http");
            eq("http://localhost:11434/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("localhost:11434/v1"),
                    "localhost 按 http");
            eq("https://example.com/v1/chat/completions",
                    TranslateConfig.resolveEndpoint("example.com/v1/chat/completions?x=1#y"),
                    "公网没写协议按 https，并去掉查询串/锚点");
        });
        test("TranslateConfig.请求体拼装与转义", () -> {
            List<String> texts = new ArrayList<>();
            texts.add("你好");
            texts.add("世界");
            String body = TranslateConfig.buildRequestBody("deepseek-chat", "auto", "zh-CN", texts);
            check(body.contains("\"model\":\"deepseek-chat\""), "模型名");
            check(body.contains("\"stream\":false"), "非流式");
            check(body.contains("Simplified Chinese"), "目标语言英文名");
            check(body.contains("automatically detected source language"), "自动检测源语言描述");
            check(body.contains("Output ONLY a JSON array of strings"), "要求只输出 JSON 数组");
            // 待翻译文字本身是 JSON 数组，作为 user content 字符串再转义一次
            check(body.contains("[\\\"你好\\\",\\\"世界\\\"]"), "待翻译文字作为 JSON 数组整体转义: " + body);
            eq("\"a\\\"b\\\\c\\nd\"", TranslateConfig.jsonQuote("a\"b\\c\nd"), "jsonQuote 转义");
            eq("\"\\u0001\"", TranslateConfig.jsonQuote(String.valueOf((char) 1)), "jsonQuote 控制字符");
        });
        test("TranslateConfig.解析纯数组与代码块", () -> {
            List<String> a = TranslateConfig.parseTranslations("[\"你好\",\"世界\"]", 2);
            check(a != null, "应解析成功");
            eqNum(2, a.size(), "条数");
            eq("你好", a.get(0), "第 1 条");
            eq("世界", a.get(1), "第 2 条");

            List<String> b = TranslateConfig.parseTranslations(
                    "```json\n[\"Hello\",\"World\"]\n```", 2);
            check(b != null, "代码块应解析成功");
            eq("Hello", b.get(0), "代码块第 1 条");
            eq("World", b.get(1), "代码块第 2 条");

            List<String> c = TranslateConfig.parseTranslations(
                    "Here is the translation:\n[\"一\", \"二\"]\nHope it helps", 2);
            check(c != null, "前后有解释文字也能截取数组");
            eq("二", c.get(1), "第 2 条");
        });
        test("TranslateConfig.解析转义与括号", () -> {
            List<String> a = TranslateConfig.parseTranslations(
                    "[\"He said: \\\"Hi\\\"\\nThen left [1].\", \"\\u4e2d\\u6587\"]", 2);
            check(a != null, "应解析成功");
            eq("He said: \"Hi\"\nThen left [1].", a.get(0), "引号换行与方括号");
            eq("中文", a.get(1), "\\uXXXX 解码");

            List<String> b = TranslateConfig.parseTranslations("[\"one\",\"two\",\"three\"]", 2);
            check(b != null && b.size() == 2, "多于期望条数时取前 expected 条");

            eq(null, TranslateConfig.parseTranslations("[\"only one\"]", 2), "条数不够返回 null");
            eq(null, TranslateConfig.parseTranslations("[]", 1), "空数组不是译文");
            eq(null, TranslateConfig.parseTranslations("[123, \"x\"]", 2), "非字符串元素失败");
            eq(null, TranslateConfig.parseTranslations(null, 1), "null 输入");
            eq(null, TranslateConfig.parseTranslations("   ", 1), "空白输入");
        });
        test("TranslateConfig.解析兜底（单条纯文本 / 按行编号）", () -> {
            List<String> one = TranslateConfig.parseTranslations("你好，世界！", 1);
            check(one != null && one.size() == 1, "单条纯文本直接当译文");
            eq("你好，世界！", one.get(0), "单条内容");

            List<String> quoted = TranslateConfig.parseTranslations("\"你好\"", 1);
            check(quoted != null, "单条带引号");
            eq("你好", quoted.get(0), "去掉首尾引号");

            List<String> lines = TranslateConfig.parseTranslations("1. 第一段\n2) 第二段\n3、第三段", 3);
            check(lines != null && lines.size() == 3, "按行编号兜底");
            eq("第一段", lines.get(0), "行 1");
            eq("第二段", lines.get(1), "行 2");
            eq("第三段", lines.get(2), "行 3");

            eq(null, TranslateConfig.parseTranslations("1. 只有一段\n2. 多出来", 3), "行数不够返回 null");
        });
    }
}
