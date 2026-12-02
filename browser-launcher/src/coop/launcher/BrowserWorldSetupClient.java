package coop.launcher;

import coop.newgame.CoopWorldSetupExchange;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;

/** One bounded request through the same TCP endpoint as gameplay (including transport relays). */
final class BrowserWorldSetupClient {
    static String fetch(String host,int port,String ticket)throws Exception{
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);String nonce=HexFormat.of().formatHex(bytes);
        try(var socket=new Socket()){
            socket.connect(new InetSocketAddress(host,port),2500);socket.setSoTimeout(4000);
            socket.getOutputStream().write((CoopWorldSetupExchange.request(ticket,nonce)+"\n").getBytes(StandardCharsets.UTF_8));
            var in=new BufferedInputStream(socket.getInputStream());var line=new ByteArrayOutputStream();int b;
            while((b=in.read())!=-1&&b!='\n'){
                if(line.size()>=CoopWorldSetupExchange.MAX_BYTES)throw new IOException("开局配置响应过长");line.write(b);
            }
            if(b!='\n')throw new IOException("房主尚未提供完整配置");
            return CoopWorldSetupExchange.verify(ticket,nonce,line.toString(StandardCharsets.UTF_8));
        }
    }
}
