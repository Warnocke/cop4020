package plc.project.evaluator;

import plc.project.parser.Ast;

import java.util.List;
import java.util.Optional;

public final class Evaluator implements Ast.Visitor<RuntimeValue, EvaluateException> {

    private Scope scope;

    public Evaluator(Scope scope) {
        this.scope = scope;
    }

    public Scope getScope() {
        return scope;
    }

    @Override
    public RuntimeValue visit(Ast.Source ast) throws EvaluateException {
        RuntimeValue value = new RuntimeValue.Primitive(null);
        try {
            for (var stmt : ast.statements()) {
                value = visit(stmt);
            }
        } catch (Return r) {
            throw new EvaluateException("Return outside function", ast);
        }
        return value;
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Let ast) throws EvaluateException {
        RuntimeValue value = ast.value().isPresent()
                ? visit(ast.value().get())
                : new RuntimeValue.Primitive(null);

        // define() throws IllegalStateException if already defined in this scope
        try {
            scope.define(ast.name(), value);
        } catch (IllegalStateException e) {
            throw new EvaluateException("Variable already defined: " + ast.name(), ast);
        }
        return value;
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Def ast) throws EvaluateException {
        // Capture defining scope for static scoping
        Scope definingScope = scope;

        RuntimeValue.Function function = new RuntimeValue.Function(ast.name(), arguments -> {
            // Evaluate order: args already evaluated by caller (Expr.Function)
            // Check arg count matches param count
            if (arguments.size() != ast.parameters().size()) {
                throw new EvaluateException(
                        "Expected " + ast.parameters().size() + " arguments, got " + arguments.size(), ast
                );
            }

            // Check parameter uniqueness
            var seen = new java.util.HashSet<String>();
            for (var param : ast.parameters()) {
                if (!seen.add(param)) {
                    throw new EvaluateException("Duplicate parameter: " + param, ast);
                }
            }

            // Scope 1: define parameters
            Scope paramScope = new Scope(definingScope);
            for (int i = 0; i < ast.parameters().size(); i++) {
                paramScope.define(ast.parameters().get(i), arguments.get(i));
            }

            // Scope 2: body (allows shadowing)
            Scope bodyScope = new Scope(paramScope);
            Scope previous = scope;
            scope = bodyScope;
            try {
                for (var stmt : ast.body()) {
                    visit(stmt);
                }
                return new RuntimeValue.Primitive(null);
            } catch (Return r) {
                return r.value;
            } finally {
                scope = previous;
            }
        });

        try {
            scope.define(ast.name(), function);
        } catch (IllegalStateException e) {
            throw new EvaluateException("Function already defined: " + ast.name(), ast);
        }

        return function;
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.If ast) throws EvaluateException {
        RuntimeValue condition = visit(ast.condition());

        // Condition must be a Boolean
        Boolean bool = requireType(condition, Boolean.class)
                .orElseThrow(() -> new EvaluateException("If condition must be a Boolean", ast.condition()));

        var body = bool ? ast.thenBody() : ast.elseBody();

        // Evaluate chosen branch in a new scope
        Scope previous = scope;
        scope = new Scope(previous);
        try {
            RuntimeValue value = new RuntimeValue.Primitive(null);
            for (var stmt : body) {
                value = visit(stmt);
            }
            return value;
        } finally {
            scope = previous;
        }
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.For ast) throws EvaluateException {
        RuntimeValue iterVal = visit(ast.expression());

        // Must be a primitive Iterable
        Iterable<?> iterable = requireType(iterVal, Iterable.class)
                .orElseThrow(() -> new EvaluateException("FOR requires an Iterable", ast.expression()));

        for (Object element : iterable) {
            // element invariant: it IS already a RuntimeValue
            RuntimeValue elemRV = (RuntimeValue) element;

            // Scope 1: loop variable (ensures closures capture per-iteration value)
            Scope iterScope = new Scope(scope);
            Scope previous = scope;
            scope = iterScope;
            try {
                scope.define(ast.name(), elemRV);

                // Scope 2: body (allows shadowing)
                Scope bodyScope = new Scope(scope);
                scope = bodyScope;
                try {
                    for (var stmt : ast.body()) {
                        visit(stmt);
                    }
                } finally {
                    scope = iterScope;
                }
            } finally {
                scope = previous;
            }
        }

        return new RuntimeValue.Primitive(null);
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Return ast) throws EvaluateException {
        RuntimeValue value = ast.value().isPresent()
                ? visit(ast.value().get())
                : new RuntimeValue.Primitive(null);
        throw new Return(value);
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Expression ast) throws EvaluateException {
        return visit(ast.expression());
    }

    @Override
    public RuntimeValue visit(Ast.Stmt.Assignment ast) throws EvaluateException {
        if (ast.expression() instanceof Ast.Expr.Variable variable) {
            if (scope.resolve(variable.name()).isEmpty()) {
                throw new EvaluateException("Undefined variable: " + variable.name(), variable);
            }
            RuntimeValue value = visit(ast.value());
            try {
                scope.assign(variable.name(), value);
            } catch (IllegalStateException e) {
                throw new EvaluateException("Variable not defined: " + variable.name(), variable);
            }
            return value;
        } else if (ast.expression() instanceof Ast.Expr.Property property) {
            RuntimeValue receiverVal = visit(property.receiver());
            RuntimeValue.ObjectValue object = requireType(receiverVal, RuntimeValue.ObjectValue.class)
                    .orElseThrow(() -> new EvaluateException("Property assignment requires an object receiver", property));
            RuntimeValue value = visit(ast.value());
            try {
                object.scope().assign(property.name(), value);
            } catch (IllegalStateException e) {
                throw new EvaluateException("Property not defined: " + property.name(), property);
            }
            return value;
        }
        throw new EvaluateException("Invalid assignment receiver", ast);
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Literal ast) throws EvaluateException {
        return new RuntimeValue.Primitive(ast.value());
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Group ast) throws EvaluateException {
        return visit(ast.expression());
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Binary ast) throws EvaluateException {
        String op = ast.operator();

        // Short-circuit AND/OR before evaluating right side
        if (op.equals("AND")) {
            Boolean left = requireType(visit(ast.left()), Boolean.class)
                    .orElseThrow(() -> new EvaluateException("AND requires Boolean left operand", ast.left()));
            if (!left) return new RuntimeValue.Primitive(false);
            Boolean right = requireType(visit(ast.right()), Boolean.class)
                    .orElseThrow(() -> new EvaluateException("AND requires Boolean right operand", ast.right()));
            return new RuntimeValue.Primitive(right);
        }
        if (op.equals("OR")) {
            Boolean left = requireType(visit(ast.left()), Boolean.class)
                    .orElseThrow(() -> new EvaluateException("OR requires Boolean left operand", ast.left()));
            if (left) return new RuntimeValue.Primitive(true);
            Boolean right = requireType(visit(ast.right()), Boolean.class)
                    .orElseThrow(() -> new EvaluateException("OR requires Boolean right operand", ast.right()));
            return new RuntimeValue.Primitive(right);
        }

        // Eager evaluation for all other operators
        RuntimeValue leftVal = visit(ast.left());

        // For - and *, validate left type before evaluating right operand
        if (op.equals("-") || op.equals("*")) {
            if (requireType(leftVal, java.math.BigInteger.class).isEmpty()
                    && requireType(leftVal, java.math.BigDecimal.class).isEmpty()) {
                throw new EvaluateException(op + " requires numeric operands", ast.left());
            }
        }

        RuntimeValue rightVal = visit(ast.right());

        return switch (op) {
            case "+" -> {
                if (requireType(leftVal, String.class).isEmpty()
                        && requireType(leftVal, java.math.BigInteger.class).isEmpty()
                        && requireType(leftVal, java.math.BigDecimal.class).isEmpty()) {
                    throw new EvaluateException("+ requires String or numeric left operand", ast.left());
                }
                if (requireType(leftVal, String.class).isPresent() || requireType(rightVal, String.class).isPresent()) {
                    yield new RuntimeValue.Primitive(leftVal.print() + rightVal.print());
                }
                if (requireType(leftVal, java.math.BigInteger.class).isPresent()) {
                    java.math.BigInteger r = requireType(rightVal, java.math.BigInteger.class)
                            .orElseThrow(() -> new EvaluateException("+ requires same-type right operand", ast.right()));
                    yield new RuntimeValue.Primitive(requireType(leftVal, java.math.BigInteger.class).get().add(r));
                }
                java.math.BigDecimal l = requireType(leftVal, java.math.BigDecimal.class).get();
                java.math.BigDecimal r = requireType(rightVal, java.math.BigDecimal.class)
                        .orElseThrow(() -> new EvaluateException("+ requires same-type right operand", ast.right()));
                yield new RuntimeValue.Primitive(l.add(r));
            }
            case "-", "*" -> {
                if (requireType(leftVal, java.math.BigInteger.class).isPresent()) {
                    java.math.BigInteger l = requireType(leftVal, java.math.BigInteger.class).get();
                    java.math.BigInteger r = requireType(rightVal, java.math.BigInteger.class)
                            .orElseThrow(() -> new EvaluateException(op + " requires same-type right operand", ast.right()));
                    yield new RuntimeValue.Primitive(op.equals("-") ? l.subtract(r) : l.multiply(r));
                }
                java.math.BigDecimal l = requireType(leftVal, java.math.BigDecimal.class)
                        .orElseThrow(() -> new EvaluateException(op + " requires numeric operands", ast.left()));
                java.math.BigDecimal r = requireType(rightVal, java.math.BigDecimal.class)
                        .orElseThrow(() -> new EvaluateException(op + " requires same-type right operand", ast.right()));
                yield new RuntimeValue.Primitive(op.equals("-") ? l.subtract(r) : l.multiply(r));
            }
            case "/" -> {
                if (requireType(leftVal, java.math.BigInteger.class).isPresent()) {
                    java.math.BigInteger l = requireType(leftVal, java.math.BigInteger.class).get();
                    java.math.BigInteger r = requireType(rightVal, java.math.BigInteger.class)
                            .orElseThrow(() -> new EvaluateException("/ requires same-type right operand", ast.right()));
                    if (r.equals(java.math.BigInteger.ZERO))
                        throw new EvaluateException("Division by zero", ast);
                    yield new RuntimeValue.Primitive(l.divide(r)); // floor division for BigInteger
                }
                java.math.BigDecimal l = requireType(leftVal, java.math.BigDecimal.class)
                        .orElseThrow(() -> new EvaluateException("/ requires numeric operands", ast.left()));
                java.math.BigDecimal r = requireType(rightVal, java.math.BigDecimal.class)
                        .orElseThrow(() -> new EvaluateException("/ requires same-type right operand", ast.right()));
                if (r.compareTo(java.math.BigDecimal.ZERO) == 0)
                    throw new EvaluateException("Division by zero", ast.right());
                yield new RuntimeValue.Primitive(l.divide(r, 0, java.math.RoundingMode.HALF_EVEN));
            }
            case "==" -> new RuntimeValue.Primitive(java.util.Objects.equals(
                    requireType(leftVal, Object.class).orElse(null),
                    requireType(rightVal, Object.class).orElse(null)
            ));
            case "!=" -> new RuntimeValue.Primitive(!java.util.Objects.equals(
                    requireType(leftVal, Object.class).orElse(null),
                    requireType(rightVal, Object.class).orElse(null)
            ));
            case "<", "<=", ">", ">=" -> {
                Comparable l = requireType(leftVal, Comparable.class)
                        .orElseThrow(() -> new EvaluateException(op + " requires Comparable left operand", ast.left()));
                // Right must be same type as left
                Object leftInner = requireType(leftVal, RuntimeValue.Primitive.class)
                        .map(RuntimeValue.Primitive::value).orElseThrow();
                Object rightInner = requireType(rightVal, RuntimeValue.Primitive.class)
                        .map(RuntimeValue.Primitive::value)
                        .filter(v -> v != null && v.getClass().equals(leftInner.getClass()))
                        .orElseThrow(() -> new EvaluateException(op + " requires same-type right operand", ast.right()));
                int cmp = l.compareTo(rightInner);
                yield new RuntimeValue.Primitive(switch (op) {
                    case "<"  -> cmp < 0;
                    case "<=" -> cmp <= 0;
                    case ">"  -> cmp > 0;
                    case ">=" -> cmp >= 0;
                    default   -> throw new AssertionError();
                });
            }
            default -> throw new EvaluateException("Unknown operator: " + op, ast);
        };
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Variable ast) throws EvaluateException {
        return scope.resolve(ast.name()).orElseThrow(() -> new EvaluateException("Undefined variable: " + ast.name(), ast));
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Property ast) throws EvaluateException {
        RuntimeValue receiverVal = visit(ast.receiver());
        RuntimeValue.ObjectValue object = requireType(receiverVal, RuntimeValue.ObjectValue.class)
                .orElseThrow(() -> new EvaluateException("Property access requires an object receiver", ast));

        return resolveProperty(object, ast.name())
                .orElseThrow(() -> new EvaluateException("Undefined property: " + ast.name(), ast));
    }

    private static Optional<RuntimeValue> resolveProperty(RuntimeValue.ObjectValue object, String name) {
        Optional<RuntimeValue> direct = object.scope().resolve(name);
        if (direct.isPresent()) return direct;
        return object.scope().resolve("prototype")
                .flatMap(proto -> requireType(proto, RuntimeValue.ObjectValue.class))
                .flatMap(proto -> resolveProperty(proto, name));
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Function ast) throws EvaluateException {
        RuntimeValue.Function function = requireType(
                scope.resolve(ast.name())
                        .orElseThrow(() -> new EvaluateException("Undefined function: " + ast.name(), ast)),
                RuntimeValue.Function.class
        ).orElseThrow(() -> new EvaluateException(ast.name() + " is not a function", ast));

        // Evaluate all arguments eagerly (left to right)
        var args = new java.util.ArrayList<RuntimeValue>();
        for (var arg : ast.arguments()) {
            args.add(visit(arg));
        }
        return function.definition().invoke(args);
    }

    @Override
    public RuntimeValue visit(Ast.Expr.Method ast) throws EvaluateException {
        RuntimeValue receiverVal = visit(ast.receiver());
        RuntimeValue.ObjectValue object = requireType(receiverVal, RuntimeValue.ObjectValue.class)
                .orElseThrow(() -> new EvaluateException("Method call requires an object receiver", ast));

        RuntimeValue.Function function = requireType(
                resolveProperty(object, ast.name())
                        .orElseThrow(() -> new EvaluateException("Undefined method: " + ast.name(), ast)),
                RuntimeValue.Function.class
        ).orElseThrow(() -> new EvaluateException(ast.name() + " is not a function", ast));

        // Evaluate arguments left-to-right, then prepend the receiver
        var args = new java.util.ArrayList<RuntimeValue>();
        args.add(object); // receiver is first argument (this)
        for (var arg : ast.arguments()) {
            args.add(visit(arg));
        }

        return function.definition().invoke(args);
    }

    @Override
    public RuntimeValue visit(Ast.Expr.ObjectExpr ast) throws EvaluateException {
        Scope objectScope = new Scope(scope);
        Scope previous = scope;
        scope = objectScope;

        try {
            // Define fields (same rules as LET)
            for (var field : ast.fields()) {
                RuntimeValue value = field.value().isPresent()
                        ? visit(field.value().get())
                        : new RuntimeValue.Primitive(null);
                try {
                    objectScope.define(field.name(), value);
                } catch (IllegalStateException e) {
                    throw new EvaluateException("Field already defined: " + field.name(), field);
                }
            }

            // Define methods (same rules as DEF, but with implicit `this` first param)
            for (var method : ast.methods()) {
                // Validate `this` is not a named parameter
                for (var param : method.parameters()) {
                    if (param.equals("this")) {
                        throw new EvaluateException("Parameter cannot be named 'this'", method);
                    }
                }

                Scope definingScope = previous;

                RuntimeValue.Function function = new RuntimeValue.Function(method.name(), arguments -> {
                    // arguments[0] is the receiver (this), rest are actual args
                    if (arguments.size() != method.parameters().size() + 1) {
                        throw new EvaluateException(
                                "Expected " + method.parameters().size() + " arguments, got " + (arguments.size() - 1), method
                        );
                    }

                    // Check parameter uniqueness
                    var seen = new java.util.HashSet<String>();
                    for (var param : method.parameters()) {
                        if (!seen.add(param)) {
                            throw new EvaluateException("Duplicate parameter: " + param, method);
                        }
                    }

                    // Scope 1: define `this` + parameters
                    Scope paramScope = new Scope(definingScope);
                    paramScope.define("this", arguments.get(0));
                    for (int i = 0; i < method.parameters().size(); i++) {
                        paramScope.define(method.parameters().get(i), arguments.get(i + 1));
                    }

                    // Scope 2: body
                    Scope bodyScope = new Scope(paramScope);
                    Scope prev = scope;
                    scope = bodyScope;
                    try {
                        for (var stmt : method.body()) {
                            visit(stmt);
                        }
                        return new RuntimeValue.Primitive(null);
                    } catch (Return r) {
                        return r.value;
                    } finally {
                        scope = prev;
                    }
                });

                try {
                    objectScope.define(method.name(), function);
                } catch (IllegalStateException e) {
                    throw new EvaluateException("Method already defined: " + method.name(), method);
                }
            }
        } finally {
            scope = previous;
        }

        return new RuntimeValue.ObjectValue(ast.name(), objectScope);

    }

    /**
     * Helper function for extracting RuntimeValues of specific types. If type
     * is a subclass of {@link RuntimeValue} the check applies to the value
     * itself, otherwise the value must be a {@link RuntimeValue.Primitive} and
     * the check applies to the primitive value.
     */
    private static <T> Optional<T> requireType(RuntimeValue value, Class<T> type) {
        //To be discussed in lecture
        Optional<Object> unwrapped = RuntimeValue.class.isAssignableFrom(type)
            ? Optional.of(value)
            : requireType(value, RuntimeValue.Primitive.class).map(RuntimeValue.Primitive::value);
        return (Optional<T>) unwrapped.filter(type::isInstance); //cast checked by isInstance
    }

    public static class Environment {

        public static RuntimeValue sqrt(List<RuntimeValue> arguments) throws EvaluateException {
            if (arguments.size() != 1) {
                throw new EvaluateException("sqrt requires exactly 1 argument");
            }
            java.math.BigDecimal val = requireType(arguments.get(0), java.math.BigDecimal.class)
                    .orElseThrow(() -> new EvaluateException("sqrt requires a Decimal argument"));
            if (val.compareTo(java.math.BigDecimal.ZERO) < 0) {
                throw new EvaluateException("sqrt requires a non-negative argument");
            }
            double result = Math.sqrt(val.doubleValue());
            return new RuntimeValue.Primitive(java.math.BigDecimal.valueOf(result).stripTrailingZeros());
        }

        public static RuntimeValue range(List<RuntimeValue> arguments) throws EvaluateException {
            if (arguments.size() != 2) {
                throw new EvaluateException("range requires exactly 2 arguments");
            }
            java.math.BigInteger from = requireType(arguments.get(0), java.math.BigInteger.class)
                    .orElseThrow(() -> new EvaluateException("range requires Integer arguments"));
            java.math.BigInteger to = requireType(arguments.get(1), java.math.BigInteger.class)
                    .orElseThrow(() -> new EvaluateException("range requires Integer arguments"));
            if (from.compareTo(to) >= 0) {
                throw new EvaluateException("range requires from < to");
            }
            var list = new java.util.ArrayList<RuntimeValue>();
            for (java.math.BigInteger i = from; i.compareTo(to) < 0; i = i.add(java.math.BigInteger.ONE)) {
                list.add(new RuntimeValue.Primitive(i));
            }
            return new RuntimeValue.Primitive(list);
        }

    }

    private static final class Return extends RuntimeException {
        final RuntimeValue value;
        Return(RuntimeValue value) {
            super(null, null, true, false);
            this.value = value;
        }
    }

    public static RuntimeValue sqrt(List<RuntimeValue> arguments) throws EvaluateException {
        if (arguments.size() != 1) {
            throw new EvaluateException("sqrt requires exactly 1 argument", null);
        }
        java.math.BigDecimal val = requireType(arguments.get(0), java.math.BigDecimal.class)
                .orElseThrow(() -> new EvaluateException("sqrt requires a Decimal argument", null));

        if (val.compareTo(java.math.BigDecimal.ZERO) < 0) {
            throw new EvaluateException("sqrt requires a non-negative argument", null);
        }

        double result = Math.sqrt(val.doubleValue());
        return new RuntimeValue.Primitive(java.math.BigDecimal.valueOf(result).stripTrailingZeros());
    }

    public static RuntimeValue range(List<RuntimeValue> arguments) throws EvaluateException {
        if (arguments.size() != 2) {
            throw new EvaluateException("range requires exactly 2 arguments", null);
        }
        java.math.BigInteger from = requireType(arguments.get(0), java.math.BigInteger.class)
                .orElseThrow(() -> new EvaluateException("range requires Integer arguments", null));
        java.math.BigInteger to = requireType(arguments.get(1), java.math.BigInteger.class)
                .orElseThrow(() -> new EvaluateException("range requires Integer arguments", null));
        if (from.compareTo(to) >= 0) {
            throw new EvaluateException("range requires from < to", null);
        }
        var list = new java.util.ArrayList<RuntimeValue>();
        for (java.math.BigInteger i = from; i.compareTo(to) < 0; i = i.add(java.math.BigInteger.ONE)) {
            list.add(new RuntimeValue.Primitive(i));
        }
        return new RuntimeValue.Primitive(list);
    }
}
