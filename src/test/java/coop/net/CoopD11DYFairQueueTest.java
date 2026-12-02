package coop.net;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DYFairQueueTest {
 static String packet(String sender,int n){return CoopMessages.datagram("session",sender,CoopMessages.Type.COMBAT_INPUT,n,1000,0,"I");}
 @Test void floodIsBoundedAndOtherPlayersDrainFairly(){var q=new CoopFairDatagramQueue();for(int n=0;n<10000;n++)q.add(packet("slow",n));q.add(packet("A",1));q.add(packet("B",1));assertTrue(q.size()<=514);assertTrue(q.overflows()>0);var found=new java.util.HashSet<String>();for(int n=0;n<3;n++)found.add(CoopMessages.parseDatagramHeader(q.poll()).senderId());assertEquals(java.util.Set.of("slow","A","B"),found);}
 @Test void concurrentFloodNeverExceedsPerSenderBounds()throws Exception{var q=new CoopFairDatagramQueue();var threads=new java.util.ArrayList<Thread>();for(int i=0;i<4;i++){String player="p"+i;var t=new Thread(()->{for(int n=0;n<5000;n++)q.add(packet(player,n));});threads.add(t);t.start();}for(var t:threads)t.join();assertTrue(q.size()<=2048);assertTrue(q.overflows()>0);q.clear();assertEquals(0,q.size());assertNull(q.poll());}
}
