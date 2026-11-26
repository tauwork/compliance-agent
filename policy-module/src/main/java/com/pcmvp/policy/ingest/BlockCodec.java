package com.pcmvp.policy.ingest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/** 块序列与定位的 JSON 编解码。解析结果必须能原样还原，否则对位层失效。 */
@Component
public class BlockCodec {

    private static final Logger log = LoggerFactory.getLogger(BlockCodec.class);

    /** 忽略未知字段：块结构以后加了字段，旧数据仍要能读，不能因为一个未知键就让锚点全丢 */
    private final ObjectMapper om = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public String encode(List<DocBlock> blocks) {
        try {
            return om.writeValueAsString(blocks);
        } catch (Exception e) {
            throw new IllegalStateException("块序列序列化失败", e);
        }
    }

    public List<DocBlock> decode(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return om.readValue(json, new TypeReference<List<DocBlock>>() {
            });
        } catch (Exception e) {
            // 解不出来就等于没有锚点：必须留日志，否则页码静默消失很难查
            log.warn("块序列反序列化失败，本次不写锚点 length={} reason={}",
                    json.length(), e.getMessage());
            return List.of();
        }
    }

    public String toJson(DocLocator locator) {
        try {
            return om.writeValueAsString(locator);
        } catch (Exception e) {
            return null;
        }
    }
}
