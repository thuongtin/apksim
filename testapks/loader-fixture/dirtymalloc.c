// Inserted with DYLD_INSERT_LIBRARIES: malloc's and realloc's new memory is full of '7', so that a text read past its
// end shows (macOS 27 ignores MallocPreScribble).
#include <malloc/malloc.h>
#include <stdlib.h>
#include <string.h>

static void *dirty_malloc(size_t n) {
  void *p = malloc(n);
  if (p) memset(p, '7', malloc_size(p));
  return p;
}

static void *dirty_realloc(void *old, size_t n) {
  size_t had = old ? malloc_size(old) : 0;
  void *p = realloc(old, n);
  if (p && malloc_size(p) > had) memset((char *)p + had, '7', malloc_size(p) - had);
  return p;
}

__attribute__((used, section("__DATA,__interpose"))) static const struct { const void *mine, *theirs; } interposed[] = {
    {(const void *)dirty_malloc, (const void *)malloc},
    {(const void *)dirty_realloc, (const void *)realloc},
};
