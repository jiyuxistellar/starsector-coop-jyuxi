package coop.newgame;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Compares the sandbox-compatible implementation with the JDK cryptographic provider.
 * The reference Mac is test-side only and never enters the production script classloader. */
class CoopWorldSetupHmac302Test {
    @ParameterizedTest @ValueSource(strings={
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"})
    void preparationProofsExactlyMatchTheJdkHmacSha256Provider(String ticket) throws Exception {
        String nonce="112233445566778899aabbccddeeff00112233445566778899aabbccddeeff00";
        String payload=new JSONObject().put("seed","MN-302").put("sectorSize","normal")
                .put("starAge","mixed").put("campaignId","fixture302-hmac")
                .put("nexWorldgen","").put("coreVersion","0.2.102")
                .put("hint","世界准备好了。\n包含转义\\与引号\"").toString();
        String requestText="request\n"+nonce;
        var generatedRequest=new JSONObject(CoopWorldSetupExchange.request(ticket,nonce));
        assertEquals(reference(ticket,requestText),generatedRequest.getString("proof"));

        // The host accepts an independently constructed, JDK-signed request.
        var referenceRequest=new JSONObject().put("coopWorldSetup",1).put("nonce",nonce)
                .put("proof",reference(ticket,requestText));
        var host=new CoopWorldSetupExchange(ticket,payload);
        String response=host.respond(referenceRequest.toString());
        assertNotNull(response);
        var generatedResponse=new JSONObject(response);
        assertEquals(payload,generatedResponse.getString("payload"));
        assertEquals(reference(ticket,"response\n"+nonce+"\n"+payload),generatedResponse.getString("proof"));

        // The guest also accepts an independently constructed, JDK-signed reply.
        var referenceResponse=new JSONObject().put("coopWorldSetup",1).put("nonce",nonce)
                .put("payload",payload).put("proof",reference(ticket,"response\n"+nonce+"\n"+payload));
        assertEquals(payload,CoopWorldSetupExchange.verify(ticket,nonce,referenceResponse.toString()));
    }

    private static String reference(String ticket,String text) throws Exception {
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(HexFormat.of().parseHex(ticket),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }
}
