package coop.launcher;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class CoopLaunchTokens {
    private CoopLaunchTokens() { }

    /** A tiny literal tokenizer, not a shell parser: no substitutions or operators. */
    static List<String> literalTokens(String text, boolean posix) throws IOException {
        List<String> values = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        char quote=0;
        for (int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if (quote!=0) {
                if(c==quote) quote=0;
                else token.append(c);
            } else if(c=='\"' || (posix && c=='\'')) quote=c;
            else if(Character.isWhitespace(c)) {
                if(token.length()>0) {values.add(token.toString());token.setLength(0);}
            } else if(posix && ";&|<>`$".indexOf(c)>=0) throw new IOException("启动参数含有 Shell 操作符");
            else token.append(c);
        }
        if(quote!=0) throw new IOException("启动参数引号不完整");
        if(token.length()>0)values.add(token.toString());
        return List.copyOf(values);
    }
}
