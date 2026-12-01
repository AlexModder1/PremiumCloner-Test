package top.niunaijun.blackbox.core;

/**
 * Obsolete. IO redirection lives in {@link RCore} now. This empty class only exists so that an old
 * IOCore.java left over in a project folder (it used removed APIs and broke the build) is overwritten.
 * It is not referenced anywhere and can be deleted.
 */
final class IOCore {
    private IOCore() {
    }
}
