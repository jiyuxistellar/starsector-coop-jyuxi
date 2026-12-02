package coop.compat;

import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Execute the supplied localization helpers in isolation, without launching the renderer. */
class CoopD11CKGameBaselineTest {
    URLClassLoader loader;
    @BeforeEach void loadBaseline()throws Exception{
        try(var paths=Files.list(Path.of("offline-deps/starsector-core"))){
            var urls=paths.filter(p->p.toString().endsWith(".jar")).map(p->{try{return p.toUri().toURL();}catch(Exception e){throw new IllegalStateException(e);}}).toArray(URL[]::new);
            loader=new URLClassLoader(urls,ClassLoader.getPlatformClassLoader());
        }
    }
    @AfterEach void closeBaseline()throws Exception{loader.close();}
    @Test void commonResourceReaderLinksToTheNewEngineResourceContext()throws Exception{
        var reader=Class.forName("com.fs.util.C",false,loader);
        var context=Class.forName("org.fossic.starsector.optimization.ResourceReadContext",false,loader);
        assertSame(context,reader.getDeclaredField("$fossic$resourceReadContext").getType());
        assertNotNull(context.getMethod("reportMissing",String.class,String.class,boolean.class));
    }
    @Test void resourceSelectorRetainsThreadIsolation()throws Exception{
        var type=Class.forName("org.fossic.starsector.optimization.ResourceReadContext",true,loader);
        var state=type.getConstructor().newInstance();var select=type.getMethod("select",String.class);var selector=type.getMethod("selector");
        select.invoke(state,"main-thread-mod");assertEquals("main-thread-mod",selector.invoke(state));
        var value=new AtomicReference<Object>();var failure=new AtomicReference<Throwable>();
        Thread thread=new Thread(()->{try{select.invoke(state,"worker-mod");value.set(selector.invoke(state));}catch(Throwable e){failure.set(e);}},"baseline-resource-test");
        thread.start();thread.join(2000);assertFalse(thread.isAlive());assertNull(failure.get());
        assertEquals("worker-mod",value.get());assertEquals("main-thread-mod",selector.invoke(state));
    }
    @Test void newChineseHighlightHelperLoadsAndClassifiesChineseCharacters()throws Exception{
        var type=Class.forName("org.fossic.starsector.dynfont.CjkHighlightMatcher",true,loader);
        var classify=type.getDeclaredMethod("isCjk",int.class);classify.setAccessible(true);
        assertEquals(true,classify.invoke(null,(int)'中'));assertEquals(false,classify.invoke(null,(int)'A'));
    }
}
