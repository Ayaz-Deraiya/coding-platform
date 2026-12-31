package org.bhantar.contest.problems;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

public final class OptionOrder {
    private OptionOrder(){}
    public static List<Integer> permutation(UUID attempt,UUID revision,int size){
        try{
            long seed=ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest((attempt+":"+revision).getBytes(StandardCharsets.UTF_8))).getLong();
            List<Integer> order=new ArrayList<>();for(int i=0;i<size;i++)order.add(i);
            Collections.shuffle(order,new Random(seed));return order;
        }catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
}
