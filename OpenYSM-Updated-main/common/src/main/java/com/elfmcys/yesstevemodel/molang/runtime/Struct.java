package com.elfmcys.yesstevemodel.molang.runtime;

public interface Struct {
    Object getProperty(int name);

    void putProperty(int name, Object value);

    /** Structs do not take more fields than this; the largest one in a model has about a dozen. */
    int MAX_FIELDS = 256;

    default int size() {
        return 0;
    }

    // FIXME: 作为 foreign 变量被访问时有线程安全问题
    Struct copy();
}