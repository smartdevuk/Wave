package uk.smartdev.wave;

import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class RoomConnectionTest {
    @Test public void offlineHintDoesNotExposeSocketDiagnostics(){
        for(Exception e:new Exception[]{
            new SocketException("sendto failed: ENETUNREACH (Network is unreachable)"),
            new IOException("EHOSTUNREACH"),
            new SocketTimeoutException("timeout")}){
            String hint=House.detail(e);
            assertTrue(hint.contains("Wi-Fi"));
            assertTrue(hint.contains("search again"));
            assertFalse(hint.contains("UNREACH"));
        }
        assertEquals("Room changed.",House.detail(new IOException("Room changed.")));
    }
}
