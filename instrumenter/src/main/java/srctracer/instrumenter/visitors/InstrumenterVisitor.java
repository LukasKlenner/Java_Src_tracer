package srctracer.instrumenter.visitors;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.BreakStmt;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.SwitchStmt;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.visitor.Visitable;
import com.github.javaparser.resolution.types.ResolvedPrimitiveType;
import com.github.javaparser.resolution.types.ResolvedType;
import srctracer.database.FunctionDatabaseWriter;
import srctracer.trace.TracerField;
import srctracer.trace.TracerMethod;
import srctracer.util.FunctionSignature;
import srctracer.util.JavaParserUtil;

import java.util.Optional;

import static com.github.javaparser.StaticJavaParser.parseType;
import static srctracer.instrumenter.Instrumenter.MAIN_LIFECYCLE_CATCH_PARAM;
import static srctracer.util.JavaParserUtil.alwaysExits;
import static srctracer.util.JavaParserUtil.alwaysExitsLoop;
import static srctracer.util.JavaParserUtil.canCompleteNormally;
import static srctracer.util.JavaParserUtil.findBreakTarget;
import static srctracer.util.JavaParserUtil.findEnclosingReturnType;
import static srctracer.util.JavaParserUtil.insertAfter;
import static srctracer.util.JavaParserUtil.insertBefore;
import static srctracer.util.JavaParserUtil.isInsideLambda;
import static srctracer.util.JavaParserUtil.isNarrowPrimitive;
import static srctracer.util.JavaParserUtil.isSimpleExpression;
import static srctracer.util.JavaParserUtil.parseStatement;
import static srctracer.util.JavaParserUtil.parseTracerCall;
import static srctracer.util.JavaParserUtil.parseTracerCallExpr;
import static srctracer.util.JavaParserUtil.parseTracerFieldAdd;
import static srctracer.util.JavaParserUtil.resolvedToAstType;
import static srctracer.util.JavaParserUtil.unwrapEnclosed;
import static srctracer.util.JavaParserUtil.wrapInSwitchExpression;

public class InstrumenterVisitor extends AbstractInstrumenterVisitor {

    /** The trace has 6 bits for the index of the switch entry. */
    private static final int MAX_SWITCH_ENTRIES = 64;

    private final FunctionDatabaseWriter functionDatabaseWriter;
    private final boolean implicitExceptions;

    private int nextFuncId;
    private int nextSwitchId = 0;
    private int nextTmpId = 0;

    private final InstrumenterStats stats = new InstrumenterStats();

    public InstrumenterVisitor(FunctionDatabaseWriter functionDatabaseWriter) {
        this(functionDatabaseWriter, null, true);
    }

    public InstrumenterVisitor(FunctionDatabaseWriter functionDatabaseWriter, String lifecycleMethodName, boolean implicitExceptions) {
        this(functionDatabaseWriter, lifecycleMethodName, implicitExceptions, 1);
    }

    /**
     * @param firstFuncId id of the first function instrumented by this visitor; when several files share one
     *                    function database, continue with {@link #getNextFuncId()} of the previous file
     */
    public InstrumenterVisitor(FunctionDatabaseWriter functionDatabaseWriter, String lifecycleMethodName, boolean implicitExceptions,
                               int firstFuncId) {
        super(lifecycleMethodName);
        this.functionDatabaseWriter = functionDatabaseWriter;
        this.implicitExceptions = implicitExceptions;
        this.nextFuncId = firstFuncId;
    }

    // ---- Method entry ----

    @Override
    protected void postVisitMethod(MethodDeclaration md) {
        if (md.getBody().isEmpty()) return;
        BlockStmt body = md.getBody().get();

        // Private and static methods are omitted from tracing.
        if (!md.isPrivate() && !md.isStatic()) {
            FunctionSignature signature = new FunctionSignature(
                    (TypeDeclaration<?>) md.getParentNode().get(),
                    md.getNameAsString(),
                    md.getParameters(),
                    md.getType()
            );
            int id = createNewFunctionId(signature);
            // The start method records its own entry only for recursive calls (see Trace._LIFECYCLE_FUNC).
            TracerMethod entry = isLifecycleMethod(md) ? TracerMethod.LIFECYCLE_FUNC : TracerMethod.FUNCTION_CALL;
            body.addStatement(0, parseTracerCall(entry, id));
            stats.incrementMethodCount();
        }

        // Record implicit return in void methods.
        if (!alwaysExits(body)) {
            body.addStatement(parseTracerCall(TracerMethod.RETURN));
        }

        if (isLifecycleMethod(md)) {
            wrapMainWithLifecycle(md);
            stats.incrementMainCount();
        }
    }

    /**
     * Replaces the lifecycle method body with:
     * trace_start("<ClassName>");
     * try { _LIFECYCLE_TRY(); _LIFECYCLE_FUNC(id); <original statements...> }
     * catch (Throwable e) { _LIFECYCLE_CATCH(...); throw e; }
     * finally { _LIFECYCLE_TRY_END(); trace_end(); }
     * <p>
     * The try markers are needed for KeY retrace only (the original source has no outer try): the proof obligation
     * wraps the call of the traced method in a try-catch, which is closed by the U of _LIFECYCLE_TRY_END.
     * _LIFECYCLE_TRY_END is in the finally block, so it is also reached when the method ends with a return
     * statement; the runtime skips it if the method threw (_LIFECYCLE_CATCH was called).
     * <p>
     * The runtime only records the first invocation of the lifecycle method; recursive calls of it are recorded
     * like any other call, so the _LIFECYCLE_* markers are only written for the outermost invocation.
     */
    private void wrapMainWithLifecycle(MethodDeclaration md) {
        BlockStmt original = md.getBody().get();
        String name = enclosingTypeName(md);

        BlockStmt tryBlock = new BlockStmt();
        tryBlock.addStatement(parseTracerCall(TracerMethod.LIFECYCLE_TRY));
        for (Statement s : original.getStatements()) {
            tryBlock.addStatement(s.clone());
        }

        BlockStmt finallyBlock = new BlockStmt();
        finallyBlock.addStatement(parseTracerCall(TracerMethod.LIFECYCLE_TRY_END));
        finallyBlock.addStatement(parseTracerCall(TracerMethod.TRACE_END));

        TryStmt tryStmt = new TryStmt();
        tryStmt.setTryBlock(tryBlock);
        tryStmt.setFinallyBlock(finallyBlock);

        CatchClause catchClause = new CatchClause();
        catchClause.setParameter(new Parameter(parseType("java.lang.Throwable"), MAIN_LIFECYCLE_CATCH_PARAM));
        BlockStmt catchBody = new BlockStmt();
        catchBody.addStatement(parseTracerCall(TracerMethod.LIFECYCLE_CATCH, TracerField.TOTAL_CATCH_COUNT.getFieldAccessString()));
        catchBody.addStatement(parseStatement("throw " + MAIN_LIFECYCLE_CATCH_PARAM + ";"));
        catchClause.setBody(catchBody);
        tryStmt.setCatchClauses(new NodeList<>(catchClause));

        BlockStmt newBody = new BlockStmt();
        newBody.addStatement(parseTracerCall(TracerMethod.TRACE_START, '"' + name + '"'));
        newBody.addStatement(tryStmt);

        md.setBody(newBody);
    }

    private static String enclosingTypeName(MethodDeclaration md) {
        Node cur = md.getParentNode().orElse(null);
        while (cur != null) {
            if (cur instanceof TypeDeclaration<?> td) return td.getNameAsString();
            cur = cur.getParentNode().orElse(null);
        }
        throw new IllegalStateException("MethodDeclaration has no enclosing TypeDeclaration: " + md.getNameAsString());
    }

    // ---- If / else ----

    @Override
    public Visitable visit(IfStmt n, Void a) {
        super.visit(n, a);

        // Pre-pass guarantees thenStmt is a BlockStmt.
        ((BlockStmt) n.getThenStmt()).addStatement(0, parseTracerCall(TracerMethod.IF));

        BlockStmt elseBlock = n.getElseStmt()
                .map(s -> (BlockStmt) s)
                .orElseGet(() -> {
                    BlockStmt b = new BlockStmt();
                    n.setElseStmt(b);
                    return b;
                });
        elseBlock.addStatement(0, parseTracerCall(TracerMethod.ELSE));

        stats.incrementIfCount();
        return n;
    }

    // ---- Ternary operator ----

    @Override
    public Visitable visit(ConditionalExpr n, Void a) {
        n.setCondition(parseTracerCallExpr(TracerMethod.COND, n.getCondition().accept(this, a)));

        Optional<Type> castType = computePreservationCast(n);

        Expression thenExpr = n.getThenExpr().clone();
        Expression elseExpr = n.getElseExpr().clone();

        if (!isSimpleExpression(thenExpr)) {
            n.setThenExpr(wrapInSwitchExpression(thenExpr));
        }
        if (!isSimpleExpression(elseExpr)) {
            n.setElseExpr(wrapInSwitchExpression(elseExpr));
        }

        thenExpr.accept(this, a);
        elseExpr.accept(this, a);

        stats.incrementTernaryCount();
        return castType.<Visitable>map(t -> {
            CastExpr cast = new CastExpr(t, n);
            cast.setData(TERNARY_REWRITE_CAST, Boolean.TRUE);
            return cast;
        }).orElse(n);
    }

    private Optional<Type> computePreservationCast(ConditionalExpr n) {
        ResolvedType ternaryType = n.calculateResolvedType();

        // Issue 1: original type is char/byte/short because constant-fitting rule applied.
        // After wrapping (no longer constant), binary promotion gives int instead.
        if (isNarrowPrimitive(ternaryType)) {
            ResolvedType thenType = n.getThenExpr().calculateResolvedType();
            ResolvedType elseType = n.getElseExpr().calculateResolvedType();
            if (thenType.equals(ResolvedPrimitiveType.INT) || elseType.equals(ResolvedPrimitiveType.INT))
                return Optional.of(resolvedToAstType(ternaryType));
        }

        // Issue 2: ternary type is int assigned to byte/short/char.
        // Original compiled → was a constant expression; wrapping loses constantness.
        if (ternaryType.isPrimitive() && ternaryType.asPrimitive() == ResolvedPrimitiveType.INT)
            return getAssignmentTargetType(n).filter(JavaParserUtil::isNarrowPrimitive);

        return Optional.empty();
    }

    private Optional<Type> getAssignmentTargetType(ConditionalExpr n) {
        Node parent = unwrapEnclosed(n.getParentNode().orElse(null));
        if (parent instanceof VariableDeclarator vd)
            return Optional.of(vd.getType());
        if (parent instanceof AssignExpr ae) {
            try {
                return Optional.of(resolvedToAstType(ae.getTarget().calculateResolvedType()));
            } catch (RuntimeException ignored) {
            }
        }
        if (parent instanceof ReturnStmt)
            return n.findAncestor(MethodDeclaration.class).map(MethodDeclaration::getType);
        return Optional.empty();
    }

    // ---- Short Circuit ----

    @Override
    public Visitable visit(BinaryExpr n, Void a) {
        super.visit(n, a);

        if (implicitExceptions) {
            // if implicit exceptions are recorded, short circuits are handled differently
            return n;
        }

        if (n.getOperator() != BinaryExpr.Operator.AND && n.getOperator() != BinaryExpr.Operator.OR) {
            return n;
        }

        n.setLeft(parseTracerCallExpr(TracerMethod.COND, wrapInSwitchExpression(n.getLeft())));
        n.setRight(wrapInSwitchExpression(n.getRight()));
        return n;
    }

    // ---- Return ----

    @Override
    public Visitable visit(ReturnStmt n, Void a) {
        super.visit(n, a);

        // Returns inside lambdas exit the lambda, not the enclosing method. Skip.
        if (isInsideLambda(n)) return n;

        BlockStmt replacement = new BlockStmt();
        Optional<Expression> expr = n.getExpression();

        if (expr.isEmpty()) {
            // void return: { _RETURN(); return; }
            replacement.addStatement(parseTracerCall(TracerMethod.RETURN));
            replacement.addStatement(new ReturnStmt());
        } else {
            // return EXPR; -> { Type tmp = EXPR; _RETURN(); return tmp; }
            Optional<Type> retType = findEnclosingReturnType(n);
            if (retType.isEmpty()) return n; // bail safely

            String tmp = "__srctracer_ret$" + nextTmpId++;
            replacement.addStatement(parseStatement(retType.get() + " " + tmp + " = " + expr.get() + ";"));
            replacement.addStatement(parseTracerCall(TracerMethod.RETURN));
            replacement.addStatement(parseStatement("return " + tmp + ";"));
        }
        stats.incrementReturnCount();
        return replacement;
    }

    // ---- Loops ----

    @Override
    public Visitable visit(WhileStmt n, Void a) {
        super.visit(n, a);
        instrumentLoop(n, (BlockStmt) n.getBody());
        return n;
    }

    @Override
    public Visitable visit(DoStmt n, Void a) {
        super.visit(n, a);
        // The first execution of the body has no condition, so only the evaluated conditions are recorded
        // (not the body entry): do s while (e) is retraced as s; while (e) s.
        n.setCondition(parseTracerCallExpr(TracerMethod.COND, n.getCondition()));
        stats.incrementLoopCount();
        return n;
    }

    @Override
    public Visitable visit(ForStmt n, Void a) {
        super.visit(n, a);
        instrumentLoop(n, (BlockStmt) n.getBody());
        return n;
    }

    @Override
    public Visitable visit(ForEachStmt n, Void a) {
        super.visit(n, a);
        instrumentLoop(n, (BlockStmt) n.getBody());
        return n;
    }

    private void instrumentLoop(Statement loopStmt, BlockStmt body) {
        body.addStatement(0, parseTracerCall(TracerMethod.LOOP_BODY));
        // after a loop that cannot complete normally (e.g. while (true) without a break), javac rejects _LOOP_END as
        // unreachable; it would never run, so the trace is the same without it
        if (canCompleteNormally(loopStmt)) {
            insertAfter(loopStmt, parseTracerCall(TracerMethod.LOOP_END));
        }
        stats.incrementLoopCount();
    }

    // ---- Break ----

    @Override
    public Visitable visit(BreakStmt n, Void a) {
        super.visit(n, a);
        if (n.getLabel().isPresent()) return n;     // labeled break — skip for now
        Statement target = findBreakTarget(n).orElse(null);
        if (target instanceof SwitchStmt) return n; // switch break — not a loop exit
        if (target instanceof DoStmt) return n;     // do-while has no _LOOP_END to suppress
        insertBefore(n, parseTracerCall(TracerMethod.BREAK));
        return n;
    }

    // ---- Switch (fall-through-safe, 6-bit case-id encoding) ----

    @Override
    public Visitable visit(SwitchStmt n, Void a) {
        super.visit(n, a);

        int switchId = nextSwitchId++;
        String flag = "__srctracer_switch$" + switchId;

        insertBefore(n, parseStatement("boolean " + flag + " = true;"));

        NodeList<SwitchEntry> entries = n.getEntries();
        // without a default, an empty one records that no case matched (index = number of cases)
        if (entries.stream().noneMatch(e -> e.getLabels().isEmpty())) {
            entries.add(new SwitchEntry());
        }
        if (entries.size() > MAX_SWITCH_ENTRIES) {
            throw new IllegalArgumentException("Switch statement with more than " + MAX_SWITCH_ENTRIES
                    + " entries (including the default) is not supported.");
        }
        for (int i = 0; i < entries.size(); i++) {
            SwitchEntry entry = entries.get(i);
            Statement caseRecord = parseStatement(
                    "if (" + flag + ") { " +
                            TracerMethod.CASE.getMethodCallString(i) + ";\n" +
                            flag + " = false; }");
            entry.getStatements().add(0, caseRecord);
        }
        stats.incrementSwitchCount();
        return n;
    }

    // ---- Try / catch ----

    @Override
    public Visitable visit(TryStmt n, Void a) {
        super.visit(n, a);

        BlockStmt tryBlock = n.getTryBlock();
        NodeList<CatchClause> catches = n.getCatchClauses();
        int catchCount = catches.size();

        String catchedExceptionVar = "__srctracer_catched_exception_$" + nextTmpId++;
        insertBefore(n, parseStatement("boolean " + catchedExceptionVar + " = false;"));
        tryBlock.addStatement(0, parseTracerCall(TracerMethod.TRY));

        // Append _TRY_END only if the body can fall through; otherwise Java
        // would reject the trailing call as unreachable code.
        if (!alwaysExitsLoop(tryBlock)) {
            tryBlock.addStatement(parseTracerCall(TracerMethod.TRY_END));
        }

        // instrument catch blocks
        for (int i = 0; i < catches.size(); i++) {
            BlockStmt catchBody = catches.get(i).getBody();
            catchBody.addStatement(0,
                    parseTracerCall(TracerMethod.CATCH, TracerField.TOTAL_CATCH_COUNT.getFieldAccessString() + " + " + i));
            catchBody.addStatement(1,
                    parseTracerFieldAdd(TracerField.TOTAL_CATCH_COUNT, catchCount));
            catchBody.addStatement(2,
                    parseStatement(catchedExceptionVar + " = true;"));
        }

        // instrument finally block
        BlockStmt finallyBlock = n.getFinallyBlock()
                .orElseGet(() -> {
                    BlockStmt block = new BlockStmt();
                    n.setFinallyBlock(block);
                    return block;
                });

        // only increment catch count if the exception was not caught by any catch block
        String catchCountField = TracerField.TOTAL_CATCH_COUNT.getFieldAccessString();
        finallyBlock.addStatement(0,
                parseStatement("if (!" + catchedExceptionVar + ") { " + catchCountField + " += " + catchCount + "; }"));

        stats.incrementTryCount();
        return n;
    }

    public InstrumenterStats getStats() {
        return stats;
    }

    public int getNextFuncId() {
        return nextFuncId;
    }

    // ---- Helpers ----

    private int createNewFunctionId(FunctionSignature signature) {
        int id = nextFuncId++;
        functionDatabaseWriter.storeFunctionId(id, signature);
        return id;
    }
}
