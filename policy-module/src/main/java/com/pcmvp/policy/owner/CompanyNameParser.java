package com.pcmvp.policy.owner;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 企业名称与制度标题的通用解析：从政策标题提取归属企业全称与核心字号。
 * <p>词表只包含行政区划与组织形式的通用词汇，不含任何具体企业名或政策名；
 * 解析失败（字号为空）返回空，由调用方留空待人工补填，不阻塞入库。
 */
public final class CompanyNameParser {

    private CompanyNameParser() {
    }

    /** 制度类标题的通用特征词（后缀剥离用，从长到短）。 */
    private static final List<String> INSTITUTION_SUFFIXES = List.of(
            "物业租赁管理制度", "物业租赁管理办法", "资产租赁管理制度", "资产租赁管理办法",
            "租赁管理制度", "租赁管理办法", "物业管理制度", "物业管理办法",
            "房产管理制度", "房产管理办法", "管理制度", "管理办法", "管理规定",
            "实施细则", "实施办法", "暂行办法", "租赁制度");

    /** 组织形式后缀（从长到短，反复剥离）。 */
    private static final List<String> ORG_FORM_SUFFIXES = List.of(
            "集团股份有限公司", "股份有限公司", "有限责任公司", "集团有限公司",
            "集团公司", "控股公司", "总公司", "分公司", "有限公司",
            "合伙企业", "合作社", "公司", "集团");

    /** 常见行政区划的通用简称（省级行政区 + 直辖市，无后缀形态）。 */
    private static final Set<String> ADMIN_SHORT_NAMES = Set.of(
            "北京", "天津", "上海", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江",
            "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南",
            "广东", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海",
            "广西", "内蒙古", "西藏", "宁夏", "新疆", "香港", "澳门", "台湾");

    /** 带后缀的行政区划前缀，如 深圳市 / 南山区 / 广东省，反复剥离。 */
    private static final Pattern ADMIN_PREFIX = Pattern.compile(
            "^([\u4e00-\u9fa5]{2,8}?(?:省|自治区|自治州|特别行政区|市|区|县|旗|盟|地区|新区|合作区|街道|镇|乡))");

    /** 解析结果：归属企业全称 + 核心字号。 */
    public record Result(String ownerCompany, String coreKey) {
    }

    /**
     * 政策标题 → 归属企业。仅当标题命中制度类特征词、且剥离制度后缀后
     * 剩余部分以组织形式后缀结尾（企业全称的结构特征，政府公文含“公司”字样的不满足）才返回结果，
     * 否则返回 null（公共政策）。
     */
    public static Result parseInstitution(String title) {
        if (title == null || title.isBlank()) {
            return null;
        }
        String cleaned = stripQuotes(title.trim());
        for (String suffix : INSTITUTION_SUFFIXES) {
            if (cleaned.length() > suffix.length() && cleaned.endsWith(suffix)) {
                String owner = cleaned.substring(0, cleaned.length() - suffix.length()).trim();
                if (endsWithOrgForm(owner)) {
                    String coreKey = core(owner);
                    return coreKey.isEmpty() ? null : new Result(owner, coreKey);
                }
                return null;
            }
        }
        return null;
    }

    /** 归属企业全称的结构特征：以组织形式后缀结尾。 */
    private static boolean endsWithOrgForm(String text) {
        for (String suffix : ORG_FORM_SUFFIXES) {
            if (text.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /** 企业全称或制度标题 → 核心字号；解析失败返回空串。 */
    public static String core(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String text = stripQuotes(name.trim());
        // 整条制度标题（如《XX公司物业租赁管理制度》）先剥制度类后缀，再按企业全称继续
        for (String suffix : INSTITUTION_SUFFIXES) {
            if (text.length() >= suffix.length() && text.endsWith(suffix)) {
                text = text.substring(0, text.length() - suffix.length()).trim();
                break;
            }
        }
        // 括注（如“（集团）”）不属于字号
        text = text.replaceAll("[（(][^（）()]{1,8}[）)]", "");
        boolean changed = true;
        while (changed && !text.isEmpty()) {
            changed = false;
            for (String suffix : ORG_FORM_SUFFIXES) {
                if (text.length() >= suffix.length() && text.endsWith(suffix)) {
                    text = text.substring(0, text.length() - suffix.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        changed = true;
        while (changed) {
            changed = false;
            Matcher matcher = ADMIN_PREFIX.matcher(text);
            if (matcher.find()) {
                text = text.substring(matcher.end()).trim();
                changed = true;
                continue;
            }
            for (String shortName : ADMIN_SHORT_NAMES) {
                if (text.length() > shortName.length() && text.startsWith(shortName)) {
                    text = text.substring(shortName.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        // 剩余不足两个汉字视为解析失败，宁缺毋滥
        if (text.isEmpty() || text.replaceAll("[^\u4e00-\u9fa5A-Za-z0-9]", "").length() < 2) {
            return "";
        }
        return text;
    }

    private static String stripQuotes(String text) {
        return text.replace("《", "").replace("》", "")
                .replace("“", "").replace("”", "")
                .replace("\"", "").replace(" ", "").replace("\u00a0", "").trim();
    }
}
