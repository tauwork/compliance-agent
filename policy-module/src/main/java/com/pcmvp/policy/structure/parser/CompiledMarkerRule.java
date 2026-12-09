package com.pcmvp.policy.structure.parser;

import java.util.regex.Pattern;

/** 编译后的编号规则。 */
public record CompiledMarkerRule(
        String type,
        Pattern pattern,
        String numGroup,
        String markerStyle
) {
}
