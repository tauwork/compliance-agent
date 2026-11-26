package com.pcmvp.policy.ingest;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 原文定位服务：把"某段文本"换算成"原文第几页/第几行"。
 * <p>这是 v2 新增的一层，解决"分片逻辑只拿到纯文本、拿不到页码"的断链：
 * 切分规则一行不改，切完再回贴位置。
 */
@Service
public class AnchorService {

    private final PolicySourceFileMapper fileMapper;
    private final BlockCodec codec;

    public AnchorService(PolicySourceFileMapper fileMapper, BlockCodec codec) {
        this.fileMapper = fileMapper;
        this.codec = codec;
    }

    /** 无来源文件（粘贴政策）时返回 EMPTY，调用方无需判空即可继续 */
    public AnchorIndex load(Long policyId) {
        PolicySourceFile file = latest(policyId);
        if (file == null || file.getTextContent() == null || file.getTextContent().isEmpty()) {
            return AnchorIndex.EMPTY;
        }
        return AnchorIndex.of(file.getTextContent(), codec.decode(file.getBlocksJson()));
    }

    public PolicySourceFile latest(Long policyId) {
        if (policyId == null) {
            return null;
        }
        return fileMapper.selectOne(new LambdaQueryWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getPolicyId, policyId)
                .orderByDesc(PolicySourceFile::getId)
                .last("LIMIT 1"));
    }

    /**
     * 拆解门禁：有来源文件的政策必须已确认入库。
     * <p>只靠前端禁用按钮是不够的——直接 POST 拆解接口就能绕过，脏 OCR 文本会污染确定性规则。
     */
    public void requireConfirmed(Long policyId) {
        PolicySourceFile file = latest(policyId);
        if (file == null) {
            return;
        }
        if (!PolicySourceFile.STATUS_CONFIRMED.equals(file.getParseStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该政策的来源文件尚未确认入库（当前状态：" + file.getParseStatus() + "），请先在校对页确认");
        }
    }
}
