package com.pcmvp.policy.eval.scoring;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 判分舍入口径的六条契约：必须与 Python {@code round(x, n)} 逐位一致。
 *
 * <p><b>唯一正确的实现</b>是 {@code new BigDecimal(double).setScale(scale, HALF_EVEN)}：
 * 用 double 的<b>精确二进制值</b>构造 BigDecimal，再做 banker's rounding。
 * 生产实现在 {@link Aggregates#roundHalfEven(double, int)}；本测试通过
 * {@link #roundUnderTest(double, int)} 转发过去，反例时只改这个转发方法，不碰生产代码。
 *
 * <p><b>为什么必须是 {@code new BigDecimal(double)} 而不是 {@code BigDecimal.valueOf(double)}：</b>
 * {@code valueOf} 走 {@code Double.toString}，拿到的是"最短的、能解析回该 double 的十进制串"，
 * 它<b>不是</b>该 double 的精确值。把这个短串当成真值，就会在末位凭空造出一个不存在的 tie，
 * 再让 HALF_EVEN / HALF_UP 去"判偶奇"，结果必然错。
 * 判据：十进制短串 ≠ 该 double 精确值时，{@code valueOf} 会造出不存在的 tie。
 * <ul>
 *   <li>{@code 0.5 / 2.5 / 3.5} 二进制精确（短串 = 真值）→ {@code valueOf} 恰好也算对，
 *       所以这三条里只有 {@code 2.5@0} 能钉死 HALF_UP（真 tie 必须判偶）；</li>
 *   <li>{@code 0.12315 / 0.12305 / 2.5e-4 / 2.675} 二进制不精确（短串 ≠ 真值）→
 *       {@code valueOf} 把短串的伪 tie 当真，六条里这几条全错。</li>
 * </ul>
 *
 * <p>六条各钉死一种错法（把错误实现套到 {@link #roundUnderTest} 上即可复现反例）：
 * <table border="1">
 *   <caption>输入 / 小数位 / 期望 / 能钉死</caption>
 *   <tr><th>输入</th><th>位</th><th>期望</th><th>钉死</th></tr>
 *   <tr><td>0.12315</td><td>4</td><td>0.1231</td><td>HALF_UP（短串末位 5 被进位）</td></tr>
 *   <tr><td>0.12325</td><td>4</td><td>0.1232</td><td>HALF_UP（同上）</td></tr>
 *   <tr><td>0.12305</td><td>4</td><td>0.1231</td><td>valueOf + HALF_EVEN（伪 tie 判偶↓）</td></tr>
 *   <tr><td>2.5e-4</td><td>4</td><td>0.0003</td><td>valueOf + HALF_EVEN（伪 tie 判偶↓）</td></tr>
 *   <tr><td>2.675</td><td>2</td><td>2.67</td><td>valueOf + HALF_EVEN（伪 tie 判偶↑）</td></tr>
 *   <tr><td>2.5</td><td>0</td><td>2</td><td>HALF_UP（真 tie 且无二进制误差）</td></tr>
 * </table>
 */
class JudgeRoundingTest {

    /**
     * 被测口径的转发点。生产实现是 {@link Aggregates#roundHalfEven(double, int)}；
     * 做反例验证时只临时替换本方法体（见类注释），验证完立刻还原，不动生产文件。
     */
    private static double roundUnderTest(double value, int scale) {
        return Aggregates.roundHalfEven(value, scale);
    }

    private static void assertRound(double expected, double value, int scale, String pins) {
        assertEquals(expected, roundUnderTest(value, scale), 0.0,
                () -> "round(" + value + ", " + scale + ") 必须等于 " + expected + "；" + pins);
    }

    /** 0.12315 的 double 真值是 0.12314999...，末位不是 5；HALF_UP 若按短串判会错进到 0.1232。 */
    @Test
    void binaryValueJustBelowTieMustNotBeRoundedUp_byHalfUp() {
        assertRound(0.1231, 0.12315, 4, "用 HALF_UP 会把 0.12315 这个短串末位 5 当成进位信号");
    }

    /** 同上一例：0.12324999... 必须停在 0.1232，HALF_UP 按短串会给 0.1233。 */
    @Test
    void binaryValueJustBelowTieMustNotBeRoundedUp_byHalfUp_second() {
        assertRound(0.1232, 0.12325, 4, "用 HALF_UP 会把 0.12325 这个短串末位 5 当成进位信号");
    }

    /** 0.12305 的 double 真值是 0.12305000000000000659...（略大于 tie）→ 必须进到 0.1231；
     *  valueOf 拿到短串 "0.12305" 造出伪 tie，HALF_EVEN 判偶停在 0.1230。 */
    @Test
    void binaryValueJustAboveTieMustRoundUp_valueOfFabricatesTie() {
        assertRound(0.1231, 0.12305, 4, "用 BigDecimal.valueOf + HALF_EVEN 会停在 0.1230");
    }

    /** 2.5e-4 的 double 真值略大于 0.00025 → 必须进到 0.0003；
     *  valueOf 短串 "2.5E-4" 造出伪 tie，HALF_EVEN 停在 0.0002。 */
    @Test
    void scientificNotationJustAboveTieMustRoundUp_valueOfFabricatesTie() {
        assertRound(0.0003, 2.5e-4, 4, "用 BigDecimal.valueOf + HALF_EVEN 会停在 0.0002");
    }

    /** 2.675 的 double 真值是 2.67499999...（小于 tie）→ 必须停在 2.67；
     *  valueOf 短串 "2.675" 造出伪 tie，HALF_EVEN 进位到 2.68。 */
    @Test
    void binaryValueJustBelowTieMustStayDown_valueOfFabricatesTie() {
        assertRound(2.67, 2.675, 2, "用 BigDecimal.valueOf + HALF_EVEN 会进到 2.68");
    }

    /** 2.5 二进制精确（短串 = 真值）：这是真 tie，HALF_EVEN 判偶给 2；HALF_UP 给 3。
     *  本条同时证明"不是所有错误都来自二进制误差"——mode 错一样会挂。 */
    @Test
    void binaryExactTieMustGoToEven_notHalfUp() {
        assertRound(2.0, 2.5, 0, "用 HALF_UP 会给 3（2.5 是二进制精确的真 tie，判偶才是 2）");
    }

    // 反例验证记录（验证后已还原为生产转发，见 roundUnderTest）：
    //  A) 把 roundUnderTest 改成 BigDecimal.valueOf(value).setScale(scale, HALF_EVEN)：
    //     0.12315 / 0.12305 / 2.5e-4 / 2.675 红（短串伪 tie）；
    //     0.12325 恰为偶数位、2.5 为真 tie 判偶 → 绿。
    //  B) 把 roundUnderTest 改成 BigDecimal.valueOf(value).setScale(scale, HALF_UP)：
    //     0.12315 / 0.12325 / 2.675 / 2.5 红（HALF_UP 撞上短串伪 tie 或真 tie）；
    //     0.12305 / 2.5e-4 短串伪 tie 恰好进位到期望值 → 绿。
    //  C) 只把正确实现里的 HALF_EVEN 换成 HALF_UP（保留 new BigDecimal(double)）：
    //     仅 2.5 红（真 tie 判偶）；其余五条 double 真值不在 tie 上 → 绿。
    //  三条错法各有各的红法，六条用例合起来才把口径钉死。
}
