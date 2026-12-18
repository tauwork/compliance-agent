package com.pcmvp.rule.mapper;

import com.pcmvp.rule.model.ClauseItemExcerpt;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ClauseItemExcerptMapper {

    @Select("<script>SELECT id, clause_id, item_text, char_start, char_end FROM clause_item "
            + "WHERE clause_id IN "
            + "<foreach collection='clauseIds' item='cid' open='(' separator=',' close=')'>#{cid}</foreach>"
            + " ORDER BY id</script>")
    List<ClauseItemExcerpt> byClauseIds(@Param("clauseIds") Collection<Long> clauseIds);
}
