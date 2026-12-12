package uk.smartdev.wave;

/** Hann-windowed 1024 point transform, logarithmic bands and peak decay at ~13 Hz. */
final class Spectrum {
    static final int N=1024, BANDS=42;
    final float[] levels=new float[BANDS];
    private final float[] re=new float[N], im=new float[N], hann=new float[N];
    private final int[] bins=new int[BANDS+1];
    Spectrum(){
        for(int i=0;i<N;i++)hann[i]=(float)(.5-.5*Math.cos(i*2*Math.PI/(N-1)));
        bins[0]=1;
        for(int i=1;i<=BANDS;i++)
            bins[i]=Math.max(bins[i-1]+1,(int)Math.round(Math.pow(450,i/(double)BANDS)));
    }
    void measure(short[] pcm){
        // Pack L and R into one complex transform. Pair k and N-k so opposite phases don't disappear.
        for(int i=0;i<N;i++){
            int j=Integer.reverse(i)>>>22;
            re[j]=pcm[2*i]*hann[i]/32768f;
            im[j]=pcm[2*i+1]*hann[i]/32768f;
        }
        for(int len=2;len<=N;len*=2) {
            double step=-2*Math.PI/len;
            float cr=(float)Math.cos(step), ci=(float)Math.sin(step);
            for(int base=0;base<N;base+=len){
                float x=1,y=0;
                for(int a=base;a<base+len/2;a++){
                    int b=a+len/2;
                    float r=re[b]*x-im[b]*y,i=im[b]*x+re[b]*y;
                    re[b]=re[a]-r; im[b]=im[a]-i;
                    re[a]+=r; im[a]+=i;
                    float tmp=x*cr-y*ci;y=y*cr+x*ci;x=tmp;
                }
            }
        }
        for(int band=0;band<BANDS;band++){
            float peak=0;
            for(int i=bins[band];i<bins[band+1];i++) {
                int j=N-i;
                float power=re[i]*re[i]+im[i]*im[i]+re[j]*re[j]+im[j]*im[j];
                peak=Math.max(peak,power);
            }
            double db=10*Math.log10(peak/(N*N*.25)+1e-10);
            levels[band]=Math.max(levels[band]*.72f,Math.max(0f,Math.min(1f,(float)((db+67)/65))));
        }
    }
}
