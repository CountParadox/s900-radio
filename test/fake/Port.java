package org.s900.radio;
import java.util.*; import java.util.concurrent.*;
class Port { static volatile boolean dead; static volatile Packet call; static volatile int pw=-1; static Map<String,String> ctl=new ConcurrentHashMap<>(); static List<String> hist=Collections.synchronizedList(new ArrayList<>()); static BlockingQueue<byte[]> q=new LinkedBlockingQueue<>(); static Packet.Decoder d=new Packet.Decoder();
 static int open(String p,int baud){return 5;} static void close(int f){}
 static void emit(Packet p){ byte[] b=p.encode(); q.add(Arrays.copyOf(b,3)); q.add(Arrays.copyOfRange(b,3,b.length)); }
 static int read(int f,byte[] b,int ms){ try{ byte[] x=q.poll(ms,TimeUnit.MILLISECONDS); if(x==null)return 0; System.arraycopy(x,0,b,0,x.length); return x.length;}catch(InterruptedException e){return 0;} }
 static int write(int f,byte[] b){ if(dead) return b.length; d.add(b,b.length); Packet p; while((p=d.next())!=null){ byte[] r={0,0};
   if(p.type==0&&p.op==38) r="FW1.0\0".getBytes(); if(p.type==0&&p.op==5) r=new byte[]{0,77};
   if(p.type==0&&p.op==37){ r=new byte[140]; byte[] m="S900".getBytes(); System.arraycopy(m,0,r,0,4); int[] v={400000000,480000000}; for(int k=0;k<2;k++)for(int i=0;i<4;i++) r[128+4*k+i]=(byte)(v[k]>>8*i);}
   if(p.type==1&&p.op==6) call=p; if(p.type==1&&p.op==23) pw=p.u16(0); emit(new Packet(128,p.op,r)); if(p.op==130) emit(new Packet(2,204,new byte[]{0,(byte)192})); } return b.length; }
 static int control(String p,String v){ if(p.endsWith("dmr_int")&&!v.equals(ctl.get(p))&&ctl.containsKey(p)) emit(new Packet(2,192,new byte[]{0,(byte)(v.equals("0")?0:15)})); ctl.put(p,v); hist.add(p+"="+v); if(p.endsWith("power")&&v.equals("1")) emit(new Packet(2,204,new byte[]{0,0})); return 0; } }
