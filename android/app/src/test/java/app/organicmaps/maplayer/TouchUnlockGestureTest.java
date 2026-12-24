package app.organicmaps.maplayer;

import org.junit.Test;
import static org.junit.Assert.*;

public class TouchUnlockGestureTest
{
  @Test public void requiresTwoFullSeconds()
  {
    TouchUnlockGesture gesture = new TouchUnlockGesture();
    gesture.begin(1000, true);
    assertFalse(gesture.ready(2999));
    assertTrue(gesture.ready(3000));
  }

  @Test public void outsideButtonCannotUnlock()
  {
    TouchUnlockGesture gesture = new TouchUnlockGesture();
    gesture.begin(1000, false);
    gesture.update(true);
    assertFalse(gesture.ready(5000));
  }

  @Test public void leavingButtonOrAddingFingerCancelsUntilNewDown()
  {
    TouchUnlockGesture gesture = new TouchUnlockGesture();
    gesture.begin(1000, true);
    gesture.update(false);
    gesture.update(true);
    assertFalse(gesture.ready(5000));
    gesture.begin(5000, true);
    assertTrue(gesture.ready(7000));
  }

  @Test public void releaseOrLifecycleCancellationClearsHold()
  {
    TouchUnlockGesture gesture = new TouchUnlockGesture();
    gesture.begin(1000, true);
    gesture.cancel();
    assertFalse(gesture.ready(5000));
    assertFalse(gesture.isHolding());
  }
}
