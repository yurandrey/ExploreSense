#pragma once

#include "std/target_os.hpp"

#if defined(OMIM_OS_IPHONE)
#define GL_SILENCE_DEPRECATION
#include <OpenGLES/ES2/glext.h>
#include <OpenGLES/ES3/gl.h>
#elif defined(OMIM_OS_MAC)
#define GL_SILENCE_DEPRECATION
#include <OpenGL/gl3.h>
#include <OpenGL/glext.h>
#elif defined(OMIM_OS_WINDOWS)
#include "std/windows.hpp"
#define GL_GLEXT_PROTOTYPES
#include <GL/gl.h>
#include "3party/GL/glext.h"
#elif defined(OMIM_OS_ANDROID)
#define GL_GLEXT_PROTOTYPES
#include <EGL/egl.h>
#if defined(ES_QUICK_ANDROID_NATIVE_HOST)
// API 28+ in the Qt experiment: link the actual system GLES3 functions.
// Avoid legacy GL function-pointer symbols interposing on Qt's GL calls.
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#else
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include "android/sdk/src/main/cpp/app/organicmaps/sdk/opengl/gl3stub.h"
#endif
#elif defined(OMIM_OS_LINUX)
#define GL_GLEXT_PROTOTYPES
#include <GL/gl.h>
#include <GL/glext.h>
#include <dlfcn.h>
#else
#define GL_GLEXT_PROTOTYPES
#include <GL/gl.h>
#include <GL/glext.h>
#endif
