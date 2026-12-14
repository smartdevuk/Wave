package uk.smartdev.wave;

import java.nio.ByteBuffer;

/** Fast path for Android's Annex B AVC samples during seek preroll only. */
final class AvcSeek {
    private AvcSeek() {}

    static boolean disposable(ByteBuffer in,int size){
        // Only a single, non-reference, non-IDR slice (nal_ref_idc = 0,
        // type = 1). Preserve parameter sets, references, multi-unit
        // samples and anything we can't identify. Bound the scan cost.
        if(size<7||size>65536||size>in.limit()||in.get(0)!=0||in.get(1)!=0||
                in.get(2)!=0||in.get(3)!=1||in.get(4)!=1)return false;
        for(int i=7;i<size;i++){
            if(in.get(i)==1&&in.get(i-1)==0&&in.get(i-2)==0)return false;
        }
        return true;
    }
}
