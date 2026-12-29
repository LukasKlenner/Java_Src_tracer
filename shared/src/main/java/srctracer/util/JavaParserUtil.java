package srctracer.util;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.LiteralExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithStatements;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.ContinueStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.LabeledStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.SwitchStmt;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.ast.stmt.YieldStmt;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.PrimitiveType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.types.ResolvedType;
import srctracer.trace.TracerField;
import srctracer.trace.TracerMethod;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import static com.github.javaparser.StaticJavaParser.parseExpression;

public class JavaParserUtil {

    public static boolean switchNeedsNullCheck(SwitchStmt switchStmt) {
        Expression selector = switchStmt.getSelector();
        ResolvedType resolvedType = selector.calculateResolvedType();
        if (resolvedType.isPrimitive()) {
            return false; // Primitive types cannot be null
        }
        // For reference types, we need to check if any case is a null literal
        boolean hasNullCase = switchStmt.getEntries().stream()
                .flatMap(entry -> entry.getLabels().stream())
                .anyMatch(Expression::isNullLiteralExpr);

        if (hasNullCase) {
            throw new IllegalArgumentException("Switch statement with a null case label is not supported.");
        }

        return true; // Reference type without null case needs a null check
    }

    /** Whether the method is preceded by a JML contract comment ({@code /*@ ... @*}{@code /}). */
    public static boolean hasJmlContract(MethodDeclaration md) {
        return md.getComment()
                .filter(c -> c.isBlockComment() || c.isJavadocComment())
                .map(c -> c.getContent().startsWith("@"))
                .orElse(false);
    }

    public static boolean isMainMethod(MethodDeclaration md) {
        if (!md.getNameAsString().equals("main")) return false;
        if (!md.isStatic()) return false;
        if (!md.getType().toString().equals("void")) return false;
        if (md.getParameters().size() != 1) return false;
        String pt = md.getParameter(0).getType().toString();
        return pt.equals("String[]") || pt.equals("java.lang.String[]");
    }

    public static String getQualifiedClassName(MethodDeclaration method) {
        TypeDeclaration<?> ancestor = (TypeDeclaration<?>) method.findAncestor(TypeDeclaration.class)
                .orElseThrow(() -> new RuntimeException("Cannot determine class name"));
        return ancestor.getFullyQualifiedName()
                .orElseThrow(() -> new RuntimeException("Cannot determine qualified name for: " + ancestor.getNameAsString()));
    }

    public static String getParamDescriptor(MethodDeclaration method) {
        return method.getParameters().stream()
                .map(param -> typeToDescriptor(param.getType()))
                .collect(Collectors.joining(","));
    }

    public static String typeToDescriptor(Type type) {
        String baseType;
        int arrayDimensions = 0;

        if (type.isArrayType()) {
            ArrayType arrayType = type.asArrayType();
            arrayDimensions = arrayType.getArrayLevel();
            type = arrayType.getComponentType();
            // getComponentType strips ALL dimensions, so arrayLevel is correct
        }

        if (type.isPrimitiveType()) {
            if (arrayDimensions == 0) {
                baseType = type.toString();
            } else {
                baseType = switch (type.asPrimitiveType().getType()) {
                    case INT -> "I";
                    case BOOLEAN -> "Z";
                    case BYTE -> "B";
                    case CHAR -> "C";
                    case DOUBLE -> "D";
                    case FLOAT -> "F";
                    case LONG -> "J";
                    case SHORT -> "S";
                };
            }
        } else {
            // Reference type — KeY uses dots, not slashes
            String name = type.asString();
            // Resolve common unqualified names
            if (name.equals("String")) name = "java.lang.String";
            if (name.equals("Object")) name = "java.lang.Object";
            baseType = "L" + name;
        }

        return "[".repeat(arrayDimensions) + baseType;
    }

    public static Statement parseTracerCall(TracerMethod method, Object... args) {
        return parseStatement(method.getMethodCallString(args) + ";");
    }

    public static Expression parseTracerCallExpr(TracerMethod method, Object... args) {
        return parseExpression(method.getMethodCallString(args));
    }

    public static Statement parseTracerFieldStore(TracerField field, Object value) {
        return parseStatement(field.getFieldAccessString() + " = " + value + ";");
    }

    public static Statement parseTracerFieldAdd(TracerField field, Object amount) {
        return parseStatement(field.getFieldAccessString() + " += " + amount + ";");
    }

    public static Statement parseStatement(String code) {
        return StaticJavaParser.parseStatement(code);
    }

    public static Expression wrapInSwitchExpression(Expression expression) {
        return wrapInSwitchExpression(new NodeList<>(), expression);
    }

    public static Expression wrapInSwitchExpression(NodeList<Statement> stmts, Expression yieldExpr) {
        NodeList<Statement> body = new NodeList<>(stmts);
        body.add(new YieldStmt(yieldExpr));
        return new SwitchExpr(
                new IntegerLiteralExpr("0"),
                new NodeList<>(
                        new SwitchEntry(
                                new NodeList<>(),
                                SwitchEntry.Type.BLOCK,
                                new NodeList<>(new BlockStmt(body)),
                                true,
                                null
                        )
                )
        );
    }

    public static void insertBefore(Node n, Statement newStmt) {
        insertBefore(n, new NodeList<>(newStmt));
    }

    public static void insertBefore(Node n, NodeList<? extends Statement> newStmts) {
        NodeList<Statement> siblings = enclosingStatements(n);
        siblings.addAll(indexByIdentity(siblings, n), newStmts);
    }

    public static void insertAfter(Node n, Statement newStmt) {
        NodeList<Statement> siblings = enclosingStatements(n);
        siblings.add(indexByIdentity(siblings, n) + 1, newStmt);
    }

    public static void replaceStatement(Statement toReplace, Statement replacement) {
        NodeList<Statement> siblings = enclosingStatements(toReplace);
        siblings.set(indexByIdentity(siblings, toReplace), replacement);
    }

    /** The statement list of the block or switch entry that directly contains {@code n}. */
    private static NodeList<Statement> enclosingStatements(Node n) {
        if (n.getParentNode().orElse(null) instanceof NodeWithStatements<?> parent) {
            return parent.getStatements();
        }
        throw new IllegalArgumentException("Node is not inside a BlockStmt or SwitchEntry: " + n);
    }

    /** {@link NodeList#indexOf} compares structurally, so it finds the first of several identical statements. */
    private static int indexByIdentity(NodeList<Statement> statements, Node n) {
        for (int i = 0; i < statements.size(); i++) {
            if (statements.get(i) == n) return i;
        }
        throw new IllegalArgumentException("Node is not in the statement list of its parent: " + n);
    }

    public static boolean isSimpleExpression(Expression expression) {

        if (expression instanceof EnclosedExpr enclosedExpr) {
            return isSimpleExpression(enclosedExpr.getInner());
        }

        if (expression instanceof UnaryExpr u
                && (u.getOperator() == UnaryExpr.Operator.MINUS
                || u.getOperator() == UnaryExpr.Operator.PLUS)
                && u.getExpression() instanceof LiteralExpr) {
            return true;
        }

        return expression instanceof NameExpr
                || expression instanceof ThisExpr
                || expression instanceof SuperExpr
                || expression instanceof LiteralExpr;
    }

    public static boolean isInsideLambda(Node n) {
        Node cur = n.getParentNode().orElse(null);
        while (cur != null) {
            if (cur instanceof LambdaExpr) return true;
            if (cur instanceof MethodDeclaration) return false;
            if (cur instanceof ConstructorDeclaration) return false;
            cur = cur.getParentNode().orElse(null);
        }
        return false;
    }

    /** The innermost loop or switch statement around {@code n}, i.e. the target of an unlabeled break. */
    public static Optional<Statement> findBreakTarget(Node n) {
        Node cur = n.getParentNode().orElse(null);
        while (cur != null) {
            if (cur instanceof SwitchStmt sw) return Optional.of(sw);
            if (isLoop(cur)) return Optional.of((Statement) cur);
            cur = cur.getParentNode().orElse(null);
        }
        return Optional.empty();
    }

    /** The unlabeled continue statements in {@code loopBody} that belong to its loop, not to a nested one. */
    public static List<ContinueStmt> findContinues(Statement loopBody) {
        return loopBody.findAll(ContinueStmt.class, c -> {
            if (c.getLabel().isPresent()) return false;
            for (Node cur = c; cur != loopBody; cur = cur.getParentNode().orElseThrow()) {
                if (isLoop(cur)) return false;
            }
            return true;
        });
    }

    /**
     * Whether a while or for loop can complete normally (JLS 14.22): its condition is not a constant expression with
     * the value true, or a break exits it. If it cannot, javac rejects any statement after it as unreachable.
     */
    public static boolean canCompleteNormally(Statement loop) {
        Optional<Expression> condition;
        if (loop instanceof WhileStmt w) condition = Optional.of(w.getCondition());
        else if (loop instanceof ForStmt f) condition = f.getCompare(); // none: always true
        else return true; // for-each; do-while, whose condition the instrumenter wraps into a call (never constant)
        if (condition.isPresent() && !Boolean.TRUE.equals(constantValue(condition.get()))) return true;

        List<String> labels = new java.util.ArrayList<>();
        for (Node cur = loop.getParentNode().orElse(null); cur instanceof LabeledStmt l;
             cur = l.getParentNode().orElse(null)) {
            labels.add(l.getLabel().asString());
        }
        return !loop.findAll(BreakStmt.class, b -> b.getLabel()
                .map(label -> labels.contains(label.asString()))
                .orElseGet(() -> findBreakTarget(b).orElse(null) == loop)).isEmpty();
    }

    /**
     * The value of a constant expression built from boolean, integer and char literals with logical operators and
     * comparisons (Boolean, or Long for integral values); null if the expression is not of this form. Arithmetic is
     * left out, so int overflow cannot make the result differ from javac's.
     */
    public static Object constantValue(Expression e) {
        if (e instanceof EnclosedExpr enclosed) return constantValue(enclosed.getInner());
        if (e instanceof BooleanLiteralExpr b) return b.getValue();
        try {
            if (e instanceof IntegerLiteralExpr i) return i.asNumber().longValue();
            if (e instanceof LongLiteralExpr l) return l.asNumber().longValue();
        } catch (NumberFormatException ignored) {
            return null;
        }
        if (e instanceof CharLiteralExpr c) return (long) c.asChar();
        if (e instanceof UnaryExpr u) {
            Object value = constantValue(u.getExpression());
            if (value instanceof Boolean b && u.getOperator() == UnaryExpr.Operator.LOGICAL_COMPLEMENT) return !b;
            if (value instanceof Long l && u.getOperator() == UnaryExpr.Operator.MINUS) return -l;
            if (value instanceof Long l && u.getOperator() == UnaryExpr.Operator.PLUS) return l;
            return null;
        }
        if (e instanceof BinaryExpr bin) {
            Object left = constantValue(bin.getLeft());
            Object right = constantValue(bin.getRight());
            if (left instanceof Boolean l && right instanceof Boolean r) {
                return switch (bin.getOperator()) {
                    case AND, BINARY_AND -> l && r;
                    case OR, BINARY_OR -> l || r;
                    case XOR, NOT_EQUALS -> l ^ r;
                    case EQUALS -> l.equals(r);
                    default -> null;
                };
            }
            if (left instanceof Long l && right instanceof Long r) {
                return switch (bin.getOperator()) {
                    case LESS -> l < r;
                    case LESS_EQUALS -> l <= r;
                    case GREATER -> l > r;
                    case GREATER_EQUALS -> l >= r;
                    case EQUALS -> l.equals(r);
                    case NOT_EQUALS -> !l.equals(r);
                    default -> null;
                };
            }
        }
        return null;
    }

    private static boolean isLoop(Node n) {
        return n instanceof WhileStmt
                || n instanceof DoStmt
                || n instanceof ForStmt
                || n instanceof ForEachStmt;
    }

    public static Optional<Type> findEnclosingReturnType(Node n) {
        Node cur = n.getParentNode().orElse(null);
        while (cur != null) {
            if (cur instanceof MethodDeclaration md) return Optional.of(md.getType());
            if (cur instanceof ConstructorDeclaration) return Optional.empty();
            if (cur instanceof LambdaExpr) return Optional.empty();
            cur = cur.getParentNode().orElse(null);
        }
        return Optional.empty();
    }

    public static boolean isNarrowPrimitive(ResolvedType t) {
        if (!t.isPrimitive()) return false;
        return switch (t.asPrimitive()) {
            case BYTE, SHORT, CHAR -> true;
            default -> false;
        };
    }

    public static boolean isNarrowPrimitive(Type t) {
        if (!(t instanceof PrimitiveType pt)) return false;
        return switch (pt.getType()) {
            case BYTE, SHORT, CHAR -> true;
            default -> false;
        };
    }

    public static Node unwrapEnclosed(Node n) {
        while (n instanceof EnclosedExpr e) n = e.getParentNode().orElse(null);
        return n;
    }

    public static Type resolvedToAstType(ResolvedType t) {
        if (t.isPrimitive()) {
            return switch (t.asPrimitive()) {
                case BYTE -> PrimitiveType.byteType();
                case SHORT -> PrimitiveType.shortType();
                case CHAR -> PrimitiveType.charType();
                case INT -> PrimitiveType.intType();
                case LONG -> PrimitiveType.longType();
                case FLOAT -> PrimitiveType.floatType();
                case DOUBLE -> PrimitiveType.doubleType();
                case BOOLEAN -> PrimitiveType.booleanType();
            };
        }

        if (t.isArray()) {
            return new ArrayType(resolvedToAstType(t.asArrayType().getComponentType()));
        }
        if (t.isReferenceType()) {
            return new ClassOrInterfaceType(null, t.asReferenceType().getQualifiedName());
        }
        throw new UnsupportedOperationException("Cannot convert type: " + t);
    }

    /** Best-effort check: does control flow always leave {@code s} via return/throw? */
    public static boolean alwaysExits(Statement s) {
        return alwaysExitsImpl(s, false);
    }

    /** Like {@link #alwaysExits} but also treats {@code break} and {@code continue} as an exit (loop context). */
    public static boolean alwaysExitsLoop(Statement s) {
        return alwaysExitsImpl(s, true);
    }

    private static boolean alwaysExitsImpl(Statement s, boolean breakExits) {
        if (s instanceof ReturnStmt) return true;
        if (s instanceof ThrowStmt) return true;
        if (breakExits && (s instanceof BreakStmt || s instanceof ContinueStmt)) return true;
        // e.g. while (true) without a break: only left by return or throw (javac rejects a statement after it)
        if ((s instanceof WhileStmt || s instanceof ForStmt) && !canCompleteNormally(s)) return true;
        if (s instanceof BlockStmt b) {
            if (b.getStatements().isEmpty()) return false;
            return alwaysExitsImpl(b.getStatement(b.getStatements().size() - 1), breakExits);
        }
        if (s instanceof IfStmt i) {
            return i.getElseStmt().isPresent()
                    && alwaysExitsImpl(i.getThenStmt(), breakExits)
                    && alwaysExitsImpl(i.getElseStmt().get(), breakExits);
        }
        if (s instanceof SwitchStmt sw) {
            NodeList<SwitchEntry> entries = sw.getEntries();
            if (entries.stream().noneMatch(e -> e.getLabels().isEmpty())) return false; // no default
            // a break of the switch itself continues after the switch
            if (!sw.findAll(BreakStmt.class, b -> b.getLabel().isEmpty()
                    && findBreakTarget(b).orElse(null) == sw).isEmpty()) return false;

            boolean currentGroupExits = false;
            for (int i = entries.size() - 1; i >= 0; i--) {
                NodeList<Statement> stmts = entries.get(i).getStatements();
                if (!stmts.isEmpty()) {
                    currentGroupExits = alwaysExitsImpl(stmts.getLast().get(), breakExits);
                }
                if (!currentGroupExits) return false;
            }
            return true;
        }
        return false;
    }
}
