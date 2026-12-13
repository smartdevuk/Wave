package uk.smartdev.wave;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

// Separate process because the offline music fixture installs a URL handler.
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35, qualifiers="w1180dp-h820dp-land-xhdpi")
public class TabletShowcaseTest {
    @Test public void tabletMixer() throws Exception {
        System.setProperty("w","1180");
        System.setProperty("h","820");
        try { new ShowcaseTest().renderApp(); }
        finally {System.clearProperty("w");System.clearProperty("h");}
    }
}
