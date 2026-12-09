package com.pcmvp.policy.structure.parser;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 编译后的解析 profile；解析热路径只读本对象。 */
public record CompiledProfile(
        String code,
        String version,
        List<CompiledMarkerRule> itemRules,
        List<CompiledMarkerRule> subItemRules,
        List<Pattern> itemReferencePatterns,
        List<Pattern> articleReferencePatterns,
        List<Pattern> provisoPatterns,
        Set<Character> sentenceEndChars
) {
}
