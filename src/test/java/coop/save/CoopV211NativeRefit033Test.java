package coop.save;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

// V2-11 H archived guest only. No XStream deserialization, engine or campaign mutation.
class CoopV211NativeRefit033Test {
    static CoopGuestSnapshot archive(){
        var s=new CoopGuestSnapshot();
        s.setFormatVersion(1);
        s.setCapturedAtMillis(1797496306478L);
        s.setSessionId("5a07a130-5ae3-45d2-aece-0e687bf0bab6");
        s.setPlayerId("4669022f-ba72-43c5-a24f-d0b3ab0ca185");
        s.setPlayerName("Ash");
        s.setCampaignId("a686ee86-3b29-46e2-9b8f-1e4d5e1c5c5e");
        s.setSeedString("MN-930131206001");
        s.setLocationId("pelephanar");
        s.setFactionId("player");
        s.setCredits(83560.0);
        s.setFleetImage("H4sIAAAAAAAA/+1aW28cR3r9KwIRYF9U3rpfBOjBa2sTJxa8sXZhBKZB1JXTUc/0pLtHMlej/57z9cyQMxaVRFgbsAMTIFld" +
                "9zrnu1b3u6s4TXX+YlXz6+3QbearZ++uchzHu6tnV/zq6VU+a7nSRgRTq2PVlsa0S4X5WgqzrshYnUipOIwZ3m7qSN2tDVzK" +
                "xlJ0kmmVDYtSN1Z4UjHxHIU36D7WXLvtPNHSb/HwmvXDMD/LMeVShWXCBce0TJx5VRxWNN6r4EKQ+RnHMu+ur2prNc/XmOH6" +
                "cCAUr6+++Obly2++/Oqv/3F99fT6qitL5SevcBg81/UyfNptt31Xp6V2G+/6IR7mPVT08a6Oy/P/5fDLmP+a7zBA2Pcor+K0" +
                "Wka3VENzXjLjdWaqhMhCypxVl7UoTeQU4zJ6muNclyGf/+UvX3/14stj7ZBff77s9LA7YR/qX8Rx80j1t3Udu023uV1acOz3" +
                "4OZT0RK/OB/iko+2q/0vzEWomnPbLDOmJqakNixYG5myqRaTZfVW/xq5kL84F/KSi1WNb+5u1jGvOhiAu5+dlktWtKnB28xs" +
                "FpIpVRJLQUZmRBTZqiSccJ/EyuOk/MycqF+cE3XJybrOsf/ZrZX0F1yUpEwphrOWYmUqt8qSa5w5gV1BO4QW7VO4kP5RMs6r" +
                "H2HjPbmSN93UDZurZ/rpod/fNtvYFQCN1t0H5W/GQp7q+x+eXr2p42GkRCs8YKUG+MJhM8e8OCfUNxTR6eVQUPH9VSylo+fY" +
                "36Q6zhD7W8hEHNfDWMvbGrfDZqKK3Y9d38Xx7oas1c0cN68vqufVuJtmrI/K1MdpvinDsDyVWroMyAoGjbd1xgI3GZOjqf64" +
                "jRu032Cvt8PNaugLjWj97sc8dP2xWLppHru0m4cRNauI8wLNm2mXpjssuaYha+wC03d//2nDWLtNG8Zcy2rX04xTbHW+GwDV" +
                "2JVKXXYbUJr6etNt/hMSjVUAZbcpO1q2TgdoSRj/bTO87Wu5rQQqsOn7On63IPQybnaE6w7HegaE+4mO93YY1zhTfZXj5hBN" +
                "HFpAwrCtRPznOQ+7zSFsKDXNh7W2JALDbnoJ3lb93Zf3DdPcYRzY/x523FqhBHeS4+eh7c99vMVC87hb1tmCEeL2yPYy+XA7" +
                "1mlZMg2b3XQMkkptgKSW42Nf39QeZYHyEjpNx4fpddf3R1GCdN4HWT9uqYPimpadVt12ka60azjzQEJxKEmKx+oIUdsR9nno" +
                "h2k6FjdlYTiPHYlgGeMa/7DZdd9tiPk6rhfCVsCs4P9rkELc1zHvsA+UdgXb2+LQy0NPrZuadn2kiO5HOsoq1nmg2aZV3WJG" +
                "mudN3SzMgbF416A2iwScZJ90ZEyxr9NMAj+Pw3aYbiawt8yfxgpnsQjmel3H+8JDD0jsdhg2ZxXkY6BfEFhCurtdQT1PpfXt" +
                "fenUYx3H12ERcpKZRbsOJ1ye8bg8bXeQrdPDFNMwP6w4rcBsOZ4LlcupDsNvyjhs6s3bg97D0GKny8MPBxtyO5CkfH999e2L" +
                "V9/87dsvXrxaDFge69ulcPzzA9hXhn9GovBB5/sA56yz9o/3fcwBnw2T+vFhZz7ivPdHFrmIgM/6B4n+p3N/e2+I38EckJAc" +
                "pD1kw6uqTTptpAmmtOqr9QUeGzmEaFUp5aVXLtoYQim8Js+z8DzE1HwjJrdxXhEFTWOaVuANc1BMV15ZjLkyXYyvWucaVFx0" +
                "U/IsJZKUoBPTtirms9Ysl6y5arFkTrN6lSGLWjGrc2A6wXuljFEZIUbJTsDtJrKp2fLorGMyIiTXeILHxLw1Y8elOFsUzWa8" +
                "LKWohlXgn3XQgXlMB8vDnYKTzFy3ZbagEi+Chdg0FjWFxSw0MxpoNOV5jJqUOmRuQhXMeeomC0cA2gSLRqWopEmhKZrNhcqV" +
                "U9i4N1jUWpSMwiibrHPC+0ry3FooileLoxV0KwKzKeWYMt4ok60zaZktFqe1x458Ra7nFeBNCDsCIg4jY9JKkUlz2LQWEsMr" +
                "/mhsmYWqLOMiluRtSCoTIFz46HRG0BzwR1ftsTckkrzmaLjMVSaCN0ivU1aFmdjAgvWIcCrAC6aF4DTkIdLeZEupRo9oRSAa" +
                "0jaD0wbGvINE+YYUNdNJrYc8IV1iMQgPQJyheMmzghAeZ/FcOzId2XgXjQss6QJ4Y5LMe2S1EAJZtNG6cGLBNIqFNM4nK+2t" +
                "SRYr4s8gU80cgKZGBjHqEjP2yirq0E1zIKgEEQsh4aFaTnuTxqZEglRJOLSHRCKVNoznFnXTMrcllS5WZCybEOV62hEgg7Jw" +
                "JquuhuTcVYI3JWtzLIFFRXsTGTwBLda4QD9IkpNLzGAzlC0G5iRFeRKS7jMw1rw5IxBber8IOXi3Fcl9xC7RzQK3YhM2mEsS" +
                "vnizwKtSq7ZVwyDGmK2KyGKxilVjSbdLSprghQZHwbHxZCuFlhgQPFTDI2jk3AkpY1mOEHMB1kyYnIFbQQyZFDht0RqkvgUa" +
                "QIJUnOA8CgYBQDeoOThNjUklixGuFRBJ6uwQKAdRmSge1Dv8SRaz1SJM1RCdoGg256A+AVqvI11oEHiwPdB6XjgXDYxG6paz" +
                "MrYAMoUVAK+3LAgjWYVwGWVhIhqZSm5aDQHaImsksiIEKYnMquIJmhCxFVIZ2D8hjAYgRRMLBRpr6OA4rncpW68tdStZhgTW" +
                "eSlQGWM9CODYQ8RP06FYR7iJELKMUIMIecDeMFGwSSNyD1EICUYDARKi1z5AZaCFwK1goojMiVkZpAglRCXIIhlKnooxTDZO" +
                "9o04DRCCJGx0JUgeOUUhsBMOGu6ZqRFar2CWgiC7qX0swgehzKIySI6xMJJm4AkWQoYaeMVKLsHypE1wBIhPqZCcgh0HeYvo" +
                "BqRgLTE0O/AOGUA3zC3RFXk4V8DNk/QW2F5bAY5xVsjF1NhiYchDYc4iU9dIz7FoSxjV4B8SRX2LhMAdiAI7FITExg2Wh6XL" +
                "LAvloKJK8pYXBfQt59aYgBshTqH/gRtWoFoBzkPm5QjcJ5AAGQLGsCGZwzZ5aVlzUXMJtYf2kyA1p7iLMFfVopuDwU+kjwJ+" +
                "QAVdJSw1GQfon6cECiSjG1ZhIUNlLGDUucCBWE/SGyVGwH1IBZulmxMMvlODMcd1BaPK6cWSa84lLCCwBKek+tEZnKjA2xZY" +
                "UFGpW0X22EgXVIa90VGCLG3JFxoupHLOBzIOvjQPN9tYTZxOamDaFE4k4dPh0EVyhkw0GgIckmEuCqiXSjAfFjk6fCG0N4VU" +
                "Fp+VILCcZ3jnWmEtlYW8abALNeBQWqfjogtwZtmHZllJZFQp44eMgeJgUmokR5VuEpHD6kaSU5tohBskhIuEtNQmoRTAX5w4" +
                "vDDcsxeseogaRAUOGJLKYKZKSIKnJuwhhEPk1y3Ru4cBOARoDUkCheioNMkQDUNrXabsDbHO9sbA1x4SxyWfubpPGvFwSLip" +
                "qhsnulD9l7vbrpJs3yL9WLKcP794+fnXLyiMjUuPL7v494eUQlDEvl5CqXdnGUo3U2yFyDaWu7Ocg1NxnMfY0Uy3Y9yuujz9" +
                "8VT3UKKcEmUkmlx+tl2CWcTpNOh4NkoGkbXSIluQ/3VXd3PdxM18ntQg/OzX0zpujvCIQzw4x9tj+rSkOah7/5BJfSxOdPAO" +
                "0cIgu1RgskFX5Y0sjueJQxKUbqkqCpZkFkVQLCFgkQysSxXNtLM4MUgV0J4RenABoYBIQwY5Xd9B7aSCzSYW4YVSM5Z8P2wH" +
                "/CqUKSYojUFyB5PIY7CLSQvkHR1r8Dbo1iokkZy3T9gSZIkvdjR6GqYiglNPjgVWGZNxBIAtwTUVbtUhsotw4VDeFsghowFC" +
                "WFAycAhwQgKNpHMWpssZx2Ij/5OChm/E3poPDr8cxplE08FpRw9n8eBCgRScAk7osJEk1eKmEkI4B69TKy1qK3QuqwC/Dcsi" +
                "vIC/FYv4g6T1QKL7E9Fex3Keqp8E4Psf3j+kr+8O2rG8TdjOsSPx/6d7+c9jnFaLgGKBQ2E7dgMpwEHLxtoWoaVJ9l+9evXk" +
                "FdK5J991c17tsQ25PySKSHjKnn/mkMbvJd+bfR7W2xu6rdjv9+tumvo6xvx6enp2rfL0/iplt+nm/f67V08498+3Zcn/ni6P" +
                "9jnUokeHw6O7bNXPj2np4dFcdpbPz3LUQ5W6HCDOexw3IK/xkw/N19d7jl9xXO2hRVEttR53+dBiLsf4hxZ3atlDHwmnP8U+" +
                "bnIt+6sH3QRvQDpe0nUk/NPYigtb/xxv49ht/jA9+RIp/pooU3sky2/qeKIr7AXft7jr57ub27ErIOzyvukIjH6+5OMnqC+A" +
                "lJeP6rwrf364HLg9Yf5m1+e42fPnJd7e1nFJ1J+K52kcYpneDmNZavYnOE/4yUvMP84Gv6RA/BT3V/PYva4fop4vUf9EvPOC" +
                "97/vat08GdqTf91tuxkgA3C9z8vdDPT3hDkQdwcVWe4oAfm5XvzkvvCIvz0Cd9KE8yd9xDif2MFadF/3wM8FB+DnLRY+qZE4" +
                "jT6upD6K9CUdH9ET+z/I/Be7aR7WH2Jf/yHs671lmp78qfbDW4Ld7AHp6kHOF8zbGG+7vp5dr/4M2P/ECJ03HoEvO+h6PoH/" +
                "QZU4TfGhDVJHBD/kQnzUBrlHzNE9Af0w1SevdlsKOT7gwfJ/hAfLFx5eLleZXeyJBbunK9ATBwsLj3JAPoIqI1CnlyP13h5f" +
                "4PmBAT8ak0cF9zERPeHwNXFwcf73dHPa93X+WCgkkSym3ISD0/aNJ5+brLwijvfOK45UxafK6e0PUgu6CEBYLzxGyUiJbj4L" +
                "hZKsllsE9h7pFsJojwBBIcVLyLtCKDXZJUsJ3CPJQOYRY6BrqYrYXSD7qQLZouDouby35xUH9Eg6o87oJpA1xIjooyippUZ8" +
                "EhLlisKIkClx1ZaCchct5Tz0riggGcjR+ayWcGN50/Uq9m/i4S1BivD2dTqIxv/+5uvwZm15mzZd47S/6U8BfrPvzf8fvGT+" +
                "7b6T/YGu57vjG9aAjFlx7ZmqjT5bQDYQOd2Ph4QERlanSzq+Ns197Na/f3/z+/c3vx478vv3N79G0/j79ze/Glv/q/z+BiHk" +
                "2B0/cFiAW8rv3/835PuCc2cqAAA=");
        s.setWalletImage("");
        s.setArtifactProof("");
        s.setCargo(List.of(
                new CoopGuestSnapshot.CargoStack("RESOURCES","supplies",92.0),
                new CoopGuestSnapshot.CargoStack("RESOURCES","fuel",48.0),
                new CoopGuestSnapshot.CargoStack("RESOURCES","metals",28.0),
                new CoopGuestSnapshot.CargoStack("RESOURCES","crew",350.0),
                new CoopGuestSnapshot.CargoStack("RESOURCES","heavy_machinery",24.0)));
        s.setShips(List.of(
                new CoopGuestSnapshot.Ship("5b58","hammerhead","","ISS Star Witch","Ash",0.7f,1.0f,"comp_hull","",""),
                new CoopGuestSnapshot.Ship("5b5a","drover","","ISS Gagarin's Dream","Hygiea Diaz",0.7f,1.0f,"faulty_grid","",""),
                new CoopGuestSnapshot.Ship("5b5c","centurion","","ISS Queen of Jupiter","",0.7f,1.0f,"comp_armor","",""),
                new CoopGuestSnapshot.Ship("5b5e","lasher","","ISS Stars Below","",0.7f,1.0f,"fragile_subsystems","",""),
                new CoopGuestSnapshot.Ship("5b60","dram","","ISS Mercurial","",0.7f,1.0f,"fragile_subsystems","","")));
        s.setOfficers(List.of(
                new CoopGuestSnapshot.Officer("Hygiea Diaz","steady",1,"helmsmanship:1.0")));
        return s;
    }
    @Test void archivedNativeRefitsExplainMissingStreamIds() throws Exception {
        var original=archive();
        assertEquals(5,original.getShips().size());
        var s=CoopGuestSnapshot.decodeBody(original.encodeBody());
        var view=new HashMap<String,Object>();
        view.put(CoopGuestSnapshotStore.PERSISTENT_KEY,s);
        var ctx=new CoopGuestSnapshotRecoveryExecutor.Context(s.getPlayerId(),s.getCampaignId(),s.getSeedString(),s.getCapturedAtMillis()+1);
        var plan=CoopGuestSnapshotRecoveryExecutor.prepare(view,ctx);
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.READY,plan.status(),plan.detail());
        s.getShips().get(0).setHullId("another");
        assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.INVALID_PAYLOAD,CoopGuestSnapshotRecoveryExecutor.prepare(view,ctx).status());
    }
}
