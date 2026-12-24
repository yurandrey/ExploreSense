package app.organicmaps.sdk.sound;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Inert compatibility API for restored legacy preferences. No speech engine,
 * voice download, audio focus, or external service is initialized. */
public enum TtsPlayer
{
  INSTANCE;

  public static Runnable sOnReloadCallback;
  public boolean setLanguage(LanguageData ignored) { return false; }
  public static @Nullable LanguageData getSelectedLanguage(List<LanguageData> ignored) { return null; }
  public void initialize(@NonNull Context ignored) {}
  public static boolean isReady() { return false; }
  public Locale getVoiceLocale() { return Locale.getDefault(); }
  public String getLanguageDisplayName() { return null; }
  public void speak(String ignored) {}
  public void playTurnNotifications(@NonNull String[] ignored) {}
  public void stop() {}
  public static boolean isEnabled() { return false; }
  public static void setEnabled(boolean ignored) {}
  public float getVolume() { return 0f; }
  public void setVolume(float ignored) {}
  public @NonNull List<LanguageData> refreshLanguages() { return Collections.emptyList(); }
}
