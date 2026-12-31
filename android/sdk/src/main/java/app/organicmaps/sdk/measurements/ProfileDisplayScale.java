// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.sdk.measurements;

/** Presentation-only vertical scale, relative to the ordinary full-range
 * chart at unchanged horizontal scale. A platform enlarges the actual
 * plotting area, not the height values, and retains the complete range. */
public enum ProfileDisplayScale
{
  COMPACT(75), NORMAL(100), ENLARGED(150), DOUBLE(200), TRIPLE(300);

  private final int percent;
  ProfileDisplayScale(int percent) { this.percent=percent; }
  public int percent() { return percent; }

  /** Fixed top/bottom decorations do not participate in plot scaling.
   * Round to nearest pixel; never accumulate rounding by resizing an
   * already resized chart. Reject invalid or overflowing dimensions. */
  public int chartHeight(int normalHeight,int fixedVerticalPixels)
  {
    if(normalHeight<=0 || fixedVerticalPixels<0 || fixedVerticalPixels>=normalHeight)
      throw new IllegalArgumentException("Invalid profile plot height");
    long plot=(long)normalHeight-fixedVerticalPixels;
    long height=fixedVerticalPixels+Math.max(1,(plot*percent+50)/100);
    if(height>Integer.MAX_VALUE) throw new IllegalArgumentException("Profile plot height overflow");
    return (int)height;
  }
}
