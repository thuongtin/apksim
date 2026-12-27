// Standalone macOS runner for faultfixture.c: "fault" 0 or 1, one to a run, "x18" and "span". A handler entered wrongly faults
// for ever with its signal blocked, so a thread of its own ends the process (no fork: the translator's two mappings are
// the parent's).
#include "elfloader.h"
#include <dlfcn.h>
#include <mach/mach.h>
#include <mach/mach_vm.h>
#include <pthread.h>
#include <string.h>
#include <unistd.h>

static void *watch(void *unused) {
  sleep(10);
  fprintf(stderr, "still running after 10 s\n");
  _exit(1);
}

static int executable(const void *p) {
  mach_vm_address_t at = (mach_vm_address_t)p;
  mach_vm_size_t size = 0;
  vm_region_basic_info_data_64_t info;
  mach_msg_type_number_t count = VM_REGION_BASIC_INFO_COUNT_64;
  mach_port_t object = MACH_PORT_NULL;
  if (mach_vm_region(mach_task_self(), &at, &size, VM_REGION_BASIC_INFO_64, (vm_region_info_t)&info, &count, &object)) return -1;
  return (info.protection & VM_PROT_EXECUTE) != 0;
}

int main(int argc, char **argv) {
  if (argc != 4) return 2;
  void *lib = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
  if (!lib) { fprintf(stderr, "%s\n", dlerror()); return 2; }
  Module *(*load)(const char *, char *, size_t) = dlsym(lib, "elf_load");
  void *(*find)(Module *, const char *) = dlsym(lib, "elf_find");
  void (*translate)(const char *) = dlsym(lib, "raw_set_translated");
  void *(*entry)(const void *) = dlsym(lib, "dbt_entry");
  if (!load || !find || !translate || !entry) return 2;
  translate("fault.so");
  char err[1024] = {0};
  Module *m = load(argv[2], err, sizeof err);
  if (!m) { fprintf(stderr, "%s\n", err); return 1; }
  void *found = find(m, "fault");
  if (!found) return 2;
  pthread_t watcher;
  if (pthread_create(&watcher, NULL, watch, NULL)) return 2;
  if (!strcmp(argv[3], "span")) {
    char *(*span)(void) = (char *(*)(void))entry(find(m, "span"));
    char *start = span();
    if (!start || ((uintptr_t)start | 16383) >= (uintptr_t)found) { fprintf(stderr, "no range that starts below the code\n"); return 1; }
    int below = executable(start), code = executable(found);
    if (below != 1 || code != 0) fprintf(stderr, "executable below the code: %d (want 1), the code: %d (want 0)\n", below, code);
    return below != 1 || code != 0;
  }
  if (!strcmp(argv[3], "x18")) {
    int (*x18)(void) = (int (*)(void))entry(find(m, "x18"));
    int wrong = x18();
    if (wrong) fprintf(stderr, "a fault under an instruction that names x18: wrong 0x%x (sp, x18, x8/x9, x18 after, sp after)\n", wrong);
    return wrong != 0;
  }
  int (*fault)(int) = (int (*)(int))entry(found);
  int write = argv[3][0] == '1', want = write ? 7 : 11;  // Linux's SIGBUS and SIGSEGV
  int got = fault(write);
  if (got != want) fprintf(stderr, "the handler was given signal %d, not %d\n", got, want);
  return got != want;
}
