package plc.project.parser;

import com.google.common.base.Preconditions;
import plc.project.lexer.Token;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * This style of parser is called <em>recursive descent</em>. Each rule in our
 * grammar has dedicated function, and references to other rules correspond to
 * calling that function. Recursive rules are therefore supported by actual
 * recursive calls, while operator precedence is encoded via the grammar.
 *
 * <p>The parser has a similar architecture to the lexer, just with
 * {@link Token}s instead of characters. As before, {@link TokenStream#peek} and
 * {@link TokenStream#match} help with traversing the token stream. Instead of
 * emitting tokens, you will instead need to extract the literal value via
 * {@link TokenStream#get} to be added to the relevant AST.
 */
public final class Parser {

    private final TokenStream tokens;

    public Parser(List<Token> tokens) {
        this.tokens = new TokenStream(tokens);
    }

    public Ast parse(String rule) throws ParseException {
        var ast = switch (rule) {
            case "source" -> parseSource();
            case "stmt" -> parseStmt();
            case "expr" -> parseExpr();
            default -> throw new AssertionError(rule);
        };
        if (tokens.has(0)) {
            throw new ParseException("Expected end of input.", tokens.getNext());
        }
        return ast;
    }

    private Ast.Source parseSource() throws ParseException {
        var statements = new ArrayList<Ast.Stmt>();
        while (tokens.has(0)) {
            statements.add(parseStmt());
        }
        return new Ast.Source(statements);
    }

    private Ast.Stmt parseStmt() throws ParseException {
        if (tokens.peek("LET")) return parseLetStmt();
        if (tokens.peek("DEF")) return parseDefStmt();
        if (tokens.peek("IF")) return parseIfStmt();
        if (tokens.peek("FOR")) return parseForStmt();
        if (tokens.peek("RETURN")) return parseReturnStmt();
        return parseExpressionOrAssignmentStmt();
    }

    private Ast.Stmt parseLetStmt() throws ParseException {
        tokens.match("LET");
        if (!tokens.peek(Token.Type.IDENTIFIER)) {
            throw new ParseException("Expected identifier after LET.", tokens.getNext());
        }
        var name = tokens.get(0).literal();
        tokens.match(Token.Type.IDENTIFIER);
        Optional<String> type = Optional.empty();
        if (tokens.match(":")) {
            if (!tokens.peek(Token.Type.IDENTIFIER)) {
                throw new ParseException("Expected type identifier after ':'.", tokens.getNext());
            }
            type = Optional.of(tokens.get(0).literal());
            tokens.match(Token.Type.IDENTIFIER);
        }
        Optional<Ast.Expr> value = Optional.empty();
        if (tokens.match("=")) {
            value = Optional.of(parseExpr());
        }
        if (!tokens.match(";")) {
            throw new ParseException("Expected ';' after let statement.", tokens.getNext());
        }
        return new Ast.Stmt.Let(name, type, value);
    }

    private Ast.Stmt parseDefStmt() throws ParseException {
        tokens.match("DEF");
        if (!tokens.peek(Token.Type.IDENTIFIER)) {
            throw new ParseException("Expected identifier after DEF.", tokens.getNext());
        }
        var name = tokens.get(0).literal();
        tokens.match(Token.Type.IDENTIFIER);
        if (!tokens.match("(")) {
            throw new ParseException("Expected '(' after function name.", tokens.getNext());
        }
        var params = new ArrayList<String>();
        var paramTypes = new ArrayList<Optional<String>>();
        if (tokens.peek(Token.Type.IDENTIFIER)) {
            params.add(tokens.get(0).literal());
            tokens.match(Token.Type.IDENTIFIER);
            if (tokens.match(":")) {
                if (!tokens.peek(Token.Type.IDENTIFIER)) {
                    throw new ParseException("Expected type identifier after ':'.", tokens.getNext());
                }
                paramTypes.add(Optional.of(tokens.get(0).literal()));
                tokens.match(Token.Type.IDENTIFIER);
            } else {
                paramTypes.add(Optional.empty());
            }
            while (tokens.match(",")) {
                if (!tokens.peek(Token.Type.IDENTIFIER)) {
                    throw new ParseException("Expected identifier after ','.", tokens.getNext());
                }
                params.add(tokens.get(0).literal());
                tokens.match(Token.Type.IDENTIFIER);
                if (tokens.match(":")) {
                    if (!tokens.peek(Token.Type.IDENTIFIER)) {
                        throw new ParseException("Expected type identifier after ':'.", tokens.getNext());
                    }
                    paramTypes.add(Optional.of(tokens.get(0).literal()));
                    tokens.match(Token.Type.IDENTIFIER);
                } else {
                    paramTypes.add(Optional.empty());
                }
            }
        }
        if (!tokens.match(")")) {
            throw new ParseException("Expected ')' after parameters.", tokens.getNext());
        }
        Optional<String> returnType = Optional.empty();
        if (tokens.match(":")) {
            if (!tokens.peek(Token.Type.IDENTIFIER)) {
                throw new ParseException("Expected return type identifier after ':'.", tokens.getNext());
            }
            returnType = Optional.of(tokens.get(0).literal());
            tokens.match(Token.Type.IDENTIFIER);
        }
        if (!tokens.match("DO")) {
            throw new ParseException("Expected 'DO' in def statement.", tokens.getNext());
        }
        var body = new ArrayList<Ast.Stmt>();
        while (!tokens.peek("END")) {
            if (!tokens.has(0)) throw new ParseException("Expected 'END' for def statement.", tokens.getNext());
            body.add(parseStmt());
        }
        tokens.match("END");
        return new Ast.Stmt.Def(name, params, paramTypes, returnType, body);
    }

    private Ast.Stmt parseIfStmt() throws ParseException {
        tokens.match("IF");
        var condition = parseExpr();
        if (!tokens.match("DO")) {
            throw new ParseException("Expected 'DO' in if statement.", tokens.getNext());
        }
        var thenBody = new ArrayList<Ast.Stmt>();
        while (!tokens.peek("ELSE") && !tokens.peek("END")) {
            if (!tokens.has(0)) throw new ParseException("Expected 'END' for if statement.", tokens.getNext());
            thenBody.add(parseStmt());
        }
        var elseBody = new ArrayList<Ast.Stmt>();
        if (tokens.match("ELSE")) {
            while (!tokens.peek("END")) {
                if (!tokens.has(0)) throw new ParseException("Expected 'END' for else block.", tokens.getNext());
                elseBody.add(parseStmt());
            }
        }
        tokens.match("END");
        return new Ast.Stmt.If(condition, thenBody, elseBody);
    }

    private Ast.Stmt parseForStmt() throws ParseException {
        tokens.match("FOR");
        if (!tokens.peek(Token.Type.IDENTIFIER)) {
            throw new ParseException("Expected identifier after FOR.", tokens.getNext());
        }
        var name = tokens.get(0).literal();
        tokens.match(Token.Type.IDENTIFIER);
        if (!tokens.match("IN")) {
            throw new ParseException("Expected 'IN' in for statement.", tokens.getNext());
        }
        var expr = parseExpr();
        if (!tokens.match("DO")) {
            throw new ParseException("Expected 'DO' in for statement.", tokens.getNext());
        }
        var body = new ArrayList<Ast.Stmt>();
        while (!tokens.peek("END")) {
            if (!tokens.has(0)) throw new ParseException("Expected 'END' for for statement.", tokens.getNext());
            body.add(parseStmt());
        }
        tokens.match("END");
        return new Ast.Stmt.For(name, expr, body);
    }

    private Ast.Stmt parseReturnStmt() throws ParseException {
        tokens.match("RETURN");
        Optional<Ast.Expr> value = Optional.empty();
        if (tokens.has(0) && !tokens.peek(";") && !tokens.peek("IF")) {
            value = Optional.of(parseExpr());
        }
        if (tokens.match("IF")) {
            var condition = parseExpr();
            if (!tokens.match(";")) {
                throw new ParseException("Expected ';' after conditional return.", tokens.getNext());
            }
            var returnStmt = new Ast.Stmt.Return(value);
            return new Ast.Stmt.If(condition, List.of(returnStmt), List.of());
        }
        if (!tokens.match(";")) {
            throw new ParseException("Expected ';' after return statement.", tokens.getNext());
        }
        return new Ast.Stmt.Return(value);
    }

    private Ast.Stmt parseExpressionOrAssignmentStmt() throws ParseException {
        var expr = parseExpr();
        if (tokens.match("=")) {
            var value = parseExpr();
            if (!tokens.match(";")) {
                throw new ParseException("Expected ';' after assignment.", tokens.getNext());
            }
            return new Ast.Stmt.Assignment(expr, value);
        }
        if (!tokens.match(";")) {
            throw new ParseException("Expected ';' after expression.", tokens.getNext());
        }
        return new Ast.Stmt.Expression(expr);
    }

    private Ast.Expr parseExpr() throws ParseException {
        return parseLogicalExpr();
    }

    private Ast.Expr parseLogicalExpr() throws ParseException {
        var left = parseComparisonExpr();
        while (tokens.peek("AND") || tokens.peek("OR")) {
            var op = tokens.get(0).literal();
            tokens.match(op);
            var right = parseComparisonExpr();
            left = new Ast.Expr.Binary(op, left, right);
        }
        return left;
    }

    private Ast.Expr parseComparisonExpr() throws ParseException {
        var left = parseAdditiveExpr();
        while (tokens.peek("<") || tokens.peek("<=") || tokens.peek(">") || tokens.peek(">=")
                || tokens.peek("==") || tokens.peek("!=")) {
            var op = tokens.get(0).literal();
            tokens.match(op);
            var right = parseAdditiveExpr();
            left = new Ast.Expr.Binary(op, left, right);
        }
        return left;
    }

    private Ast.Expr parseAdditiveExpr() throws ParseException {
        var left = parseMultiplicativeExpr();
        while (tokens.peek("+") || tokens.peek("-")) {
            var op = tokens.get(0).literal();
            tokens.match(op);
            var right = parseMultiplicativeExpr();
            left = new Ast.Expr.Binary(op, left, right);
        }
        return left;
    }

    private Ast.Expr parseMultiplicativeExpr() throws ParseException {
        var left = parseSecondaryExpr();
        while (tokens.peek("*") || tokens.peek("/")) {
            var op = tokens.get(0).literal();
            tokens.match(op);
            var right = parseSecondaryExpr();
            left = new Ast.Expr.Binary(op, left, right);
        }
        return left;
    }

    private Ast.Expr parseSecondaryExpr() throws ParseException {
        var expr = parsePrimaryExpr();
        while (tokens.peek(".")) {
            expr = parsePropertyOrMethod(expr);
        }
        return expr;
    }

    private Ast.Expr parsePropertyOrMethod(Ast.Expr receiver) throws ParseException {
        tokens.match(".");
        if (!tokens.peek(Token.Type.IDENTIFIER)) {
            throw new ParseException("Expected identifier after '.'.", tokens.getNext());
        }
        var name = tokens.get(0).literal();
        tokens.match(Token.Type.IDENTIFIER);
        if (tokens.match("(")) {
            var args = new ArrayList<Ast.Expr>();
            if (!tokens.peek(")")) {
                args.add(parseExpr());
                while (tokens.match(",")) {
                    args.add(parseExpr());
                }
            }
            if (!tokens.match(")")) {
                throw new ParseException("Expected ')' after method arguments.", tokens.getNext());
            }
            return new Ast.Expr.Method(receiver, name, args);
        }
        return new Ast.Expr.Property(receiver, name);
    }

    private Ast.Expr parsePrimaryExpr() throws ParseException {
        if (tokens.peek("NIL") || tokens.peek("TRUE") || tokens.peek("FALSE")
                || tokens.peek(Token.Type.INTEGER) || tokens.peek(Token.Type.DECIMAL)
                || tokens.peek(Token.Type.CHARACTER) || tokens.peek(Token.Type.STRING)) {
            return parseLiteralExpr();
        }
        if (tokens.peek("(")) return parseGroupExpr();
        if (tokens.peek("OBJECT")) return parseObjectExpr();
        if (tokens.peek(Token.Type.IDENTIFIER)) return parseVariableOrFunctionExpr();
        throw new ParseException("Expected expression.", tokens.getNext());
    }

    private Ast.Expr parseLiteralExpr() throws ParseException {
        if (tokens.match("NIL")) return new Ast.Expr.Literal(null);
        if (tokens.match("TRUE")) return new Ast.Expr.Literal(true);
        if (tokens.match("FALSE")) return new Ast.Expr.Literal(false);
        if (tokens.peek(Token.Type.INTEGER)) {
            var val = new java.math.BigInteger(tokens.get(0).literal());
            tokens.match(Token.Type.INTEGER);
            return new Ast.Expr.Literal(val);
        }
        if (tokens.peek(Token.Type.DECIMAL)) {
            var val = new java.math.BigDecimal(tokens.get(0).literal());
            tokens.match(Token.Type.DECIMAL);
            return new Ast.Expr.Literal(val);
        }
        if (tokens.peek(Token.Type.CHARACTER)) {
            var raw = tokens.get(0).literal(); // 'x'
            tokens.match(Token.Type.CHARACTER);
            var unescaped = unescape(raw.substring(1, raw.length() - 1));
            return new Ast.Expr.Literal(unescaped.charAt(0));
        }
        if (tokens.peek(Token.Type.STRING)) {
            var raw = tokens.get(0).literal(); // "..."
            tokens.match(Token.Type.STRING);
            var unescaped = unescape(raw.substring(1, raw.length() - 1));
            return new Ast.Expr.Literal(unescaped);
        }
        throw new ParseException("Expected literal.", tokens.getNext());
    }

    private Ast.Expr parseGroupExpr() throws ParseException {
        tokens.match("(");
        var expr = parseExpr();
        if (!tokens.match(")")) {
            throw new ParseException("Expected ')' after group expression.", tokens.getNext());
        }
        return new Ast.Expr.Group(expr);
    }

    private Ast.Expr parseObjectExpr() throws ParseException {
        tokens.match("OBJECT");
        Optional<String> name = Optional.empty();
        if (tokens.peek(Token.Type.IDENTIFIER) && !tokens.peek("DO") && !tokens.peek("LET") && !tokens.peek("DEF") && !tokens.peek("END")) {
            name = Optional.of(tokens.get(0).literal());
            tokens.match(Token.Type.IDENTIFIER);
        }
        if (!tokens.match("DO")) {
            throw new ParseException("Expected 'DO' in object expression.", tokens.getNext());
        }
        var fields = new ArrayList<Ast.Stmt.Let>();
        while (tokens.peek("LET")) {
            fields.add((Ast.Stmt.Let) parseLetStmt());
        }
        var methods = new ArrayList<Ast.Stmt.Def>();
        while (tokens.peek("DEF")) {
            methods.add((Ast.Stmt.Def) parseDefStmt());
        }
        if (!tokens.match("END")) {
            throw new ParseException("Expected 'END' for object expression.", tokens.getNext());
        }
        return new Ast.Expr.ObjectExpr(name, fields, methods);
    }

    private Ast.Expr parseVariableOrFunctionExpr() throws ParseException {
        var name = tokens.get(0).literal();
        tokens.match(Token.Type.IDENTIFIER);
        if (tokens.match("(")) {
            var args = new ArrayList<Ast.Expr>();
            if (!tokens.peek(")")) {
                args.add(parseExpr());
                while (tokens.match(",")) {
                    args.add(parseExpr());
                }
            }
            if (!tokens.match(")")) {
                throw new ParseException("Expected ')' after function arguments.", tokens.getNext());
            }
            return new Ast.Expr.Function(name, args);
        }
        return new Ast.Expr.Variable(name);
    }

    private static String unescape(String s) {
        return s.replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
                .replace("\\'", "'")
                .replace("\\\"", "\"")
                .replace("\\\\", "\\");
    }


    private static final class TokenStream {

        private final List<Token> tokens;
        private int index = 0;

        private TokenStream(List<Token> tokens) {
            this.tokens = tokens;
        }

        /**
         * Returns true if there is a token at (index + offset).
         */
        public boolean has(int offset) {
            return index + offset < tokens.size();
        }

        /**
         * Returns the token at (index + offset).
         */
        public Token get(int offset) {
            Preconditions.checkState(has(offset));
            return tokens.get(index + offset);
        }

        /**
         * Returns the next token, if present.
         */
        public Optional<Token> getNext() {
            return index < tokens.size() ? Optional.of(tokens.get(index)) : Optional.empty();
        }

        /**
         * Returns true if the next characters match their corresponding
         * pattern. Each pattern is either a {@link Token.Type}, matching tokens
         * of that type, or a {@link String}, matching tokens with that literal.
         * In effect, {@code new Token(Token.Type.IDENTIFIER, "literal")} is
         * matched by both {@code peek(Token.Type.IDENTIFIER)} and
         * {@code peek("literal")}.
         */
        public boolean peek(Object... patterns) {
            if (!has(patterns.length - 1)) {
                return false;
            }
            for (int offset = 0; offset < patterns.length; offset++) {
                var token = tokens.get(index + offset);
                var pattern = patterns[offset];
                Preconditions.checkState(pattern instanceof Token.Type || pattern instanceof String, pattern);
                if (!token.type().equals(pattern) && !token.literal().equals(pattern)) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Equivalent to peek, but also advances the token stream.
         */
        public boolean match(Object... patterns) {
            var peek = peek(patterns);
            if (peek) {
                index += patterns.length;
            }
            return peek;
        }

    }

}
