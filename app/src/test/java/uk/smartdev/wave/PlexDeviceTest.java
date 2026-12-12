package uk.smartdev.wave;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PlexDeviceTest {
    private static final String CLIENT="wave-test-42",NONCE="0a5bb60c-8616-4a47-86e9-a86a4503becf";
    private static byte[] decode(String value){return Base64.getUrlDecoder().decode(value);}
    private static JSONObject read(String value)throws Exception{
        return new JSONObject(new String(decode(value),StandardCharsets.UTF_8));
    }
    private static PublicKey publicKey(JSONObject jwk,boolean rsa)throws Exception{
        assertFalse(jwk.has("d"));
        assertEquals(6,jwk.length());
        assertEquals("sig",jwk.getString("use"));
        if(rsa){
            assertEquals("RSA",jwk.getString("kty"));
            assertEquals("RS256",jwk.getString("alg"));
            assertEquals("AQAB",jwk.getString("e"));
            byte[] n=decode(jwk.getString("n"));
            assertEquals(384,n.length);
            return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
                    new BigInteger(1,n),new BigInteger(1,decode(jwk.getString("e")))));
        }
        assertEquals("OKP",jwk.getString("kty"));
        assertEquals("EdDSA",jwk.getString("alg"));
        assertEquals("Ed25519",jwk.getString("crv"));
        assertEquals(32,decode(jwk.getString("x")).length);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(
                decode("MCowBQYDK2VwAyEA"+jwk.getString("x"))));
    }
    private static void exercise(PlexDevice device,boolean rsa)throws Exception{
        JSONObject key=device.jwk();
        assertEquals(rsa?"RS256":"EdDSA",key.getString("alg"));
        String original=device.sign(CLIENT,null);
        PlexDevice saved=PlexDevice.restore(device.exportKey());
        assertEquals(key.getString("kid"),saved.jwk().getString("kid"));
        String renewed=saved.sign(CLIENT,NONCE);
        verify(key,original,CLIENT,null);
        verify(key,renewed,CLIENT,NONCE);
        assertNotEquals(original,renewed);
    }
    static void verify(JSONObject key,String token,String clientId,String nonce)throws Exception{
        boolean rsa="RS256".equals(key.getString("alg"));
        PublicKey pub=publicKey(key,rsa);
        assertTrue(token.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"));
        String[] parts=token.split("\\.");
        JSONObject header=read(parts[0]),claims=read(parts[1]);
        assertEquals(key.getString("alg"),header.getString("alg"));
        assertEquals(key.getString("kid"),header.getString("kid"));
        assertEquals("JWT",header.getString("typ"));
        assertEquals("plex.tv",claims.getString("aud"));
        assertEquals(clientId,claims.getString("iss"));
        assertTrue(Math.abs(System.currentTimeMillis()/1000-claims.getLong("iat"))<10);
        assertEquals(300,claims.getLong("exp")-claims.getLong("iat"));
        if(nonce==null)assertFalse(claims.has("nonce"));
        else{
            assertEquals(nonce,claims.getString("nonce"));
            assertEquals("restricted",claims.getString("scope"));
        }
        Signature verifier=Signature.getInstance(rsa?"SHA256withRSA":"Ed25519");
        verifier.initVerify(pub);
        verifier.update((parts[0]+"."+parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(decode(parts[2])));
    }
    @Test public void pinAndRefreshWithEd25519()throws Exception{exercise(PlexDevice.generate(),false);}
    @Test public void pinAndRefreshWithRsa()throws Exception{exercise(PlexDevice.generate("RSA"),true);}
    @Test public void rejectsBrokenDeviceOrChallenge()throws Exception{
        PlexDevice first=PlexDevice.generate();
        String[] parts=first.exportKey().split("\\.");
        String other=PlexDevice.generate().exportKey().split("\\.")[2];
        for(String malformed:new String[]{null,"","missing.key","bad.type."+other,parts[0]+"."+parts[1]+"."+other}){
            IOException failure=assertThrows(IOException.class,()->PlexDevice.restore(malformed));
            assertFalse(failure.getMessage().contains(other));
        }
        assertThrows(IOException.class,()->first.sign("",NONCE));
        assertThrows(IOException.class,()->first.sign(CLIENT,""));
    }
}
