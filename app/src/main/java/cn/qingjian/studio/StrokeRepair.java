package cn.qingjian.studio;

import android.graphics.Bitmap;

/**
 * Preserve details between letters. Try to invert a translucent neutral
 * layer before filling opaque strokes from neighbouring photograph pixels.
 * On smooth backgrounds, multi-colour badges or ambiguous foregrounds keep
 * the four-sided background estimate.
 */
final class StrokeRepair {
    private StrokeRepair() {}

    private static int bucket(int c){
        return ((c>>12)&0xf00) | ((c>>8)&0xf0) | ((c>>4)&15);
    }
    private static int dist(int a, int b){
        int r=(a>>16&255)-(b>>16&255),g=(a>>8&255)-(b>>8&255),u=(a&255)-(b&255);
        return r*r+g*g+u*u;
    }

    // 'base' already contains the edge-interpolation fallback. A border of
    // original neighbouring pixels is read only from inside the photograph.
    static void refine(Bitmap photo, int left, int top, int w, int h, int[] base){
        int n=w*h;
        if(n<300 || n>240000 || w<15 || h<12)return;
        if(left==0||top==0||left+w>=photo.getWidth()||top+h>=photo.getHeight())return;
        int stride=w+2, count=stride*(h+2);
        int[] original=new int[count];
        photo.getPixels(original,0,stride,left-1,top-1,stride,h+2);
        int[] inner=new int[4096], rim=new int[4096];
        int edge=0,rough=0;
        for(int y=0,k=0;y<h+2;y++)for(int x=0;x<stride;x++,k++){
            int c=original[k];
            if((c>>>24)!=255)return;
            int id=bucket(c);
            if(y==0||y==h+1||x==0||x==w+1){
                rim[id]++;
                edge++;
                if((x>0&&(y==0||y==h+1)&&dist(c,original[k-1])>240)
                        ||(y>0&&(x==0||x==w+1)&&dist(c,original[k-stride])>240))rough++;
            }else inner[id]++;
        }
        if(rough*100<edge)return;
        int peak=-1;double best=.026;
        for(int i=0;i<4096;++i){
            double score=inner[i]/(double)n - 1.7*rim[i]/edge;
            if(score>best){peak=i;best=score;}
        }
        // Solid white, black and saturated badges with an opaque core
        // should continue using the opaque-stroke or background path.
        boolean solid=best>.055 && (peak==0||peak==4095
                ||(peak&0xf00)==0xf00&&(peak&15)==0
                ||(peak&0xf00)==0&&(peak&15)==15);
        if(!solid && AlphaRepair.apply(original,base,w,h))return;
        if(w<h*1.35f || rough*12<edge || peak<0)return;
        int red=0,green=0,blue=0,ink=0;
        for(int c:original)if(bucket(c)==peak){red+=c>>16&255;green+=c>>8&255;blue+=c&255;ink++;}
        int color=0xff000000|(red/ink<<16)|(green/ink<<8)|(blue/ink);
        int other=0;
        for(int x=0;x<w;x++){
            if(dist(color,original[x+1])<3800)other++;
            if(dist(color,original[count-2-x])<3800)other++;
        }
        if(other>w*.20f)return;
        int low=w,high=0,topRow=h,bottom=0,coverage=0;
        int[] sat=new int[count];
        for(int y=1;y<=h;y++){
            int sum=0;
            for(int x=1,k=y*stride+1;x<=w;x++,k++){
                int c=original[k];
                if(dist(c,color)<4300){
                    low=Math.min(low,x);high=Math.max(high,x);topRow=Math.min(topRow,y);bottom=Math.max(bottom,y);
                    sum++;coverage++;
                }
                sat[k]=sat[k-stride]+sum;
            }
        }
        if(high-low<w*.59f||bottom-topRow<h*.39f||coverage<n*.05f||coverage>n*.52f)return;
        int radius=Math.max(2,Math.min(10,Math.round(h*.105f)));
        boolean[] hidden=new boolean[count];
        int covered=0;
        for(int y=1;y<=h;++y){
            int a=Math.max(0,y-radius-1)*stride,b=Math.min(h,y+radius)*stride;
            for(int x=1,k=y*stride+1;x<=w;++x,++k){
                int i=Math.max(0,x-radius-1),j=Math.min(w,x+radius);
                if(sat[b+j]-sat[b+i]-sat[a+j]+sat[a+i]>0){hidden[k]=true;covered++;}
            }
        }
        if(covered>n*.91f)return;

        // Opposing rays favour the closest pair that agrees in colour.
        // This continues nearby edges and leaves clean islands untouched.
        int[] steps={1,stride,stride-1,stride+1};
        for(int y=1,j=0;y<=h;y++)for(int x=1,k=y*stride+1;x<=w;x++,k++,j++){
            if(!hidden[k]){base[j]=original[k];continue;}
            float r=0,g=0,b=0,total=0;
            for(int s:steps){
                int u=k-s,v=k+s;
                while(hidden[u])u-=s;
                while(hidden[v])v+=s;
                float l=(k-u)/(float)s,t=(v-k)/(float)s;
                int c=original[u],d=original[v];
                float weight=(s==1||s==stride?1f:.50f)/(l*t*(1f+dist(c,d)/3900f));
                float ca=weight*t/(l+t),cb=weight-ca;
                r+=ca*(c>>16&255)+cb*(d>>16&255);g+=ca*(c>>8&255)+cb*(d>>8&255);
                b+=ca*(c&255)+cb*(d&255);total+=weight;
            }
            base[j]=0xff000000 | Math.round(r/total)<<16 | Math.round(g/total)<<8 | Math.round(b/total);
        }
    }
}
