package app.organicmaps.sdk.sound;

import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import java.util.Set;
import java.util.Locale;

/**
 * {@code LanguageData} describes single voice language managed by {@link TtsPlayer}.
 * Supported languages are listed in {@code strings-tts.xml} file, for details see comments there.
 */
public class LanguageData
{
  static class NotAvailableException extends Exception
  {
    NotAvailableException(Locale locale)
    {
      super("Locale \"" + locale + "\" is not supported by current TTS engine");
    }
  }

  public final Locale locale;
  public final String name;
  public final String internalCode;
  public final boolean downloaded;

  LanguageData(String line, String name, TextToSpeech tts, Set<Voice> voices) throws NotAvailableException, IllegalArgumentException
  {
    this.name = name;

    String[] parts = line.split(":");
    String code = (parts.length > 1 ? parts[1] : null);

    parts = parts[0].split("-");
    String language = parts[0];
    internalCode = (code == null ? language : code);

    String country = (parts.length > 1 ? parts[1] : "");
    locale = new Locale(language, country);

    // tts.isLanguageAvailable() may throw IllegalArgumentException if the TTS is corrupted internally.
    int status = tts.isLanguageAvailable(locale);
    if (status < TextToSpeech.LANG_MISSING_DATA)
      throw new NotAvailableException(locale);

    downloaded = findOfflineVoice(voices) != null;
  }

  static boolean isOfflineVoice(Voice voice)
  {
    return voice != null && !voice.isNetworkConnectionRequired() &&
        (voice.getFeatures() == null || !voice.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
  }

  Voice findOfflineVoice(Set<Voice> voices)
  {
    if (voices == null)
      return null;
    Voice best = null;
    int bestScore = -1;
    for (Voice voice : voices)
    {
      if (!isOfflineVoice(voice) || !matchesLocale(voice.getLocale()))
        continue;
      int score = locale.equals(voice.getLocale()) ? 2 :
          locale.getCountry().equals(voice.getLocale().getCountry()) ? 1 : 0;
      if (score > bestScore || (score == bestScore && best != null &&
          voice.getQuality() > best.getQuality()))
      {
        best = voice;
        bestScore = score;
      }
    }
    return best;
  }

  boolean matchesLocale(Locale locale)
  {
    String lang = locale.getLanguage();
    if (!lang.equals(this.locale.getLanguage()))
      return false;

    if ("zh".equals(lang) && "zh-Hant".equals(internalCode))
    {
      // Chinese is a special case
      String country = locale.getCountry();
      return "TW".equals(country) || "MO".equals(country) || "HK".equals(country);
    }

    return true;
  }

  boolean matchesInternalCode(String internalCode)
  {
    return this.internalCode.equals(internalCode);
  }

  @Override
  public String toString()
  {
    return name + ": " + locale + ", internal: " + internalCode + (downloaded ? " - " : " - NOT ") + "downloaded";
  }
}
