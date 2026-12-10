package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/** semantic-roles.yml 里的一种文件（招租方案、租赁合同等），供内容核查规则使用。 */
public class DocumentKind {

    private String name;
    private List<String> aliases = new ArrayList<>();

    public DocumentKind() {
    }

    public DocumentKind(String name, List<String> aliases) {
        this.name = name;
        this.aliases = aliases == null ? new ArrayList<>() : aliases;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<String> getAliases() {
        return aliases;
    }

    public void setAliases(List<String> aliases) {
        this.aliases = aliases;
    }

    /** 文件名或正文里出现了任一别名，就认作这种文件。 */
    public boolean matches(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String alias : aliases) {
            if (alias != null && !alias.isBlank() && text.contains(alias)) {
                return true;
            }
        }
        return false;
    }
}
