package tv.iqtvlite.legacy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class LegacyLogoLoaderTest {
    private static final int LIMIT = 2 * 1024 * 1024;

    @Test public void allowsExactLimit() throws IOException {
        assertEquals(LIMIT, LegacyLogoLoader.readBytes(new ByteArrayInputStream(new byte[LIMIT])).length);
    }

    @Test(expected = IOException.class)
    public void rejectsUnknownLengthOverLimit() throws IOException {
        LegacyLogoLoader.readBytes(new ByteArrayInputStream(new byte[LIMIT + 1]));
    }
}
