package coop.util;

import java.io.OutputStream;
import java.util.Arrays;

/** A bounded in-memory sink for GZIP and ordered chunks. No file handles. */
public final class CoopMemoryBuffer extends OutputStream {
    private final int limit;
    private byte[] bytes=new byte[0];
    private int used;
    public CoopMemoryBuffer(int limit) {
        if(limit<=0 || limit>256*1024*1024)throw new IllegalArgumentException("invalid memory limit");
        this.limit=limit;
    }
    private void reserve(int length) {
        if(length<0 || length>limit-used)throw new IllegalArgumentException("snapshot exceeds limit");
        int size=used+length;
        if(size>bytes.length)bytes=Arrays.copyOf(bytes,Math.min(limit,Math.max(size,Math.max(512,bytes.length*2))));
    }
    @Override public void write(int value){reserve(1);bytes[used++]=(byte)value;}
    @Override public void write(byte[] value,int offset,int length) {
        java.util.Objects.checkFromIndexSize(offset,length,value.length);
        reserve(length);System.arraycopy(value,offset,bytes,used,length);used+=length;
    }
    public void writeBytes(byte[] value){write(value,0,value.length);}
    public int size(){return used;}
    public byte[] toByteArray(){return Arrays.copyOf(bytes,used);}
}
