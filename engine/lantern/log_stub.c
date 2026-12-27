// The command-line test build is static, and Android's log library only exists as a shared one.
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
int __android_log_print(int p, const char* t, const char* f, ...) { va_list a; va_start(a, f); int r = vfprintf(stderr, f, a); va_end(a); return r; }
int __android_log_write(int p, const char* t, const char* m) { return fprintf(stderr, "%s\n", m); }
void __android_log_assert(const char* c, const char* t, const char* f, ...) { abort(); }
