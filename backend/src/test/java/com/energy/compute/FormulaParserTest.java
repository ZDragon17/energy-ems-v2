package com.energy.compute;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 虚拟点位受限公式引擎：语法白名单、运算语义、空值传播、注入面拒绝。
 * 期望值均为手算。
 */
class FormulaParserTest {

    private static BigDecimal eval(String expr, Map<String, BigDecimal> vars) {
        FormulaParser.Parsed parsed = FormulaParser.parse(expr);
        return FormulaParser.eval(parsed.root(), vars);
    }

    private static Map<String, BigDecimal> vars(String... kv) {
        Map<String, BigDecimal> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], new BigDecimal(kv[i + 1]));
        }
        return m;
    }

    @Test
    @DisplayName("四则与优先级：1+2*3=7，(1+2)*3=9")
    void precedenceAndParens() {
        assertEquals(0, new BigDecimal("7").compareTo(eval("1+2*3", Map.of())));
        assertEquals(0, new BigDecimal("9").compareTo(eval("(1+2)*3", Map.of())));
        assertEquals(0, new BigDecimal("2.5").compareTo(eval("10/4", Map.of())));
        assertEquals(0, new BigDecimal("-1.5").compareTo(eval("1 - 2.5", Map.of())));
    }

    @Test
    @DisplayName("一元负号与嵌套括号：-(2+3)*-2=10，((1+2))=3")
    void unaryMinusAndNesting() {
        assertEquals(0, new BigDecimal("10").compareTo(eval("-(2+3)*-2", Map.of())));
        assertEquals(0, new BigDecimal("3").compareTo(eval("((1+2))", Map.of())));
    }

    @Test
    @DisplayName("点位引用与除零：D=a+b 正常；除零该槽位为 null 而不是抛错")
    void varRefsAndDivByZero() {
        assertEquals(0, new BigDecimal("9").compareTo(eval("{a}+{b}", vars("a", "4", "b", "5"))));
        assertNull(eval("{a}/{b}", vars("a", "10", "b", "0")));
        assertNull(eval("{a}/0", vars("a", "10")));
    }

    @Test
    @DisplayName("缺数传播：任一引用缺数，结果为 null（不补 0）")
    void missingVarPropagates() {
        assertNull(eval("{a}+{b}", vars("a", "4")));
        assertNull(eval("{a}*{b}", vars("b", "0")));
    }

    @Test
    @DisplayName("引用码集合按出现顺序去重，供取数")
    void referencedCodesCollected() {
        var parsed = FormulaParser.parse("{importKwh} + {importKwh} * ({pvPower} - 1)");
        assertEquals(java.util.List.of("importKwh", "pvPower"), java.util.List.copyOf(parsed.codes()));
    }

    @Test
    @DisplayName("点位码允许字母数字下划线点")
    void codeCharset() {
        assertEquals(0, new BigDecimal("1").compareTo(eval("{grid_meter.total}", vars("grid_meter.total", "1"))));
    }

    @Test
    @DisplayName("注入面拒绝：函数调用/属性访问/引号/分号等白名单外字符全部拒绝")
    void injectionRejected() {
        String[] bad = {
                "T(java.lang.Runtime)", "''.getClass()", "{a};DROP TABLE x", "{a} OR 1=1",
                "import java.io", "{a}\\u0041", "system('ls')", "1;2", "{a}{b}", "1 # 2",
        };
        for (String expr : bad) {
            assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse(expr),
                    "应拒绝: " + expr);
        }
    }

    @Test
    @DisplayName("语法错误带位置：未闭合括号/点位/结尾多余")
    void syntaxErrors() {
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse("(1+2"));
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse("{a"));
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse("{}"));
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse("1+"));
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse("1 2"));
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse(""));
        assertThrows(FormulaParser.ParseException.class, () -> FormulaParser.parse("1."));
    }

    @Test
    @DisplayName("长度上限：表达式/点位码超长拒绝（防御超长输入）")
    void lengthLimits() {
        assertThrows(FormulaParser.ParseException.class,
                () -> FormulaParser.parse("1+" .repeat(300) + "1"));
        assertThrows(FormulaParser.ParseException.class,
                () -> FormulaParser.parse("{" + "a".repeat(65) + "}"));
        // 恰好在上限内可用
        assertTrue(FormulaParser.parse("{" + "a".repeat(64) + "}+1") != null);
    }
}
