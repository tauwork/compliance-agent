package com.pcmvp.llm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 大模型接入配置（界面可维护）。
 * api_key 字段持有的是 AES-GCM 密文，明文只在 ModelConfigService 内部解密，绝不出接口。
 */
@Getter
@Setter
@NoArgsConstructor
@TableName("sys_model_provider")
public class ModelProvider {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private String provider;        // 协议类型，暂只支持 openai-compatible

    private String baseUrl;         // 完整地址，含 /v1

    private String apiKey;          // 密文：v1:base64iv:base64data

    /** LLM / EMBEDDING / RERANKER */
    private String modelType;

    /** 真实模型标识，如 BAAI/bge-large-zh-v1.5；对话模型可与 chatModel 相同 */
    private String modelName;

    /** 向量维度：EMBEDDING 由“测试连接”自动探测后写回 */
    private Integer dim;

    /** 模型上下文上限：EMBEDDING 决定切分粒度（splitter_ver = v1:max_tokens） */
    private Integer maxTokens;

    private String chatModel;

    private String reasonerModel;

    private Integer timeoutSeconds;

    private Boolean enabled;

    private Boolean isDefault;

    private String remark;

    private LocalDateTime lastTestAt;

    private Boolean lastTestOk;

    private Integer lastTestMs;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
