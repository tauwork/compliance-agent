package com.pcmvp.policy.structure.semantic;

import java.util.regex.Pattern;

/**
 * 条款内引用解析的模式配置（semantic-roles.yml 的 clauseReference 节）。
 *
 * <p>识别「本指引第十六条」「按照第二十二条」类引用片段并从中提取纯条号。
 * 模式是通用公文用语，按文档体例在 yml 调整即可，不需要改代码；
 * 未配置或配置非法时回落内置默认，坏配置不允许打断拆解流程。
 */
public class ClauseReferenceLexicon {

    private static final String DEFAULT_FULL =
            "[本该原此]{0,2}[指引办法细则规章]{0,3}第[一二三四五六七八九十百零〇两\\d０-９]+条";
    private static final String DEFAULT_NO =
            "第[一二三四五六七八九十百零〇两\\d０-９]+条";

    private String fullPattern;
    private String noPattern;

    private volatile Pattern fullCompiled;
    private volatile Pattern noCompiled;

    public String getFullPattern() {
        return fullPattern;
    }

    public void setFullPattern(String fullPattern) {
        this.fullPattern = fullPattern;
        this.fullCompiled = null;
    }

    public String getNoPattern() {
        return noPattern;
    }

    public void setNoPattern(String noPattern) {
        this.noPattern = noPattern;
        this.noCompiled = null;
    }

    /** 引用片段模式；未配置或非法时回落内置默认。 */
    public Pattern full() {
        Pattern p = fullCompiled;
        if (p == null) {
            p = compileOrFallback(fullPattern, DEFAULT_FULL);
            fullCompiled = p;
        }
        return p;
    }

    /** 纯条号模式（从引用片段中提取「第十六条」）；未配置或非法时回落内置默认。 */
    public Pattern no() {
        Pattern p = noCompiled;
        if (p == null) {
            p = compileOrFallback(noPattern, DEFAULT_NO);
            noCompiled = p;
        }
        return p;
    }

    private static Pattern compileOrFallback(String configured, String fallback) {
        String source = configured == null || configured.isBlank() ? fallback : configured;
        try {
            return Pattern.compile(source);
        } catch (RuntimeException e) {
            return Pattern.compile(fallback);
        }
    }
}
