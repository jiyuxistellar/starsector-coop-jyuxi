package coop.fleet;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Simulated sender streams, not Windows game acceptance. */
class CoopD11CDMotionRegressionTest {
    @Test void staleOpposingVelocityCannotReverseAForwardSegment() {
        var motion=new CoopMotionInterpolator();
        motion.addSample(0,0,0,-10,0);
        motion.addSample(.1,1,0,10,0);
        float previous=0;
        for(int i=1;i<=100;i++) {
            var pose=motion.evaluate(i*.001);
            assertTrue(pose.x()>=previous-1e-5,"forward samples must not loop backwards");
            assertTrue(pose.x()<=1.00001); previous=pose.x();
        }
    }
    @Test void delayedDecelerationSampleDoesNotSnapBackAtArrival() {
        var motion=new CoopMotionInterpolator();
        motion.addSample(0,0,0,100,0);
        var predicted=motion.evaluateRendered(.2);
        assertEquals(20,predicted.x(),1e-4);
        motion.addSample(.2,10,0,0,0);
        assertEquals(predicted.x(),motion.evaluateRendered(.2).x(),1e-4);
        // Correction ends; a stop is not changed into permanent authoritative drift.
        assertEquals(10,motion.evaluateRendered(2).x(),.001);
    }
    @Test void simultaneousBurstAndPausedRenderingDoNotConsumeCorrection() {
        var motion=new CoopMotionInterpolator();
        motion.addSample(0,0,0,100,0); motion.evaluateRendered(.2);
        motion.addSample(.2,10,0,0,0);motion.addSample(.3,10,0,0,0);
        for(int i=0;i<100;i++)assertEquals(20,motion.evaluateRendered(.2).x(),1e-4);
        motion.clear();motion.addSample(2,500,0,0,0);
        assertEquals(500,motion.evaluateRendered(2).x());
    }
    @Test void teleportDoesNotInheritLateSampleCorrection() {
        var motion=new CoopMotionInterpolator();
        motion.addSample(0,0,0,100,0);motion.evaluateRendered(.2);
        motion.addSample(.2,10,0,0,0);
        assertEquals(CoopMotionInterpolator.AddResult.TELEPORT,motion.addSample(.3,4000,0,0,0));
        assertEquals(4000,motion.evaluateRendered(.3).x());
    }
    @Test void groupSlotIterationOrderIsNotAReadbackFailureButAutofireStillIs() {
        String a="L1|0|0\nG|LINKED|1|Yg,YQ";
        String b="L1|0|0\nG|LINKED|1|YQ,Yg";
        assertEquals(CoopShipLoadout.canonical(a),CoopShipLoadout.canonical(b));
        assertNotEquals(CoopShipLoadout.canonical(a),CoopShipLoadout.canonical(b.replace("|1|","|0|")));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={0,1,2})
    void sameForwardStreamSurvivesContinuousJitteredAndBurstDelivery(int mode) {
        var motion=new CoopMotionInterpolator();
        int next=0;float previous=0;
        for(int frame=0;frame<360;frame++) {
            double now=frame/60.0;
            while(next<=60) {
                double stamp=next*.1;
                double arrival=stamp+.08;
                if(mode==1)arrival+=next%4==0?.15:0;
                if(mode==2 && stamp>=1 && stamp<1.5)arrival=1.58;
                if(arrival>now)break;
                motion.addSample(stamp,(float)(stamp*100),0,100,0);next++;
            }
            var pose=motion.evaluateRendered(Math.max(0,now-.2));
            if(pose==null)continue;
            assertTrue(pose.x()>=previous-.001,"forward motion reversed in mode "+mode);
            assertTrue(pose.x()-previous<15,"large render hop in mode "+mode);
            previous=pose.x();
        }
    }
}
