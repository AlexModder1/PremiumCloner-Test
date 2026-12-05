#ifndef BLACKBOX_NATIVEIOHOOK_H
#define BLACKBOX_NATIVEIOHOOK_H

class NativeIOHook {
public:
    static void init();
    static void enableLibcInline();
    static void refresh();
    static void dumpRecentCalls(int fd);
};

#endif // BLACKBOX_NATIVEIOHOOK_H
