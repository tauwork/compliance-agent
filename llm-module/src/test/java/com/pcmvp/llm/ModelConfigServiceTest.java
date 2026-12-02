package com.pcmvp.llm;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelConfigServiceTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, ModelProvider.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void setDefaultOnlyClearsSameType() {
        ModelProviderMapper mapper = mock(ModelProviderMapper.class);
        ModelProvider target = new ModelProvider();
        target.setId(9L);
        target.setModelType(ModelTypes.EMBEDDING);
        when(mapper.selectById(9L)).thenReturn(target);
        ModelConfigService service = new ModelConfigService(mapper);

        service.setDefault(9L);

        ArgumentCaptor<LambdaUpdateWrapper<ModelProvider>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper, times(2)).update(isNull(), captor.capture());
        List<LambdaUpdateWrapper<ModelProvider>> wrappers = captor.getAllValues();
        String clearSql = wrappers.get(0).getSqlSegment();
        String setSql = wrappers.get(1).getSqlSegment();
        assertTrue(clearSql.contains("model_type"), "clear must be scoped by model_type: " + clearSql);
        assertTrue(wrappers.get(0).getSqlSet().contains("is_default"),
                "clear must set is_default=false: " + wrappers.get(0).getSqlSet());
        assertTrue(setSql.contains("id"), setSql);
    }
}
