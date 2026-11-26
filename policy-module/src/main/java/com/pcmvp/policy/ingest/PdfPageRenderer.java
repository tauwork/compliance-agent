package com.pcmvp.policy.ingest;

import com.pcmvp.policy.ingest.model.DocumentParseException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

/**
 * 把 PDF 某一页渲染成 PNG，供人工校对时对照原图。
 * <p>没有原图的"校对"等于闭眼改字，所以这个能力放在 P0 接口里，虽然 UI 可以先用最简形态。
 * 渲染前先按页面尺寸估算像素，超限直接拒绝，避免先分配一张大图再 OOM。
 */
@Component
public class PdfPageRenderer {

    private final IngestProperties props;

    public PdfPageRenderer(IngestProperties props) {
        this.props = props;
    }

    public byte[] render(byte[] pdfBytes, int pageNo) {
        return render(pdfBytes, pageNo, props.getPdfRenderDpi());
    }

    /** OCR 需要比预览更高的分辨率，因此 dpi 由调用方决定（预览 120，OCR 默认 200） */
    public byte[] render(byte[] pdfBytes, int pageNo, int dpi) {
        try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
            int total = doc.getNumberOfPages();
            if (pageNo < 1 || pageNo > total) {
                throw new DocumentParseException("页码超出范围（共 " + total + " 页）");
            }
            PDRectangle box = doc.getPage(pageNo - 1).getMediaBox();
            double scale = dpi / 72.0;
            long pixels = (long) (box.getWidth() * scale) * (long) (box.getHeight() * scale);
            if (pixels > props.getMaxRenderPixels()) {
                throw new DocumentParseException("该页尺寸过大，无法预览");
            }
            BufferedImage image = new PDFRenderer(doc).renderImageWithDPI(pageNo - 1, dpi);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (DocumentParseException e) {
            throw e;
        } catch (Exception e) {
            throw new DocumentParseException("原页渲染失败：" + e.getMessage(), e);
        }
    }
}
