package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.mapper.ClauseItemMapper;
import com.pcmvp.policy.structure.semantic.LeaseDocumentCutter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 条内分项。
 *
 * <p>所有政策统一走结构节点投影（{@link LeaseDocumentCutter}）：把“第X条”切成条内节点，
 * 并给每一项标语义角色（例外型列举、违规型列举、义务、条件、程序、定义、开放列举）。
 * 旧的正则切分分支已随 document-cut.yml 门控退役。
 * 规则生成以 item 为单位，例外型 item 不再生成命中规则。
 */
@Service
public class ClauseItemService {

    private static final Logger log = LoggerFactory.getLogger(ClauseItemService.class);

    private final ClauseItemMapper itemMapper;
    private final LeaseDocumentCutter cutter;

    public ClauseItemService(ClauseItemMapper itemMapper, LeaseDocumentCutter cutter) {
        this.itemMapper = itemMapper;
        this.cutter = cutter;
    }

    /** 结构节点投影，不清空：消失的条款项只标 inactive，已发布规则不动。 */
    @Transactional
    public List<ClauseItem> rebuild(Long policyId) {
        cutter.cut(policyId);
        List<ClauseItem> items = list(policyId);
        log.info("clause items rebuilt via cutter policyId={} items={}", policyId, items.size());
        return items;
    }

    public List<ClauseItem> list(Long policyId) {
        return itemMapper.selectList(new LambdaQueryWrapper<ClauseItem>()
                .eq(ClauseItem::getPolicyId, policyId)
                .eq(ClauseItem::getStatus, "active")
                .orderByAsc(ClauseItem::getClauseId)
                .orderByAsc(ClauseItem::getSeq));
    }
}
