package quality;

import net.sourceforge.pmd.lang.ast.Node;
import net.sourceforge.pmd.lang.java.ast.*;
import net.sourceforge.pmd.lang.java.rule.AbstractJavaRule;

public final class NullGuard extends AbstractJavaRule {
    @Override public Object visit(ASTMethodCall call, Object data) {
        if (call.getMethodName().equals("setParameter") && call.getArguments().size() >= 2) {
            var value = call.getArguments().get(1);
            if (value instanceof ASTNullLiteral ||
                value instanceof ASTVariableAccess v && !v.getTypeMirror().isPrimitive() && !guarded(call, v)) {
                asCtx(data).addViolation(call);
            }
        }
        return super.visit(call, data);
    }

    private boolean guarded(Node call, ASTVariableAccess v) {
        if (v.getReferencedSym() == null) return false;
        for (Node n = call; n != null && !(n instanceof ASTMethodDeclaration)
                && !(n instanceof ASTLambdaExpression); n = n.getParent()) {
            if (!(n.getParent() instanceof ASTBlock block)) continue;
            for (int i = n.getIndexInParent() - 1; i >= 0; i--) {
                Node stmt = block.getChild(i);
                if (stmt.descendants(ASTVariableAccess.class).any(x ->
                        v.getReferencedSym().equals(x.getReferencedSym())
                        && x.getAccessType() == ASTAssignableExpr.AccessType.WRITE)) return false;
                if (stmt instanceof ASTIfStatement check && tests(check.getCondition(), v)) {
                    Node branch = check.getThenBranch();
                    if (branch instanceof ASTBlock body && body.getNumChildren() == 1) branch = body.getChild(0);
                    if (branch instanceof ASTReturnStatement) return true;
                }
            }
        }
        return false;
    }

    private boolean tests(ASTExpression expr, ASTVariableAccess v) {
        if (!(expr instanceof ASTInfixExpression op)) return false;
        var a = op.getLeftOperand();
        var b = op.getRightOperand();
        if (op.getOperator() == BinaryOp.CONDITIONAL_OR) return tests(a,v) || tests(b,v);
        if (op.getOperator() != BinaryOp.EQ) return false;
        if (a instanceof ASTNullLiteral) a = b;
        else if (!(b instanceof ASTNullLiteral)) return false;
        return a instanceof ASTVariableAccess ref && v.getReferencedSym().equals(ref.getReferencedSym());
    }
}
