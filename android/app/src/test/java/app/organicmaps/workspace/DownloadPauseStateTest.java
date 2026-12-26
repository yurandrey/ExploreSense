package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class DownloadPauseStateTest
{
  private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);

  private static byte[] encode(DownloadPauseState state) throws IOException
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes)) { state.write(out); }
    return bytes.toByteArray();
  }

  private static DownloadPauseState decode(byte[] bytes) throws IOException
  {
    return DownloadPauseState.read(new DataInputStream(new ByteArrayInputStream(bytes)));
  }

  @Test public void groupPauseAndSelectiveResumePersist() throws Exception
  {
    DownloadPauseState state = decode(encode(DownloadPauseState.empty().pause(Set.of(A, B))));
    assertTrue(state.paused(A));
    assertTrue(state.paused(B));
    assertFalse(state.paused(C));
    state = decode(encode(state.resume(Set.of(A))));
    assertFalse(state.paused(A));
    assertTrue(state.paused(B));
    assertTrue(state.hasPauses());
  }

  @Test public void unexpandableGroupFailsClosedUntilExplicitReset() throws Exception
  {
    DownloadPauseState state = decode(encode(DownloadPauseState.empty().pause(Set.of())));
    assertTrue(state.allPaused());
    assertTrue(state.resume(Set.of(A)).paused(A));
    assertTrue(state.paused(C));
    assertFalse(DownloadPauseState.empty().hasPauses());
  }

  @Test public void damagedPauseStateIsNotTreatedAsEmpty() throws Exception
  {
    byte[] valid = encode(DownloadPauseState.empty().pause(Set.of(A)));
    try { decode(Arrays.copyOf(valid, valid.length - 1)); fail(); } catch (IOException expected) {}
    valid[0] = 0;
    try { decode(valid); fail(); } catch (IOException expected) {}
  }
}
