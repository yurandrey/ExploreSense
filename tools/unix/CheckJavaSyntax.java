import com.sun.source.util.JavacTask;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/** Parse Java source without Android dependencies; deliberately no type attribution. */
public class CheckJavaSyntax
{
  public static void main(String[] args) throws Exception
  {
    JavaCompiler compiler=ToolProvider.getSystemJavaCompiler();
    if(compiler==null) throw new IllegalStateException("JDK required");
    var diagnostics=new DiagnosticCollector<JavaFileObject>();
    try(var files=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8))
    {
      JavacTask task=(JavacTask)compiler.getTask(null,files,diagnostics,
          List.of("-proc:none","--source","21"),null,
          files.getJavaFileObjectsFromStrings(Arrays.asList(args)));
      int parsed=0;
      for(var unit:task.parse()) parsed++;
      boolean failed=false;
      for(var diagnostic:diagnostics.getDiagnostics())
      {
        if(diagnostic.getKind()!=Diagnostic.Kind.ERROR) continue;
        System.err.println(diagnostic);
        failed=true;
      }
      if(failed) System.exit(1);
      if(parsed!=args.length) throw new IllegalStateException("Incomplete parse");
      System.out.println("Java syntax audit: "+parsed+" source files parsed (no Android type checking)");
    }
  }
}
