import numpy as np, wave
from scipy.signal import hilbert, firwin, fftconvolve
from PIL import Image
def load(p):
    w=wave.open(p); return np.frombuffer(w.readframes(w.getnframes()),'<i2').astype(float), w.getframerate()
def dec(p, noise=0):
    x,fs=load(p)
    if noise: x=x+np.random.default_rng(1).normal(0,noise*30000/2**.5,len(x))
    x=fftconvolve(x,firwin(255,[900,2600],fs=fs,pass_zero=False),'same')
    f=np.diff(np.unwrap(np.angle(hilbert(x))))*fs/2/np.pi
    k=np.ones(13)/13; f=np.convolve(f,k,'same'); c=np.concatenate([[0],np.cumsum(f)])
    def mean(a,b):
        a=np.clip((np.asarray(a)*fs).astype(int),0,len(f)-2); b=np.clip((np.asarray(b)*fs).astype(int),1,len(f)-1); return (c[b]-c[a])/np.maximum(1,b-a)
    # start bit: 1900 for 300 ms then 1200 for 30 ms
    t=next(t for t in np.arange(.3,1.6,.001) if abs(mean(t-.25,t-.01)-1900)<25 and abs(mean(t+.005,t+.025)-1200)<40 and mean(t+.012,t+.028)<1350)
    i=int((t-.02)*fs); t=(i+np.argmax(f[i:i+int(.045*fs)]<1550))/fs
    bits=[int(mean(t+.03*(i+1)+.008,t+.03*(i+1)+.022)<1200) for i in range(8)]
    code=sum(b<<i for i,b in enumerate(bits[:7])); assert sum(bits)%2==0,'parity'
    T=t+.3; W=320; lev=lambda f:np.clip((f-1500)/800*255,0,255)
    def row(s,ms,n=W): e=s+np.arange(n+1)*ms/1000/n; return lev(mean(e[:-1],e[1:]))
    if code in(44,60):
        im=np.zeros((256,W,3)); 
        for y in range(256):
            if code==44: L=446.446e-3; s=T+y*L+5.434e-3; o=[(1,s),(2,s+.147004),(0,s+.294008)]; ms=146.432
            else: L=428.22e-3; s=T+.009+y*L+.0015; o=[(1,s),(2,s+.13974),(0,s+.13974+.13824+.0105)]; ms=138.24
            for ch,a in o: im[y,:,ch]=row(a,ms)
    else:
        Y=np.zeros((240,W)); C=np.zeros((240,160)); 
        for y in range(240):
            s=T+y*.150; Y[y]=row(s+.012,88); C[y]=row(s+.106,44,160)
        V=np.repeat(np.repeat(C[0::2],2,0),2,1)-128; U=np.repeat(np.repeat(C[1::2],2,0),2,1)-128; Z=(Y-16)*1.164
        im=np.stack([Z+1.596*V,Z-.392*U-.813*V,Z+2.017*U],2)
    return code,np.clip(im,0,255).astype('uint8')
W=Image.new('RGB',(960,520))
for m in range(3):
    a=np.asarray(Image.open(f'in{m}.png').convert('RGB'))
    code,b=dec(f'm{m}.wav'); _,n=dec(f'm{m}.wav',.2)
    print(m,'VIS',code,'error',abs(a.astype(int)-b).mean().round(1),'with noise',abs(a.astype(int)-n).mean().round(1))
    W.paste(Image.fromarray(a),(m*320,0)); W.paste(Image.fromarray(b),(m*320,260))
W.save('cmp.png')
