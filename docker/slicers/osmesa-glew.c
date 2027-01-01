/* Bambu Studio's Linux build draws plate pictures in an OSMesa context, but its GLEW was built for GLX:
   it looks functions up through glX and gives up when there is no GLX display. Preloaded together with
   libOSMesa.so.8 (which answers the plain gl* calls), this answers GLEW's glX questions from OSMesa. */
#include <string.h>
typedef void (*fn)(void);
extern fn OSMesaGetProcAddress(const char *name);
static void *display(void) { return (void *)1; }
int glXQueryVersion(void *d, int *major, int *minor) { *major = 1; *minor = 4; return 1; }
const char *glXGetClientString(void *d, int name) { return ""; }
static void nothing(void) {}
fn glXGetProcAddressARB(const unsigned char *name) {
  const char *n = (const char *)name;
  if (!strcmp(n, "glXGetCurrentDisplay")) return (fn)display;
  if (!strncmp(n, "glX", 3)) return nothing;
  return OSMesaGetProcAddress(n);
}
fn glXGetProcAddress(const unsigned char *name) { return glXGetProcAddressARB(name); }
