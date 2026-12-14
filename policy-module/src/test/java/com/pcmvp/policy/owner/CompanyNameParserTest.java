package com.pcmvp.policy.owner;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 通用解析：标准全称、区划+组织形式、无前缀、书名号、解析失败返回空。样例均为虚构企业名。 */
class CompanyNameParserTest {

    @Test
    void coreFromStandardFullName() {
        assertEquals("云溪", CompanyNameParser.core("云溪股份有限公司"));
        assertEquals("云溪", CompanyNameParser.core("云溪有限责任公司"));
        assertEquals("云溪", CompanyNameParser.core("云溪集团公司"));
    }

    @Test
    void coreStripsAdminPrefixAndOrgForm() {
        assertEquals("云溪", CompanyNameParser.core("海城市云溪股份有限公司"));
        assertEquals("云溪", CompanyNameParser.core("广东省云州市云溪股份有限公司"));
        assertEquals("云溪", CompanyNameParser.core("深圳市云溪（集团）股份有限公司"));
    }

    @Test
    void coreWithoutAnyPrefix() {
        assertEquals("云溪", CompanyNameParser.core("云溪"));
        assertEquals("云溪股份", CompanyNameParser.core("云溪股份"));
    }

    @Test
    void coreFromBookTitleMarks() {
        assertEquals("云溪", CompanyNameParser.core("《云溪股份有限公司物业租赁管理制度》"));
    }

    @Test
    void coreFailsOnBareOrgFormOrGarbage() {
        assertEquals("", CompanyNameParser.core("股份有限公司"));
        assertEquals("", CompanyNameParser.core("有限公司"));
        assertEquals("", CompanyNameParser.core(""));
        assertEquals("", CompanyNameParser.core(null));
    }

    @Test
    void institutionTitleYieldsOwnerCompany() {
        CompanyNameParser.Result result =
                CompanyNameParser.parseInstitution("海城市云溪股份有限公司物业租赁管理制度");
        assertEquals("海城市云溪股份有限公司", result.ownerCompany());
        assertEquals("云溪", result.coreKey());
        CompanyNameParser.Result quoted =
                CompanyNameParser.parseInstitution("《云溪股份有限公司租赁管理办法》");
        assertEquals("云溪股份有限公司", quoted.ownerCompany());
        assertEquals("云溪", quoted.coreKey());
    }

    @Test
    void publicPolicyTitleIsNotInstitution() {
        // 无「公司/企业」字样的政策标题一律按公共政策处理
        assertNull(CompanyNameParser.parseInstitution("海城市住房租赁管理办法"));
        assertNull(CompanyNameParser.parseInstitution("物业租赁管理规定"));
        assertNull(CompanyNameParser.parseInstitution(null));
        assertNull(CompanyNameParser.parseInstitution("  "));
        assertNull(CompanyNameParser.parseInstitution("云溪物业租赁管理制度"));
        // 标题中段含“公司”字样但剥离制度后缀后不以组织形式结尾的政府公文，不判为企业制度
        assertNull(CompanyNameParser.parseInstitution("某市南山区股份合作公司集体资产租赁监督管理实施细则"));
        // 组织形式出现在中段、制度后缀前还有别的词的，同样不判为企业制度
        assertNull(CompanyNameParser.parseInstitution("某公司集体资产租赁监督管理暂行办法"));
    }
}
