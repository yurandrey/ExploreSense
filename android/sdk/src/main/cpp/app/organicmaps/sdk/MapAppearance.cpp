#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "drape_frontend/postprocess_renderer.hpp"

extern "C"
{
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_MapAppearance_nativeSetDisplayColorMode(JNIEnv *, jclass, jint mode)
{
  using Mode = df::PostprocessRenderer::DisplayColorMode;
  if (mode < static_cast<jint>(Mode::Normal) || mode > static_cast<jint>(Mode::HighContrastDark))
    return;
  if (df::PostprocessRenderer::SetDisplayColorMode(static_cast<Mode>(mode)) &&
      g_framework != nullptr)
    g_framework->NativeFramework()->InvalidateRendering();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_MapAppearance_nativeSet(JNIEnv *, jclass, jint mapAppearance)
{
  auto const val = static_cast<MapAppearance>(mapAppearance);
  if (val != g_framework->CurrentMapAppearance())
    g_framework->SwitchToMapAppearance(val);
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_MapAppearance_nativeGet(JNIEnv *, jclass)
{
  return g_framework->CurrentMapAppearance();
}
}
