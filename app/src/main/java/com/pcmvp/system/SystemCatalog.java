package com.pcmvp.system;

import java.util.List;

/** 菜单目录。角色的菜单权限只认这里的 key。 */
public final class SystemCatalog {

    public record Item(String key, String name) {}

    public record Group(String name, List<Item> items) {}

    public static final List<Group> GROUPS = List.of(
            new Group("工作台", List.of(
                    new Item("/", "合规驾驶舱"),
                    new Item("/assistant", "AI工作台"))),
            new Group("政策法规", List.of(
                    new Item("/policies", "知识库"),
                    new Item("/rules", "规则集"),
                    new Item("/ontology", "本体库"))),
            new Group("业务单据", List.of(
                    new Item("/documents/formal", "正式单据"),
                    new Item("/documents/process", "过程单据"))),
            new Group("合规审核", List.of(
                    new Item("/reviews/scenarios", "审核场景"),
                    new Item("/reviews/records", "审核记录"))),
            new Group("风险预警", List.of(
                    new Item("/risks", "风险预警"),
                    new Item("/tickets", "整改闭环"))),
            new Group("系统管理", List.of(
                    new Item("/system/users", "用户管理"),
                    new Item("/system/roles", "角色管理"),
                    new Item("/system/permissions", "权限管理"),
                    new Item("/system/models", "模型配置"),
                    new Item("/usage", "词元用量"),
                    new Item("/system/audit", "系统日志"),
                    new Item("/system/openapi", "对外接口")))
    );

    public static final List<String> KEYS = GROUPS.stream().flatMap(g -> g.items().stream()).map(Item::key).toList();

    private SystemCatalog() {}
}
