package app.organicmaps.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small offline lexical highlighter. It never evaluates code or changes
 * text. Unknown languages and over-limit blocks retain plain code styling. */
public final class MarkdownCodeHighlight
{
  private MarkdownCodeHighlight() {}
  public enum Kind { KEYWORD, STRING, COMMENT, NUMBER }
  public record Token(Kind kind,int start,int end) {}
  private enum Language { C, JAVA, KOTLIN, PYTHON, JS, JSON }
  private static final int MAX_CHARS=65536, MAX_TOKENS=4096;
  private static final Set<String> C=Set.of("auto","bool","break","case","char","class","const","constexpr",
      "continue","default","delete","do","double","else","enum","extern","false","float","for","if","int",
      "long","namespace","new","nullptr","private","protected","public","return","short","signed","sizeof",
      "static","struct","switch","template","true","typedef","union","unsigned","using","void","volatile","while");
  private static final Set<String> JAVA=Set.of("abstract","boolean","break","byte","case","catch","char",
      "class","const","continue","default","do","double","else","enum","extends","false","final","finally",
      "float","for","if","implements","import","instanceof","int","interface","long","new","null","package",
      "private","protected","public","record","return","short","static","super","switch","this","throw",
      "throws","true","try","var","void","while","yield");
  private static final Set<String> KOTLIN=Set.of("as","break","class","continue","data","do","else","false",
      "for","fun","if","import","in","interface","is","null","object","package","private","public","return",
      "super","this","throw","true","try","typealias","val","var","when","while");
  private static final Set<String> PYTHON=Set.of("False","None","True","and","as","assert","async","await",
      "break","class","continue","def","del","elif","else","except","finally","for","from","global","if",
      "import","in","is","lambda","nonlocal","not","or","pass","raise","return","try","while","with","yield");
  private static final Set<String> JS=Set.of("async","await","break","case","catch","class","const","continue",
      "default","delete","do","else","export","extends","false","finally","for","function","if","import","in",
      "instanceof","let","new","null","return","super","switch","this","throw","true","try","typeof","var","void","while");
  private static final Set<String> JSON=Set.of("true","false","null");

  private static Language language(String info)
  {
    if(info==null || info.length()>256) return null;
    String name=info.trim().split("\\s+",2)[0].toLowerCase(Locale.ROOT);
    return switch(name)
    {
      case "c","h","cpp","c++","cxx","hpp","arduino" -> Language.C;
      case "java" -> Language.JAVA;
      case "kt","kotlin" -> Language.KOTLIN;
      case "py","python","python3" -> Language.PYTHON;
      case "js","javascript","ts","typescript" -> Language.JS;
      case "json" -> Language.JSON;
      default -> null;
    };
  }

  private static Set<String> keywords(Language lang)
  {
    return switch(lang)
    {
      case C -> C; case JAVA -> JAVA; case KOTLIN -> KOTLIN;
      case PYTHON -> PYTHON; case JS -> JS; case JSON -> JSON;
    };
  }

  private static boolean starts(String s,int p,String token) { return s.startsWith(token,p); }
  private static boolean digit(char c) { return c>='0' && c<='9'; }
  private static boolean hex(char c) { return digit(c) || c>='a'&&c<='f' || c>='A'&&c<='F'; }
  private static boolean identifier(char c) { return Character.isLetterOrDigit(c) || c=='_' || c=='$'; }
  private static int lineEnd(String s,int p)
  {
    while(p<s.length() && s.charAt(p)!='\r' && s.charAt(p)!='\n') p++;
    return p;
  }

  public static List<Token> tokens(String info,String code)
  {
    Language lang=language(info);
    if(lang==null || code==null || code.length()>MAX_CHARS) return List.of();
    List<Token> result=new ArrayList<>();
    Set<String> words=keywords(lang);
    boolean slash=lang!=Language.PYTHON && lang!=Language.JSON;
    for(int p=0;p<code.length();)
    {
      int start=p;
      char c=code.charAt(p);
      Kind type=null;
      if((slash && starts(code,p,"//")) || (lang==Language.PYTHON && c=='#'))
      { p=lineEnd(code,p); type=Kind.COMMENT; }
      else if(slash && starts(code,p,"/*"))
      {
        int depth=1; p+=2;
        while(p<code.length() && depth>0)
        {
          if(lang==Language.KOTLIN && starts(code,p,"/*")) { depth++; p+=2; }
          else if(starts(code,p,"*/")) { depth--; p+=2; }
          else p++;
        }
        type=Kind.COMMENT;
      }
      else if(c=='"' || c=='\'' && lang!=Language.JSON || c=='\u0060' && lang==Language.JS)
      {
        boolean triple=(lang==Language.PYTHON || lang==Language.KOTLIN || lang==Language.JAVA) &&
            p+2<code.length() && code.charAt(p+1)==c && code.charAt(p+2)==c;
        p+=triple?3:1;
        while(p<code.length())
        {
          char next=code.charAt(p);
          if(next=='\\' && !(triple && lang==Language.KOTLIN)) { p=Math.min(code.length(),p+2); continue; }
          if(next==c && (!triple || p+2<code.length() && code.charAt(p+1)==c && code.charAt(p+2)==c))
          { p+=triple?3:1; break; }
          if(!triple && c!='\u0060' && (next=='\r'||next=='\n')) break;
          p++;
        }
        type=Kind.STRING;
      }
      else if(digit(c) && (p==0 || !identifier(code.charAt(p-1))))
      {
        p++;
        if(c=='0' && p<code.length() && (code.charAt(p)=='x'||code.charAt(p)=='X'))
        {
          p++;
          while(p<code.length() && hex(code.charAt(p))) p++;
        }
        else
        {
          while(p<code.length() && digit(code.charAt(p))) p++;
          if(p+1<code.length() && code.charAt(p)=='.' && digit(code.charAt(p+1)))
          { p++; while(p<code.length() && digit(code.charAt(p))) p++; }
          if(p<code.length() && (code.charAt(p)=='e'||code.charAt(p)=='E'))
          {
            int q=p+1;
            if(q<code.length() && (code.charAt(q)=='+'||code.charAt(q)=='-')) q++;
            int digits=q;
            while(q<code.length() && digit(code.charAt(q))) q++;
            if(q>digits) p=q;
          }
        }
        if(p==code.length() || !identifier(code.charAt(p))) type=Kind.NUMBER;
      }
      else if(identifier(c))
      {
        p++;
        while(p<code.length() && identifier(code.charAt(p))) p++;
        if(words.contains(code.substring(start,p))) type=Kind.KEYWORD;
      }
      else p++;
      if(type!=null)
      {
        if(result.size()>=MAX_TOKENS) return List.of();
        result.add(new Token(type,start,p));
      }
    }
    return List.copyOf(result);
  }
}
