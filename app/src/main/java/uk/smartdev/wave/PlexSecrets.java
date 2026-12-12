package uk.smartdev.wave;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Store only an authenticated ciphertext in preferences. An unclaimed LAN server needs no key. */
final class PlexSecrets {
    private static final String STORE="AndroidKeyStore",ALIAS="wave.plex.token.v1";
    private static final int IV=12,TAG=128;
    private PlexSecrets(){}
    static final class Locked extends IOException {
        Locked(){super("Couldn’t unlock the Plex sign-in. Reconnect in Settings.");}
    }

    static String seal(String plain)throws IOException{
        if("".equals(plain))return "";
        try{return encrypt(plain,key(true));}
        catch(GeneralSecurityException | IOException | RuntimeException unavailable){
            throw new IOException("Android couldn’t protect the Plex sign-in. Try reconnecting.");
        }
    }
    static String open(String encrypted)throws IOException{
        if("".equals(encrypted))return "";
        try{return decrypt(encrypted,key(false));}
        catch(GeneralSecurityException | IOException | RuntimeException unavailable){
            throw new Locked();
        }
    }

    private static synchronized SecretKey key(boolean create)throws GeneralSecurityException,IOException{
        KeyStore store=KeyStore.getInstance(STORE);
        store.load(null);
        SecretKey existing=(SecretKey)store.getKey(ALIAS,null);
        if(existing!=null)return existing;
        if(!create)throw new GeneralSecurityException();
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,STORE);
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    // The keystore generates a new random IV on every encryption. The tag follows the ciphertext.
    static String encrypt(String plain,SecretKey key)throws GeneralSecurityException{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key);
        byte[] iv=cipher.getIV();
        if(iv==null || iv.length!=IV)throw new GeneralSecurityException();
        byte[] body=cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(IV+body.length).put(iv).put(body).array());
    }
    static String decrypt(String encrypted,SecretKey key)throws GeneralSecurityException{
        byte[] data=Base64.getDecoder().decode(encrypted);
        if(data.length<=IV+TAG/8)throw new GeneralSecurityException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(TAG,data,0,IV));
        return new String(cipher.doFinal(data,IV,data.length-IV),StandardCharsets.UTF_8);
    }
}
