package coop.net;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Exact original Inbound value contract, executed against actual 111 and the prepared draft. */
class CoopMissionInboundReceipt312Test {
    @Test void originalTwoArgumentConstructorValueIdentityAndWireRemainTheSame()throws Exception{
        var message=CoopMessages.missionClaimRequest("session-312",91,1000,"mission","guest-312").withSenderId("guest-312");
        var first=new CoopNetService.Inbound(message,17);
        var duplicate=new CoopNetService.Inbound(message,17);
        assertEquals(message,first.message());assertEquals(17,first.connectionGeneration());
        assertEquals(first,duplicate);assertEquals(31*message.hashCode()+Long.hashCode(17),first.hashCode());
        assertEquals("Inbound[message="+message+", connectionGeneration=17]",first.toString());
        assertNotEquals(first,new CoopNetService.Inbound(message,18));
        for(var method:List.of(CoopNetService.Inbound.class.getDeclaredMethod("equals",Object.class),
                CoopNetService.Inbound.class.getDeclaredMethod("hashCode"),CoopNetService.Inbound.class.getDeclaredMethod("toString"))){
            assertTrue(java.lang.reflect.Modifier.isPublic(method.getModifiers()));
            assertTrue(java.lang.reflect.Modifier.isFinal(method.getModifiers()),"preserve actual original record method flags");
        }
        String wire=CoopMessages.encode(message);
        try{
            var constructor=CoopNetService.Inbound.class.getConstructor(CoopMessages.Message.class,long.class,Boolean.class);
            var read=CoopNetService.Inbound.class.getMethod("connectionProvenAtRead");
            for(Boolean proof:Arrays.asList(Boolean.TRUE,Boolean.FALSE,null)){
                var receipt=(CoopNetService.Inbound)constructor.newInstance(message,17,proof);
                assertEquals(proof,read.invoke(receipt));assertEquals(first,receipt);assertEquals(receipt,first);
                assertEquals(first.hashCode(),receipt.hashCode());assertEquals(first.toString(),receipt.toString());
                assertEquals(wire,CoopMessages.encode(receipt.message()));
            }
        }catch(NoSuchMethodException original111){
            assertEquals(2,CoopNetService.Inbound.class.getRecordComponents().length,"actual baseline has original record shape");
        }
        System.out.println("INBOUND_RECORD_COMPONENTS="+CoopNetService.Inbound.class.getRecordComponents().length);
    }
}
