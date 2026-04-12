Evaluator (TEST 2 - All) (72/79):
    Evaluator (72/79):
        Provided Examples (47/48):
            Binary Expr (10/11):
                Op/ Decimal Rounding Down (0/1): Unexpected RuntimeValue `Primitive[value=1, class=BigDecimal]`, expected a different value.
        Additional Examples (25/31):
            Environment (0/2):
                sqrt Precision (0/1): Unexpected RuntimeValue `Primitive[value=1.4142135623730951454746218587388284504413604736328125, class=BigDecimal]`, expected a different value.
                range Decreasing (0/1): Unexpected RuntimeValue `Primitive[value=[], class=ArrayList]`, expected an EvaluateException.
            Binary Expr (5/6):
                Op/ Decimal Rounding Up (0/1): Unexpected RuntimeValue `Primitive[value=1, class=BigDecimal]`, expected a different value.
            Method Expr (1/2):
                Prototypal Inheritance (0/1): Unexpected EvaluateException `Undefined method: inherited_methodâŠ - @ ast Method[receiver=Variable[name=object], name=inherited_method, arguments=[]]` thrown, expected a successful evaluation.
            Object Expr (3/4):
                Method Scope Field (0/1): Unexpected RuntimeValue `Primitive[value=null, class=N/A]`, expected an EvaluateException.
            Exception Ast (1/2):
                Binary / Divide By Zero (0/1): Unexpected EvaluateException AST `Binary[operator=/, left=Literal[value=1.0, class=BigDecimal], right=Literal[value=0.0, class=BigDecimal]], expected a different AST.
