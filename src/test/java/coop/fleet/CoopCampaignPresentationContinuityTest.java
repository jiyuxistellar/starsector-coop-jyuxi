package coop.fleet;

import com.fs.graphics.util.Fader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class CoopCampaignPresentationContinuityTest {
    public static class WindowsLinuxIndicator {
        final Fader circle=new Fader(0,1,1);
        public Fader Ó00000(){return circle;}
    }
    public static class MacIndicator {
        final Fader circle=new Fader(0,1,1);
        public Fader Object(){return circle;}
    }

    @Test
    void resolvesBothRealRc8PlatformAccessorAliasesWithoutNativeReturnTypeLinkage() throws Throwable {
        var winLinux=new WindowsLinuxIndicator();var mac=new MacIndicator();
        assertSame(winLinux.circle,CoopPlayerPresenceVisuals.circleFaderMethod(winLinux.getClass()).invoke(winLinux));
        assertSame(mac.circle,CoopPlayerPresenceVisuals.circleFaderMethod(mac.getClass()).invoke(mac));
        assertThrows(NoSuchMethodException.class,()->CoopPlayerPresenceVisuals.circleFaderMethod(String.class));
    }
    @Test
    void lateCorrectionAboveOldTwoHundredUnitCutKeepsPositionAndVelocityContinuous() {
        CoopMotionInterpolator motion = new CoopMotionInterpolator();
        motion.addSample(0, 0, 0, 0, 0);
        CoopMotionInterpolator.Pose before = motion.evaluateRendered(.8, .016);
        motion.addSample(1, 600, 0, 0, 0);
        CoopMotionInterpolator.Pose sameFrame = motion.evaluateRendered(.8, 0);
        assertEquals(before.x(), sameFrame.x(), .001);
        assertEquals(before.velocityX(), sameFrame.velocityX(), .001);
        CoopMotionInterpolator.Pose accelerated = motion.evaluateRendered(.816, .016);
        assertTrue(accelerated.x() > before.x());
        assertTrue(accelerated.x() < 5, "first correction frame accelerates gradually");
        for (int i=1; i<=180; i++) motion.evaluateRendered(.816+i/60d, 1/60d);
        assertEquals(600, motion.evaluateRendered(4, 1/60d).x(), .01);
    }

    @ParameterizedTest
    @ValueSource(ints={2,3,4})
    void senderClockReseatAfterOutageStaysContinuousForEveryRemotePlayer(int players) {
        for (int peer=1; peer<players; peer++) {
            CoopMotionInterpolator motion = new CoopMotionInterpolator();
            CoopMotionTimeline timeline = new CoopMotionTimeline();
            motion.addSample(0, peer*100, 0, 0, 0);
            timeline.noteSample(0);
            double cursor=timeline.advance(0);
            CoopMotionInterpolator.Pose before=motion.evaluateRendered(cursor,0);
            for(int frame=0;frame<100;frame++) {
                cursor=timeline.advance(1/60d);
                before=motion.evaluateRendered(cursor,1/60d);
            }
            motion.addSample(3, peer*100+800, 0, 0, 0);
            timeline.noteSample(3);
            cursor=timeline.advance(1/60d);
            CoopMotionInterpolator.Pose resumed=motion.evaluateRendered(cursor,1/60d);
            assertEquals(before.x(),resumed.x(),.001,"clock reseat does not teleport peer "+peer);
            assertEquals(0,resumed.velocityX(),.001,"resume starts at the displayed velocity");
            double prior=resumed.x();
            for(int frame=0;frame<240;frame++) {
                cursor=timeline.advance(1/60d);
                var current=motion.evaluateRendered(cursor,1/60d);
                assertTrue(current.x()+.001>=prior,"no reverse compensation hop");
                assertTrue(current.x()-prior<32,"correction distributed across frames");
                prior=current.x();
            }
            assertEquals(peer*100+800,prior,.01);
        }
    }

    @Test
    void pauseDoesNotAdvanceCorrectionAndRealTeleportOrLocationResetStillCuts() {
        CoopMotionInterpolator motion=new CoopMotionInterpolator();
        motion.addSample(0,0,0,0,0);
        motion.evaluateRendered(.5,0);
        motion.addSample(1,400,0,0,0);
        var paused=motion.evaluateRendered(.5,0);
        for(int i=0;i<60;i++) assertEquals(paused,motion.evaluateRendered(.5,0));
        assertEquals(CoopMotionInterpolator.AddResult.TELEPORT,
                motion.addSample(2,5000,0,0,0));
        assertEquals(5000,motion.evaluateRendered(2,1/60d).x());
        motion.clear();
        motion.addSample(0,-8000,0,0,0);
        assertEquals(-8000,motion.evaluateRendered(0,1/60d).x());
    }

    @Test
    void invalidFrameDurationHoldsCorrectionWithoutContaminatingFollowingFrames() {
        CoopMotionInterpolator motion=new CoopMotionInterpolator();
        motion.addSample(0,0,0,0,0);
        motion.evaluateRendered(.5,0);
        motion.addSample(1,400,0,0,0);
        var before=motion.evaluateRendered(.5,0);
        for(double dt:new double[]{Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,-1}) {
            assertEquals(before,motion.evaluateRendered(.5,dt));
        }
        var next=motion.evaluateRendered(.516,.016);
        assertTrue(Float.isFinite(next.x())&&Float.isFinite(next.velocityX()));
        assertTrue(next.x()>before.x()&&next.x()<5);
    }

    @Test
    void nativePlayerCircleKeepsSteadyBrightnessWhileSelectionPulseDoesNotBounce() {
        Fader circle=new Fader(.1f,.25f,.25f);
        Fader flash=new Fader(0,.25f,.5f);
        for(int frame=0;frame<240;frame++) {
            // The native indicator's selection path requests this bounce-down animation.
            circle.fadeOut();
            flash.setBounceDown(true);
            flash.fadeIn();
            CoopPlayerPresenceVisuals.stabilize(circle,flash);
            circle.advance(1/60f);
            flash.advance(1/60f);
            assertEquals(1,circle.getBrightness(),0);
            assertEquals(0,flash.getBrightness(),0);
        }
    }

    @Test
    void engagementVisualPulseStopsAcrossRefreshAndPauseWithoutTouchingAnotherFleet() {
        Fader playerPulse=new Fader(0,.1f,.1f,true,true);
        Fader otherPulse=new Fader(0,.1f,.1f,true,true);
        otherPulse.fadeIn();
        float otherMin=1,otherMax=0;
        for(int frame=0;frame<240;frame++) {
            if(frame%15==0) {
                // The native setNoEngaging path re-arms this independent cosmetic fader.
                playerPulse.setBounce(true,true);
                playerPulse.fadeIn();
            }
            CoopPlayerPresenceVisuals.stabilizeEngagementPulse(playerPulse);
            float dt=frame>=90&&frame<120 ? 0 : 1/60f;
            playerPulse.advance(dt);
            otherPulse.advance(dt);
            assertEquals(1,.75f+.25f*(1-playerPulse.getBrightness()),0,
                    "native rendered circle multiplier remains constant");
            otherMin=Math.min(otherMin,otherPulse.getBrightness());
            otherMax=Math.max(otherMax,otherPulse.getBrightness());
        }
        assertTrue(otherMax-otherMin>.9f,"another fleet retains its native pulse");
    }
}
