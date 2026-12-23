package coop.seed;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.*;

class CoopHomeworldRandomTest {
    private static final String KEY="coop.newGameSeed";
    private String old;
    @BeforeEach void start() { old=System.getProperty(KEY);System.setProperty(KEY,"MN-317260224"); }
    @AfterEach void end() { if(old==null)System.clearProperty(KEY);else System.setProperty(KEY,old); }

    @Test void sameWorldAfterThreeIndependentGeneratingHistories() {
        var host=new Random(113);
        var a=new Random(79);
        var b=new Random(13);
        a.nextDouble();
        for(int i=0;i<912;i++)b.nextLong();
        var x=CoopHomeworldRandom.open(host,"0.12.2d",true,"player",false);
        var y=CoopHomeworldRandom.open(a,"0.12.2d",true,"player",false);
        var z=CoopHomeworldRandom.open(b,"0.12.2d",true,"player",false);
        assertNotSame(x.stream(),y.stream());
        assertNotSame(z.stream(),y.stream());
        for(int i=0;i<2048;i++) {
            int v=x.stream().nextInt();
            assertEquals(v,y.stream().nextInt());
            assertEquals(v,z.stream().nextInt());
        }
        assertSame(host,x.restore(x.stream()));
        assertEquals(new Random(113).nextLong(),host.nextLong());
        assertSame(a,y.restore(y.stream()));
        assertSame(b,z.restore(z.stream()));
    }

    @Test void differentWorldAndForeignReplacementAreNotClobbered() {
        var saved=new Random(77);
        var a=CoopHomeworldRandom.open(saved,"0.12.2d",true,"player",false);
        System.setProperty(KEY,"MN-317260225");
        var b=CoopHomeworldRandom.open(saved,"0.12.2d",true,"player",false);
        assertNotEquals(a.stream().nextLong(),b.stream().nextLong());
        assertSame(b.stream(),a.restore(b.stream()));
        assertSame(saved,a.restore(saved));
        assertNull(a.restore(null));
    }

    @Test void noOtherGeneratorIsSelected() {
        var r=new Random(17);
        assertNull(CoopHomeworldRandom.open(r,"0.12.2c",true,"player",false));
        assertNull(CoopHomeworldRandom.open(r,null,true,"player",false));
        assertNull(CoopHomeworldRandom.open(r,"0.12.2d",false,"player",false));
        assertNull(CoopHomeworldRandom.open(r,"0.12.2d",true,"hegemony",false));
        assertNull(CoopHomeworldRandom.open(r,"0.12.2d",true,"player",true));
        System.clearProperty(KEY);
        assertNull(CoopHomeworldRandom.open(r,"0.12.2d",true,"player",false));
        assertEquals(new Random(17).nextLong(),r.nextLong());
    }
}
