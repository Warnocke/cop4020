package plc.project.analyzer;

import plc.project.parser.Ast;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class Analyzer implements Ast.Visitor<Type, AnalyzeException> {

    private Context context;

    public Analyzer(Scope scope) {
        this.context = new Context(scope, Optional.empty(), new HashSet<>(), false);
    }

    public Context getContext() {
        return context;
    }

    @Override
    public Type visit(Ast.Source ast) throws AnalyzeException {
        Type type = Type.NIL;
        for (var statement : ast.statements()) {
            type = visit(statement);
        }
        return type;
    }

    @Override
    public Type visit(Ast.Stmt.Let ast) throws AnalyzeException {
        // Visit value once up front if present
        Optional<Type> valueTypeOpt = Optional.empty();
        if (ast.value().isPresent()) {
            valueTypeOpt = Optional.of(visit(ast.value().get()));
        }
        // Determine variable type: annotation > value type > Dynamic
        Type varType;
        if (ast.type().isPresent()) {
            var typeName = ast.type().get();
            varType = Optional.ofNullable(Environment.TYPES.get(typeName))
                .orElseThrow(() -> new AnalyzeException("Unknown type: " + typeName, ast));
            // If value also present, it must be a subtype of the declared type
            if (valueTypeOpt.isPresent() && !TypeHooks.isSubtypeOf(valueTypeOpt.get(), varType)) {
                throw new AnalyzeException("Value type " + valueTypeOpt.get() + " is not a subtype of " + varType, ast);
            }
        } else if (valueTypeOpt.isPresent()) {
            varType = valueTypeOpt.get();
        } else {
            varType = Type.DYNAMIC;
        }
        // Declare in scope (throws if already defined)
        try {
            context.scope().declare(ast.name(), varType);
        } catch (IllegalStateException e) {
            throw new AnalyzeException("Variable '" + ast.name() + "' is already defined.", ast);
        }
        // Track initialization: no value means uninitialized
        if (ast.value().isEmpty()) {
            context.uninitialized().add(ast.name());
        }
        return varType;
    }

    @Override
    public Type visit(Ast.Stmt.Def ast) throws AnalyzeException {
        // Resolve parameter types
        var paramTypes = new ArrayList<Type>();
        for (int i = 0; i < ast.parameters().size(); i++) {
            var typeOpt = ast.parameterTypes().get(i);
            if (typeOpt.isPresent()) {
                var typeName = typeOpt.get();
                paramTypes.add(Optional.ofNullable(Environment.TYPES.get(typeName))
                    .orElseThrow(() -> new AnalyzeException("Unknown parameter type: " + typeName, ast)));
            } else {
                paramTypes.add(Type.DYNAMIC);
            }
        }
        // Resolve return type
        Type returnType;
        if (ast.returnType().isPresent()) {
            var typeName = ast.returnType().get();
            returnType = Optional.ofNullable(Environment.TYPES.get(typeName))
                .orElseThrow(() -> new AnalyzeException("Unknown return type: " + typeName, ast));
        } else {
            returnType = Type.DYNAMIC;
        }
        // Declare in current scope before body analysis to allow recursion
        var funcType = new Type.Function(paramTypes, returnType);
        try {
            context.scope().declare(ast.name(), funcType);
        } catch (IllegalStateException e) {
            throw new AnalyzeException("Function '" + ast.name() + "' is already defined.", ast);
        }
        // Build body context: child scope, function set, empty uninitialized, returns=false
        var bodyScope = new Scope(context.scope());
        var bodyCtx = new Context(bodyScope, Optional.of(funcType), new HashSet<>(), false);
        for (int i = 0; i < ast.parameters().size(); i++) {
            bodyCtx.scope().declare(ast.parameters().get(i), paramTypes.get(i));
        }
        var savedCtx = context;
        context = bodyCtx;
        for (var stmt : ast.body()) visit(stmt);
        context = savedCtx;
        // Non-Nil, non-Dynamic return type requires all paths to return
        if (!returnType.equals(Type.DYNAMIC) && !returnType.equals(Type.NIL) && !bodyCtx.returns()) {
            throw new AnalyzeException("Function '" + ast.name() + "' does not return on all paths.", ast);
        }
        return funcType;
    }

    @Override
    public Type visit(Ast.Stmt.If ast) throws AnalyzeException {
        var condType = visit(ast.condition());
        if (!TypeHooks.isSubtypeOf(condType, Type.BOOLEAN)) {
            throw new AnalyzeException("If condition must be Boolean, got " + condType, ast);
        }
        var thenCtx = new Context(context);
        var savedCtx = context;
        context = thenCtx;
        for (var stmt : ast.thenBody()) visit(stmt);
        context = savedCtx;

        var elseCtx = new Context(context);
        context = elseCtx;
        for (var stmt : ast.elseBody()) visit(stmt);
        context = savedCtx;

        context.merge(List.of(thenCtx, elseCtx));
        return Type.DYNAMIC;
    }

    @Override
    public Type visit(Ast.Stmt.For ast) throws AnalyzeException {
        var exprType = visit(ast.expression());
        if (!TypeHooks.isSubtypeOf(exprType, Type.ITERABLE)) {
            throw new AnalyzeException("For expression must be Iterable, got " + exprType, ast);
        }
        var forCtx = new Context(context);
        forCtx.scope().declare(ast.name(), Type.INTEGER);
        var savedCtx = context;
        context = forCtx;
        for (var stmt : ast.body()) visit(stmt);
        context = savedCtx;
        return Type.NIL;
    }

    @Override
    public Type visit(Ast.Stmt.Return ast) throws AnalyzeException {
        if (context.function().isEmpty()) {
            throw new AnalyzeException("Return outside of function.", ast);
        }
        var returnType = context.function().get().returns();
        Type valueType = ast.value().isPresent() ? visit(ast.value().get()) : Type.NIL;
        if (!TypeHooks.isSubtypeOf(valueType, returnType)) {
            throw new AnalyzeException("Return value type " + valueType + " is not a subtype of " + returnType, ast);
        }
        context.returns(true);
        return Type.NIL;
    }

    @Override
    public Type visit(Ast.Stmt.Expression ast) throws AnalyzeException {
        return visit(ast.expression());
    }

    @Override
    public Type visit(Ast.Stmt.Assignment ast) throws AnalyzeException {
        return switch (ast.expression()) {
            case Ast.Expr.Variable var -> {
                var varType = context.scope().resolve(var.name())
                    .orElseThrow(() -> new AnalyzeException("Undefined variable: " + var.name(), ast));
                var valueType = visit(ast.value());
                if (!TypeHooks.isSubtypeOf(valueType, varType)) {
                    throw new AnalyzeException("Value type " + valueType + " is not a subtype of " + varType, ast);
                }
                context.uninitialized().remove(var.name());
                yield varType;
            }
            case Ast.Expr.Property prop -> {
                var receiverType = visit(prop.receiver());
                var propType = lookupProperty(receiverType, prop.name(), ast);
                var valueType = visit(ast.value());
                if (!TypeHooks.isSubtypeOf(valueType, propType)) {
                    throw new AnalyzeException("Value type " + valueType + " is not a subtype of property type " + propType, ast);
                }
                yield propType;
            }
            default -> throw new AnalyzeException("Cannot assign to a non-variable/property expression.", ast);
        };
    }

    @Override
    public Type visit(Ast.Expr.Literal ast) throws AnalyzeException {
        return switch (ast.value()) {
            case null -> Type.NIL;
            case Boolean _ -> Type.BOOLEAN;
            case BigInteger _ -> Type.INTEGER;
            case BigDecimal _ -> Type.DECIMAL;
            case Character _ -> Type.CHARACTER;
            case String _ -> Type.STRING;
            default -> throw new AssertionError(ast.value().getClass());
        };
    }

    @Override
    public Type visit(Ast.Expr.Group ast) throws AnalyzeException {
        return visit(ast.expression());
    }

    @Override
    public Type visit(Ast.Expr.Binary ast) throws AnalyzeException {
        var leftType = visit(ast.left());
        var rightType = visit(ast.right());
        return switch (ast.operator()) {
            case "+", "-", "*", "/" -> {
                // String concatenation: any + String -> String
                if (ast.operator().equals("+") && TypeHooks.isSubtypeOf(rightType, Type.STRING)) {
                    yield Type.STRING;
                }
                // Both Dynamic -> Dynamic; otherwise use the concrete side
                if (leftType.equals(Type.DYNAMIC) && rightType.equals(Type.DYNAMIC)) {
                    yield Type.DYNAMIC;
                }
                var resultType = leftType.equals(Type.DYNAMIC) ? rightType : leftType;
                if (!resultType.equals(Type.INTEGER) && !resultType.equals(Type.DECIMAL)) {
                    throw new AnalyzeException("Arithmetic requires Integer or Decimal operands, got " + resultType, ast);
                }
                if (!TypeHooks.isSubtypeOf(leftType, resultType)) {
                    throw new AnalyzeException("Left operand " + leftType + " is incompatible with " + resultType, ast);
                }
                if (!TypeHooks.isSubtypeOf(rightType, resultType)) {
                    throw new AnalyzeException("Right operand " + rightType + " is incompatible with " + resultType, ast);
                }
                yield resultType;
            }
            case "<", "<=", ">", ">=" -> {
                if (!TypeHooks.isSubtypeOf(leftType, Type.COMPARABLE)) {
                    throw new AnalyzeException("Left operand must be Comparable, got " + leftType, ast);
                }
                if (!TypeHooks.isSubtypeOf(rightType, Type.COMPARABLE)) {
                    throw new AnalyzeException("Right operand must be Comparable, got " + rightType, ast);
                }
                yield Type.BOOLEAN;
            }
            case "==", "!=" -> {
                if (!TypeHooks.isSubtypeOf(leftType, rightType) && !TypeHooks.isSubtypeOf(rightType, leftType)) {
                    throw new AnalyzeException("Equality operands have incompatible types: " + leftType + " and " + rightType, ast);
                }
                yield Type.BOOLEAN;
            }
            case "AND", "OR" -> {
                if (!TypeHooks.isSubtypeOf(leftType, Type.BOOLEAN)) {
                    throw new AnalyzeException("Left operand of " + ast.operator() + " must be Boolean, got " + leftType, ast);
                }
                if (!TypeHooks.isSubtypeOf(rightType, Type.BOOLEAN)) {
                    throw new AnalyzeException("Right operand of " + ast.operator() + " must be Boolean, got " + rightType, ast);
                }
                yield Type.BOOLEAN;
            }
            default -> throw new AnalyzeException("Unknown operator: " + ast.operator(), ast);
        };
    }

    @Override
    public Type visit(Ast.Expr.Variable ast) throws AnalyzeException {
        var varType = context.scope().resolve(ast.name())
            .orElseThrow(() -> new AnalyzeException("Undefined variable: " + ast.name(), ast));
        if (context.uninitialized().contains(ast.name())) {
            throw new AnalyzeException("Variable '" + ast.name() + "' is uninitialized.", ast);
        }
        return varType;
    }

    @Override
    public Type visit(Ast.Expr.Property ast) throws AnalyzeException {
        var receiverType = visit(ast.receiver());
        return lookupProperty(receiverType, ast.name(), ast);
    }

    @Override
    public Type visit(Ast.Expr.Function ast) throws AnalyzeException {
        var resolved = context.scope().resolve(ast.name())
            .orElseThrow(() -> new AnalyzeException("Undefined function: " + ast.name(), ast));
        if (resolved.equals(Type.DYNAMIC)) {
            for (var arg : ast.arguments()) visit(arg);
            return Type.DYNAMIC;
        }
        if (!(resolved instanceof Type.Function func)) {
            throw new AnalyzeException("'" + ast.name() + "' is not a function.", ast);
        }
        if (ast.arguments().size() != func.parameters().size()) {
            throw new AnalyzeException("Wrong argument count for '" + ast.name() + "'.", ast);
        }
        for (int i = 0; i < ast.arguments().size(); i++) {
            var argType = visit(ast.arguments().get(i));
            if (!TypeHooks.isSubtypeOf(argType, func.parameters().get(i))) {
                throw new AnalyzeException("Argument " + i + " type mismatch in call to '" + ast.name() + "'.", ast);
            }
        }
        return func.returns();
    }

    @Override
    public Type visit(Ast.Expr.Method ast) throws AnalyzeException {
        var receiverType = visit(ast.receiver());
        var methodType = lookupProperty(receiverType, ast.name(), ast);
        if (methodType.equals(Type.DYNAMIC)) {
            for (var arg : ast.arguments()) visit(arg);
            return Type.DYNAMIC;
        }
        if (!(methodType instanceof Type.Function func)) {
            throw new AnalyzeException("'" + ast.name() + "' is not a method.", ast);
        }
        // Note: method Type.Function has no receiver parameter in the Analyzer
        if (ast.arguments().size() != func.parameters().size()) {
            throw new AnalyzeException("Wrong argument count for method '" + ast.name() + "'.", ast);
        }
        for (int i = 0; i < ast.arguments().size(); i++) {
            var argType = visit(ast.arguments().get(i));
            if (!TypeHooks.isSubtypeOf(argType, func.parameters().get(i))) {
                throw new AnalyzeException("Argument " + i + " type mismatch in call to method '" + ast.name() + "'.", ast);
            }
        }
        return func.returns();
    }

    @Override
    public Type visit(Ast.Expr.ObjectExpr ast) throws AnalyzeException {
        var objScope = new Scope(null);
        var objType = new Type.ObjectType(ast.name(), objScope);

        // Fields: LET-like, but uninitialized not tracked per spec limitation
        for (var field : ast.fields()) {
            Optional<Type> valueTypeOpt = Optional.empty();
            if (field.value().isPresent()) {
                valueTypeOpt = Optional.of(visit(field.value().get()));
            }
            Type fieldType;
            if (field.type().isPresent()) {
                var typeName = field.type().get();
                fieldType = Optional.ofNullable(Environment.TYPES.get(typeName))
                    .orElseThrow(() -> new AnalyzeException("Unknown field type: " + typeName, field));
                if (valueTypeOpt.isPresent() && !TypeHooks.isSubtypeOf(valueTypeOpt.get(), fieldType)) {
                    throw new AnalyzeException("Field value type mismatch.", field);
                }
            } else if (valueTypeOpt.isPresent()) {
                fieldType = valueTypeOpt.get();
            } else {
                fieldType = Type.DYNAMIC;
            }
            try {
                objScope.declare(field.name(), fieldType);
            } catch (IllegalStateException e) {
                throw new AnalyzeException("Field '" + field.name() + "' is already defined.", field);
            }
        }

        // Methods: DEF-like
        for (var method : ast.methods()) {
            var paramTypes = new ArrayList<Type>();
            for (int i = 0; i < method.parameters().size(); i++) {
                var typeOpt = method.parameterTypes().get(i);
                if (typeOpt.isPresent()) {
                    var typeName = typeOpt.get();
                    paramTypes.add(Optional.ofNullable(Environment.TYPES.get(typeName))
                        .orElseThrow(() -> new AnalyzeException("Unknown parameter type: " + typeName, method)));
                } else {
                    paramTypes.add(Type.DYNAMIC);
                }
            }
            Type returnType;
            if (method.returnType().isPresent()) {
                var typeName = method.returnType().get();
                returnType = Optional.ofNullable(Environment.TYPES.get(typeName))
                    .orElseThrow(() -> new AnalyzeException("Unknown return type: " + typeName, method));
            } else {
                returnType = Type.DYNAMIC;
            }
            var funcType = new Type.Function(paramTypes, returnType);
            try {
                objScope.declare(method.name(), funcType);
            } catch (IllegalStateException e) {
                throw new AnalyzeException("Method '" + method.name() + "' is already defined.", method);
            }
            // Analyze body in a child of the current context scope
            var bodyScope = new Scope(context.scope());
            var bodyCtx = new Context(bodyScope, Optional.of(funcType), new HashSet<>(), false);
            for (int i = 0; i < method.parameters().size(); i++) {
                bodyCtx.scope().declare(method.parameters().get(i), paramTypes.get(i));
            }
            var savedCtx = context;
            context = bodyCtx;
            for (var stmt : method.body()) visit(stmt);
            context = savedCtx;
        }

        return objType;
    }

    /**
     * Looks up a property name on a receiver type, following prototypal inheritance.
     * A Dynamic receiver permits any property and returns Dynamic.
     */
    private Type lookupProperty(Type receiverType, String name, Ast ast) throws AnalyzeException {
        if (receiverType.equals(Type.DYNAMIC)) return Type.DYNAMIC;
        if (receiverType instanceof Type.ObjectType obj) {
            var prop = obj.scope().get(name);
            if (prop.isPresent()) return prop.get();
            // Follow prototypal inheritance via the "prototype" field
            var protoOpt = obj.scope().get("prototype");
            if (protoOpt.isPresent()) {
                return lookupProperty(protoOpt.get(), name, ast);
            }
            throw new AnalyzeException("Property '" + name + "' not found.", ast);
        }
        throw new AnalyzeException("Cannot access property '" + name + "' on non-object type: " + receiverType, ast);
    }

    public static final class ContextHooks {

        /**
         * A variable remains uninitialized if it is uninitialized in ANY branch (union).
         * It is only considered initialized when ALL branches initialize it.
         */
        public static Set<String> mergeUninitialized(List<Set<String>> children) {
            var result = new HashSet<String>();
            for (var child : children) {
                result.addAll(child);
            }
            return result;
        }

        /**
         * Control flow is guaranteed to return only when ALL branches return (AND).
         */
        public static boolean mergeReturns(List<Boolean> children) {
            if (children.isEmpty()) return false;
            for (var returns : children) {
                if (!returns) return false;
            }
            return true;
        }

    }

    public static final class EnvironmentHooks {

        public static final Type SQRT = new Type.Function(List.of(Type.DECIMAL), Type.DECIMAL);
        public static final Type RANGE = new Type.Function(List.of(Type.INTEGER, Type.INTEGER), Type.ITERABLE);

    }

    public static final class TypeHooks {

        public static boolean isSubtypeOf(Type subtype, Type supertype) {
            if (subtype.equals(supertype)) return true;
            if (supertype.equals(Type.ANY)) return true;
            // Dynamic is compatible with everything (gradual typing)
            if (subtype.equals(Type.DYNAMIC) || supertype.equals(Type.DYNAMIC)) return true;

            var comparables = Set.of(Type.BOOLEAN, Type.INTEGER, Type.DECIMAL, Type.CHARACTER, Type.STRING);

            // Boolean/Integer/Decimal/Character/String are subtypes of Comparable
            if (supertype.equals(Type.COMPARABLE) && comparables.contains(subtype)) return true;

            // Nil, Comparable, Iterable, ObjectType are subtypes of Equatable;
            // Comparable subtypes are also transitively subtypes of Equatable
            if (supertype.equals(Type.EQUATABLE)) {
                if (subtype.equals(Type.NIL) || subtype.equals(Type.COMPARABLE) ||
                    subtype.equals(Type.ITERABLE) || subtype instanceof Type.ObjectType) {
                    return true;
                }
                if (comparables.contains(subtype)) return true;
            }

            // Prototypal inheritance: ObjectType is subtype of supertype if its prototype field is
            if (subtype instanceof Type.ObjectType obj) {
                var protoOpt = obj.scope().get("prototype");
                if (protoOpt.isPresent()) {
                    return isSubtypeOf(protoOpt.get(), supertype);
                }
            }

            return false;
        }

    }

}
