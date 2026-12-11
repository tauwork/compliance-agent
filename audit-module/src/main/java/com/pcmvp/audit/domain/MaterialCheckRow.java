package com.pcmvp.audit.domain;

import java.util.List;

/**
 * 申报单提交时随表单带来的「材料核对」行（不落申报表，经 MaterialRowWriter 写入 declaration_material）。
 * 材料名必须逐字来自核对模板（服务端护栏），contents 为该材料的内容勾选。
 */
public class MaterialCheckRow {

    private String materialName;
    private Boolean submitted;
    private List<ContentCheck> contents;
    private String note;

    public static class ContentCheck {
        private String content;
        private Boolean present;

        public String getContent() { return content; }
        public void setContent(String content) { this.content = content; }
        public Boolean getPresent() { return present; }
        public void setPresent(Boolean present) { this.present = present; }
    }

    public String getMaterialName() { return materialName; }
    public void setMaterialName(String materialName) { this.materialName = materialName; }
    public Boolean getSubmitted() { return submitted; }
    public void setSubmitted(Boolean submitted) { this.submitted = submitted; }
    public List<ContentCheck> getContents() { return contents; }
    public void setContents(List<ContentCheck> contents) { this.contents = contents; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
}
