package com.pcmvp.policy.owner;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.PolicyMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 存量政策归属企业回填：启动期一次性扫描 owner_company 为空的政策，
 * 对标题命中制度类特征的行调用通用解析回填，并把核对清单输出到日志，人工复核后生效。
 * <p>只填空值，幂等；人工修正过的政策不会被覆盖。解析失败留空待人工补填。
 */
@Component
public class PolicyOwnerBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PolicyOwnerBackfill.class);

    private final PolicyMapper policyMapper;

    public PolicyOwnerBackfill(PolicyMapper policyMapper) {
        this.policyMapper = policyMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Policy> rows = policyMapper.selectList(new LambdaQueryWrapper<Policy>()
                .isNull(Policy::getOwnerCompany)
                .isNotNull(Policy::getTitle));
        List<Long> filled = new ArrayList<>();
        for (Policy policy : rows) {
            CompanyNameParser.Result result = CompanyNameParser.parseInstitution(policy.getTitle());
            if (result == null) {
                continue;
            }
            policyMapper.update(null, new LambdaUpdateWrapper<Policy>()
                    .eq(Policy::getId, policy.getId())
                    .set(Policy::getOwnerCompany, result.ownerCompany())
                    .set(Policy::getOwnerCompanyKey, result.coreKey()));
            filled.add(policy.getId());
            // 核对清单：逐条输出解析结果，供运营人工复核
            log.info("政策归属企业回填核对 policyId={} title={} ownerCompany={} ownerCompanyKey={}",
                    policy.getId(), policy.getTitle(), result.ownerCompany(), result.coreKey());
        }
        if (!filled.isEmpty()) {
            log.info("政策归属企业回填完成，共 {} 条：{}", filled.size(), filled);
        }
    }
}
