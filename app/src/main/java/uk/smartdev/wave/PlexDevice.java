package uk.smartdev.wave;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import org.json.JSONException;
import org.json.JSONObject;

/** Device proofs for the Plex PIN and nonce exchanges. Only the public JWK goes to Plex. */
final class PlexDevice {
    // RFC 8410 SubjectPublicKeyInfo for exactly one 32-byte Ed25519 public key.
    private static final byte[] ED_PREFIX={0x30,42,0x30,5,6,3,43,101,112,3,33,0};
    private final String algorithm,kid;
    private final KeyPair pair;

    private PlexDevice(String algorithm,KeyPair pair)throws GeneralSecurityException{
        this.algorithm=algorithm;
        this.pair=pair;
        kid=encode(MessageDigest.getInstance("SHA-256").digest(pair.getPublic().getEncoded()));
    }

    static PlexDevice generate()throws IOException{
        // Some Android providers support Ed25519 signatures but cannot generate or reload Ed keys.
        for(String algorithm:new String[]{"Ed25519","EdDSA"}){
            try{return generate(algorithm);}catch(IOException unavailable){ /* Try the next provider name. */ }
        }
        return generate("RSA");
    }
    static PlexDevice generate(String algorithm)throws IOException{
        try{
            KeyPairGenerator generator=KeyPairGenerator.getInstance(checked(algorithm));
            if("RSA".equals(algorithm))generator.initialize(3072);
            PlexDevice created=new PlexDevice(algorithm,generator.generateKeyPair());
            // Don't register a key that we cannot use after the app restarts.
            return restore(created.exportKey());
        }catch(GeneralSecurityException|RuntimeException failure){throw unavailable();}
    }
    private static String checked(String algorithm)throws IOException{
        if(!"Ed25519".equals(algorithm) && !"EdDSA".equals(algorithm) && !"RSA".equals(algorithm))
            throw unavailable();
        return algorithm;
    }
    private static IOException unavailable(){return new IOException("Couldn’t use the Plex device key.");}
    private static String encode(byte[] data){return Base64.getUrlEncoder().withoutPadding().encodeToString(data);}
    private static String unsigned(BigInteger number){
        byte[] bytes=number.toByteArray();
        return encode(bytes[0]==0?Arrays.copyOfRange(bytes,1,bytes.length):bytes);
    }
    private boolean rsa(){return "RSA".equals(algorithm);}
    private String jwtAlgorithm(){return rsa()?"RS256":"EdDSA";}
    private Signature signature()throws GeneralSecurityException{
        return Signature.getInstance(rsa()?"SHA256withRSA":algorithm);
    }

    JSONObject jwk()throws IOException{
        try{
            JSONObject key=new JSONObject().put("kid",kid).put("alg",jwtAlgorithm()).put("use","sig");
            if(rsa()){
                RSAPublicKey pub=(RSAPublicKey)pair.getPublic();
                if(pub.getModulus().bitLength()<2048)throw unavailable();
                return key.put("kty","RSA").put("n",unsigned(pub.getModulus())).put("e",unsigned(pub.getPublicExponent()));
            }
            byte[] spki=pair.getPublic().getEncoded();
            if(spki.length!=ED_PREFIX.length+32 || !Arrays.equals(ED_PREFIX,Arrays.copyOf(spki,ED_PREFIX.length)))
                throw unavailable();
            return key.put("kty","OKP").put("crv","Ed25519").put("x",encode(Arrays.copyOfRange(spki,ED_PREFIX.length,spki.length)));
        }catch(JSONException|RuntimeException failure){throw unavailable();}
    }

    /** Private key material. Encrypt with PlexSecrets before writing preferences. */
    String exportKey()throws IOException{
        try{return algorithm+"."+encode(pair.getPublic().getEncoded())+"."+encode(pair.getPrivate().getEncoded());}
        catch(RuntimeException failure){throw unavailable();}
    }
    static PlexDevice restore(String exported)throws IOException{
        try{
            if(exported==null || exported.length()>8192)throw unavailable();
            String[] parts=exported.split("\\.",-1);
            if(parts.length!=3)throw unavailable();
            KeyFactory keys=KeyFactory.getInstance(checked(parts[0]));
            Base64.Decoder decoder=Base64.getUrlDecoder();
            PublicKey pub=keys.generatePublic(new X509EncodedKeySpec(decoder.decode(parts[1])));
            PrivateKey priv=keys.generatePrivate(new PKCS8EncodedKeySpec(decoder.decode(parts[2])));
            PlexDevice device=new PlexDevice(parts[0],new KeyPair(pub,priv));
            device.jwk();
            byte[] challenge=device.kid.getBytes(StandardCharsets.US_ASCII);
            Signature verifier=device.signature();
            verifier.initVerify(pub);
            verifier.update(challenge);
            if(!verifier.verify(device.signBytes(challenge)))throw unavailable();
            return device;
        }catch(GeneralSecurityException|RuntimeException failure){throw unavailable();}
    }
    private byte[] signBytes(byte[] bytes)throws GeneralSecurityException{
        Signature signer=signature();
        signer.initSign(pair.getPrivate());
        signer.update(bytes);
        return signer.sign();
    }
    String sign(String client,String nonce)throws IOException{
        if(client==null || !client.matches("[A-Za-z0-9._-]{1,128}") ||
                nonce!=null && (nonce.trim().isEmpty() || nonce.length()>512))
            throw new IOException("Invalid Plex device challenge.");
        try{
            long now=System.currentTimeMillis()/1000;
            JSONObject header=new JSONObject().put("typ","JWT").put("alg",jwtAlgorithm()).put("kid",kid);
            JSONObject payload=new JSONObject().put("aud","plex.tv").put("iss",client)
                    .put("iat",now).put("exp",now+300);
            if(nonce!=null)payload.put("nonce",nonce).put("scope","restricted");
            String message=encode(header.toString().getBytes(StandardCharsets.UTF_8))+"."+
                    encode(payload.toString().getBytes(StandardCharsets.UTF_8));
            return message+"."+encode(signBytes(message.getBytes(StandardCharsets.US_ASCII)));
        }catch(GeneralSecurityException|JSONException|RuntimeException failure){throw unavailable();}
    }
}
