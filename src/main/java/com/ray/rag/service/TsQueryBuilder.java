package com.ray.rag.service;

import org.springframework.stereotype.Component;
import java.util.*;
import java.util.regex.Pattern;

/** Query and index share bounded CJK bigrams and punctuation-free identifier tokens. */
@Component
public class TsQueryBuilder {
    private static final Pattern TOKEN = Pattern.compile("[a-z0-9]+(?:[_.-][a-z0-9]+)*|[一-鿿]+");
    private static final Set<String> STOP = Set.of("多少","什么","如何","请问","哪些","怎么","是否",
            "哪个","的是","是谁","的有","the","are","what","how","is","of","and","to");

    public static Set<String> codes(String text) {
        var codes = new LinkedHashSet<String>();
        var match = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (match.find() && codes.size()<16) {
            String s=match.group();
            if (s.length()<=80 && s.matches(".*[0-9].*") && (s.matches(".*[a-z].*") || s.length()>=4))
                codes.add(s.replaceAll("[-_.]",""));
        }
        return codes;
    }

    static Set<String> terms(String text) {
        var out = new LinkedHashSet<>(codes(text));
        var match = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (match.find() && out.size()<4096) {
            String s=match.group();
            if (s.charAt(0)>127) {
                for(int i=1;i<s.length() && out.size()<4096;i++) out.add(s.substring(i-1,i+1));
            } else if (s.length()>=2 && s.length()<=80) out.add(s.replaceAll("[-_.]",""));
        }
        out.removeAll(STOP);
        return out;
    }

    public String build(String query) {
        if (query==null) return null;
        String ts=String.join(" | ",terms(query).stream().limit(48).toList());
        return ts.isBlank()?null:ts;
    }
}
