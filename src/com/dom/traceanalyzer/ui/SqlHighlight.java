package com.dom.traceanalyzer.ui;

import java.util.*;
import java.util.regex.*;

/** Finds the parts of SQL worth colouring. */
final class SqlHighlight {
    enum Kind { KEYWORD, STRING, COMMENT, IDENTIFIER, NUMBER }
    record Token(int start,int end,Kind kind) { }
    private static final Pattern TOKENS=Pattern.compile("--[^\\r\\n]*|/\\*[\\s\\S]*?\\*/|'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|\\b(?:select|from|where|and|or|insert|into|values|update|set|delete|merge|join|left|right|inner|outer|on|group|by|order|having|union|all|as|case|when|then|else|end|with|over|partition|distinct|null|is|not|in|exists|begin|declare|return|create|table|commit|rollback)\\b|\\b[0-9]+(?:\\.[0-9]+)?\\b",Pattern.CASE_INSENSITIVE);
    private SqlHighlight() { }
    static List<Token> tokens(String sql) {
        List<Token> result=new ArrayList<>();
        Matcher matcher=TOKENS.matcher(sql);
        while(matcher.find()) {
            String token=matcher.group();
            Kind kind=token.startsWith("--") || token.startsWith("/*") ? Kind.COMMENT
                : token.startsWith("'") ? Kind.STRING : token.startsWith("\"") ? Kind.IDENTIFIER
                : Character.isDigit(token.charAt(0)) ? Kind.NUMBER : Kind.KEYWORD;
            result.add(new Token(matcher.start(),matcher.end(),kind));
        }
        return List.copyOf(result);
    }
}
