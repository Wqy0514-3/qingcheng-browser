package com.qingcheng.browser.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;

/**
 * 文档文字提取（v1.3.0 从 FileOpener 拆出的纯 Java 实现，便于在桌面 JVM 上做自动化测试）。
 *
 * 覆盖：docx / xlsx / pptx（Office Open XML）、odt / ods / odp（OpenDocument）、
 * epub 电子书、老版 doc / xls / ppt（二进制扫描）、rtf 富文本。
 * 所有 ZIP 类格式统一走 {@link ZipGuard} 的解析保护；超限一律返回 null。
 */
public final class DocumentTextExtractor {

    /** 老版 Office（doc/xls/ppt）二进制扫描的最大字节数 */
    public static final long MAX_LEGACY_OFFICE_BYTES = 50L * 1024 * 1024;
    /** 纯文本一次读入内存的最大字节数 */
    public static final long MAX_TEXT_BYTES = 20L * 1024 * 1024;

    private DocumentTextExtractor() {
    }

    /** 是不是"可以显示"的字符（汉字、字母、数字、常用标点等） */
    public static boolean isReadableChar(char c) {
        // 控制字符（如换行、制表、各种看不见的二进制字符）都是杂音，过滤掉
        if (Character.isISOControl(c) || c == '\uFFFD') {
            return false;
        }
        // 微软私有区字符（Word 域代码产生的杂音，如 \uF00A）也过滤掉
        if (c >= 0xE000 && c <= 0xF8FF) {
            return false;
        }
        // 剩下的可见字符（空格及以上）都算可读
        return c >= 0x20;
    }

    /**
     * 从 Word / Excel / PPT 文件里把文字提取出来。
     * 这些文件本质是一个 zip 压缩包，里面是 XML，把文字节点抓出来拼起来。
     *
     * @return 提取到的文字；失败或超出安全阈值返回 null
     */
    public static String extractOfficeText(File file) {
        StringBuilder sb = new StringBuilder();
        ZipGuard guard = null;
        try {
            guard = new ZipGuard(file);
            ZipEntry entry;
            while ((entry = guard.next()) != null) {
                String name = entry.getName();
                // Word 正文、Excel 共享字符串、Excel 表格、PPT 每页幻灯片
                boolean isWord = name.equals("word/document.xml");
                boolean isExcelShared = name.startsWith("xl/sharedStrings.xml");
                boolean isExcelSheet = name.startsWith("xl/worksheets/") && name.endsWith(".xml");
                boolean isSlide = name.startsWith("ppt/slides/slide") && name.endsWith(".xml");
                if (entry.isDirectory() || !(isWord || isExcelShared || isExcelSheet || isSlide)) {
                    continue;
                }

                String xml = guard.readCurrent();
                if (xml == null) {
                    return null;   // 超出阈值（压缩炸弹/超大文档）：整份放弃
                }

                if (isWord) {
                    // Word：每个 <w:p> 是一个段落，按段落切分，段与段之间换行
                    for (String para : xml.split("</w:p>")) {
                        String t = extractXmlText(para, false);
                        if (!t.trim().isEmpty()) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(t);
                        }
                    }
                } else if (isExcelSheet) {
                    // Excel 表格：每个 <row> 是一行，按行切分，行与行之间换行
                    for (String row : xml.split("</row>")) {
                        String t = extractXmlText(row, true);
                        if (!t.trim().isEmpty()) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            sb.append(t);
                        }
                    }
                } else {
                    // 共享字符串和 PPT 幻灯片：整块提取即可
                    String t = extractXmlText(xml, isExcelShared);
                    if (!t.trim().isEmpty()) {
                        if (sb.length() > 0) {
                            sb.append("\n\n");
                        }
                        sb.append(t);
                    }
                }
            }
            if (guard.isAborted()) {
                return null;   // 条目数超过上限：整份放弃
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (guard != null) {
                guard.close();
            }
        }
    }

    /**
     * 从 XML 里把文字内容抓出来。
     * Word 的文字在 &lt;w:t&gt; 里，PPT 在 &lt;a:t&gt; 里，Excel 在 &lt;t&gt; 和 &lt;v&gt; 里。
     */
    public static String extractXmlText(String xml, boolean includeValue) {
        String tag = includeValue ? "(?:(?:w:|a:)?t|v)" : "(?:w:|a:)?t";
        Pattern p = Pattern.compile(
                "<(" + tag + ")(?:\\s[^>]*)?>(.*?)</\\1>",
                Pattern.DOTALL);
        Matcher m = p.matcher(xml);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String piece = m.group(2);
            if (piece != null && !piece.isEmpty()) {
                out.append(piece);
            }
        }
        return out.toString();
    }

    /**
     * 从老版本的 .doc / .ppt 文件里抓取文字（按 UTF-16 小端扫描连续可显示字符）。
     *
     * @return 提取到的文字；提取失败或超限返回 null
     */
    public static String extractLegacyOfficeText(File file) {
        try {
            byte[] data = readAllBytes(file, MAX_LEGACY_OFFICE_BYTES);
            if (data == null || data.length < 8) {
                return null;
            }
            StringBuilder result = new StringBuilder();
            StringBuilder current = new StringBuilder();
            // 从偶数位置开始，两个字节拼成一个字符（UTF-16 小端）
            for (int i = 0; i + 1 < data.length; i += 2) {
                int code = (data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8);
                char c = (char) code;
                if (isReadableChar(c)) {
                    current.append(c);
                } else {
                    // 遇到不可读字符：当前攒的文字够长就算一段正文
                    if (current.length() >= 4) {
                        if (result.length() > 0) {
                            result.append('\n');
                        }
                        result.append(current);
                    }
                    current.setLength(0);
                }
            }
            if (current.length() >= 4) {
                if (result.length() > 0) {
                    result.append('\n');
                }
                result.append(current);
            }
            return result.length() > 0 ? result.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 从 RTF 富文本里把纯文字提取出来（剥掉 \控制字 与 { } 格式组）。
     */
    public static String extractRtfText(String rtf) {
        if (rtf == null) {
            return null;
        }
        // \par 是 RTF 里的"换行"，先替换成真正的换行符
        String text = rtf.replace("\\par", "\n")
                .replace("\\line", "\n")
                .replace("\\tab", "\t");

        StringBuilder out = new StringBuilder();
        boolean inControl = false;   // 是不是正在读一个控制字（\ 开头的一串）
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inControl) {
                if (c == ' ') {
                    // 控制字后面的单个空格是分隔符：既结束控制字，也不输出这个空格
                    // （v1.3.0 修正：之前空格也 continue，会把紧跟其后的第一个单词当成
                    //  控制字的一部分吞掉，例如 "\deff0 Hello" 里的 "Hello" 会丢失）
                    inControl = false;
                    continue;
                }
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-') {
                    continue;
                }
                inControl = false;
            }
            if (c == '\\') {
                inControl = true;
            } else if (c == '{' || c == '}') {
                // 格式组的花括号直接丢掉
            } else if (c == '\n') {
                out.append('\n');
            } else {
                out.append(c);
            }
        }
        String result = out.toString().trim();
        return result.isEmpty() ? null : result;
    }

    /** 从 EPUB 电子书里提取文字（本质是 zip 包里的 xhtml / html） */
    public static String extractEpubText(File file) {
        return extractTextFromZip(file, new String[]{".xhtml", ".html", ".htm"});
    }

    /**
     * 从 OpenDocument 文档（odt / ods / odp）里提取文字（content.xml 里的 text:p 段落）。
     */
    public static String extractOdfText(File file) {
        ZipGuard guard = null;
        try {
            guard = new ZipGuard(file);
            ZipEntry entry;
            String contentXml = null;
            while ((entry = guard.next()) != null) {
                if (entry.getName().equals("content.xml") && !entry.isDirectory()) {
                    contentXml = guard.readCurrent();
                    if (contentXml == null) {
                        return null;
                    }
                    break;
                }
            }
            if (guard.isAborted()) {
                return null;   // 条目数超过上限：整份放弃
            }
            if (contentXml == null) {
                return null;
            }
            // 段落结束换行，让文字有段落感
            contentXml = contentXml.replace("</text:p>", "</text:p>\n");
            String text = stripTags(contentXml);
            // XML 实体还原成真正的字符（&amp; → & 等）
            text = unescapeEntities(text);
            text = text.trim();
            return text.isEmpty() ? null : text;
        } catch (Exception e) {
            return null;
        } finally {
            if (guard != null) {
                guard.close();
            }
        }
    }

    /**
     * 从 zip 包里把所有网页文件（按后缀找）的文字提取出来拼在一起。
     */
    public static String extractTextFromZip(File file, String[] suffixes) {
        StringBuilder sb = new StringBuilder();
        ZipGuard guard = null;
        try {
            guard = new ZipGuard(file);
            ZipEntry entry;
            while ((entry = guard.next()) != null) {
                String name = entry.getName().toLowerCase();
                boolean want = false;
                for (String suffix : suffixes) {
                    if (name.endsWith(suffix)) {
                        want = true;
                        break;
                    }
                }
                if (!want || entry.isDirectory()) {
                    continue;
                }
                String html = guard.readCurrent();
                if (html == null) {
                    return null;   // 超出阈值（压缩炸弹/超大电子书）：整份放弃
                }
                // 段落类标签结束的地方补个换行，不然整本书挤成一大段
                html = html.replace("</p>", "</p>\n")
                        .replace("</div>", "</div>\n")
                        .replace("</h1>", "</h1>\n")
                        .replace("</h2>", "</h2>\n")
                        .replace("</h3>", "</h3>\n")
                        .replace("</br>", "</br>\n")
                        .replace("<br/>", "\n")
                        .replace("<br />", "\n");
                String text = stripTags(html);
                text = unescapeEntities(text).replace("&nbsp;", " ");
                if (!text.trim().isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append("\n\n");
                    }
                    sb.append(text.trim());
                }
            }
            if (guard.isAborted()) {
                return null;   // 条目数超过上限：整份放弃
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (guard != null) {
                guard.close();
            }
        }
    }

    /** 把 HTML / XML 里所有标签剥掉，只留下文字（script / style 整块去掉） */
    public static String stripTags(String html) {
        if (html == null) {
            return "";
        }
        String text = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ");
        text = text.replaceAll("(?s)<[^>]*>", "");
        return text;
    }

    private static String unescapeEntities(String text) {
        return text.replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'");
    }

    /** 读纯文本（自动识别 UTF-8 / GBK）；超过大小上限返回 null */
    public static String readText(File file) {
        try {
            if (file == null || file.length() > MAX_TEXT_BYTES) {
                return null;
            }
            byte[] data = readAllBytes(file, MAX_TEXT_BYTES);
            if (data == null) {
                return null;
            }
            String utf = new String(data, Charset.forName("UTF-8"));
            if (utf.indexOf('\uFFFD') >= 0) {
                String gbk = new String(data, Charset.forName("GBK"));
                if (gbk.indexOf('\uFFFD') < 0) {
                    return gbk;
                }
            }
            return utf;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 把整个文件读成字节数组（文件不存在、读失败或超过 maxBytes 返回 null）。
     * finally 里保证输入流关闭。
     */
    public static byte[] readAllBytes(File file, long maxBytes) {
        if (file == null || maxBytes <= 0 || file.length() > maxBytes) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            long total = 0;
            int len;
            while ((len = in.read(buffer)) > 0) {
                total += len;
                if (total > maxBytes) {
                    return null;
                }
                bos.write(buffer, 0, len);
            }
            return bos.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}