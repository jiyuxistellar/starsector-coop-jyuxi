package coop.time;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Compiles native API fixtures while the game JRE executes the production classes and tests. */
public final class CoopNativeFixtureCompiler297 {
    private CoopNativeFixtureCompiler297(){}
    public static void compile(Path output,String classpath,Path... sources) throws Exception {
        var options=new ArrayList<>(List.of("-source","17","-target","17","-encoding","UTF-8","-classpath",classpath,"-d",output.toString()));
        var compiler=javax.tools.ToolProvider.getSystemJavaCompiler();
        if(compiler!=null){
            var diagnostics=new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
            try(var files=compiler.getStandardFileManager(diagnostics,null,null)){
                assertTrue(compiler.getTask(null,files,diagnostics,options,null,
                        files.getJavaFileObjects(Arrays.stream(sources).map(Path::toFile).toArray(java.io.File[]::new))).call(),diagnostics.getDiagnostics().toString());
            }
            return;
        }
        String configured=System.getProperty("coop.test.compilerJava","");
        assertFalse(configured.isBlank(),"Native fixture shell compilation on the game JRE requires explicit -Dcoop.test.compilerJava=<absolute JDK java>; tests are not skipped");
        Path java=Path.of(configured);assertTrue(java.isAbsolute()&&Files.isRegularFile(java)&&Files.isExecutable(java),"Invalid explicit native fixture compiler: "+java);
        var command=new ArrayList<>(List.of(java.toString(),"-m","jdk.compiler/com.sun.tools.javac.Main"));
        command.addAll(options);for(Path source:sources)command.add(source.toString());
        Path log=output.resolve("fixture-compiler.log");
        Process process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try{
            assertTrue(process.waitFor(45,TimeUnit.SECONDS),"Native fixture compiler timed out: "+command);
            assertEquals(0,process.exitValue(),"Native fixture compiler failed: "+command+"\n"+Files.readString(log));
        }finally{if(process.isAlive())process.destroyForcibly();}
    }
}
