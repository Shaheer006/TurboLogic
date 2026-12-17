grammar TurboDSL;

// Parser rules
program     : ruleDecl+ EOF ;

ruleDecl    : RULE STRING TYPE ruleKind PRIORITY NUMBER COLON
              WHEN expr
              THEN actionList ;

ruleKind    : SAFETY | STRATEGY ;

actionList  : actionCall (AND actionCall)* ;

actionCall  : IDENT LPAREN (expr (COMMA expr)*)? RPAREN ;

expr        : orExpr ;
orExpr      : andExpr (OR andExpr)* ;
andExpr     : notExpr (AND notExpr)* ;
notExpr     : NOT notExpr | cmpExpr ;
cmpExpr     : addExpr (cmpOp addExpr)? ;
cmpOp       : EQ | NEQ | LT | LTE | GT | GTE | IN ;
addExpr     : mulExpr ((PLUS | MINUS) mulExpr)* ;
mulExpr     : unaryExpr ((STAR | SLASH) unaryExpr)* ;
unaryExpr   : MINUS unaryExpr | primary ;

primary     : NUMBER
            | STRING
            | BOOL
            | listLiteral
            | fieldPath
            | LPAREN expr RPAREN ;

listLiteral : LBRACKET (expr (COMMA expr)*)? RBRACKET ;
fieldPath   : IDENT (DOT IDENT)* ;

// Lexer rules
RULE        : 'RULE' ;
TYPE        : 'TYPE' ;
SAFETY      : 'SAFETY' ;
STRATEGY    : 'STRATEGY' ;
PRIORITY    : 'PRIORITY' ;
WHEN        : 'WHEN' ;
THEN        : 'THEN' ;
AND         : 'AND' ;
OR          : 'OR' ;
NOT         : 'NOT' ;
IN          : 'IN' ;

BOOL        : 'true' | 'false' ;
NUMBER      : [0-9]+ ('.' [0-9]+)? ;
STRING      : '"' (~["\\\r\n] | '\\' ["\\])* '"' ;
IDENT       : [a-zA-Z_][a-zA-Z0-9_]* ;

EQ          : '==' ;
NEQ         : '!=' ;
LTE         : '<=' ;
GTE         : '>=' ;
LT          : '<' ;
GT          : '>' ;
PLUS        : '+' ;
MINUS       : '-' ;
STAR        : '*' ;
SLASH       : '/' ;

COLON       : ':' ;
COMMA       : ',' ;
DOT         : '.' ;
LPAREN      : '(' ;
RPAREN      : ')' ;
LBRACKET    : '[' ;
RBRACKET    : ']' ;

COMMENT     : '#' ~[\r\n]* -> skip ;
WS          : [ \t\r\n]+ -> skip ;