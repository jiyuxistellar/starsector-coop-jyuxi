package coop.net;

import java.util.Arrays;

/** Bounded in-memory wire primitives; no java.io classes in the game sandbox. */
public final class CoopBinaryBuffer {
    private CoopBinaryBuffer() { }
    public static final class Writer implements AutoCloseable {
        private final byte[] data;
        private int pos;
        public Writer(int cap) {
            if (cap < 0 || cap > 1024 * 1024) throw new IllegalArgumentException("buffer cap");
            data = new byte[cap];
        }
        private void need(int n) { if (n < 0 || n > data.length-pos) throw new IllegalArgumentException("buffer full"); }
        public void writeByte(int v) { need(1); data[pos++] = (byte)v; }
        public void writeBoolean(boolean v) { writeByte(v ? 1 : 0); }
        public void writeShort(int v) { need(2); writeByte(v >>> 8); writeByte(v); }
        public void writeInt(int v) { need(4); writeShort(v >>> 16); writeShort(v); }
        public void writeLong(long v) { need(8); writeInt((int)(v >>> 32)); writeInt((int)v); }
        public void writeFloat(float v) { writeInt(Float.floatToIntBits(v)); }
        public void writeUTF(String v) {
            long size=0;
            for (int i=0;i<v.length();i++) { int ch=v.charAt(i);size+=ch>=1&&ch<=127 ? 1 : ch<=2047 ? 2 : 3; }
            if (size>65535) throw new IllegalArgumentException("UTF length");
            need((int)size+2);writeShort((int)size);
            for (int i=0;i<v.length();i++) {
                int ch=v.charAt(i);
                if(ch>=1&&ch<=127) writeByte(ch);
                else if(ch<=2047) { writeByte(192|(ch>>6));writeByte(128|(ch&63)); }
                else { writeByte(224|(ch>>12));writeByte(128|((ch>>6)&63));writeByte(128|(ch&63)); }
            }
        }
        public byte[] toByteArray() { return Arrays.copyOf(data,pos); }
        public void close() { }
    }
    public static final class Reader implements AutoCloseable {
        private final byte[] data; private int pos;
        public Reader(byte[] data) {
            if(data==null||data.length>1024*1024)throw new IllegalArgumentException("buffer cap");this.data=data;
        }
        private void need(int n) { if(n<0||n>data.length-pos)throw new IllegalArgumentException("truncated buffer"); }
        public int readUnsignedByte() { need(1);return data[pos++]&255; }
        public boolean readBoolean() { return readUnsignedByte()!=0; }
        public int readUnsignedShort() { need(2);return readUnsignedByte()<<8|readUnsignedByte(); }
        public int readInt() { need(4);return readUnsignedShort()<<16|readUnsignedShort(); }
        public long readLong() { need(8);return (long)readInt()<<32 | (readInt()&0xffffffffL); }
        public float readFloat() { return Float.intBitsToFloat(readInt()); }
        public int available() { return data.length-pos; }
        public String readUTF() {
            int n=readUnsignedShort();need(n);int end=pos+n;StringBuilder out=new StringBuilder(n);
            while(pos<end) {
                int a=readUnsignedByte();
                if(a<=127)out.append((char)a);
                else if((a&224)==192) { if(pos>=end)throw new IllegalArgumentException("UTF truncated");int b=readUnsignedByte();if((b&192)!=128)throw new IllegalArgumentException("UTF continuation");out.append((char)((a&31)<<6|b&63)); }
                else if((a&240)==224) { if(end-pos<2)throw new IllegalArgumentException("UTF truncated");int b=readUnsignedByte(),c=readUnsignedByte();if((b&192)!=128||(c&192)!=128)throw new IllegalArgumentException("UTF continuation");out.append((char)((a&15)<<12|(b&63)<<6|c&63)); }
                else throw new IllegalArgumentException("UTF leader");
            }
            return out.toString();
        }
        public void close() { }
    }
}
