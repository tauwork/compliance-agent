package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.model.DocMeta;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.util.Iterator;
import java.util.List;

/**
 * 图片摄取：本身没有文本层，一律走 OCR。
 * <p>这里只做两件事：确认是能解码的图片、挡住像素炸弹（先读尺寸，不整张解码）。
 * 真正的识别在 {@code PolicyOcrWorker}，保证请求线程不做分钟级操作。
 */
@Component
public class ImageDocumentParser implements DocumentParser {

    private final IngestProperties props;

    public ImageDocumentParser(IngestProperties props) {
        this.props = props;
    }

    @Override
    public String parserVersion() {
        return "image-1";
    }

    @Override
    public boolean supports(FileKind kind) {
        return kind == FileKind.IMAGE;
    }

    @Override
    public String sourceType(FileKind kind) {
        return "image";
    }

    @Override
    public ParsedDocument parse(byte[] bytes, String filename, String fileHash) {
        long pixels;
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                throw new DocumentParseException("图片无法读取");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new DocumentParseException("图片格式无法识别（支持 PNG/JPG/GIF/BMP/TIFF/WebP）");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long width = reader.getWidth(0);
                long height = reader.getHeight(0);
                pixels = width * height;
            } finally {
                reader.dispose();
            }
        } catch (DocumentParseException e) {
            throw e;
        } catch (Exception e) {
            throw new DocumentParseException("图片解析失败：" + e.getMessage(), e);
        }
        if (pixels > props.getMaxRenderPixels()) {
            throw new DocumentParseException("图片尺寸过大（" + pixels + " 像素），请压缩后上传");
        }
        DocMeta meta = DocMeta.of("image", fileHash, null, 1, 0, List.of(1), null, false, "");
        return new ParsedDocument("", List.of(), meta);
    }
}
