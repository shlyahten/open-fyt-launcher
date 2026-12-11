package com.syu.ipc;

import com.syu.ipc.IModuleCallback;

/**
 * AIDL-контракт шины FYT (com.syu.ms).
 * Порядок методов ВАЖЕН: transaction codes = 1 (cmd), 2 (get), 3 (register), 4 (unregister).
 * Метод get() возвращает null в радио-модуле; объявлен как void, чтобы не зависеть
 * от служебного Parcelable-формата сервера.
 */
interface IRemoteModule {
    void cmd(int code, in int[] ints, in float[] floats, in String[] strs);
    void get(int code, in int[] ints, in float[] floats, in String[] strs);
    void register(IModuleCallback callback, int code, int flags);
    void unregister(IModuleCallback callback, int code);
}
