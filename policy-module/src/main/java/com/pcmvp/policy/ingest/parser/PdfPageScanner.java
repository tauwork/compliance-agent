package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.TextNormalizer;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * PDF 逐页文本抽取。被两条链路共用：
 * <ul>
 *   <li>纯文本层 PDF → PdfDocumentParser 直接拼全文</li>
 *   <li>混排/扫描 PDF → OCR worker 只需要对扫描页做识别，文本页不能重复 OCR</li>
 * </ul>
 * 判定按页而不是按全文平均：封面页、红头页会让平均值失真。
 */
@Component
public class PdfPageScanner {

    /** 一页的结果。text 已做"第X/条"断行修复 */
    public record PageText(int pageNo, String text) {
        public int chars() {
            return text == null ? 0 : text.length();
        }
    }

    /**
     * @param pageCount     总页数
     * @param pages         有文本层的页（按页码升序）
     * @param scannedPages  无文本层的页
     * @param charCount     有文本层页的字符总数
     * @param replacement   替换字符数，用于判断字体缺 ToUnicode
     */
    public record Scan(int pageCount, List<PageText> pages, List<Integer> scannedPages,
                       int charCount, int replacement) {
    }

    private final IngestProperties props;

    public PdfPageScanner(IngestProperties props) {
        this.props = props;
    }

    public Scan scan(byte[] bytes) {
        List<PageText> pages = new ArrayList<>();
        List<Integer> scanned = new ArrayList<>();
        int charCount = 0;
        int replacement = 0;
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            int pageCount = doc.getNumberOfPages();
            if (pageCount <= 0) {
                throw new DocumentParseException("PDF 没有页面");
            }
            if (pageCount > props.getPdfMaxPages()) {
                throw new DocumentParseException("PDF 共 " + pageCount + " 页，超过上限 "
                        + props.getPdfMaxPages() + " 页，请拆分后上传");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String raw = stripper.getText(doc);
                // 先归一化字体映射产生的康熙部首/兼容字符，再修复断行条号；
                // 替换是一对一的，后续块与条款偏移仍然成立。
                String text = repairBrokenClauseNo(
                        TextNormalizer.normalize(raw == null ? "" : raw));
                if (text.replaceAll("\\s", "").length() < props.getScannedPageChars()) {
                    scanned.add(page);
                    continue;
                }
                pages.add(new PageText(page, text));
                charCount += text.length();
                replacement += countReplacement(text);
                if (charCount > props.getMaxChars()) {
                    throw new DocumentParseException("文本超过上限（" + props.getMaxChars() + " 字符），请拆分后上传");
                }
            }
            return new Scan(pageCount, pages, scanned, charCount, replacement);
        } catch (DocumentParseException e) {
            throw e;
        } catch (Exception e) {
            throw new DocumentParseException("PDF 解析失败（文件可能已加密或损坏）：" + rootMessage(e), e);
        }
    }

    /** 把"第X"与"条"被断行拆开的常见情况合回去，否则下游按条款号切分会漏切 */
    private String repairBrokenClauseNo(String raw) {
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        return text.replaceAll("(第[一二三四五六七八九十百零]+)\\s*\\n\\s*(条)", "$1$2");
    }

    private int countReplacement(String text) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\uFFFD') {
                n++;
            }
        }
        return n;
    }

    private String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return msg == null || msg.isBlank() ? cur.getClass().getSimpleName() : msg;
    }
}
