package com.energy.compute;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 虚拟点位受限公式解析与求值。
 *
 * <p>语法（LL(1) 递归下降，单遍无回溯）：数字、四则运算 {@code + - * /}、括号、
 * 一元负号、点位引用 {@code {code}}（code 为字母/数字/下划线）；空白忽略。</p>
 *
 * <p><b>安全边界</b>：词法白名单外字符直接拒绝——没有标识符、方法调用、属性访问，
 * 不存在表达式注入面；无回溯解析，不存在 ReDoS 面；表达式长度与点位码长度有上限。
 * 求值为纯 BigDecimal 十进制运算。</p>
 *
 * <p><b>空值语义</b>：引用的点位在该时刻缺数（null）时结果为 null（不补 0——
 * 0 是一个值，补 0 会伪造数据）；除数为 0 时该槽位结果为 null（不抛错中断整条曲线）。</p>
 */
public final class FormulaParser {

    /** 表达式最大长度：防御超长输入拖垮解析 */
    public static final int MAX_EXPRESSION_LENGTH = 512;
    /** 点位码最大长度 */
    public static final int MAX_CODE_LENGTH = 64;

    private FormulaParser() {
    }

    /** 表达式语法非法（带位置信息） */
    public static final class ParseException extends RuntimeException {
        public ParseException(String message) {
            super(message);
        }
    }

    /** 表达式 AST 节点 */
    public sealed interface Node permits Num, Var, Neg, BinOp {
    }

    public record Num(BigDecimal value) implements Node {
    }

    /** 点位引用：求值时从变量表取，缺数传播 null */
    public record Var(String code) implements Node {
    }

    public record Neg(Node inner) implements Node {
    }

    /** op ∈ + - * / */
    public record BinOp(char op, Node left, Node right) implements Node {
    }

    /** 解析结果：AST 根 + 引用的点位码集合（保序去重，供取数） */
    public record Parsed(Node root, Set<String> codes) {
    }

    /**
     * 解析表达式。
     *
     * @throws ParseException 语法非法 / 超长 / 引用了空码
     */
    public static Parsed parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new ParseException("表达式不能为空");
        }
        if (expression.length() > MAX_EXPRESSION_LENGTH) {
            throw new ParseException("表达式超长（>" + MAX_EXPRESSION_LENGTH + "）");
        }
        Parser p = new Parser(expression);
        Node root = p.parseExpr();
        p.expectEnd();
        return new Parsed(root, p.codes);
    }

    /**
     * 求值。变量缺失（vars 中无该码或值为 null）与除零返回 null 并沿树向上传播。
     */
    public static BigDecimal eval(Node node, Map<String, BigDecimal> vars) {
        if (node instanceof Num n) {
            return n.value();
        }
        if (node instanceof Var v) {
            return vars.get(v.code());
        }
        if (node instanceof Neg neg) {
            BigDecimal inner = eval(neg.inner(), vars);
            return inner == null ? null : inner.negate();
        }
        BinOp bin = (BinOp) node;
        BigDecimal left = eval(bin.left(), vars);
        BigDecimal right = eval(bin.right(), vars);
        if (left == null || right == null) {
            return null;
        }
        return switch (bin.op()) {
            case '+' -> left.add(right);
            case '-' -> left.subtract(right);
            case '*' -> left.multiply(right);
            case '/' -> right.signum() == 0 ? null
                    : left.divide(right, 6, java.math.RoundingMode.HALF_UP);
            default -> throw new IllegalStateException("非法运算符: " + bin.op());
        };
    }

    // ==================== 递归下降解析（单遍） ====================

    private static final class Parser {
        private final String src;
        private int pos;
        private final Set<String> codes = new LinkedHashSet<>();

        Parser(String src) {
            this.src = src;
        }

        Node parseExpr() {
            Node left = parseTerm();
            while (true) {
                skipSpaces();
                if (peek() == '+' || peek() == '-') {
                    char op = take();
                    left = new BinOp(op, left, parseTerm());
                } else {
                    return left;
                }
            }
        }

        Node parseTerm() {
            Node left = parseFactor();
            while (true) {
                skipSpaces();
                if (peek() == '*' || peek() == '/') {
                    char op = take();
                    left = new BinOp(op, left, parseFactor());
                } else {
                    return left;
                }
            }
        }

        Node parseFactor() {
            skipSpaces();
            char c = peek();
            if (c == '-') {
                take();
                return new Neg(parseFactor());
            }
            if (c == '+') {
                take();
                return parseFactor();
            }
            if (c == '(') {
                take();
                Node inner = parseExpr();
                skipSpaces();
                if (peek() != ')') {
                    throw new ParseException("缺少右括号, 位置 " + pos);
                }
                take();
                return inner;
            }
            if (c == '{') {
                return parseVar();
            }
            if (c >= '0' && c <= '9') {
                return parseNumber();
            }
            throw new ParseException("非法字符 '" + printable(c) + "', 位置 " + pos
                    + "（只允许数字、+ - * /、括号与 {点位码}）");
        }

        private Node parseVar() {
            take(); // '{'
            StringBuilder code = new StringBuilder();
            while (peek() != '}' && peek() != '\0') {
                char c = take();
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '_' || c == '.';
                if (!ok) {
                    throw new ParseException("点位码含非法字符 '" + printable(c) + "', 位置 " + (pos - 1));
                }
                if (code.length() >= MAX_CODE_LENGTH) {
                    throw new ParseException("点位码超长（>" + MAX_CODE_LENGTH + "）");
                }
                code.append(c);
            }
            if (peek() != '}') {
                throw new ParseException("点位引用缺少 '}', 位置 " + pos);
            }
            take();
            if (code.isEmpty()) {
                throw new ParseException("点位引用为空, 位置 " + pos);
            }
            codes.add(code.toString());
            return new Var(code.toString());
        }

        private Node parseNumber() {
            int start = pos;
            while (peek() >= '0' && peek() <= '9') {
                take();
            }
            if (peek() == '.') {
                take();
                if (peek() < '0' || peek() > '9') {
                    throw new ParseException("小数点后缺少数字, 位置 " + pos);
                }
                while (peek() >= '0' && peek() <= '9') {
                    take();
                }
            }
            return new Num(new BigDecimal(src.substring(start, pos)));
        }

        private char peek() {
            return pos < src.length() ? src.charAt(pos) : '\0';
        }

        private char take() {
            char c = peek();
            pos++;
            return c;
        }

        private void skipSpaces() {
            while (peek() == ' ' || peek() == '\t' || peek() == '\n' || peek() == '\r') {
                pos++;
            }
        }

        void expectEnd() {
            skipSpaces();
            if (pos < src.length()) {
                throw new ParseException("表达式存在无法解析的尾部, 位置 " + pos);
            }
        }

        private static String printable(char c) {
            return c == '\0' ? "EOF" : String.valueOf(c);
        }
    }
}
