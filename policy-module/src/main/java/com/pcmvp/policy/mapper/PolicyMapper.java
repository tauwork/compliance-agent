package com.pcmvp.policy.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pcmvp.policy.domain.Policy;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PolicyMapper extends BaseMapper<Policy> {

    /**
     * 回填正文指纹：显式把 updated_at 赋回原值，避免 ON UPDATE CURRENT_TIMESTAMP
     * 因为一次纯派生字段回填而把政策的“更新时间”整体刷新。
     */
    @Update("UPDATE policy SET content_hash = #{hash}, content_simhash = #{simhash}, "
            + "updated_at = updated_at WHERE id = #{id}")
    int updateFingerprint(@Param("id") Long id, @Param("hash") String hash,
                          @Param("simhash") Long simhash);
}
