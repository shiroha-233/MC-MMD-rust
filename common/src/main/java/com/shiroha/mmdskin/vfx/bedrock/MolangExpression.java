package com.shiroha.mmdskin.vfx.bedrock;

import com.shiroha.mmdskin.vfx.VfxDiagnostic;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable, load-time compiled pure-scalar Molang expression from the manifest-v1 §4 whitelist.
 * Supports numbers, parentheses, unary +/- / !, arithmetic, comparisons, short-circuit && and ||,
 * ternary ?:, and whitelisted math.* functions. Trig inputs are degrees. Identifiers and math
 * function names are case-insensitive. No assignment, loops, strings, or external access.
 */
public final class MolangExpression {
    public static final int MAX_LENGTH = 512;
    public static final int MAX_AST_NODES = 128;
    public static final int MAX_PARSE_DEPTH = 24;

    private static final Map<String, Integer> VARIABLE_IDS = buildVariables();
    private static final Map<String, Func> FUNCTIONS = buildFunctions();

    private static final int OP_CONST = 0;
    private static final int OP_VAR = 1;
    private static final int OP_NEG = 2;
    private static final int OP_POS = 3;
    private static final int OP_NOT = 4;
    private static final int OP_ADD = 5;
    private static final int OP_SUB = 6;
    private static final int OP_MUL = 7;
    private static final int OP_DIV = 8;
    private static final int OP_LT = 9;
    private static final int OP_LE = 10;
    private static final int OP_GT = 11;
    private static final int OP_GE = 12;
    private static final int OP_EQ = 13;
    private static final int OP_NE = 14;
    private static final int OP_AND = 15;
    private static final int OP_OR = 16;
    private static final int OP_TERNARY = 17;
    private static final int OP_CALL = 18;

    // Variable slots in MolangContext
    static final int V_PARTICLE_AGE = 0;
    static final int V_PARTICLE_LIFETIME = 1;
    static final int V_EMITTER_AGE = 2;
    static final int V_EMITTER_LIFETIME = 3;
    static final int V_PRAND_1 = 4;
    static final int V_ERAND_1 = 8;

    private enum Func {
        SIN(1), COS(1), ABS(1), CLAMP(3), LERP(3), MIN(2), MAX(2),
        SQRT(1), POW(2), FLOOR(1), CEIL(1), RANDOM(2);

        final int arity;

        Func(int arity) {
            this.arity = arity;
        }
    }

    private static final class Node {
        final int op;
        final int a;
        final int b;
        final int c;
        final double num;
        final Func func;
        final Node left;
        final Node mid;
        final Node right;

        private Node(int op, double num, int varIndex) {
            this.op = op;
            this.num = num;
            this.a = varIndex;
            this.b = 0;
            this.c = 0;
            this.func = null;
            this.left = null;
            this.mid = null;
            this.right = null;
        }

        private Node(int op, Node left, Node mid, Node right) {
            this.op = op;
            this.num = 0;
            this.a = 0;
            this.b = 0;
            this.c = 0;
            this.func = null;
            this.left = left;
            this.mid = mid;
            this.right = right;
        }

        private Node(Func func, Node[] args) {
            this.op = OP_CALL;
            this.num = 0;
            this.a = 0;
            this.b = 0;
            this.c = 0;
            this.func = func;
            // call()/rangeOf() read 1-arg functions from left, 2-arg from left+right and
            // 3-arg from left+mid+right. Pack arguments into those slots by arity so a
            // two-argument call never leaves `right` null.
            switch (args.length) {
                case 1 -> {
                    this.left = args[0];
                    this.mid = null;
                    this.right = null;
                }
                case 2 -> {
                    this.left = args[0];
                    this.mid = null;
                    this.right = args[1];
                }
                default -> {
                    this.left = args.length > 0 ? args[0] : null;
                    this.mid = args.length > 1 ? args[1] : null;
                    this.right = args.length > 2 ? args[2] : null;
                }
            }
        }
    }

    private final Node root;
    private final String source;
    private final int nodeCount;
    private final String fieldPath;

    private MolangExpression(Node root, String source, int nodeCount, String fieldPath) {
        this.root = root;
        this.source = source;
        this.nodeCount = nodeCount;
        this.fieldPath = fieldPath;
    }

    public String source() {
        return source;
    }

    public String fieldPath() {
        return fieldPath;
    }

    public int nodeCount() {
        return nodeCount;
    }

    /** Compiles or throws {@link MolangCompileException} on any syntax, whitelist, or budget violation. */
    public static MolangExpression compile(String expression, String fieldPath) {
        String path = fieldPath == null ? "expression" : fieldPath;
        if (expression == null) {
            throw new MolangCompileException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Molang expression is null");
        }
        if (expression.length() > MAX_LENGTH) {
            throw new MolangCompileException(path, VfxDiagnostic.Code.BUDGET_CLAMPED,
                    "Molang expression length " + expression.length() + " exceeds " + MAX_LENGTH);
        }
        if (expression.isBlank()) {
            throw new MolangCompileException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Molang expression is blank");
        }
        Parser parser = new Parser(expression, path);
        Node root = parser.parseExpression(1);
        parser.skipSpace();
        if (parser.pos < expression.length()) {
            throw parser.error("Unexpected trailing characters at offset " + parser.pos);
        }
        return new MolangExpression(root, expression, parser.nodes, path);
    }

    public static MolangExpression compile(String expression) {
        return compile(expression, "expression");
    }

    /** Convenience one-off evaluation using an existing context (no allocation for compiled AST). */
    public static double eval(String expression, MolangContext context, double defaultValue) {
        MolangExpression compiled = compile(expression);
        return compiled.evaluate(context, defaultValue);
    }

    /**
     * Evaluates with bounded node visits and finite-number checks. Returns {@code defaultValue}
     * on division by zero, negative sqrt, pow overflow, non-finite result, or node budget exhaustion,
     * recording the fault on {@code ctx}.
     */
    public double evaluate(MolangContext ctx, double defaultValue) {
        if (ctx == null) {
            return defaultValue;
        }
        ctx.beginEvaluation();
        try {
            double value = evalNode(root, ctx);
            if (!Double.isFinite(value)) {
                return ctx.fault("Non-finite Molang result in " + fieldPath);
            }
            return value;
        } catch (MolangContext.EvalAbort abort) {
            if (abort == MolangContext.EvalAbort.BUDGET) {
                ctx.fault("Molang node visit budget exceeded in " + fieldPath);
            }
            return defaultValue;
        }
    }

    public double evaluate(MolangContext ctx) {
        return evaluate(ctx, 0.0);
    }

    private double evalNode(Node n, MolangContext ctx) {
        ctx.consumeNode();
        switch (n.op) {
            case OP_CONST:
                return n.num;
            case OP_VAR:
                return variable(n.a, ctx);
            case OP_NEG:
                return finite(-evalNode(n.left, ctx), ctx);
            case OP_POS:
                return evalNode(n.left, ctx);
            case OP_NOT:
                return truthy(evalNode(n.left, ctx)) ? 0.0 : 1.0;
            case OP_ADD:
                return finite(evalNode(n.left, ctx) + evalNode(n.right, ctx), ctx);
            case OP_SUB:
                return finite(evalNode(n.left, ctx) - evalNode(n.right, ctx), ctx);
            case OP_MUL:
                return finite(evalNode(n.left, ctx) * evalNode(n.right, ctx), ctx);
            case OP_DIV: {
                double numer = evalNode(n.left, ctx);
                double denom = evalNode(n.right, ctx);
                if (denom == 0.0) {
                    return ctx.fault("Division by zero in " + fieldPath);
                }
                return finite(numer / denom, ctx);
            }
            case OP_LT:
                return evalNode(n.left, ctx) < evalNode(n.right, ctx) ? 1.0 : 0.0;
            case OP_LE:
                return evalNode(n.left, ctx) <= evalNode(n.right, ctx) ? 1.0 : 0.0;
            case OP_GT:
                return evalNode(n.left, ctx) > evalNode(n.right, ctx) ? 1.0 : 0.0;
            case OP_GE:
                return evalNode(n.left, ctx) >= evalNode(n.right, ctx) ? 1.0 : 0.0;
            case OP_EQ:
                return evalNode(n.left, ctx) == evalNode(n.right, ctx) ? 1.0 : 0.0;
            case OP_NE:
                return evalNode(n.left, ctx) != evalNode(n.right, ctx) ? 1.0 : 0.0;
            case OP_AND:
                if (!truthy(evalNode(n.left, ctx))) {
                    return 0.0;
                }
                return truthy(evalNode(n.right, ctx)) ? 1.0 : 0.0;
            case OP_OR:
                if (truthy(evalNode(n.left, ctx))) {
                    return 1.0;
                }
                return truthy(evalNode(n.right, ctx)) ? 1.0 : 0.0;
            case OP_TERNARY:
                return truthy(evalNode(n.left, ctx)) ? evalNode(n.mid, ctx) : evalNode(n.right, ctx);
            case OP_CALL:
                return call(n, ctx);
            default:
                return ctx.fault("Invalid AST node");
        }
    }

    private double call(Node n, MolangContext ctx) {
        switch (n.func) {
            case SIN:
                return finite(Math.sin(Math.toRadians(evalNode(n.left, ctx))), ctx);
            case COS:
                return finite(Math.cos(Math.toRadians(evalNode(n.left, ctx))), ctx);
            case ABS:
                return finite(Math.abs(evalNode(n.left, ctx)), ctx);
            case FLOOR:
                return finite(Math.floor(evalNode(n.left, ctx)), ctx);
            case CEIL:
                return finite(Math.ceil(evalNode(n.left, ctx)), ctx);
            case SQRT: {
                double x = evalNode(n.left, ctx);
                if (x < 0.0) {
                    return ctx.fault("math.sqrt of negative value in " + fieldPath);
                }
                return finite(Math.sqrt(x), ctx);
            }
            case CLAMP: {
                double x = evalNode(n.left, ctx);
                double lo = evalNode(n.mid, ctx);
                double hi = evalNode(n.right, ctx);
                return Math.min(Math.max(x, lo), hi);
            }
            case LERP: {
                double a = evalNode(n.left, ctx);
                double b = evalNode(n.mid, ctx);
                double t = evalNode(n.right, ctx);
                return finite(a + (b - a) * t, ctx);
            }
            case MIN:
                return Math.min(evalNode(n.left, ctx), evalNode(n.right, ctx));
            case MAX:
                return Math.max(evalNode(n.left, ctx), evalNode(n.right, ctx));
            case POW: {
                double base = evalNode(n.left, ctx);
                double exp = evalNode(n.right, ctx);
                double r = Math.pow(base, exp);
                if (!Double.isFinite(r)) {
                    return ctx.fault("math.pow overflow/non-finite in " + fieldPath);
                }
                return r;
            }
            case RANDOM: {
                double a = evalNode(n.left, ctx);
                double b = evalNode(n.right, ctx);
                if (!Double.isFinite(a) || !Double.isFinite(b)) {
                    return ctx.fault("math.random non-finite bound in " + fieldPath);
                }
                double lo = Math.min(a, b);
                double hi = Math.max(a, b);
                if (lo == hi) {
                    return lo;
                }
                return finite(lo + (hi - lo) * ctx.nextRandomUnit(), ctx);
            }
            default:
                return ctx.fault("Unsupported function in " + fieldPath);
        }
    }

    private static double variable(int id, MolangContext ctx) {
        if (id < V_PRAND_1) {
            return switch (id) {
                case V_PARTICLE_AGE -> ctx.particleAge();
                case V_PARTICLE_LIFETIME -> ctx.particleLifetime();
                case V_EMITTER_AGE -> ctx.emitterAge();
                case V_EMITTER_LIFETIME -> ctx.emitterLifetime();
                default -> 0.0;
            };
        }
        if (id < V_ERAND_1) {
            return ctx.particleRandom(id - V_PRAND_1 + 1);
        }
        return ctx.emitterRandom(id - V_ERAND_1 + 1);
    }

    private static boolean truthy(double v) {
        return v != 0.0;
    }

    private static double finite(double v, MolangContext ctx) {
        if (!Double.isFinite(v)) {
            return ctx.fault("Arithmetic overflow / non-finite result");
        }
        return v;
    }

    /** Static numeric range estimate used only for the native EmitterDef summary fields. */
    double[] estimateRange() {
        return rangeOf(root);
    }

    private static double[] rangeOf(Node n) {
        if (n.op == OP_CONST) {
            return new double[]{n.num, n.num};
        }
        if (n.op == OP_VAR) {
            return switch (n.a) {
                case V_PARTICLE_AGE, V_EMITTER_AGE -> new double[]{0.0, 30.0};
                case V_PARTICLE_LIFETIME, V_EMITTER_LIFETIME -> new double[]{0.01, 30.0};
                default -> new double[]{0.0, 1.0};
            };
        }
        if (n.op == OP_POS) {
            return rangeOf(n.left);
        }
        if (n.op == OP_NEG) {
            double[] r = rangeOf(n.left);
            return r == null ? null : new double[]{-r[1], -r[0]};
        }
        if (n.op == OP_ADD || n.op == OP_SUB || n.op == OP_MUL) {
            double[] l = rangeOf(n.left);
            double[] r = rangeOf(n.right);
            if (l == null || r == null) {
                return null;
            }
            if (n.op == OP_ADD) {
                return new double[]{l[0] + r[0], l[1] + r[1]};
            }
            if (n.op == OP_SUB) {
                return new double[]{l[0] - r[1], l[1] - r[0]};
            }
            double p1 = l[0] * r[0], p2 = l[0] * r[1], p3 = l[1] * r[0], p4 = l[1] * r[1];
            return new double[]{Math.min(Math.min(p1, p2), Math.min(p3, p4)),
                    Math.max(Math.max(p1, p2), Math.max(p3, p4))};
        }
        if (n.op == OP_CALL && n.func == Func.RANDOM) {
            double[] l = rangeOf(n.left);
            double[] r = rangeOf(n.right);
            if (l != null && r != null && l[0] == l[1] && r[0] == r[1]) {
                return new double[]{Math.min(l[0], r[0]), Math.max(l[0], r[0])};
            }
        }
        if (n.op == OP_TERNARY) {
            double[] a = rangeOf(n.mid);
            double[] b = rangeOf(n.right);
            if (a != null && b != null) {
                return new double[]{Math.min(a[0], b[0]), Math.max(a[1], b[1])};
            }
        }
        return null;
    }

    private static Map<String, Integer> buildVariables() {
        Map<String, Integer> map = new HashMap<>();
        String[] baseNames = {
            "particle_age", "particle_lifetime", "emitter_age", "emitter_lifetime"
        };
        for (int i = 0; i < baseNames.length; i++) {
            register(map, baseNames[i], i);
        }
        for (int i = 1; i <= 4; i++) {
            register(map, "particle_random_" + i, V_PRAND_1 + (i - 1));
            register(map, "emitter_random_" + i, V_ERAND_1 + (i - 1));
        }
        // Explicit legacy aliases only (no character stripping / guessing).
        alias(map, "particleage", V_PARTICLE_AGE);
        alias(map, "particlelifetime", V_PARTICLE_LIFETIME);
        alias(map, "emitterage", V_EMITTER_AGE);
        alias(map, "emitterlifetime", V_EMITTER_LIFETIME);
        for (int i = 1; i <= 4; i++) {
            alias(map, "particlerandom" + i, V_PRAND_1 + (i - 1));
            alias(map, "emitterrandom" + i, V_ERAND_1 + (i - 1));
        }
        return Map.copyOf(map);
    }

    private static void register(Map<String, Integer> map, String snake, int id) {
        map.put(snake, id);
        map.put("variable." + snake, id);
        map.put("v." + snake, id);
        String compact = snake.replace("_", "");
        map.put(compact, id);
        map.put("variable." + compact, id);
        map.put("v." + compact, id);
    }

    private static void alias(Map<String, Integer> map, String compactLower, int id) {
        map.put(compactLower, id);
    }

    private static Map<String, Func> buildFunctions() {
        Map<String, Func> map = new HashMap<>();
        for (Func f : Func.values()) {
            map.put("math." + f.name().toLowerCase(Locale.ROOT), f);
        }
        return Map.copyOf(map);
    }

    private static final class Parser {
        private final String src;
        private final String path;
        private final int length;
        private int pos;
        private int nodes;

        Parser(String src, String path) {
            this.src = src;
            this.path = path;
            this.length = src.length();
        }

        MolangCompileException error(String msg) {
            return new MolangCompileException(path, VfxDiagnostic.Code.BAD_SCHEMA, msg);
        }

        void skipSpace() {
            while (pos < length && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        boolean match(String token) {
            skipSpace();
            if (src.startsWith(token, pos)) {
                pos += token.length();
                return true;
            }
            return false;
        }

        char peek() {
            skipSpace();
            return pos < length ? src.charAt(pos) : '\0';
        }

        Node addNode(Node n) {
            nodes++;
            if (nodes > MAX_AST_NODES) {
                throw new MolangCompileException(path, VfxDiagnostic.Code.BUDGET_CLAMPED,
                        "Molang AST node count exceeds " + MAX_AST_NODES);
            }
            return n;
        }

        void checkDepth(int depth) {
            if (depth > MAX_PARSE_DEPTH) {
                throw new MolangCompileException(path, VfxDiagnostic.Code.BUDGET_CLAMPED,
                        "Molang nesting depth exceeds " + MAX_PARSE_DEPTH);
            }
        }

        Node parseExpression(int depth) {
            checkDepth(depth);
            Node cond = parseLogicalOr(depth);
            if (match("?")) {
                Node yes = parseExpression(depth + 1);
                if (!match(":")) {
                    throw error("Expected ':' in ternary expression");
                }
                Node no = parseExpression(depth + 1);
                return addNode(new Node(OP_TERNARY, cond, yes, no));
            }
            return cond;
        }

        Node parseLogicalOr(int depth) {
            checkDepth(depth);
            Node left = parseLogicalAnd(depth);
            while (match("||")) {
                Node right = parseLogicalAnd(depth);
                left = addNode(new Node(OP_OR, left, null, right));
            }
            return left;
        }

        Node parseLogicalAnd(int depth) {
            checkDepth(depth);
            Node left = parseEquality(depth);
            while (match("&&")) {
                Node right = parseEquality(depth);
                left = addNode(new Node(OP_AND, left, null, right));
            }
            return left;
        }

        Node parseEquality(int depth) {
            checkDepth(depth);
            Node left = parseComparison(depth);
            while (true) {
                if (match("==")) {
                    left = addNode(new Node(OP_EQ, left, null, parseComparison(depth)));
                } else if (match("!=")) {
                    left = addNode(new Node(OP_NE, left, null, parseComparison(depth)));
                } else {
                    return left;
                }
            }
        }

        Node parseComparison(int depth) {
            checkDepth(depth);
            Node left = parseAdditive(depth);
            while (true) {
                if (match("<=")) {
                    left = addNode(new Node(OP_LE, left, null, parseAdditive(depth)));
                } else if (match(">=")) {
                    left = addNode(new Node(OP_GE, left, null, parseAdditive(depth)));
                } else if (match("<")) {
                    left = addNode(new Node(OP_LT, left, null, parseAdditive(depth)));
                } else if (match(">")) {
                    left = addNode(new Node(OP_GT, left, null, parseAdditive(depth)));
                } else {
                    return left;
                }
            }
        }

        Node parseAdditive(int depth) {
            checkDepth(depth);
            Node left = parseMultiplicative(depth);
            while (true) {
                if (match("+")) {
                    left = addNode(new Node(OP_ADD, left, null, parseMultiplicative(depth)));
                } else if (match("-")) {
                    left = addNode(new Node(OP_SUB, left, null, parseMultiplicative(depth)));
                } else {
                    return left;
                }
            }
        }

        Node parseMultiplicative(int depth) {
            checkDepth(depth);
            Node left = parseUnary(depth);
            while (true) {
                if (match("*")) {
                    left = addNode(new Node(OP_MUL, left, null, parseUnary(depth)));
                } else if (match("/")) {
                    left = addNode(new Node(OP_DIV, left, null, parseUnary(depth)));
                } else {
                    return left;
                }
            }
        }

        Node parseUnary(int depth) {
            checkDepth(depth);
            if (match("-")) {
                return addNode(new Node(OP_NEG, parseUnary(depth + 1), null, null));
            }
            if (match("+")) {
                return addNode(new Node(OP_POS, parseUnary(depth + 1), null, null));
            }
            if (match("!")) {
                return addNode(new Node(OP_NOT, parseUnary(depth + 1), null, null));
            }
            return parsePrimary(depth);
        }

        Node parsePrimary(int depth) {
            checkDepth(depth);
            char ch = peek();
            if (ch == '(') {
                pos++;
                Node inner = parseExpression(depth + 1);
                if (!match(")")) {
                    throw error("Expected ')' at offset " + pos);
                }
                return inner;
            }
            if (ch == '"' || ch == '\'') {
                throw error("String literals are not allowed in numeric Molang expressions");
            }
            if ((ch >= '0' && ch <= '9') || ch == '.') {
                return addNode(new Node(OP_CONST, parseNumber(), 0));
            }
            if (isIdentStart(ch)) {
                String ident = parseIdentifier();
                String lower = ident.toLowerCase(Locale.ROOT);
                if (peek() == '(') {
                    pos++;
                    Func func = FUNCTIONS.get(lower);
                    if (func == null) {
                        throw error("Unsupported Molang function '" + ident + "'");
                    }
                    Node[] args = new Node[func.arity];
                    for (int i = 0; i < func.arity; i++) {
                        if (i > 0) {
                            if (!match(",")) {
                                throw error("Expected ',' in arguments of " + ident);
                            }
                        }
                        args[i] = parseExpression(depth + 1);
                    }
                    if (!match(")")) {
                        throw error("Expected ')' or too many arguments in " + ident);
                    }
                    return addNode(new Node(func, args));
                }
                if (lower.equals("true")) {
                    return addNode(new Node(OP_CONST, 1.0, 0));
                }
                if (lower.equals("false")) {
                    return addNode(new Node(OP_CONST, 0.0, 0));
                }
                Integer varId = VARIABLE_IDS.get(lower);
                if (varId == null) {
                    throw error("Unsupported or unscoped Molang variable '" + ident + "'");
                }
                return addNode(new Node(OP_VAR, 0.0, varId));
            }
            throw error("Unexpected character '" + ch + "' at offset " + pos);
        }

        double parseNumber() {
            skipSpace();
            int start = pos;
            boolean digits = false;
            while (pos < length && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                pos++;
                digits = true;
            }
            if (pos < length && src.charAt(pos) == '.') {
                pos++;
                while (pos < length && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                    pos++;
                    digits = true;
                }
            }
            if (!digits) {
                throw error("Invalid number at offset " + start);
            }
            if (pos < length && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                pos++;
                if (pos < length && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                int expDigitsStart = pos;
                while (pos < length && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                    pos++;
                }
                if (pos == expDigitsStart) {
                    throw error("Invalid exponent in number at offset " + start);
                }
            }
            String raw = src.substring(start, pos);
            try {
                double d = Double.parseDouble(raw);
                if (!Double.isFinite(d)) {
                    throw error("Non-finite numeric literal '" + raw + "'");
                }
                return d;
            } catch (NumberFormatException e) {
                throw error("Invalid numeric literal '" + raw + "'");
            }
        }

        String parseIdentifier() {
            skipSpace();
            int start = pos;
            while (pos < length) {
                char c = src.charAt(pos);
                if (isIdentPart(c)) {
                    pos++;
                } else {
                    break;
                }
            }
            return src.substring(start, pos);
        }

        private static boolean isIdentStart(char c) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
        }

        private static boolean isIdentPart(char c) {
            return isIdentStart(c) || (c >= '0' && c <= '9') || c == '.';
        }
    }
}
