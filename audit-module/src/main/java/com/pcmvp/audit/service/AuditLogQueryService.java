package com.pcmvp.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.domain.AuditLog;
import com.pcmvp.audit.mapper.AuditLogMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计日志只读查询：按动作/业务类型/实体/关键字分页。
 * <p>只读，不提供修改与删除入口——哈希链一旦断链就无法证明历史。
 */
@Service
public class AuditLogQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AuditLogMapper mapper;
    private final ObjectMapper om = new ObjectMapper();

    public AuditLogQueryService(AuditLogMapper mapper) {
        this.mapper = mapper;
    }

    public Map<String, Object> page(String bizType, String action, String entityRef, String keyword,
                                    LocalDateTime from, LocalDateTime to, int page, int size) {
        int p = Math.max(1, page);
        int s = Math.min(MAX_PAGE_SIZE, Math.max(1, size));

        LambdaQueryWrapper<AuditLog> q = new LambdaQueryWrapper<>();
        q.eq(hasText(action), AuditLog::getAction, trim(action));
        q.eq(hasText(bizType), AuditLog::getBizType, trim(bizType));
        q.eq(hasText(entityRef), AuditLog::getEntityRef, trim(entityRef));
        q.ge(from != null, AuditLog::getTs, from);
        q.le(to != null, AuditLog::getTs, to);
        // 关键字只搜 payload：想按标题/原因找强制入库记录时最常用
        q.like(hasText(keyword), AuditLog::getPayload, trim(keyword));

        long total = mapper.selectCount(q);
        // PostgreSQL 不允许在 COUNT(*) 上按未分组列排序，排序只加在列表查询上。
        q.orderByDesc(AuditLog::getId);
        q.last("LIMIT " + s + " OFFSET " + ((long) (p - 1) * s));
        List<Map<String, Object>> items = new ArrayList<>();
        for (AuditLog row : mapper.selectList(q)) {
            items.add(view(row));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        out.put("items", items);
        return out;
    }

    private Map<String, Object> view(AuditLog row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("eventId", row.getEventId());
        m.put("ts", row.getTs());
        m.put("bizType", row.getBizType());
        m.put("action", row.getAction());
        m.put("entityRef", row.getEntityRef());
        m.put("payload", parse(row.getPayload()));
        m.put("prevHash", row.getPrevHash());
        m.put("hash", row.getHash());
        return m;
    }

    /** payload 正常是 JSON 对象；历史脏数据解析失败时原样返回字符串，页面仍可查看。 */
    private Object parse(String payload) {
        if (payload == null || payload.isBlank()) {
            return Map.of();
        }
        try {
            return om.readValue(payload, Object.class);
        } catch (Exception e) {
            return payload;
        }
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }
}
