package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.TextDecoder;
import com.pcmvp.policy.ingest.model.BlockCollector;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocMeta;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/** md / txt：按行成块，保留空行（空行是 split 的段落回退依据），md 额外识别标题样式。 */
@Component
public class TxtDocumentParser implements DocumentParser {

    private static final Pattern MD_HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");

    private final IngestProperties props;

    public TxtDocumentParser(IngestProperties props) {
        this.props = props;
    }

    @Override
    public String parserVersion() {
        return "text-1";
    }

    @Override
    public boolean supports(FileKind kind) {
        return kind == FileKind.TXT || kind == FileKind.MD;
    }

    @Override
    public String sourceType(FileKind kind) {
        return kind == FileKind.MD ? "md" : "txt";
    }

    @Override
    public ParsedDocument parse(byte[] bytes, String filename, String fileHash) {
        TextDecoder.Decoded decoded = TextDecoder.decode(bytes);
        String text = decoded.text();
        BlockCollector collector = new BlockCollector(props.getMaxChars());
        String[] lines = text.split("\n", -1);
        boolean md = filename != null && (filename.toLowerCase().endsWith(".md")
                || filename.toLowerCase().endsWith(".markdown"));
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (md) {
                var m = MD_HEADING.matcher(line);
                if (m.matches()) {
                    collector.add(m.group(2), DocBlock.KIND_HEADING, null, i + 1,
                            "h" + m.group(1).length(), null);
                    continue;
                }
            }
            collector.add(line, DocBlock.KIND_LINE, null, i + 1, null, null);
        }
        if (collector.isEmpty()) {
            throw new com.pcmvp.policy.ingest.model.DocumentParseException("文件内容为空，没有可解析的文字");
        }
        DocMeta meta = DocMeta.of(sourceType(md ? FileKind.MD : FileKind.TXT), fileHash, decoded.charset(),
                null, collector.length(), List.of(), null, !decoded.certain(),
                decoded.certain() ? "" : "编码无法确定，已按 UTF-8 替换解码，请校对");
        return collector.build(meta);
    }
}
