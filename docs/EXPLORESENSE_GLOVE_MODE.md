# Glove mode (V0.1)

Independent of light/dark theme, disabled by default, stored in the native settings. When enabled:
- Map zoom controls are visible regardless of the ordinary zoom-button preference, and return to the ordinary preference when disabled.
- Main side touch targets are enlarged to at least 64 dp on screens at least 400 dp tall, or 56 dp in shorter layouts. Bottom controls are enlarged only on sufficiently wide non-navigation layouts; compact navigation search wheel spacing is preserved.
- Volume up/down zoom on release in the active map window, not in other activities, dialogs or focused text fields. Hardware back retains its ordinary meaning unless the touch lock is active.
- Lock via main menu or long press on My position, including navigation. The transparent in-app touch shield prevents touches from reaching map and map controls. Long-press the unlock button, or use system Back. The lock clears when the activity pauses or is recreated so a user cannot be locked out. It does not lock the entire Android device.
- Not yet Android-compiled or phone-tested. Check normal and compact layouts, navigation, rotation, zoom buttons preference restoration, system Back, and repeated lock/unlock. Further accessibility and layout adjustments may be needed.
