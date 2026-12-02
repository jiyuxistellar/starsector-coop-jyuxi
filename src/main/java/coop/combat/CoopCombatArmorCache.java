package coop.combat;

import java.util.Base64;

/** One latest decoded grid per replica ship; never shared across battles or entities. */
final class CoopCombatArmorCache {
    private int width=-1, height=-1;
    private String encoded;
    private float[] values;

    float[] decode(int width, int height, String encoded) {
        if (width==this.width && height==this.height && encoded.equals(this.encoded)) return values;
        if(width<0 || height<0 || width>64 || height>64) throw new IllegalArgumentException("armor dimensions");
        byte[] bytes=Base64.getDecoder().decode(encoded);
        if(bytes.length!=width*height*4) throw new IllegalArgumentException("armor payload size");
        float[] next=new float[width*height];
        for(int n=0,i=0;n<next.length;n++,i+=4) {
            next[n]=Float.intBitsToFloat((bytes[i]&255)<<24 | (bytes[i+1]&255)<<16
                    | (bytes[i+2]&255)<<8 | (bytes[i+3]&255));
            if(!Float.isFinite(next[n]) || next[n]<0) throw new IllegalArgumentException("armor value");
        }
        this.width=width;this.height=height;this.encoded=encoded;this.values=next;
        return next;
    }
}
