package quality;

import net.sourceforge.pmd.lang.java.ast.*;
import net.sourceforge.pmd.lang.java.rule.AbstractJavaRule;

public final class ControllerEntity extends AbstractJavaRule {
    @Override public Object visit(ASTClassType type, Object data) {
        if (type.getSimpleName().endsWith("Entity") &&
            ("." + type.getRoot().getPackageName() + ".").contains(".controller.")) {
            asCtx(data).addViolation(type);
        }
        return super.visit(type, data);
    }
}
